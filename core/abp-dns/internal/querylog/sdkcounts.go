package querylog

import "strings"

// sdkCategorySignatures mirrors AppDataParsers.SDK_SIGNATURES using stable
// ASCII category keys so diagnostics can report aggregate leak-hint counts
// without ever emitting or persisting raw queried domains.
var sdkCategorySignatures = []struct {
	key      string
	suffixes []string
}{
	{"csj", []string{"pangolin-sdk-toutiao.com", "pangolin-sdk-toutiao1.com", "pangolin-sdk-toutiao-b.com", "pglstatp-toutiao.com", "pglstatp-toutiao-b.com", "csjplatform.com", "pangolin-dsp-toutiao.com"}},
	{"bytedance_track", []string{"zijieapi.com", "ctobsnssdk.com", "mssdk.volces.com"}},
	{"gdt", []string{"gdt.qq.com", "ugdtimg.com", "gdtimg.com", "sdk.e.qq.com"}},
	{"tencent_track", []string{"beacon.qq.com", "btrace.qq.com", "h.trace.qq.com", "oth.eve.mdt.qq.com", "oth.str.mdt.qq.com", "bugly.qq.com"}},
	{"umeng", []string{"umeng.com", "umengcloud.com"}},
	{"kuaishou", []string{"ad.kuaishou.com", "adserver.kuaishou.com", "e.kuaishou.com", "union.kuaishou.com", "adx.kuaishou.com", "adukwai.com", "gdfp.gifshow.com"}},
	{"baidu_ads", []string{"cpro.baidu.com", "pos.baidu.com", "cbjs.baidu.com", "mobads.baidu.com", "mobads-logs.baidu.com", "eclick.baidu.com"}},
	{"baidu_track", []string{"hm.baidu.com"}},
	{"ali_ads", []string{"tanx.com", "alimama.com", "mmstat.com"}},
	{"jd_ads", []string{"x.jd.com", "janapi.jd.com", "mars.jd.com", "uranus.jd.com"}},
	{"xiaomi_ads", []string{"ad.xiaomi.com", "ad.mi.com", "adapi.xiaomi.com"}},
	{"huawei_ads", []string{"ads.hicloud.com", "pps.hicloud.com", "adx-drcn.op.dbankcloud.cn"}},
	{"oppo_ads", []string{"ads.oppomobile.com", "adsfs.heytapimage.com", "bdapi-ads.realmemobile.com"}},
	{"vivo_ads", []string{"adreq.vivo.com.cn", "adlog.vivo.com.cn", "stsdk.vivo.com.cn", "vcardsdk.vivo.com.cn"}},
	{"mintegral", []string{"rayjump.com", "mbridge.com", "mintegral.com"}},
	{"topon", []string{"anythinktech.com"}},
	{"sigmob", []string{"sigmob.cn"}},
	{"beizi", []string{"beizi.biz"}},
	{"fancy", []string{"fancydsp.com", "fancyapi.com"}},
	{"menta", []string{"mentamob.com"}},
	{"wangmai", []string{"adwangmai.com"}},
	{"vlion", []string{"vlion.cn", "advlion.com"}},
	{"google_ads", []string{"doubleclick.net", "googlesyndication.com", "googleadservices.com"}},
	{"google_analytics", []string{"app-measurement.com", "google-analytics.com"}},
	{"appsflyer", []string{"appsflyer.com"}},
	{"adjust", []string{"adjust.com"}},
}

func matchesDomainSuffix(name, suffix string) bool {
	if name == suffix {
		return true
	}
	return len(name) > len(suffix) && name[len(name)-len(suffix)-1] == '.' && strings.HasSuffix(name, suffix)
}

func matchSDKCategory(normalizedDomain string) string {
	if normalizedDomain == "" {
		return ""
	}
	for _, cat := range sdkCategorySignatures {
		for _, suffix := range cat.suffixes {
			if matchesDomainSuffix(normalizedDomain, suffix) {
				return cat.key
			}
		}
	}
	return ""
}

func isCountableUnblockedSDK(e Entry) bool {
	if e.Verdict != VerdictAllowed {
		return false
	}
	if e.Source == "sni" {
		return false
	}
	if e.Upstream == "rewrite" || e.Upstream == "aaaa_policy" {
		return false
	}
	// Align with api/querylog.go: any explicit rule on an allowed response is a whitelist hit.
	if e.Rule != "" {
		return false
	}
	// Failed upstream lookups (SERVFAIL) are connectivity errors, not filter leaks.
	if e.RCode == 2 {
		return false
	}
	return true
}

// UnblockedSDKCounts returns a copy of aggregate counts for allowed DNS
// queries matching built-in ad/analytics SDK categories (zero domains stored).
func (l *Log) UnblockedSDKCounts() map[string]uint64 {
	if l == nil {
		return nil
	}
	l.mu.RLock()
	defer l.mu.RUnlock()
	if l.week != "" {
		if cur := isoWeekNow(); l.week != cur && shouldRollOver(l.week, cur) {
			return nil
		}
	}
	if len(l.unblockedSDK) == 0 {
		return nil
	}
	out := make(map[string]uint64, len(l.unblockedSDK))
	for k, v := range l.unblockedSDK {
		if v > 0 {
			out[k] = v
		}
	}
	if len(out) == 0 {
		return nil
	}
	return out
}
