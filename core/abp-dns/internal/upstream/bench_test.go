package upstream

import (
	"fmt"
	"sync/atomic"
	"testing"
	"time"

	"github.com/miekg/dns"
)

const benchmarkCacheEntries = 256

func benchmarkQuestion(name string) dns.Question {
	return dns.Question{Name: dns.Fqdn(name), Qtype: dns.TypeA, Qclass: dns.ClassINET}
}

func benchmarkResponse(name string) *dns.Msg {
	msg := new(dns.Msg)
	msg.SetQuestion(dns.Fqdn(name), dns.TypeA)
	msg.Response = true
	msg.Answer = []dns.RR{&dns.A{
		Hdr: dns.RR_Header{Name: dns.Fqdn(name), Rrtype: dns.TypeA, Class: dns.ClassINET, Ttl: 300},
		A:   []byte{93, 184, 216, 34},
	}}
	return msg
}

// fillBenchmarkCache preloads warm entries so lookups exercise the LRU fast
// path instead of the miss path.
func fillBenchmarkCache(b *testing.B, n int) (*Cache, []dns.Question) {
	b.Helper()
	cache := NewCache(n*2, 0)
	questions := make([]dns.Question, n)
	for i := 0; i < n; i++ {
		name := fmt.Sprintf("host%d.cache-bench.example", i)
		questions[i] = benchmarkQuestion(name)
		if !cache.Put(questions[i], benchmarkResponse(name)) {
			b.Fatalf("preload %q failed", name)
		}
	}
	if got := cache.Len(); got != n {
		b.Fatalf("cache holds %d entries, want %d", got, n)
	}
	return cache, questions
}

// BenchmarkCacheLookupHit measures a warm LRU lookup that returns a defensive
// copy of the cached response.
func BenchmarkCacheLookupHit(b *testing.B) {
	cache, questions := fillBenchmarkCache(b, benchmarkCacheEntries)
	q := questions[0]
	if _, ok := cache.Get(q); !ok {
		b.Fatalf("warm entry %q missing", q.Name)
	}
	b.ReportAllocs()
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		cache.Get(q)
	}
}

// BenchmarkCacheLookupParallel measures concurrent warm lookups spread over
// many keys, the pattern of parallel client queries hitting one resolver cache.
func BenchmarkCacheLookupParallel(b *testing.B) {
	cache, questions := fillBenchmarkCache(b, benchmarkCacheEntries)
	var counter atomic.Uint64
	b.ReportAllocs()
	b.ResetTimer()
	b.RunParallel(func(pb *testing.PB) {
		for pb.Next() {
			idx := int(counter.Add(1) % uint64(len(questions)))
			cache.Get(questions[idx])
		}
	})
	b.StopTimer()
	// Keep the compiler from proving the cache is only written once.
	if cache.Len() == 0 {
		b.Fatal("cache emptied during benchmark")
	}
}

// BenchmarkCacheLookupMiss measures the negative path: a key that is not
// cached must not allocate a response.
func BenchmarkCacheLookupMiss(b *testing.B) {
	cache := NewCache(benchmarkCacheEntries, time.Minute)
	q := benchmarkQuestion("absent.cache-bench.example")
	b.ReportAllocs()
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		cache.Get(q)
	}
}
