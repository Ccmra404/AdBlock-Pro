package upstream

import (
	"container/list"
	"sync"
	"time"

	"github.com/miekg/dns"
)

type cacheKey struct {
	name   string
	qtype  uint16
	qclass uint16
}

type cacheEntry struct {
	key        cacheKey
	msg        *dns.Msg
	stored     time.Time
	expires    time.Time
	hits       uint32
	prefetched bool
	// gen is the cache generation the entry was stored in. Entries from an
	// older generation describe a previous network and are never served.
	gen uint64
}

const (
	// prefetchMinTTL avoids prefetching very short-lived DNS records.
	prefetchMinTTL = 10 * time.Second
	// prefetchMinHits limits background prefetching to hot domains queried
	// multiple times from cache, so one-shot lookups never waste upstream traffic.
	prefetchMinHits uint32 = 2
	// prefetchRemainingDivisor triggers prefetch in the final 10% (1/10) of TTL.
	prefetchRemainingDivisor = 10
)

// Cache is a bounded, concurrency-safe LRU cache for DNS responses. Entries
// expire according to the smallest record TTL (or SOA negative TTL for
// negative answers) and an optional maximum TTL cap.
type Cache struct {
	mu         sync.Mutex
	capacity   int
	maxTTL     time.Duration
	generation uint64
	order      *list.List
	items      map[cacheKey]*list.Element
}

// NewCache creates a cache holding at most capacity entries. A maxTTL > 0
// caps how long an entry may be cached.
func NewCache(capacity int, maxTTL time.Duration) *Cache {
	if capacity <= 0 {
		capacity = 1
	}
	if maxTTL < 0 {
		maxTTL = 0
	}
	return &Cache{
		capacity: capacity,
		maxTTL:   maxTTL,
		order:    list.New(),
		items:    make(map[cacheKey]*list.Element),
	}
}

func keyFromQuestion(q dns.Question) cacheKey {
	name := q.Name
	if len(name) > 0 && name[len(name)-1] == '.' {
		name = name[:len(name)-1]
	}
	return cacheKey{name: stringLower(name), qtype: q.Qtype, qclass: q.Qclass}
}

// staleTTL is the TTL advertised for an expired entry served by the
// optimistic cache while a background refresh is running. It is deliberately
// tiny: Android netd adds its own long-lived cache on top of the resolver, so a
// stale answer must not be pinned by a large TTL once the upstream recovers.
const staleTTL uint32 = 5

// optimisticEligible reports whether a response may be replayed by the
// optimistic cache. Only NOERROR and NXDOMAIN describe data; SERVFAIL, REFUSED
// and other error codes describe a transient failure and must never be served
// stale.
func optimisticEligible(msg *dns.Msg) bool {
	if msg == nil {
		return false
	}
	return msg.Rcode == dns.RcodeSuccess || msg.Rcode == dns.RcodeNameError
}

// Get returns a copy of the cached response with its TTLs aged by the time
// spent in the cache. Expired entries are removed.
func (c *Cache) Get(q dns.Question) (*dns.Msg, bool) {
	msg, _, ok := c.lookup(q, 0)
	return msg, ok
}

// lookup returns a cached response. When the entry is expired but still inside
// grace, the response is returned with stale=true and every TTL is reduced to
// staleTTL so clients do not pin the stale data. grace <= 0 disables stale
// serving and expired entries are dropped instead.
func (c *Cache) lookup(q dns.Question, grace time.Duration) (*dns.Msg, bool, bool) {
	msg, stale, _, ok := c.lookupWithPrefetch(q, grace)
	return msg, stale, ok
}

