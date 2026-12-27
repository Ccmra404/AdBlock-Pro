package querylog

import "testing"

func TestUnblockedSDKCountsExclusionsAndReset(t *testing.T) {
	l := New(8)
	// Intentionally keep ring buffer disabled: aggregate counters still run.
	l.Add(Entry{QName: "api-access.pangolin-sdk-toutiao1.com.", Verdict: VerdictAllowed})
	l.Add(Entry{QName: "sdk.sigmob.cn", Verdict: VerdictAllowed})
	l.Add(Entry{QName: "sdk.sigmob.cn", Verdict: VerdictAllowed})
	// Excluded cases:
	l.Add(Entry{QName: "adsmind.ugdtimg.com", Verdict: VerdictBlocked})
	l.Add(Entry{QName: "adsmind.ugdtimg.com", Verdict: VerdictAllowed, Rule: "@@||ugdtimg.com^"})
	l.Add(Entry{QName: "adsmind.ugdtimg.com", Verdict: VerdictAllowed, Upstream: "rewrite"})
	l.Add(Entry{QName: "adsmind.ugdtimg.com", Verdict: VerdictAllowed, Upstream: "aaaa_policy"})
	l.Add(Entry{QName: "adsmind.ugdtimg.com", Verdict: VerdictAllowed, Source: "sni"})
	l.Add(Entry{QName: "adsmind.ugdtimg.com", Verdict: VerdictAllowed, RCode: 2})
	l.Add(Entry{QName: "api.github.com", Verdict: VerdictAllowed})

	got := l.UnblockedSDKCounts()
	if got["csj"] != 1 || got["sigmob"] != 2 || len(got) != 2 {
		t.Fatalf("UnblockedSDKCounts = %v, want {csj:1 sigmob:2}", got)
	}
	// Returned map must be a defensive copy.
	got["sigmob"] = 999
	if l.UnblockedSDKCounts()["sigmob"] != 2 {
		t.Fatal("UnblockedSDKCounts returned an aliased map")
	}

	// Stale previous-week counters must read as nil even before the next Add().
	l.mu.Lock()
	l.week = "2020-W01"
	l.mu.Unlock()
	if stale := l.UnblockedSDKCounts(); stale != nil {
		t.Fatalf("expected nil for stale ISO week, got %v", stale)
	}
	l.mu.Lock()
	l.week = isoWeekNow()
	l.mu.Unlock()

	if err := l.ResetStats(""); err != nil {
		t.Fatalf("ResetStats: %v", err)
	}
	if after := l.UnblockedSDKCounts(); after != nil {
		t.Fatalf("expected nil after ResetStats, got %v", after)
	}
}

func TestMatchSDKCategoryZeroAllocs(t *testing.T) {
	if got := matchSDKCategory("fakeumeng.com"); got != "" {
		t.Fatalf("fakeumeng.com matched %q, want empty", got)
	}
	if got := matchSDKCategory("a.umeng.com"); got != "umeng" {
		t.Fatalf("a.umeng.com matched %q, want umeng", got)
	}
	for tc, want := range map[string]string{
		"api.csjplatform.com":     "csj",
		"android.bugly.qq.com":    "tencent_track",
		"sdkconfig.ad.xiaomi.com": "xiaomi_ads",
		"adx.ads.oppomobile.com":  "oppo_ads",
		"adreq.vivo.com.cn":       "vivo_ads",
		"pps.hicloud.com":         "huawei_ads",
		"net.rayjump.com":         "mintegral",
		"mars.jd.com":             "jd_ads",
		"grs.hicloud.com":         "",
		"account.xiaomi.com":      "",
	} {
		if got := matchSDKCategory(tc); got != want {
			t.Fatalf("matchSDKCategory(%q) = %q, want %q", tc, got, want)
		}
	}
	for _, domain := range []string{"api.github.com", "a.umeng.com", "sdk.sigmob.cn"} {
		allocs := testing.AllocsPerRun(100, func() {
			_ = matchSDKCategory(domain)
		})
		if allocs != 0 {
			t.Fatalf("matchSDKCategory(%q) allocs = %v, want 0", domain, allocs)
		}
	}
}
