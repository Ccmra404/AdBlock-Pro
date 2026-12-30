package querylog

import (
	"sort"
	"time"
)

const (
	// retryStormBuckets splits the 60-second sliding window into 10-second buckets.
	retryStormBuckets    = 6
	retryStormBucketSecs = 10
	// RetryStormWindowSeconds is the sliding observation window exposed to clients.
	RetryStormWindowSeconds = retryStormBuckets * retryStormBucketSecs
	// RetryStormBackoffThreshold is the silent threshold where IsRetryStorm
	// engages bounded StormBlockTTL backoff to cool noisy SDK retries early.
	RetryStormBackoffThreshold uint64 = 100
	// RetryStormThreshold is the minimum blocked queries for the same (uid, domain)
	// within RetryStormWindowSeconds before surfacing a user-facing battery alert.
	// Dual-stack Android lookups emit 2-3 queries (A/AAAA/HTTPS) per attempt, so
	// 240/60s (~4 qps) avoids false alarms on normal ad SDK retries.
	RetryStormThreshold uint64 = 240
	// maxTrackedStormKeys bounds memory (~2.5 KiB total) even under adversarial query churn.
	maxTrackedStormKeys = 64
)

// RetryStorm describes a blocked domain that an app (or unknown UID 0) is
// retrying rapidly inside a short sliding window — a common cause of SDK
// background battery drain after DNS blocking.
type RetryStorm struct {
	UID           int
	Domain        string
	Count         uint64
	WindowSeconds int
}

type stormKey struct {
	uid    int
	domain string
}

type stormEntry struct {
	buckets    [retryStormBuckets]uint32
	lastBucket int64
}

func (e *stormEntry) advance(bucket int64) {
	if e.lastBucket == 0 {
		e.lastBucket = bucket
		return
	}
	delta := bucket - e.lastBucket
	if delta <= 0 {
		return
	}
	if delta >= retryStormBuckets {
		e.buckets = [retryStormBuckets]uint32{}
	} else {
		for step := int64(1); step <= delta; step++ {
			idx := int((e.lastBucket + step) % retryStormBuckets)
			if idx < 0 {
				idx += retryStormBuckets
			}
			e.buckets[idx] = 0
		}
	}
	e.lastBucket = bucket
}

func (e *stormEntry) add(bucket int64) {
	e.advance(bucket)
	idx := int(bucket % retryStormBuckets)
	if idx < 0 {
		idx += retryStormBuckets
	}
	e.buckets[idx]++
}

func (e *stormEntry) total(bucket int64) uint64 {
	if e.lastBucket == 0 {
		return 0
	}
	delta := bucket - e.lastBucket
	if delta >= retryStormBuckets {
		return 0
	}
	var sum uint64
	if delta <= 0 {
		for _, c := range e.buckets {
			sum += uint64(c)
		}
		return sum
	}
	// Only sum buckets that haven't aged out yet.
	for i := int64(0); i < retryStormBuckets-delta; i++ {
		idx := int((e.lastBucket - i) % retryStormBuckets)
		if idx < 0 {
			idx += retryStormBuckets
		}
		sum += uint64(e.buckets[idx])
	}
	return sum
}

func bucketOf(t time.Time) int64 {
	return t.Unix() / retryStormBucketSecs
}

func (l *Log) recordBlockedBurstLocked(now time.Time, uid int, domain string) {
	if domain == "" {
		return
	}
	if uid < 0 {
		uid = 0
	}
	if l.storms == nil {
		l.storms = make(map[stormKey]*stormEntry)
	}
	b := bucketOf(now)
	key := stormKey{uid: uid, domain: domain}
	if entry, ok := l.storms[key]; ok {
		entry.add(b)
		return
	}
	if len(l.storms) >= maxTrackedStormKeys {
		// Evict expired entries first; if still full, drop the quietest entry.
		var quietKey stormKey
		var quietCount uint64
		hasQuiet := false
		for k, v := range l.storms {
			cnt := v.total(b)
			if cnt == 0 {
				delete(l.storms, k)
				continue
			}
			if !hasQuiet || cnt < quietCount {
				quietKey = k
				quietCount = cnt
				hasQuiet = true
			}
		}
		if len(l.storms) >= maxTrackedStormKeys && hasQuiet {
			delete(l.storms, quietKey)
		}
	}
	entry := &stormEntry{}
	entry.add(b)
	l.storms[key] = entry
}

// IsRetryStorm reports whether (uid, domain) has reached
// RetryStormBackoffThreshold blocked queries inside the active sliding window.
func (l *Log) IsRetryStorm(now time.Time, uid int, domain string) bool {
	if l == nil || domain == "" {
		return false
	}
	if uid < 0 {
		uid = 0
	}
	if now.IsZero() {
		now = time.Now()
	}
	b := bucketOf(now)
	l.mu.RLock()
	if len(l.storms) == 0 {
		l.mu.RUnlock()
		return false
	}
	entry, ok := l.storms[stormKey{uid: uid, domain: domain}]
	if !ok {
		l.mu.RUnlock()
		return false
	}
	hit := entry.total(b) >= RetryStormBackoffThreshold
	l.mu.RUnlock()
	return hit
}

// RetryStorms returns active blocked-domain retry bursts at time now (or
// time.Now() when now is zero) whose count meets RetryStormThreshold, ordered
// by descending count and capped at limit.
func (l *Log) RetryStorms(now time.Time, limit int) []RetryStorm {
	if l == nil {
		return nil
	}
	if now.IsZero() {
		now = time.Now()
	}
	if limit <= 0 {
		limit = 5
	}
	b := bucketOf(now)

	l.mu.RLock()
	if len(l.storms) == 0 {
		l.mu.RUnlock()
		return nil
	}
	var out []RetryStorm
	for k, entry := range l.storms {
		cnt := entry.total(b)
		if cnt >= RetryStormThreshold {
			out = append(out, RetryStorm{
				UID:           k.uid,
				Domain:        k.domain,
				Count:         cnt,
				WindowSeconds: RetryStormWindowSeconds,
			})
		}
	}
	l.mu.RUnlock()

	if len(out) == 0 {
		return nil
	}
	sort.Slice(out, func(i, j int) bool {
		if out[i].Count != out[j].Count {
			return out[i].Count > out[j].Count
		}
		if out[i].Domain != out[j].Domain {
			return out[i].Domain < out[j].Domain
		}
		return out[i].UID < out[j].UID
	})
	if len(out) > limit {
		out = out[:limit]
	}
	return out
}