// lookupWithPrefetch behaves like lookup and also reports whether a fresh,
// frequently hit entry has entered the final 10% of its TTL and should be
// proactively refreshed in the background.
func (c *Cache) lookupWithPrefetch(q dns.Question, grace time.Duration) (*dns.Msg, bool, bool, bool) {
	if c == nil {
		return nil, false, false, false
	}
	key := keyFromQuestion(q)
	now := time.Now()

	c.mu.Lock()
	el, ok := c.items[key]
	if !ok {
		c.mu.Unlock()
		return nil, false, false, false
	}
	entry := el.Value.(*cacheEntry)
	if entry.gen != c.generation {
		// The entry belongs to a previous network: never replay it. Dropping
		// it here keeps the cache from slowly filling with unusable records.
		c.order.Remove(el)
		delete(c.items, key)
		c.mu.Unlock()
		return nil, false, false, false
	}
	if now.Before(entry.expires) {
		c.order.MoveToFront(el)
		entry.hits++
		shouldPrefetch := false
		if !entry.prefetched && entry.hits >= prefetchMinHits {
			totalTTL := entry.expires.Sub(entry.stored)
			remaining := entry.expires.Sub(now)
			if totalTTL >= prefetchMinTTL && remaining <= totalTTL/prefetchRemainingDivisor {
				entry.prefetched = true
				shouldPrefetch = true
			}
		}
		cachedMsg := entry.msg
		age := uint32(now.Sub(entry.stored) / time.Second)
		c.mu.Unlock()
		msg := cachedMsg.Copy()
		ageMessage(msg, age)
		return msg, false, shouldPrefetch, true
	}
	if grace > 0 && now.Before(entry.expires.Add(grace)) {
		if !optimisticEligible(entry.msg) {
			// A cached failure must neither be replayed nor keep occupying
			// the cache; drop it so the next query goes upstream.
			c.order.Remove(el)
			delete(c.items, key)
			c.mu.Unlock()
			return nil, false, false, false
		}
		c.order.MoveToFront(el)
		cachedMsg := entry.msg
		c.mu.Unlock()
		msg := cachedMsg.Copy()
		setTTLs(msg, staleTTL)
		return msg, true, false, true
	}
	c.order.Remove(el)
	delete(c.items, key)
	c.mu.Unlock()
	return nil, false, false, false
}

// Put stores a copy of msg if it carries a usable TTL. The boolean result
// reports whether the response was cached.
func (c *Cache) Put(q dns.Question, msg *dns.Msg) bool {
	stored, _ := c.putWithGen(q, msg, 0, false)
	return stored
}

// PutIfGeneration stores msg only if c.generation still matches expectedGen,
// preventing pre-network-switch answers from entering the new generation.
func (c *Cache) PutIfGeneration(q dns.Question, msg *dns.Msg, expectedGen uint64) (stored, genChanged bool) {
	return c.putWithGen(q, msg, expectedGen, true)
}

func (c *Cache) putWithGen(q dns.Question, msg *dns.Msg, expectedGen uint64, checkGen bool) (bool, bool) {
	if c == nil || msg == nil {
		return false, false
	}
	// Error responses are transient: caching them (or replaying them stale)
	// would extend an upstream outage past its real duration.
	if !optimisticEligible(msg) {
		return false, false
	}
	ttl := responseTTL(msg)
	if ttl == 0 {
		return false, false
	}
	cacheFor := time.Duration(ttl) * time.Second
	if c.maxTTL > 0 && cacheFor > c.maxTTL {
		cacheFor = c.maxTTL
	}
	if cacheFor <= 0 {
		return false, false
	}

	key := keyFromQuestion(q)
	now := time.Now()
	stored := msg.Copy()
	if c.maxTTL > 0 {
		maxSec := uint32(c.maxTTL / time.Second)
		if maxSec == 0 {
			maxSec = 1
		}
		clampTTLs(stored, maxSec)
	}
	entry := &cacheEntry{
		key:     key,
		msg:     stored,
		stored:  now,
		expires: now.Add(cacheFor),
	}

	c.mu.Lock()
	defer c.mu.Unlock()
	if checkGen && c.generation != expectedGen {
		return false, true
	}
	entry.gen = c.generation
	if el, ok := c.items[key]; ok {
		el.Value = entry
		c.order.MoveToFront(el)
		return true, false
	}
	el := c.order.PushFront(entry)
	c.items[key] = el
	for c.order.Len() > c.capacity {
		last := c.order.Back()
		if last == nil {
			break
		}
		c.order.Remove(last)
		delete(c.items, last.Value.(*cacheEntry).key)
	}
	return true, false
}

