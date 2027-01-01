package upstream

import (
	"context"
	"errors"
	"net"
	"net/netip"
	"sort"
	"strconv"
	"sync"
	"syscall"
	"time"

	"github.com/miekg/dns"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/socketmark"
)

const (
	fastestProbeTimeout = 150 * time.Millisecond
	fastestProbeMaxIPs  = 4
	fastestCacheMaxSize = 512
	fastestAliveTTL     = 5 * time.Minute
	fastestDeadTTL      = 60 * time.Second
)

type ipRTTEntry struct {
	rtt       time.Duration
	dead      bool
	expiresAt time.Time
}

type ipRTTCache struct {
	mu      sync.RWMutex
	entries map[netip.Addr]ipRTTEntry
}

func newIPRTTCache() *ipRTTCache {
	return &ipRTTCache{entries: make(map[netip.Addr]ipRTTEntry, 64)}
}

func (c *ipRTTCache) Get(ip netip.Addr, now time.Time) (ipRTTEntry, bool) {
	if c == nil {
		return ipRTTEntry{}, false
	}
	c.mu.RLock()
	ent, ok := c.entries[ip]
	c.mu.RUnlock()
	if !ok || !now.Before(ent.expiresAt) {
		return ipRTTEntry{}, false
	}
	return ent, true
}

func (c *ipRTTCache) Put(ip netip.Addr, rtt time.Duration, dead bool, now time.Time) {
	if c == nil {
		return
	}
	ttl := fastestAliveTTL
	if dead {
		ttl = fastestDeadTTL
	}
	c.mu.Lock()
	if len(c.entries) >= fastestCacheMaxSize {
		for k, v := range c.entries {
			if !now.Before(v.expiresAt) {
				delete(c.entries, k)
			}
		}
		if len(c.entries) >= fastestCacheMaxSize {
			for k := range c.entries {
				delete(c.entries, k)
				if len(c.entries) <= fastestCacheMaxSize*3/4 {
					break
				}
			}
		}
	}
	c.entries[ip] = ipRTTEntry{rtt: rtt, dead: dead, expiresAt: now.Add(ttl)}
	c.mu.Unlock()
}

func (c *ipRTTCache) Clear() {
	if c == nil {
		return
	}
	c.mu.Lock()
	clear(c.entries)
	c.mu.Unlock()
}

// isPublicGlobalIP reports whether ip is a routable global address suitable
// for outbound RTT probing (never probes loopback, RFC1918 private, link-local,
// multicast, or unspecified addresses).
func isPublicGlobalIP(ip netip.Addr) bool {
	if !ip.IsValid() {
		return false
	}
	ip = ip.Unmap()
	return ip.IsGlobalUnicast() && !ip.IsPrivate() && !ip.IsLoopback() &&
		!ip.IsLinkLocalUnicast() && !ip.IsLinkLocalMulticast() && !ip.IsMulticast() && !ip.IsUnspecified()
}

func rrToAddr(rr dns.RR) (netip.Addr, bool) {
	switch v := rr.(type) {
	case *dns.A:
		if ip4 := v.A.To4(); ip4 != nil {
			return netip.AddrFrom4([4]byte(ip4)), true
		}
	case *dns.AAAA:
		if ip16 := v.AAAA.To16(); ip16 != nil {
			return netip.AddrFrom16([16]byte(ip16)), true
		}
	}
	return netip.Addr{}, false
}

// defaultProbeIP performs one bounded non-blocking TCP-443 connect to measure
// real path RTT. A fast TCP RST (ECONNREFUSED) still proves host reachability
// and round-trip latency, matching SmartDNS semantics.
func (c *Client) defaultProbeIP(ctx context.Context, ip netip.Addr) (time.Duration, bool) {
	dialer := &net.Dialer{
		Timeout: fastestProbeTimeout,
		Control: socketmark.Control(c.socketMark),
	}
	target := net.JoinHostPort(ip.String(), strconv.Itoa(443))
	start := time.Now()
	conn, err := dialer.DialContext(ctx, "tcp", target)
	rtt := time.Since(start)
	if err == nil {
		_ = conn.Close()
		return rtt, true
	}
	if errors.Is(err, syscall.ECONNREFUSED) {
		return rtt, true
	}
	return 0, false
}

func (c *Client) probeIP(ctx context.Context, ip netip.Addr) (time.Duration, bool) {
	if c.ipProbe != nil {
		return c.ipProbe(ctx, ip)
	}
	return c.defaultProbeIP(ctx, ip)
}

