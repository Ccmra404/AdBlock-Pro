package querylog

import (
	"fmt"
	"testing"
	"time"
)

func TestRetryStormDetectionWindowAndExpiry(t *testing.T) {
	l := New(64)
	// Keep ring-buffer recording disabled to prove storm detection works even
	// when the query log itself is off.
	l.Configure(Settings{Enabled: false})

	base := time.Unix(1_700_000_000, 0)
	// Below threshold -> no storm.
	for i := 0; i < int(RetryStormThreshold-1); i++ {
		l.Add(Entry{
			Time:      base.Add(time.Duration(i%50) * time.Second),
			QName:     "ads.retry.example.",
			ClientUID: 10201,
			Verdict:   VerdictBlocked,
		})
	}
	if got := l.RetryStorms(base.Add(50*time.Second), 5); len(got) != 0 {
		t.Fatalf("below threshold reported storms: %+v", got)
	}

	// Allowed and SNI entries must not trigger retry storms.
	for i := 0; i < 150; i++ {
		l.Add(Entry{Time: base.Add(50 * time.Second), QName: "ok.example", ClientUID: 10201, Verdict: VerdictAllowed})
		l.Add(Entry{Time: base.Add(50 * time.Second), QName: "sni.example", ClientUID: 10201, Verdict: VerdictBlocked, Source: "sni"})
	}
	if got := l.RetryStorms(base.Add(50*time.Second), 5); len(got) != 0 {
		t.Fatalf("allowed/sni reported storms: %+v", got)
	}

	// Crossing threshold triggers storm with exact UID and count.
	l.Add(Entry{Time: base.Add(50 * time.Second), QName: "ads.retry.example", ClientUID: 10201, Verdict: VerdictBlocked})
	storms := l.RetryStorms(base.Add(50*time.Second), 5)
	if len(storms) != 1 || storms[0].UID != 10201 || storms[0].Domain != "ads.retry.example" || storms[0].Count != RetryStormThreshold {
		t.Fatalf("storms = %+v, want 1 storm for uid=10201 ads.retry.example count=%d", storms, RetryStormThreshold)
	}

	// After the 60s window passes, the storm ages out automatically.
	if got := l.RetryStorms(base.Add(120*time.Second), 5); len(got) != 0 {
		t.Fatalf("expired storm was still reported: %+v", got)
	}
}

func TestRetryStormBoundedKeysAndReset(t *testing.T) {
	l := New(32)
	base := time.Unix(1_700_000_000, 0)
	// Insert > maxTrackedStormKeys distinct noisy domains plus one hot domain.
	for i := 0; i < int(RetryStormThreshold)+20; i++ {
		l.Add(Entry{Time: base, QName: "hot.ad.example", ClientUID: 10300, Verdict: VerdictBlocked})
	}
	for i := 0; i < maxTrackedStormKeys+20; i++ {
		l.Add(Entry{Time: base, QName: fmt.Sprintf("noise-%d.example", i), ClientUID: 10301, Verdict: VerdictBlocked})
	}
	storms := l.RetryStorms(base, 5)
	if len(storms) != 1 || storms[0].Domain != "hot.ad.example" {
		t.Fatalf("hot domain was evicted by noise: %+v", storms)
	}
	if err := l.ResetStats(""); err != nil {
		t.Fatalf("ResetStats: %v", err)
	}
	if got := l.RetryStorms(base, 5); len(got) != 0 {
		t.Fatalf("ResetStats did not clear retry storms: %+v", got)
	}
}

func TestIsRetryStormThresholdAndExpiry(t *testing.T) {
	l := New(32)
	base := time.Unix(1700001000, 0).UTC()

	for i := 0; i < int(RetryStormBackoffThreshold)-1; i++ {
		l.Add(Entry{Time: base, QName: "burst.ad.example", Verdict: VerdictBlocked})
	}
	if l.IsRetryStorm(base, 0, "burst.ad.example") {
		t.Fatal("IsRetryStorm must stay false below backoff threshold")
	}
	l.Add(Entry{Time: base, QName: "burst.ad.example", Verdict: VerdictBlocked})
	if !l.IsRetryStorm(base, 0, "burst.ad.example") {
		t.Fatal("IsRetryStorm must be true once backoff threshold is reached")
	}
	if got := l.RetryStorms(base, 5); len(got) != 0 {
		t.Fatalf("UI RetryStorms must stay quiet below alert threshold (%d), got %+v", RetryStormThreshold, got)
	}
	if l.IsRetryStorm(base, 10201, "burst.ad.example") {
		t.Fatal("IsRetryStorm must scope by UID")
	}
	if l.IsRetryStorm(base.Add(65*time.Second), 0, "burst.ad.example") {
		t.Fatal("IsRetryStorm must return false after sliding window expires")
	}
}
