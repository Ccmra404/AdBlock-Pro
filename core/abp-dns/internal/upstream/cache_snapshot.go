package upstream

import (
	"bytes"
	"encoding/binary"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"time"

	"github.com/miekg/dns"
)

const (
	maxSnapshotEntries = 512
	maxSnapshotBytes   = 128 * 1024
	snapshotHeaderSize = 5 + 8 + 2
)

var snapshotMagic = [5]byte{'A', 'B', 'P', 'C', 1}

type snapshotCandidate struct {
	msg    *dns.Msg
	age    uint32
	remSec uint32
	hits   uint32
}

type restoredCandidate struct {
	key    cacheKey
	msg    *dns.Msg
	remDur time.Duration
	hits   uint32
}

// SaveToFile atomically persists up to 512 unexpired MRU NOERROR/NXDOMAIN
// entries (bounded to <= 128 KiB) so restarts keep a warm DNS cache.
func (c *Cache) SaveToFile(path string) error {
	return c.saveAt(path, time.Now())
}

func (c *Cache) saveAt(path string, now time.Time) error {
	if c == nil || path == "" {
		return nil
	}

	c.mu.Lock()
	candidates := make([]snapshotCandidate, 0, min(len(c.items), maxSnapshotEntries))
	for el := c.order.Front(); el != nil && len(candidates) < maxSnapshotEntries; el = el.Next() {
		entry := el.Value.(*cacheEntry)
		if entry.gen != c.generation || !now.Before(entry.expires) || !optimisticEligible(entry.msg) {
			continue
		}
		rem := entry.expires.Sub(now) / time.Second
		if rem < 2 {
			continue
		}
		var age uint32
		if now.After(entry.stored) {
			age = uint32(now.Sub(entry.stored) / time.Second)
		}
		candidates = append(candidates, snapshotCandidate{
			msg:    entry.msg,
			age:    age,
			remSec: uint32(rem),
			hits:   entry.hits,
		})
	}
	c.mu.Unlock()

	buf := make([]byte, snapshotHeaderSize, min(maxSnapshotBytes, snapshotHeaderSize+len(candidates)*128))
	copy(buf[:5], snapshotMagic[:])
	binary.BigEndian.PutUint64(buf[5:13], uint64(now.Unix()))

	var count uint16
	for i := range candidates {
		cand := &candidates[i]
		msg := cand.msg.Copy()
		stripOPTRecords(msg)
		ageMessage(msg, cand.age)
		if responseTTL(msg) == 0 {
			continue
		}
		wire, err := msg.Pack()
		if err != nil || len(wire) < 12 || len(wire) > 4096 {
			continue
		}
		if len(buf)+10+len(wire) > maxSnapshotBytes {
			break
		}
		var meta [10]byte
		binary.BigEndian.PutUint32(meta[0:4], cand.remSec)
		binary.BigEndian.PutUint32(meta[4:8], cand.hits)
		binary.BigEndian.PutUint16(meta[8:10], uint16(len(wire)))
		buf = append(buf, meta[:]...)
		buf = append(buf, wire...)
		count++
	}
	binary.BigEndian.PutUint16(buf[13:15], count)

	dir := filepath.Dir(path)
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return fmt.Errorf("cache snapshot mkdir: %w", err)
	}
	tmp, err := os.CreateTemp(dir, ".dns-cache-*.tmp")
	if err != nil {
		return fmt.Errorf("cache snapshot create temp: %w", err)
	}
	tmpName := tmp.Name()
	cleanup := true
	defer func() {
		if cleanup {
			_ = os.Remove(tmpName)
		}
	}()
	_ = tmp.Chmod(0o600)
	if _, err := tmp.Write(buf); err != nil {
		_ = tmp.Close()
		return fmt.Errorf("cache snapshot write: %w", err)
	}
	if err := tmp.Close(); err != nil {
		return fmt.Errorf("cache snapshot close: %w", err)
	}
	if err := os.Rename(tmpName, path); err != nil {
		return fmt.Errorf("cache snapshot rename: %w", err)
	}
	cleanup = false
	return nil
}

