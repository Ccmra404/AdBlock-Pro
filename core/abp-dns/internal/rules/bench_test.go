package rules

import (
	"bytes"
	"fmt"
	"sync/atomic"
	"testing"

	"github.com/miekg/dns"
)

const benchmarkRuleCount = 100000

// buildBenchmarkRules creates a 100k-line mixed rule set shaped like a real
// AdGuard/AdBlock subscription: hosts entries, domain anchors, exceptions,
// $important and $dnstype modifiers plus a few wildcards.
func buildBenchmarkRules(n int) []byte {
	var b bytes.Buffer
	b.Grow(n * 32)
	for i := 0; i < n; i++ {
		switch {
		case i%1000 == 0:
			fmt.Fprintf(&b, "||wild*%d.example^\n", i)
		case i%10 == 0:
			fmt.Fprintf(&b, "0.0.0.0 host%d.tracker.example\n", i)
		case i%10 == 1:
			fmt.Fprintf(&b, "||ads%d.example^\n", i)
		case i%10 == 2:
			fmt.Fprintf(&b, "||analytics%d.example^$important\n", i)
		case i%10 == 3:
			fmt.Fprintf(&b, "@@||safe%d.example^\n", i)
		case i%10 == 4:
			fmt.Fprintf(&b, "plain%d.example\n", i)
		case i%10 == 5:
			fmt.Fprintf(&b, "||typed%d.example^$dnstype=A\n", i)
		case i%10 == 6:
			fmt.Fprintf(&b, "||bad%d.example^$dnstype=~AAAA\n", i)
		case i%10 == 7:
			fmt.Fprintf(&b, "||deep.sub%d.example^\n", i)
		default:
			fmt.Fprintf(&b, "||cdn%d.example^\n", i)
		}
	}
	return b.Bytes()
}

func loadBenchmarkEngine(b *testing.B, data []byte) *Engine {
	b.Helper()
	e := New()
	if _, err := e.LoadList("bench", false, bytes.NewReader(data)); err != nil {
		b.Fatalf("LoadList: %v", err)
	}
	if e.Len() < benchmarkRuleCount/2 {
		b.Fatalf("loaded only %d rules", e.Len())
	}
	return e
}

// BenchmarkRuleCompile100k measures parsing and indexing a 100k-line
// subscription from scratch, including the per-line metadata allocations.
func BenchmarkRuleCompile100k(b *testing.B) {
	data := buildBenchmarkRules(benchmarkRuleCount)
	b.SetBytes(int64(len(data)))
	b.ReportAllocs()
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		e := New()
		if _, err := e.LoadList("bench", false, bytes.NewReader(data)); err != nil {
			b.Fatalf("LoadList: %v", err)
		}
	}
}

var benchmarkHitQueries = []string{
	"x.ads77771.example",
	"host10.tracker.example",
	"plain44444.example",
	"a.typed55555.example",
	"wildX9000.example",
}

var benchmarkHitTypes = []uint16{dns.TypeA, dns.TypeAAAA, dns.TypeA, dns.TypeA, dns.TypeA}

// BenchmarkRuleMatchHit measures single-threaded lookup of rules that exist in
// the 100k-line set. The DNS hot path must stay near zero-allocation; the only
// remaining allocation is the bounded match slice.
func BenchmarkRuleMatchHit(b *testing.B) {
	e := loadBenchmarkEngine(b, buildBenchmarkRules(benchmarkRuleCount))
	for i, q := range benchmarkHitQueries {
		if e.Match(q, benchmarkHitTypes[i]).Verdict == VerdictNone {
			b.Fatalf("benchmark query %q unexpectedly missed", q)
		}
	}
	b.ReportAllocs()
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		idx := i % len(benchmarkHitQueries)
		e.Match(benchmarkHitQueries[idx], benchmarkHitTypes[idx])
	}
}

// BenchmarkRuleMatchMiss measures the negative path: the engine has to walk
// every priority band of a 100k-line set and find nothing.
func BenchmarkRuleMatchMiss(b *testing.B) {
	e := loadBenchmarkEngine(b, buildBenchmarkRules(benchmarkRuleCount))
	if got := e.Match("no-such-rule.example", dns.TypeA).Verdict; got != VerdictNone {
		b.Fatalf("miss query matched: %v", got)
	}
	b.ReportAllocs()
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		e.Match("no-such-rule.example", dns.TypeA)
	}
}

// BenchmarkRuleMatchParallel measures concurrent lookup throughput, the shape
// of a busy Android resolver with many client goroutines.
func BenchmarkRuleMatchParallel(b *testing.B) {
	e := loadBenchmarkEngine(b, buildBenchmarkRules(benchmarkRuleCount))
	var counter atomic.Uint64
	b.ReportAllocs()
	b.ResetTimer()
	b.RunParallel(func(pb *testing.PB) {
		for pb.Next() {
			idx := int(counter.Add(1) % uint64(len(benchmarkHitQueries)))
			e.Match(benchmarkHitQueries[idx], benchmarkHitTypes[idx])
		}
	})
}