func (c *Client) fastestAddrQuery(ctx context.Context, eps []*endpoint, req *dns.Msg) (*dns.Msg, error) {
	resp, err := c.raceEndpoints(ctx, eps, req, true)
	if err != nil || resp == nil || resp.Rcode != dns.RcodeSuccess || len(req.Question) == 0 {
		return resp, err
	}
	qt := req.Question[0].Qtype
	if qt != dns.TypeA && qt != dns.TypeAAAA {
		return resp, nil
	}
	c.rankFastestAddrs(ctx, resp)
	return resp, nil
}

// rankFastestAddrs reorders A/AAAA answer records in place so the lowest-RTT
// reachable public IP comes first and dead nodes sink to the end. Non-address
// records (such as CNAMEs) keep their original positions. Always fail-open:
// no answer record is ever removed.
func (c *Client) rankFastestAddrs(ctx context.Context, resp *dns.Msg) {
	if resp == nil || len(resp.Answer) < 2 {
		return
	}
	type addrSlot struct {
		idx int
		ip  netip.Addr
		rr  dns.RR
	}
	slots := make([]addrSlot, 0, len(resp.Answer))
	seen := make(map[netip.Addr]struct{}, len(resp.Answer))
	var publicIPs []netip.Addr
	for i, rr := range resp.Answer {
		ip, ok := rrToAddr(rr)
		if !ok {
			continue
		}
		slots = append(slots, addrSlot{idx: i, ip: ip, rr: rr})
		if isPublicGlobalIP(ip) {
			if _, dup := seen[ip]; !dup {
				seen[ip] = struct{}{}
				publicIPs = append(publicIPs, ip)
			}
		}
	}
	if len(publicIPs) < 2 {
		return
	}

	now := c.currentTime()
	results := make(map[netip.Addr]ipRTTEntry, len(publicIPs))
	var toProbe []netip.Addr
	for _, ip := range publicIPs {
		if ent, ok := c.rttCache.Get(ip, now); ok {
			results[ip] = ent
		} else if len(toProbe) < fastestProbeMaxIPs {
			toProbe = append(toProbe, ip)
		}
	}

	if len(toProbe) > 0 {
		budget := fastestProbeTimeout
		if ctx != nil {
			if dl, ok := ctx.Deadline(); ok {
				rem := time.Until(dl) / 2
				if rem <= 0 {
					budget = 0
				} else if rem < budget {
					budget = rem
				}
			}
		}
		if budget >= 10*time.Millisecond {
			parent := context.Background()
			if ctx != nil {
				parent = ctx
			}
			probeCtx, cancel := context.WithTimeout(parent, budget)
			fullBudget := budget >= fastestProbeTimeout
			type probeRes struct {
				ip    netip.Addr
				rtt   time.Duration
				alive bool
			}
			ch := make(chan probeRes, len(toProbe))
			for _, ip := range toProbe {
				ip := ip
				go func() {
					rtt, alive := c.probeIP(probeCtx, ip)
					ch <- probeRes{ip: ip, rtt: rtt, alive: alive}
				}()
			}
			for range toProbe {
				res := <-ch
				// Never poison rttCache with dead=true when caller context was
				// cancelled or probing ran under a truncated remaining deadline.
				if res.alive || (fullBudget && (ctx == nil || ctx.Err() == nil)) {
					c.rttCache.Put(res.ip, res.rtt, !res.alive, now)
				}
				if res.alive || fullBudget {
					results[res.ip] = ipRTTEntry{rtt: res.rtt, dead: !res.alive}
				}
			}
			cancel()
		}
	}

	// Score order: 0 = alive (ordered by RTT asc), 1 = unprobed, 2 = dead.
	type ranked struct {
		slot  addrSlot
		tier  int
		rtt   time.Duration
		order int
	}
	items := make([]ranked, len(slots))
	for i, s := range slots {
		r := ranked{slot: s, tier: 1, order: i}
		if ent, ok := results[s.ip]; ok {
			if ent.dead {
				r.tier = 2
			} else {
				r.tier = 0
				r.rtt = ent.rtt
			}
		}
		items[i] = r
	}
	sort.SliceStable(items, func(i, j int) bool {
		if items[i].tier != items[j].tier {
			return items[i].tier < items[j].tier
		}
		if items[i].tier == 0 && items[i].rtt != items[j].rtt {
			return items[i].rtt < items[j].rtt
		}
		return items[i].order < items[j].order
	})
	for i, s := range slots {
		resp.Answer[s.idx] = items[i].slot.rr
	}
}
