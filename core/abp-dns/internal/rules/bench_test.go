package rules

import (
	"bytes"
	"fmt"
	"testing"

	"github.com/miekg/dns"
)

const benchmarkRuleCount = 100000

// buildBenchmarkRules creates a 100k-line mixed rule set.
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

func BenchmarkLoad100kRules(b *testing.B) {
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

func BenchmarkMatch100kRules(b *testing.B) {
	e := loadBenchmarkEngine(b, buildBenchmarkRules(benchmarkRuleCount))
	queries := []string{
		"x.ads77771.example",
		"host10.tracker.example",
		"plain44444.example",
		"a.typed55555.example",
		"wildX9000.example",
	}
	qtypes := []uint16{dns.TypeA, dns.TypeAAAA, dns.TypeA, dns.TypeA, dns.TypeA}
	b.ReportAllocs()
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		idx := i % len(queries)
		e.Match(queries[idx], qtypes[idx])
	}
}

func BenchmarkMatchMiss100kRules(b *testing.B) {
	e := loadBenchmarkEngine(b, buildBenchmarkRules(benchmarkRuleCount))
	b.ReportAllocs()
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		e.Match("no-such-rule.example", dns.TypeA)
	}
}
