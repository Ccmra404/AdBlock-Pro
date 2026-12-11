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
	key     cacheKey
	msg     *dns.Msg
	stored  time.Time
	expires time.Time
}

// Cache is a bounded, concurrency-safe LRU cache for DNS responses. Entries
// expire according to the smallest record TTL (or SOA negative TTL for
// negative answers) and an optional maximum TTL cap.
type Cache struct {
	mu       sync.Mutex
	capacity int
	maxTTL   time.Duration
	order    *list.List
	items    map[cacheKey]*list.Element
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

// Get returns a copy of the cached response with its TTLs aged by the time
// spent in the cache. Expired entries are removed.
func (c *Cache) Get(q dns.Question) (*dns.Msg, bool) {
	if c == nil {
		return nil, false
	}
	key := keyFromQuestion(q)
	now := time.Now()

	c.mu.Lock()
	el, ok := c.items[key]
	if !ok {
		c.mu.Unlock()
		return nil, false
	}
	entry := el.Value.(*cacheEntry)
	if !now.Before(entry.expires) {
		c.order.Remove(el)
		delete(c.items, key)
		c.mu.Unlock()
		return nil, false
	}
	c.order.MoveToFront(el)
	msg := entry.msg.Copy()
	age := uint32(now.Sub(entry.stored) / time.Second)
	c.mu.Unlock()

	ageMessage(msg, age)
	return msg, true
}

// Put stores a copy of msg if it carries a usable TTL. The boolean result
// reports whether the response was cached.
func (c *Cache) Put(q dns.Question, msg *dns.Msg) bool {
	if c == nil || msg == nil {
		return false
	}
	ttl := responseTTL(msg)
	if ttl == 0 {
		return false
	}
	cacheFor := time.Duration(ttl) * time.Second
	if c.maxTTL > 0 && cacheFor > c.maxTTL {
		cacheFor = c.maxTTL
	}
	if cacheFor <= 0 {
		return false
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
	if el, ok := c.items[key]; ok {
		el.Value = entry
		c.order.MoveToFront(el)
		return true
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
	return true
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