// LoadFromFile restores unexpired entries from a previous SaveToFile snapshot,
// deducting real wall-clock downtime from record TTLs. Missing, corrupt,
// oversized or clock-skewed files are ignored fail-open (returns 0).
func (c *Cache) LoadFromFile(path string) int {
	return c.loadAt(path, time.Now())
}

func (c *Cache) loadAt(path string, now time.Time) int {
	if c == nil || path == "" {
		return 0
	}
	f, err := os.Open(path)
	if err != nil {
		return 0
	}
	data, readErr := io.ReadAll(io.LimitReader(f, maxSnapshotBytes+1))
	_ = f.Close()
	if readErr != nil || len(data) < snapshotHeaderSize || len(data) > maxSnapshotBytes {
		return 0
	}
	if !bytes.Equal(data[:5], snapshotMagic[:]) {
		return 0
	}

	savedUnix := int64(binary.BigEndian.Uint64(data[5:13]))
	count := int(binary.BigEndian.Uint16(data[13:15]))
	if count == 0 || count > maxSnapshotEntries || savedUnix <= 0 {
		return 0
	}
	nowUnix := now.Unix()
	if nowUnix+60 < savedUnix {
		// Reject backward clock skew rather than artificially extending TTLs.
		return 0
	}
	var elapsed uint64
	if nowUnix > savedUnix {
		elapsed = uint64(nowUnix - savedUnix)
	}

	restored := make([]restoredCandidate, 0, count)
	off := snapshotHeaderSize
	for i := 0; i < count; i++ {
		if off+10 > len(data) {
			return 0
		}
		remSec := binary.BigEndian.Uint32(data[off : off+4])
		hits := binary.BigEndian.Uint32(data[off+4 : off+8])
		wireLen := int(binary.BigEndian.Uint16(data[off+8 : off+10]))
		off += 10
		if wireLen < 12 || wireLen > 4096 || off+wireLen > len(data) {
			return 0
		}
		wire := data[off : off+wireLen]
		off += wireLen

		if elapsed >= uint64(remSec) {
			continue
		}
		msg := new(dns.Msg)
		if err := msg.Unpack(wire); err != nil {
			return 0
		}
		if len(msg.Question) != 1 || !optimisticEligible(msg) {
			continue
		}
		stripOPTRecords(msg)
		ageMessage(msg, uint32(elapsed))
		remTTL := responseTTL(msg)
		if remTTL == 0 {
			continue
		}
		remSecLeft := remSec - uint32(elapsed)
		if remTTL < remSecLeft {
			remSecLeft = remTTL
		}
		remDur := time.Duration(remSecLeft) * time.Second
		if c.maxTTL > 0 && remDur > c.maxTTL {
			remDur = c.maxTTL
			maxSec := uint32(c.maxTTL / time.Second)
			if maxSec == 0 {
				maxSec = 1
			}
			clampTTLs(msg, maxSec)
		}
		restored = append(restored, restoredCandidate{
			key:    keyFromQuestion(msg.Question[0]),
			msg:    msg,
			remDur: remDur,
			hits:   hits,
		})
	}
	if off != len(data) || len(restored) == 0 {
		return 0
	}

	c.mu.Lock()
	defer c.mu.Unlock()
	loaded := 0
	for i := len(restored) - 1; i >= 0; i-- {
		rc := &restored[i]
		if _, exists := c.items[rc.key]; exists {
			// Never overwrite an entry already populated by a fresher live query.
			continue
		}
		el := c.order.PushFront(&cacheEntry{
			key:     rc.key,
			msg:     rc.msg,
			stored:  now,
			expires: now.Add(rc.remDur),
			hits:    rc.hits,
			gen:     c.generation,
		})
		c.items[rc.key] = el
		loaded++
		for c.order.Len() > c.capacity {
			last := c.order.Back()
			if last == nil {
				break
			}
			c.order.Remove(last)
			delete(c.items, last.Value.(*cacheEntry).key)
		}
	}
	return loaded
}

func stripOPTRecords(msg *dns.Msg) {
	if msg == nil || len(msg.Extra) == 0 {
		return
	}
	kept := msg.Extra[:0]
	for _, rr := range msg.Extra {
		if rr != nil && rr.Header().Rrtype != dns.TypeOPT {
			kept = append(kept, rr)
		}
	}
	msg.Extra = kept
}