// Delete removes the cached entry for q, if any.
func (c *Cache) Delete(q dns.Question) {
	if c == nil {
		return
	}
	key := keyFromQuestion(q)
	c.mu.Lock()
	defer c.mu.Unlock()
	if el, ok := c.items[key]; ok {
		c.order.Remove(el)
		delete(c.items, key)
	}
}

// Clear drops every cached entry.
func (c *Cache) Clear() {
	if c == nil {
		return
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	c.order = list.New()
	c.items = make(map[cacheKey]*list.Element)
}

// BumpGeneration invalidates every entry stored so far without touching the
// entries themselves. A network switch (Wi-Fi <-> mobile, captive portal)
// makes previously cached answers untrustworthy; the stale records are dropped
// lazily on their next lookup so no query ever replays them.
func (c *Cache) BumpGeneration() {
	if c == nil {
		return
	}
	c.mu.Lock()
	c.generation++
	c.mu.Unlock()
}

// Generation returns the current cache generation token.
func (c *Cache) Generation() uint64 {
	if c == nil {
		return 0
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.generation
}

// Len reports the number of cached entries.
func (c *Cache) Len() int {
	if c == nil {
		return 0
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	return len(c.items)
}

func clampTTLs(msg *dns.Msg, max uint32) {
	if msg == nil {
		return
	}
	for _, section := range [][]dns.RR{msg.Answer, msg.Ns, msg.Extra} {
		for _, rr := range section {
			if rr == nil || rr.Header().Rrtype == dns.TypeOPT {
				continue
			}
			if rr.Header().Ttl > max {
				rr.Header().Ttl = max
			}
		}
	}
}

// setTTLs overwrites every record TTL with ttl. It is used for stale responses
// served by the optimistic cache.
func setTTLs(msg *dns.Msg, ttl uint32) {
	if msg == nil {
		return
	}
	for _, section := range [][]dns.RR{msg.Answer, msg.Ns, msg.Extra} {
		for _, rr := range section {
			if rr == nil || rr.Header().Rrtype == dns.TypeOPT {
				continue
			}
			rr.Header().Ttl = ttl
		}
	}
}

func ageMessage(msg *dns.Msg, age uint32) {
	if msg == nil || age == 0 {
		return
	}
	for _, section := range [][]dns.RR{msg.Answer, msg.Ns, msg.Extra} {
		for _, rr := range section {
			if rr == nil || rr.Header().Rrtype == dns.TypeOPT {
				continue
			}
			h := rr.Header()
			if h.Ttl > age {
				h.Ttl -= age
			} else {
				h.Ttl = 0
			}
		}
	}
}

func responseTTL(msg *dns.Msg) uint32 {
	if msg == nil {
		return 0
	}
	var ttl uint32
	found := false
	for _, rr := range msg.Answer {
		if rr == nil || rr.Header().Rrtype == dns.TypeOPT {
			continue
		}
		h := rr.Header().Ttl
		if !found || h < ttl {
			ttl = h
			found = true
		}
	}
	if found && ttl > 0 {
		return ttl
	}
	// Negative caching: RFC 2308 uses min(SOA TTL, SOA.MINIMUM), capped to
	// 300 seconds for sanity.
	for _, rr := range msg.Ns {
		soa, ok := rr.(*dns.SOA)
		if !ok {
			continue
		}
		t := soa.Hdr.Ttl
		if soa.Minttl < t {
			t = soa.Minttl
		}
		if t > 300 {
			t = 300
		}
		return t
	}
	return 0
}

func stringLower(s string) string {
	// Avoid importing strings only for ToLower in this hot path.
	for i := 0; i < len(s); i++ {
		if s[i] >= 'A' && s[i] <= 'Z' {
			b := []byte(s)
			for j := i; j < len(b); j++ {
				if b[j] >= 'A' && b[j] <= 'Z' {
					b[j] += 'a' - 'A'
				}
			}
			return string(b)
		}
	}
	return s
}
