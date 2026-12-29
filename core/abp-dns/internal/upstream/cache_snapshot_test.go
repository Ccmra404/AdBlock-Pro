package upstream

import (
	"fmt"
	"net"
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/miekg/dns"
)

func makeTestCacheAnswer(qname string, ttl uint32, ipStr string) (dns.Question, *dns.Msg) {
	fqdn := dns.Fqdn(qname)
	msg := new(dns.Msg)
	msg.SetQuestion(fqdn, dns.TypeA)
	msg.Response = true
	msg.Rcode = dns.RcodeSuccess
	msg.Answer = []dns.RR{
		&dns.A{
			Hdr: dns.RR_Header{Name: fqdn, Rrtype: dns.TypeA, Class: dns.ClassINET, Ttl: ttl},
			A:   net.ParseIP(ipStr).To4(),
		},
	}
	msg.SetEdns0(1232, false)
	return msg.Question[0], msg
}

func TestCacheSnapshotRoundTripTTLAgingAndExpiry(t *testing.T) {
	c1 := NewCache(64, time.Hour)
	qLong, mLong := makeTestCacheAnswer("warm.example", 300, "93.184.216.34")
	qShort, mShort := makeTestCacheAnswer("ephemeral.example", 15, "198.51.100.8")
	if !c1.Put(qLong, mLong) || !c1.Put(qShort, mShort) {
		t.Fatal("failed to populate cache")
	}
	// Touch qLong so it becomes MRU with hits=1.
	if _, ok := c1.Get(qLong); !ok {
		t.Fatal("expected hit on warm.example")
	}

	snapPath := filepath.Join(t.TempDir(), "dns-cache.bin")
	baseNow := time.Now()
	if err := c1.saveAt(snapPath, baseNow); err != nil {
		t.Fatalf("saveAt: %v", err)
	}

	// Simulate 45 seconds of daemon downtime: ephemeral (15s) expires, warm (300s) ages to ~255s.
	c2 := NewCache(64, time.Hour)
	loaded := c2.loadAt(snapPath, baseNow.Add(45*time.Second))
	if loaded != 1 {
		t.Fatalf("loaded = %d, want 1", loaded)
	}
	if _, ok := c2.Get(qShort); ok {
		t.Fatal("expired ephemeral entry should not be restored")
	}
	el := c2.items[keyFromQuestion(qLong)]
	if el == nil {
		t.Fatal("warm.example missing from restored cache")
	}
	ent := el.Value.(*cacheEntry)
	if ent.hits != 1 {
		t.Fatalf("restored hits = %d, want 1", ent.hits)
	}
	if len(ent.msg.Extra) != 0 {
		t.Fatalf("EDNS0 OPT record should be stripped from persisted entry: %+v", ent.msg.Extra)
	}
	gotTTL := responseTTL(ent.msg)
	if gotTTL < 250 || gotTTL > 256 {
		t.Fatalf("restored aged TTL = %d, want ~255", gotTTL)
	}
}

func TestCacheSnapshotCorruptTruncatedAndClockSkewFailOpen(t *testing.T) {
	dir := t.TempDir()
	c := NewCache(32, time.Hour)

	// 1. Missing file returns 0 cleanly.
	if n := c.LoadFromFile(filepath.Join(dir, "missing.bin")); n != 0 {
		t.Fatalf("missing file returned %d", n)
	}

	// 2. Corrupt magic header returns 0 cleanly.
	badMagic := filepath.Join(dir, "bad-magic.bin")
	_ = os.WriteFile(badMagic, []byte("NOPE\x00123456789012345"), 0o600)
	if n := c.LoadFromFile(badMagic); n != 0 {
		t.Fatalf("bad magic returned %d", n)
	}

	// 3. Valid snapshot truncated mid-entry returns 0 fail-open.
	src := NewCache(32, time.Hour)
	q, m := makeTestCacheAnswer("ok.example", 120, "192.0.2.1")
	src.Put(q, m)
	validPath := filepath.Join(dir, "valid.bin")
	now := time.Now()
	if err := src.saveAt(validPath, now); err != nil {
		t.Fatal(err)
	}
	raw, err := os.ReadFile(validPath)
	if err != nil {
		t.Fatal(err)
	}
	truncPath := filepath.Join(dir, "trunc.bin")
	_ = os.WriteFile(truncPath, raw[:len(raw)-5], 0o600)
	if n := c.loadAt(truncPath, now.Add(2*time.Second)); n != 0 || c.Len() != 0 {
		t.Fatalf("truncated snapshot loaded %d entries (len=%d), want 0", n, c.Len())
	}

	// 4. Backward clock jump (> 60s earlier than savedAt) is ignored fail-open.
	if n := c.loadAt(validPath, now.Add(-5*time.Minute)); n != 0 {
		t.Fatalf("clock-skewed snapshot loaded %d, want 0", n)
	}
}

func TestCacheSnapshotEnforcesEntryAndByteBoundsAndSkipsStaleGen(t *testing.T) {
	c := NewCache(1024, time.Hour)
	// Insert one entry before generation bump (stale network) -> must NOT be saved.
	qOld, mOld := makeTestCacheAnswer("oldnet.example", 300, "192.0.2.99")
	c.Put(qOld, mOld)
	c.BumpGeneration()

	for i := 0; i < 700; i++ {
		q, m := makeTestCacheAnswer(fmt.Sprintf("host-%03d.cdn.example.com", i), 600, "203.0.113.10")
		c.Put(q, m)
	}

	snapPath := filepath.Join(t.TempDir(), "bounded.bin")
	now := time.Now()
	if err := c.saveAt(snapPath, now); err != nil {
		t.Fatal(err)
	}
	info, err := os.Stat(snapPath)
	if err != nil {
		t.Fatal(err)
	}
	if info.Size() > maxSnapshotBytes {
		t.Fatalf("snapshot size = %d, exceeds %d", info.Size(), maxSnapshotBytes)
	}

	dst := NewCache(1024, time.Hour)
	loaded := dst.loadAt(snapPath, now.Add(time.Second))
	if loaded <= 0 || loaded > maxSnapshotEntries {
		t.Fatalf("loaded = %d, want 1..%d", loaded, maxSnapshotEntries)
	}
	if _, ok := dst.Get(qOld); ok {
		t.Fatal("entry from previous network generation must never be saved/restored")
	}
	// Most recent entry (host-699) must be preserved ahead of older LRU entries.
	qNewest, _ := makeTestCacheAnswer("host-699.cdn.example.com", 600, "203.0.113.10")
	if _, ok := dst.Get(qNewest); !ok {
		t.Fatal("MRU entry host-699 was not preserved in bounded snapshot")
	}
}
