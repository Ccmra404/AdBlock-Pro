package com.ccmra.adblockpro.data

/**
 * Pure-Kotlin parsers for all module script outputs:
 * - online rule catalog (`webui-job.sh config rule-catalog [refresh]`)
 * - active subscriptions (`dns_filter_json`)
 * - rule sources (`webui-config.sh list-sources`)
 * - personal lists (`list-blacklist` / `list-whitelist`)
 * - domain observation results (`observe-result <id>`) + offline SDK hints
 * - DNS policy (`--dns-policy-info`), domain check (`--check-domain`)
 * - operation history logs + humanized Chinese summaries
 * - maintenance notices (`scripts/notice.sh list`)
 */
object AppDataParsers {

    private val DOMAIN_PATTERN = Regex(
        "^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+$",
    )
    private val APP_FILTER_KEY_PATTERN = Regex(
        "^(0|[1-9][0-9]{0,4}):[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$",
    )
    private val OBSERVE_META_TAIL = Regex("\\r?\\n__ABP_META__truncated=(0|1)\\s*$")
    private val OBSERVE_PAGE_SEP = Regex("\\r?\\n__ABP_PAGE__\\r?\\n")

    private val SDK_SIGNATURES: List<Pair<String, List<String>>> = listOf(
        "字节穿山甲/巨量" to listOf("pangolin-sdk-toutiao.com", "pangolin-sdk-toutiao1.com", "pangolin-sdk-toutiao-b.com", "pglstatp-toutiao.com", "pglstatp-toutiao-b.com", "csjplatform.com", "pangolin-dsp-toutiao.com"),
        "字节跳动统计" to listOf("zijieapi.com", "ctobsnssdk.com", "mssdk.volces.com"),
        "腾讯广点通" to listOf("gdt.qq.com", "ugdtimg.com", "gdtimg.com", "sdk.e.qq.com"),
        "腾讯灯塔/统计" to listOf("beacon.qq.com", "btrace.qq.com", "h.trace.qq.com", "oth.eve.mdt.qq.com", "oth.str.mdt.qq.com", "bugly.qq.com"),
        "友盟统计" to listOf("umeng.com", "umengcloud.com"),
        "快手联盟" to listOf("ad.kuaishou.com", "adserver.kuaishou.com", "e.kuaishou.com", "union.kuaishou.com", "adx.kuaishou.com", "adukwai.com", "gdfp.gifshow.com"),
        "百度联盟" to listOf("cpro.baidu.com", "pos.baidu.com", "cbjs.baidu.com", "mobads.baidu.com", "mobads-logs.baidu.com", "eclick.baidu.com"),
        "百度统计" to listOf("hm.baidu.com"),
        "阿里广告/统计" to listOf("tanx.com", "alimama.com", "mmstat.com"),
        "京东广告/埋点" to listOf("x.jd.com", "janapi.jd.com", "mars.jd.com", "uranus.jd.com"),
        "小米广告 SDK" to listOf("ad.xiaomi.com", "ad.mi.com", "adapi.xiaomi.com"),
        "华为鲸鸿动能" to listOf("ads.hicloud.com", "pps.hicloud.com", "adx-drcn.op.dbankcloud.cn"),
        "OPPO/一加/真我广告" to listOf("ads.oppomobile.com", "adsfs.heytapimage.com", "bdapi-ads.realmemobile.com"),
        "vivo 广告 SDK" to listOf("adreq.vivo.com.cn", "adlog.vivo.com.cn", "stsdk.vivo.com.cn", "vcardsdk.vivo.com.cn"),
        "Mintegral 汇量广告" to listOf("rayjump.com", "mbridge.com", "mintegral.com"),
        "TopOn 聚合广告" to listOf("anythinktech.com"),
        "Sigmob 聚合广告" to listOf("sigmob.cn"),
        "倍孜广告 SDK" to listOf("beizi.biz"),
        "泛橙广告 DSP" to listOf("fancydsp.com", "fancyapi.com"),
        "Menta 广告 SDK" to listOf("mentamob.com"),
        "旺脉广告 SDK" to listOf("adwangmai.com"),
        "瑞狮广告联盟" to listOf("vlion.cn", "advlion.com"),
        "Google 广告 SDK" to listOf("doubleclick.net", "googlesyndication.com", "googleadservices.com"),
        "Firebase/Google 分析" to listOf("app-measurement.com", "google-analytics.com"),
        "AppsFlyer" to listOf("appsflyer.com"),
        "Adjust" to listOf("adjust.com"),
    )

    fun matchSdkHint(domain: String): String? {
        val d = normalizeDomain(domain)
        if (d.isEmpty()) return null
        for ((name, suffixes) in SDK_SIGNATURES) {
            if (suffixes.any { d == it || d.endsWith(".$it") }) return name
        }
        return null
    }

    /**
     * Rank timed observation entries for rapid troubleshooting:
     * unblocked SDK hints -> whitelisted overrides -> other unblocked -> blocked,
     * then by descending hit count and domain name.
     */
    fun sortObservationDomains(items: List<ObservationDomain>): List<ObservationDomain> =
        items.map { item ->
            val tier = when {
                !item.isBlocked && !item.isWhitelisted && matchSdkHint(item.domain) != null -> 0
                item.isWhitelisted -> 1
                !item.isBlocked -> 2
                else -> 3
            }
            item to tier
        }.sortedWith(
            compareBy<Pair<ObservationDomain, Int>> { it.second }
                .thenByDescending { it.first.count }
                .thenBy { it.first.domain },
        ).map { it.first }

    /**
     * Collects allowed, non-whitelisted, non-rewritten query-log entries matching
     * built-in ad/analytics SDK signatures so the user can explicitly pick up to
     * [limit] suspect domains to attach to an `ad_leak` feedback submission.
     */
    data class SuspectDomainCandidate(
        val domain: String,
        val sdkHint: String,
        val count: Int,
    )

    /**
     * Mirrors Go `isCountableUnblockedSDK`: excludes blocked, whitelisted,
     * rewritten, SNI, AAAA-policy synthetic NODATA, and upstream SERVFAIL
     * responses so connectivity errors never masquerade as ad-filter leaks.
     */
    fun isCountableAdLeakEntry(entry: QueryLogEntry): Boolean {
        if (entry.blocked || entry.whitelisted || entry.rewritten) return false
        if (entry.source.equals("sni", ignoreCase = true)) return false
        if (entry.upstream.equals("aaaa_policy", ignoreCase = true)) return false
        if (entry.status.equals("SERVFAIL", ignoreCase = true)) return false
        return true
    }

    fun selectSuspectUnblockedDomains(
        entries: List<QueryLogEntry>,
        limit: Int = 10,
    ): List<SuspectDomainCandidate> {
        if (limit <= 0) return emptyList()
        val counts = LinkedHashMap<String, Pair<String, Int>>()
        for (entry in entries) {
            if (!isCountableAdLeakEntry(entry)) continue
            val domain = normalizeDomain(entry.domain)
            if (domain.isEmpty() || domain.any { it <= ' ' } || !domain.contains('.')) continue
            val hint = matchSdkHint(domain) ?: continue
            val prev = counts[domain]
            counts[domain] = hint to ((prev?.second ?: 0) + 1)
        }
        return counts.entries
            .map { (domain, pair) -> SuspectDomainCandidate(domain, pair.first, pair.second) }
            .sortedWith(compareByDescending<SuspectDomainCandidate> { it.count }.thenBy { it.domain })
            .take(limit)
    }

    /**
     * Appends whole user-selected suspect domain lines within [maxChars] without
     * splitting UTF-16 surrogate pairs or emitting a partial header/domain line.
     */
    fun appendSuspectDomains(
        description: String,
        selected: List<SuspectDomainCandidate>,
        maxItems: Int = 10,
        maxChars: Int = 2000,
    ): String {
        val budget = maxChars.coerceAtLeast(0)
        if (budget == 0) return ""
        val base = trimSafeUtf16(description.trim(), budget)
        val picked = selected.take(maxItems.coerceAtLeast(0))
        if (picked.isEmpty()) return base
        val header = "[疑似漏拦域名（用户手动勾选）]"
        val prefix = if (base.isEmpty()) header else "$base\n\n$header"
        if (prefix.length >= budget) return base
        val out = StringBuilder(prefix)
        var added = 0
        for (item in picked) {
            val line = buildString {
                append('\n').append("- ").append(item.domain).append(" (").append(item.sdkHint)
                if (item.count > 0) append(", x").append(item.count)
                append(')')
            }
            if (out.length + line.length > budget) break
            out.append(line)
            added++
        }
        return if (added > 0) out.toString() else base
    }

    private fun trimSafeUtf16(s: String, maxChars: Int): String {
        if (s.length <= maxChars) return s
        var end = maxChars
        if (end > 0 && s[end - 1].isHighSurrogate()) {
            end--
        }
        return s.substring(0, end)
    }

    /** Parses `top_blocked_domains`, `top_queried_domains`, `filter_hits`, `top_blocked_uids`, and `retry_storms` from `GET /api/v1/stats`. */
    fun parseTopDomains(body: String): TopDomainsSnapshot {
        if (body.isBlank()) return TopDomainsSnapshot()
        return TopDomainsSnapshot(
            blocked = parseTopDomainArray(body, "top_blocked_domains"),
            queried = parseTopDomainArray(body, "top_queried_domains"),
            filterHits = parsePositiveCountMap(body, "filter_hits"),
            blockedUids = parseTopBlockedUids(body),
            retryStorms = parseRetryStorms(body),
        )
    }

    private fun parseRetryStorms(body: String): List<RetryStormStat> {
        val out = ArrayList<RetryStormStat>()
        for (obj in extractArrayObjects(body, "retry_storms")) {
            val domain = normalizeDomain(jsonString(obj, "domain"))
            val count = jsonLong(obj, "count") ?: continue
            if (domain.isEmpty() || count <= 0L) continue
            val uid = (jsonLong(obj, "uid")?.toInt() ?: 0).coerceAtLeast(0)
            val windowSeconds = (jsonLong(obj, "window_seconds")?.toInt() ?: 60).coerceAtLeast(1)
            out.add(RetryStormStat(uid = uid, domain = domain, count = count, windowSeconds = windowSeconds))
        }
        return out.sortedWith(compareByDescending<RetryStormStat> { it.count }.thenBy { it.domain })
    }

    private fun parseTopBlockedUids(body: String): List<TopUidStat> {
        val merged = LinkedHashMap<Int, Long>()
        for (obj in extractArrayObjects(body, "top_blocked_uids")) {
            val uid = jsonLong(obj, "uid")?.toInt() ?: continue
            val count = jsonLong(obj, "count") ?: continue
            if (uid > 0 && count > 0L) {
                merged[uid] = (merged[uid] ?: 0L) + count
            }
        }
        return merged.entries
            .map { TopUidStat(uid = it.key, count = it.value) }
            .sortedWith(compareByDescending<TopUidStat> { it.count }.thenBy { it.uid })
    }

    private fun parsePositiveCountMap(body: String, key: String): Map<String, Long> {
        val keyMatch = Regex("\"${Regex.escape(key)}\"\\s*:\\s*\\{").find(body) ?: return emptyMap()
        val start = keyMatch.range.last + 1
        val end = body.indexOf('}', start)
        if (end < 0) return emptyMap()
        val inner = body.substring(start, end)
        val out = LinkedHashMap<String, Long>()
        for (m in Regex("\"([^\"\\\\]+)\"\\s*:\\s*([0-9]+)").findAll(inner)) {
            val id = m.groupValues[1].trim()
            val count = m.groupValues[2].toLongOrNull() ?: continue
            if (id.isNotEmpty() && count > 0L) {
                out[id] = count
            }
        }
        return out
    }

    private fun parseTopDomainArray(body: String, key: String): List<TopDomainStat> {
        val merged = LinkedHashMap<String, Long>()
        for (obj in extractArrayObjects(body, key)) {
            val quoteStart = obj.indexOf('"')
            if (quoteStart < 0) continue
            val (rawDomain, afterQuote) = readJsonStringWithEnd(obj, quoteStart + 1)
            val domain = normalizeDomain(rawDomain)
            if (domain.isEmpty()) continue
            val colonIdx = obj.indexOf(':', afterQuote)
            if (colonIdx < 0) continue
            val count = Regex("^\\s*([0-9]+)\\s*[,}]")
                .find(obj.substring(colonIdx + 1))
                ?.groupValues
                ?.get(1)
                ?.toLongOrNull()
                ?: continue
            if (count > 0L) {
                merged[domain] = (merged[domain] ?: 0L) + count
            }
        }
        return merged.entries.map { (domain, count) -> TopDomainStat(domain = domain, count = count) }
    }

    fun isValidDomain(input: String): Boolean {
        val domain = normalizeDomain(input)
        return domain.length in 3..253 && DOMAIN_PATTERN.matches(domain)
    }

    fun normalizeDomain(input: String): String =
        input.trim().lowercase().trimEnd('.')

    fun parseRuleSources(raw: String): RuleSourcesSnapshot {
        var mode = "balanced"
        val items = ArrayList<RuleSource>()
        val pendingAdds = ArrayList<String>()
        val pendingRemoves = ArrayList<String>()
        val pendingReplaces = ArrayList<Pair<String, String>>()
        for (line in raw.lineSequence()) {
            val trimmed = line.trimEnd('\r')
            if (trimmed.isBlank()) continue
            val cols = trimmed.split('\t')
            when (cols.firstOrNull()) {
                "mode" -> {
                    val m = cols.getOrNull(1)?.trim().orEmpty()
                    if (m in setOf("light", "balanced", "strict")) mode = m
                }
                "source" -> {
                    if (cols.size >= 5) {
                        val listType = if (cols.getOrNull(7)?.trim() == "rewrite") "rewrite" else "block"
                        items.add(
                            RuleSource(
                                id = cols[1].trim(),
                                name = cols[2].trim(),
                                url = cols[3].trim(),
                                enabled = cols[4].trim() == "enabled",
                                kind = cols.getOrNull(5)?.trim().orEmpty(),
                                removable = cols.getOrNull(6)?.trim() == "removable",
                                listType = listType,
                            ),
                        )
                    }
                }
                "pending_add" -> cols.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let(pendingAdds::add)
                "pending_remove" -> cols.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let(pendingRemoves::add)
                "pending_replace" -> {
                    val oldUrl = cols.getOrNull(1)?.trim().orEmpty()
                    val newUrl = cols.getOrNull(2)?.trim().orEmpty()
                    if (oldUrl.isNotEmpty() && newUrl.isNotEmpty()) {
                        pendingReplaces.add(oldUrl to newUrl)
                    }
                }
            }
        }
        return RuleSourcesSnapshot(
            mode = mode,
            sources = items,
            pendingAdds = pendingAdds,
            pendingRemoves = pendingRemoves,
            pendingReplaces = pendingReplaces,
        )
    }

    /** Parses `dns_filter_json` from `bindhosts.sh --status`, skipping internal user/shared lists. */
    fun parseActiveSubscriptions(
        json: String,
        targetToSource: Map<String, String> = emptyMap(),
    ): List<ActiveSubscription> {
        if (json.isBlank()) return emptyList()
        val out = ArrayList<ActiveSubscription>()
        fun readArray(fieldName: String, listType: String) {
            val objs = extractArrayObjects(json, fieldName)
            for (obj in objs) {
                val url = jsonString(obj, "url")
                if (url.isEmpty() ||
                    url.endsWith("/adblock-pro-user-rules.txt") ||
                    url.endsWith("/adblock-pro-shared-app-rules.txt")
                ) {
                    continue
                }
                val sourceUrl = if (listType == "block" || listType == "rewrite") targetToSource[url].orEmpty() else ""
                out.add(
                    ActiveSubscription(
                        id = jsonLong(obj, "id") ?: 0L,
                        name = jsonString(obj, "name").ifBlank { sourceUrl.ifBlank { url } },
                        url = url,
                        sourceUrl = sourceUrl,
                        listType = listType,
                        enabled = jsonBool(obj, "enabled") ?: false,
                        rulesCount = jsonLong(obj, "rules_count")?.toInt(),
                        lastUpdated = jsonString(obj, "last_updated"),
                        status = jsonString(obj, "status"),
                        isLocalMirror = sourceUrl.isNotEmpty(),
                        duplicateRules = jsonLong(obj, "duplicate_rules")?.toInt()?.coerceAtLeast(0) ?: 0,
                    ),
                )
            }
        }
        readArray("filters", "block")
        readArray("whitelist_filters", "allow")
        readArray("rewrite_filters", "rewrite")
        return out
    }

    /** Parses online rule catalog JSON from `webui-job.sh config rule-catalog [refresh]`. */
    fun parseRuleCatalog(json: String): RuleCatalog? {
        if (json.isBlank()) return null
        val revision = jsonLong(json, "revision") ?: return null
        val objs = extractArrayObjects(json, "items")
        if (objs.isEmpty()) return null
        val items = objs.mapNotNull { obj ->
            val id = jsonString(obj, "id")
            val name = jsonString(obj, "name")
            val url = jsonString(obj, "url")
            if (id.isEmpty() || name.isEmpty() || url.isEmpty()) return@mapNotNull null
            CatalogItem(
                id = id,
                name = name,
                category = jsonString(obj, "category"),
                description = jsonString(obj, "description"),
                url = url,
                special = jsonString(obj, "special"),
                companionNote = jsonString(obj, "companionNote"),
                overlapNote = jsonString(obj, "overlapNote"),
                brands = extractStringArray(obj, "brands"),
            )
        }
        return if (items.isEmpty()) null else RuleCatalog(revision = revision, items = items)
    }

    /** Parses `bindhosts.sh --dns-policy-info` output. */
    fun parseDnsPolicy(
        raw: String,
        httpdnsBlocked: Boolean = false,
        ipv6DnsMode: String = "off",
        sniBlock: Boolean = false,
        supportsSniBlock: Boolean = false,
    ): DnsPolicyInfo {
        val map = LinkedHashMap<String, String>()
        for (line in raw.lineSequence()) {
            val t = line.trim()
            val eq = t.indexOf('=')
            if (eq > 0) map[t.substring(0, eq).trim()] = t.substring(eq + 1).trim()
        }
        val normalizedV6 = map["ipv6_dns_mode"]?.takeIf { it in setOf("off", "redirect", "block") }
            ?: ipv6DnsMode.takeIf { it in setOf("off", "redirect", "block") }
            ?: "off"
        return DnsPolicyInfo(
            available = map["available"] == "1",
            blockMode = map["block_mode"]?.takeIf { it in setOf("ip", "nxdomain", "refused") } ?: "ip",
            optimisticCache = map["optimistic_cache"] == "on",
            blockDohCanary = map["block_doh_canary"] == "on",
            blockDot853 = map["block_dot_853"] == "on",
            blockHttpDns = httpdnsBlocked || map["block_httpdns"] == "on",
            ipv6DnsMode = normalizedV6,
            aaaaPolicy = map["aaaa_policy"]?.takeIf { it in setOf("off", "ipv4_preferred", "nodata_all") } ?: "off",
            aaaaPolicySupported = "aaaa_policy" in map,
            blockDoh = map["block_doh"] == "on",
            supportsBlockDoh = "block_doh" in map,
            sniBlock = sniBlock || map["sni_block"] == "on",
            supportsSniBlock = supportsSniBlock,
        )
    }

    /** Returns true when saving requires updating abp-dns.json (and restarting abp-dns). */
    fun dnsPolicyCoreFieldsChanged(updated: DnsPolicyInfo, baseline: DnsPolicyInfo): Boolean =
        updated.blockMode != baseline.blockMode ||
            updated.optimisticCache != baseline.optimisticCache ||
            updated.blockDohCanary != baseline.blockDohCanary ||
            updated.blockDot853 != baseline.blockDot853 ||
            (updated.aaaaPolicySupported && updated.aaaaPolicy != baseline.aaaaPolicy) ||
            (updated.supportsBlockDoh && updated.blockDoh != baseline.blockDoh)

    /** Builds the `--dns-policy` positional payload gated by module capabilities. */
    fun buildDnsPolicyPayload(policy: DnsPolicyInfo): String {
        val base = "${policy.blockMode}:${if (policy.optimisticCache) "on" else "off"}:" +
            "${if (policy.blockDohCanary) "on" else "off"}:${if (policy.blockDot853) "on" else "off"}"
        if (!policy.aaaaPolicySupported && !policy.supportsBlockDoh) return base
        val safeAaaa = policy.aaaaPolicy.takeIf { it in setOf("off", "ipv4_preferred", "nodata_all") } ?: "off"
        val withAaaa = "$base:$safeAaaa"
        return if (policy.supportsBlockDoh) {
            "$withAaaa:${if (policy.blockDoh) "on" else "off"}"
        } else {
            withAaaa
        }
    }

    /** Parses `bindhosts.sh --check-domain <domain>` JSON output. */
    fun parseDomainCheck(domain: String, raw: String): DomainCheckResult {
        if (raw.isBlank()) {
            return DomainCheckResult(domain, false, "检查失败", "本地服务未返回结果")
        }
        val reason = jsonString(raw, "reason")
        if (reason.isEmpty()) {
            return DomainCheckResult(domain, false, "检查失败", "返回结果缺少判定状态")
        }
        val rule = jsonString(raw, "rule").ifBlank {
            extractArrayObjects(raw, "rules").firstOrNull()?.let { jsonString(it, "text") }.orEmpty()
        }
        val ipAddrs = extractStringArray(raw, "ip_addrs")
        val isRewritten = reason in setOf("Rewrite", "RewriteEtcHosts", "RewriteRule", "Rewritten")
        val (title, detail) = when (reason) {
            "FilteredBlackList" -> "已命中拦截规则" to "请查看命中规则，确认是否属于误拦截。"
            "NotFilteredWhiteList" -> "已命中放行规则" to "该域名已被本地过滤服务放行。"
            "NotFilteredNotFound" -> "未命中过滤规则" to "本地规则未拦截该域名。"
            "FilteredSafeBrowsing" -> "安全浏览拦截" to "本地服务将该域名判定为安全风险。"
            "FilteredParental" -> "家长控制拦截" to "该域名被家长控制策略拦截。"
            "FilteredInvalid" -> "无效域名" to "本地服务未将该域名作为普通域名放行。"
            "Rewrite", "RewriteEtcHosts", "RewriteRule", "Rewritten" -> "已命中 DNS 重写" to (
                if (ipAddrs.isNotEmpty()) "重写目标：${ipAddrs.joinToString("、")}"
                else "该域名已按 hosts 映射规则直接返回自定义 IP。"
            )
            else -> reason to "本地过滤引擎已返回判定。"
        }
        return DomainCheckResult(
            domain = domain,
            ok = true,
            verdictTitle = title,
            detail = detail,
            matchedRule = rule,
            isBlocked = reason == "FilteredBlackList",
            isNotFound = reason == "NotFilteredNotFound",
            isRewritten = isRewritten,
        )
    }

    /**
     * Parses `webui-job.sh observe-result <id>`:
     * - Primary format: `\n__ABP_PAGE__\n`-delimited JSON pages (`{"data":[...]}` or `[...]`)
     *   optionally ending with `\n__ABP_META__truncated=0|1`.
     * - Fallback format: legacy TSV lines (`domain\tcount\t...\treason\tfilter_id\trule\tsource`).
     */
    fun parseObservationSnapshot(raw: String, startedAtMs: Long = 0L): ObservationResult {
        var snapshot = raw
        var truncated = false
        val metaMatch = OBSERVE_META_TAIL.find(snapshot)
        if (metaMatch != null) {
            truncated = metaMatch.groupValues[1] == "1"
            snapshot = snapshot.substring(0, metaMatch.range.first)
        }
        val trimmed = snapshot.trim()
        if (trimmed.isEmpty()) return ObservationResult(domains = emptyList(), truncated = truncated)

        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            val pages = OBSERVE_PAGE_SEP.split(trimmed).filter { it.isNotBlank() }
            val entries = ArrayList<QueryLogEntry>()
            for (rawPage in pages) {
                val p = rawPage.trim()
                val normalizedJson = if (p.startsWith("[")) "{\"data\":$p}" else p
                val payload = QueryLogParser.parsePayload(normalizedJson)
                    ?: return ObservationResult(error = "观察结果格式无效，请重试读取")
                entries.addAll(payload.entries)
            }

            class Acc(
                val domain: String,
                var count: Int = 0,
                var latestMs: Long = 0L,
                var reason: String = "",
                var filterId: String = "",
                var ruleText: String = "",
                var source: String = "",
            )

            val byDomain = LinkedHashMap<String, Acc>()
            for (entry in entries) {
                val entryMs = parseIsoEpochMs(entry.time)
                if (startedAtMs > 0L) {
                    if (entryMs == null || entryMs < startedAtMs) continue
                }
                val domain = normalizeDomain(entry.domain)
                if (!isValidDomain(domain)) continue
                val acc = byDomain.getOrPut(domain) { Acc(domain) }
                acc.count += 1
                if (entryMs != null && entryMs > acc.latestMs) acc.latestMs = entryMs
                val src = entry.source.lowercase()
                if (src == "sni" || (src == "dns" && acc.source.isEmpty())) {
                    acc.source = src
                }
                if (entry.reason.startsWith("Filtered", ignoreCase = true)) {
                    acc.reason = entry.reason
                } else if (acc.reason.isEmpty()) {
                    acc.reason = entry.reason
                }
                if (entry.blocked && acc.filterId.isEmpty()) {
                    acc.filterId = "1"
                }
                if (entry.rule.isNotBlank() && acc.ruleText.isEmpty()) {
                    acc.ruleText = entry.rule.take(300)
                }
            }
            val list = byDomain.values
                .sortedWith(compareByDescending<Acc> { it.count }.thenByDescending { it.latestMs })
                .map { acc ->
                    ObservationDomain(
                        domain = acc.domain,
                        count = acc.count,
                        reason = acc.reason,
                        filterId = acc.filterId,
                        ruleText = acc.ruleText,
                        source = acc.source,
                    )
                }
            return ObservationResult(domains = list, truncated = truncated)
        }

        // Legacy TSV fallback
        val byDomain = LinkedHashMap<String, ObservationDomain>()
        for (line in snapshot.lineSequence()) {
            val lineTrimmed = line.trimEnd('\r')
            if (lineTrimmed.isBlank() || lineTrimmed.startsWith("#")) continue
            val cols = lineTrimmed.split('\t')
            if (cols.isEmpty()) continue
            val domain = normalizeDomain(cols[0])
            if (domain == "domain" || !isValidDomain(domain)) continue
            val count = cols.getOrNull(1)?.trim()?.toIntOrNull()?.coerceAtLeast(1) ?: 1
            val reason = cols.getOrNull(3)?.trim().orEmpty()
            val filterId = cols.getOrNull(4)?.trim().orEmpty()
            val ruleText = cols.getOrNull(5)?.trim().orEmpty()
            val source = cols.getOrNull(6)?.trim().orEmpty()
            val prev = byDomain[domain]
            if (prev == null) {
                byDomain[domain] = ObservationDomain(domain, count, reason, filterId, ruleText, source)
            } else {
                byDomain[domain] = prev.copy(
                    count = prev.count + count,
                    reason = prev.reason.ifBlank { reason },
                    filterId = prev.filterId.ifBlank { filterId },
                    ruleText = prev.ruleText.ifBlank { ruleText },
                )
            }
        }
        return ObservationResult(
            domains = byDomain.values.sortedByDescending { it.count },
            truncated = truncated,
        )
    }

    fun parseObservationResult(raw: String, startedAtMs: Long = 0L): List<ObservationDomain> =
        parseObservationSnapshot(raw, startedAtMs).domains

    private fun parseIsoEpochMs(raw: String): Long? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        return try {
            java.time.OffsetDateTime.parse(t).toInstant().toEpochMilli()
        } catch (_: Exception) {
            try {
                java.time.Instant.parse(t).toEpochMilli()
            } catch (_: Exception) {
                null
            }
        }
    }

    fun parseDomainList(raw: String): List<String> = raw.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("!") }
        .distinct()
        .toList()

    /** Parses `scripts/rule-store.sh show` output, stripping metadata & `domain\t` prefix. */
    fun parseSharedRules(raw: String): List<String> = raw.lineSequence()
        .map { it.trimEnd('\r') }
        .filter { it.startsWith("domain\t") }
        .mapNotNull { normalizeSharedRuleEntry(it.substring("domain\t".length)) }
        .distinct()
        .toList()

    private fun normalizeSharedRuleEntry(rawEntry: String): String? {
        val line = rawEntry.trim().lowercase()
        return when {
            line.startsWith("@@||") && line.endsWith("^") -> {
                val d = normalizeDomain(line.removePrefix("@@||").removeSuffix("^"))
                if (isValidDomain(d)) "@@||$d^" else null
            }
            line.startsWith("||") && line.endsWith("^\$badfilter") -> {
                val d = normalizeDomain(line.removePrefix("||").removeSuffix("^\$badfilter"))
                if (isValidDomain(d)) "||$d^\$badfilter" else null
            }
            line.startsWith("0.0.0.0 ") && line.endsWith("\$badfilter") -> {
                val d = normalizeDomain(line.removePrefix("0.0.0.0 ").removeSuffix("\$badfilter"))
                if (isValidDomain(d)) "0.0.0.0 $d\$badfilter" else null
            }
            else -> {
                val d = normalizeDomain(line)
                if (isValidDomain(d)) d else null
            }
        }
    }

    /** Parses `webui-config.sh check-update` output (`<curVer>\t<curCode>\n{...update.json}`). */
    fun parseUpdateCheck(raw: String): UpdateCheckResult {
        val lines = raw.trim().lines()
        if (lines.isEmpty()) {
            return UpdateCheckResult(ok = false, summary = "远端版本信息格式无效", raw = raw)
        }
        val headerCols = lines.first().split('\t')
        val currentVersion = headerCols.getOrNull(0)?.trim().orEmpty().ifBlank { "unknown" }
        val currentCode = headerCols.getOrNull(1)?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: 0
        val jsonBody = lines.drop(1).joinToString("\n").trim()
        if (!jsonBody.startsWith("{")) {
            return UpdateCheckResult(ok = false, summary = "远端版本信息格式无效", raw = raw)
        }
        val remoteVersion = jsonString(jsonBody, "version").trim()
        val remoteCode = jsonLong(jsonBody, "versionCode")?.toInt()?.takeIf { it > 0 } ?: 0
        if (remoteVersion.isEmpty() || remoteCode <= 0) {
            return UpdateCheckResult(ok = false, summary = "远端版本信息格式无效", raw = raw)
        }
        val downloadUrl = jsonString(jsonBody, "zipUrl").trim()
        val changelogUrl = jsonString(jsonBody, "changelog").trim()
        return when {
            currentCode <= 0 -> UpdateCheckResult(
                ok = true,
                summary = "远端最新版本 $remoteVersion（无法确认本地版本编号）",
                raw = raw,
                currentVersion = currentVersion,
                currentCode = 0,
                remoteVersion = remoteVersion,
                remoteCode = remoteCode,
                downloadUrl = downloadUrl,
                changelogUrl = changelogUrl,
            )
            remoteCode > currentCode -> UpdateCheckResult(
                ok = true,
                summary = "发现新版本 $remoteVersion（当前 $currentVersion）",
                raw = raw,
                currentVersion = currentVersion,
                currentCode = currentCode,
                remoteVersion = remoteVersion,
                remoteCode = remoteCode,
                hasUpdate = true,
                downloadUrl = downloadUrl,
                changelogUrl = changelogUrl,
            )
            remoteCode < currentCode -> UpdateCheckResult(
                ok = true,
                summary = "当前本地版本较新（本地 $currentVersion · 远端 $remoteVersion）",
                raw = raw,
                currentVersion = currentVersion,
                currentCode = currentCode,
                remoteVersion = remoteVersion,
                remoteCode = remoteCode,
                localNewer = true,
                downloadUrl = downloadUrl,
                changelogUrl = changelogUrl,
            )
            else -> UpdateCheckResult(
                ok = true,
                summary = "当前已是最新版本 $currentVersion",
                raw = raw,
                currentVersion = currentVersion,
                currentCode = currentCode,
                remoteVersion = remoteVersion,
                remoteCode = remoteCode,
                upToDate = true,
                downloadUrl = downloadUrl,
                changelogUrl = changelogUrl,
            )
        }
    }

    fun parseOperationLogs(raw: String): List<OperationLogEntry> {
        val out = ArrayList<OperationLogEntry>()
        for (line in raw.lineSequence()) {
            val trimmed = line.trimEnd('\r')
            if (trimmed.isBlank()) continue
            val cols = trimmed.split('\t')
            if (cols.size < 3) continue
            val id = cols[0].trim()
            if (id.isEmpty() || !id.all { it.isDigit() }) continue
            out.add(
                OperationLogEntry(
                    id = id,
                    status = cols[1].trim(),
                    action = cols[2].trim(),
                    argument = cols.getOrNull(3)?.trim().orEmpty(),
                    summary = cols.getOrNull(4)?.trim().orEmpty(),
                ),
            )
        }
        return out
    }

    fun humanActionTitle(action: String, argument: String = ""): String = when (action) {
        "--update" -> "规则更新"
        "--sync-shared" -> "同步共享规则"
        "--apply-personal" -> "应用个人名单"
        "--pause" -> "暂停过滤核心"
        "--resume" -> "启动过滤核心"
        "--rollback" -> "恢复规则"
        "--rollback-history" -> "恢复历史规则"
        "--filtering" -> if (argument == "off") "关闭广告过滤" else "开启广告过滤"
        "--takeover" -> if (argument == "off") "关闭 DNS 接管" else "开启 DNS 接管"
        "--set-per-app-tproxy", "per-app-tproxy" ->
            if (argument == "off") "关闭分应用 TPROXY" else "开启分应用 TPROXY"
        "--set-httpdns", "httpdns" ->
            if (argument == "off") "关闭 HTTPDNS 降级" else "开启 HTTPDNS 降级"
        "--set-ipv6-dns", "ipv6-dns" -> when (argument) {
            "redirect" -> "开启 IPv6 智能双栈"
            "block" -> "开启 IPv6 DNS 阻断回退"
            "off" -> "关闭 IPv6 DNS 接管"
            else -> "设置 IPv6 DNS 接管"
        }
        "--set-sni-block", "sni-block" ->
            if (argument == "off") "关闭 SNI/QUIC 防绕过" else "开启 SNI/QUIC 防绕过"
        "--restart" -> "重启 DNS 核心"
        "--diagnose", "diagnose" -> "环境诊断"
        "--observe" -> "域名观察"
        "--dns-save" -> "保存上游 DNS"
        "--dns-restore" -> "恢复默认 DNS"
        "--dns-policy" -> "DNS 引擎策略"
        "--backup-export" -> "导出完整备份"
        "--backup-restore" -> "恢复完整备份"
        "--factory-reset" -> "恢复默认设置"
        "clear-app-cache" -> "清理应用缓存"
        "add-blacklist" -> "添加黑名单"
        "remove-blacklist" -> "删除黑名单"
        "add-whitelist" -> "添加白名单"
        "remove-whitelist" -> "删除白名单"
        "import-lists", "import-personal" -> "导入个人规则"
        "export-rules" -> "导出规则"
        "set-source" -> "切换规则来源"
        "add-source" -> "导入规则来源"
        "remove-source" -> "删除规则来源"
        "rename-source" -> "重命名规则来源"
        "edit-source" -> "修改规则来源"
        "auto-update" -> "每日更新设置"
        "autostart" -> "开机启动设置"
        "vpn-compat" -> "VPN 自动兼容设置"
        "notice" -> "维护公告设置"
        "app-filter-set" -> "应用过滤设置"
        else -> action.ifBlank { "模块操作" }
    }

    /** Matches WebUI's `humanizeLogSummary`: hides raw `diag_mem_pid=...` and English stdout. */
    fun humanizeLogSummary(entry: OperationLogEntry): String {
        val text = entry.summary.trim()
            .replace(Regex("^\\[(成功|结果|进度|完成|提醒|!|\\+)]\\s*"), "")
            .trim()
        if (text.isEmpty()) {
            return when {
                entry.isFailure -> "操作未完成，请点击查看详情"
                entry.isRunning -> "正在执行…"
                else -> "操作已完成"
            }
        }
        val memMatch = Regex("(?:diag_|dns_)?mem_rss(?:_kb)?\\s*=\\s*(\\d+)", RegexOption.IGNORE_CASE).find(text)
            ?: Regex("dns_rss_kb\\s*=\\s*(\\d+)", RegexOption.IGNORE_CASE).find(text)
        if (memMatch != null) {
            val kb = memMatch.groupValues[1].toDoubleOrNull() ?: 0.0
            return String.format(java.util.Locale.US, "环境诊断完成 · 核心内存 %.1f MB", kb / 1024.0)
        }
        if (Regex("^diag_[a-z0-9_]+=", RegexOption.IGNORE_CASE).containsMatchIn(text) ||
            Regex("(?:^|\\s)diag_mem_pid=", RegexOption.IGNORE_CASE).containsMatchIn(text)
        ) {
            return "环境诊断完成"
        }
        val lower = text.lowercase()
        return when {
            lower.startsWith("dns filtering on") -> "已开启广告过滤"
            lower.startsWith("dns filtering off") -> "已关闭广告过滤"
            "rules updated" in lower -> "规则更新完成"
            "observation completed" in lower || "obs completed" in lower -> "域名观察完成"
            "diagnostic complete" in lower -> "环境诊断完成"
            "core stopped" in lower -> "DNS 核心已停止"
            "core started" in lower -> "DNS 核心已启动"
            "settings saved" in lower -> "设置已保存"
            text.all { it in ' '..'~' } && Regex("[a-zA-Z]{3,}").containsMatchIn(text) -> {
                when {
                    entry.isFailure -> "操作未完成，请点击查看详情"
                    entry.isRunning -> "正在执行…"
                    else -> "操作已完成"
                }
            }
            else -> text
        }
    }

    fun parseNotices(json: String): List<NoticeItem> {
        if (json.isBlank()) return emptyList()
        return extractArrayObjects(json, "notices").mapNotNull { obj ->
            val id = jsonString(obj, "id")
            val title = jsonString(obj, "title")
            if (id.isEmpty() || title.isEmpty()) return@mapNotNull null
            NoticeItem(
                id = id,
                type = jsonString(obj, "type").ifEmpty { "maintenance" },
                title = title,
                body = jsonString(obj, "body"),
                url = jsonString(obj, "url"),
                priority = jsonString(obj, "priority").ifEmpty { "normal" },
                isRead = Regex("\"read\"\\s*:\\s*true\\b").containsMatchIn(obj),
            )
        }
    }

    /** Validates that [json] is a schema_version 1 notice document with a `notices` array. */
    fun isValidNoticeFeed(json: String): Boolean {
        val trimmed = json.trim()
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return false
        val schemaOk = Regex("\"schema_version\"\\s*:\\s*1\\b").containsMatchIn(trimmed)
        val hasArray = Regex("\"notices\"\\s*:\\s*\\[").containsMatchIn(trimmed)
        return schemaOk && hasArray
    }

    /**
     * Filters a raw `docs/notice.json` document identically to `scripts/notice.sh`
     * (schema_version 1, ID/type/length/URL validation, UTC `expires_at`,
     * `min_version_code`/`max_version_code` bounds, deduplication, dismissed set,
     * and 3/10 item caps). Returns `null` if the document itself is invalid.
     */
    fun parseAndFilterNotices(
        rawJson: String,
        moduleVersionCode: Int?,
        dismissedIds: Set<String>,
        includeDismissed: Boolean,
        nowEpochSec: Long = System.currentTimeMillis() / 1_000L,
    ): List<NoticeItem>? {
        if (!isValidNoticeFeed(rawJson)) return null
        val limit = if (includeDismissed) 10 else 3
        val seen = HashSet<String>()
        val out = ArrayList<NoticeItem>(limit)
        for (obj in extractArrayObjects(rawJson, "notices")) {
            val id = jsonString(obj, "id")
            if (!NOTICE_ID_PATTERN.matches(id)) continue
            val type = jsonString(obj, "type")
            if (type != "maintenance" && type != "poll") continue
            val title = jsonString(obj, "title")
            if (title.isEmpty() || title.length > 120) continue
            val body = jsonString(obj, "body")
            if (body.length > 1000) continue
            val url = jsonString(obj, "url")
            if (url.isNotEmpty() && (url.length > 300 || !NOTICE_URL_PATTERN.matches(url))) continue
            val priority = if (jsonString(obj, "priority") == "high") "high" else "normal"

            val minVer = extractOptionalNoticeInt(obj, "min_version_code") ?: continue
            val maxVer = extractOptionalNoticeInt(obj, "max_version_code") ?: continue
            val expiresRaw = jsonString(obj, "expires_at")
            if (expiresRaw.isNotEmpty()) {
                val expEpoch = parseUtcIsoEpochSeconds(expiresRaw) ?: continue
                if (expEpoch <= nowEpochSec) continue
            }

            val isRead = id in dismissedIds
            if (isRead && !includeDismissed) continue
            if (!seen.add(id)) continue
            if (moduleVersionCode != null && moduleVersionCode > 0) {
                if (minVer >= 0 && minVer > moduleVersionCode) continue
                if (maxVer >= 0 && maxVer < moduleVersionCode) continue
            }
            out.add(
                NoticeItem(
                    id = id,
                    type = type,
                    title = title,
                    body = body,
                    url = url,
                    priority = priority,
                    isRead = isRead,
                ),
            )
            if (out.size >= limit) break
        }
        return out
    }

    /** Returns -1 when absent/null, non-negative integer when valid, or null when malformed. */
    private fun extractOptionalNoticeInt(obj: String, key: String): Int? {
        val m = Regex("\"${Regex.escape(key)}\"\\s*:\\s*([^,}\\s]+)").find(obj) ?: return -1
        val raw = m.groupValues[1].trim()
        if (raw == "null") return -1
        if (!Regex("^[0-9]{1,10}$").matches(raw)) return null
        return raw.toIntOrNull()
    }

    /** Strict UTC `YYYY-MM-DDTHH:MM:SSZ` to Unix epoch seconds (Howard Hinnant algorithm). */
    internal fun parseUtcIsoEpochSeconds(raw: String): Long? {
        val m = NOTICE_EXPIRES_PATTERN.matchEntire(raw) ?: return null
        val y = m.groupValues[1].toInt()
        val mo = m.groupValues[2].toInt()
        val d = m.groupValues[3].toInt()
        val hh = m.groupValues[4].toInt()
        val mi = m.groupValues[5].toInt()
        val ss = m.groupValues[6].toInt()
        if (mo !in 1..12 || d !in 1..31 || hh !in 0..23 || mi !in 0..59 || ss !in 0..59) return null
        val y2 = if (mo <= 2) y - 1 else y
        val era = Math.floorDiv(y2, 400)
        val yoe = y2 - era * 400
        val doy = (153 * (mo + if (mo > 2) -3 else 9) + 2) / 5 + d - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        val days = era.toLong() * 146097L + doe.toLong() - 719468L
        return days * 86400L + hh * 3600L + mi * 60L + ss
    }

    fun friendlyError(raw: String): String {
        val text = raw.trim()
        if (text.isEmpty()) return "操作暂未完成，请稍后重试"
        val lower = text.lowercase()
        return when {
            "429" in lower -> "控制接口会话繁忙，请点重试或重启 DNS 核心"
            "401" in lower || "403" in lower -> "应用控制会话已过期，正在重新握手，请稍后重试"
            "curl:" in lower || "connection refused" in lower || "failed to connect" in lower ->
                "本地 DNS 核心暂未响应，请确认服务运行中后重试"
            "timeout" in lower || "超时" in text -> "模块响应超时，请稍后重试"
            "root" in lower && "不可用" in text -> "未获得 Root 授权，请检查授权管理器"
            else -> text
        }
    }

    // ---- Settings Subpages Parsers & Encoders ----

    fun parseTrustedWifiList(raw: String): List<String> {
        val seen = LinkedHashSet<String>()
        for (part in raw.split(',', '\r', '\n')) {
            val trimmed = part.trim()
            val cleaned = if (trimmed.length >= 2 &&
                ((trimmed.startsWith('"') && trimmed.endsWith('"')) || (trimmed.startsWith('\'') && trimmed.endsWith('\'')))
            ) {
                trimmed.substring(1, trimmed.length - 1)
            } else {
                trimmed
            }
            if (cleaned.isEmpty() || cleaned.length > 64 || cleaned.any { it.code < 32 }) continue
            seen.add(cleaned)
            if (seen.size >= 32) break
        }
        return seen.toList()
    }

    fun appFilterKey(uid: Int, packageName: String): String =
        "${(uid / 100000).coerceAtLeast(0)}:$packageName"

    fun isValidAppFilterKey(key: String): Boolean =
        key.length <= 265 && APP_FILTER_KEY_PATTERN.matches(key)

    fun parseAppFilterExcluded(raw: String): Set<String> {
        val out = LinkedHashSet<String>()
        for (line in raw.lineSequence()) {
            val trimmed = line.trimEnd('\r')
            if (trimmed.isBlank()) continue
            val cols = trimmed.split('\t')
            if (cols.size == 2 && cols[0] == "excluded") {
                val key = cols[1].trim()
                if (isValidAppFilterKey(key)) {
                    out.add(key)
                }
            }
        }
        return out
    }

    fun parseDnsUpstreamInfo(raw: String): DnsUpstreamInfo? {
        val src = raw.trim()
        if (src.isEmpty() || !src.startsWith("{")) return null
        val rev = jsonString(src, "revision")
        if (!Regex("^[a-f0-9]{64}$").matches(rev)) return null
        val editable = jsonBool(src, "editable") ?: return null
        val backupAvailable = jsonBool(src, "backup_available") ?: return null
        val upstreamMode = jsonString(src, "upstream_mode").ifBlank { "load_balance" }
        val config = DnsUpstreamConfig(
            upstreamDns = extractStringArray(src, "upstream_dns"),
            bootstrapDns = extractStringArray(src, "bootstrap_dns"),
            fallbackDns = extractStringArray(src, "fallback_dns"),
            upstreamMode = upstreamMode,
        )
        return DnsUpstreamInfo(
            editable = editable,
            backupAvailable = backupAvailable,
            revision = rev,
            config = config,
        )
    }

    fun parseDnsTestResults(raw: String): List<DnsTestRow> {
        val src = raw.trim()
        val start = src.indexOf('[')
        if (start < 0) return emptyList()
        return extractTopLevelObjects(src, start + 1).mapNotNull { obj ->
            val server = jsonString(obj, "server")
            val ok = jsonBool(obj, "ok")
            if (server.isBlank() || ok == null) null else DnsTestRow(server = server, ok = ok)
        }
    }

    fun loopbackDnsTestTargets(config: DnsUpstreamConfig): List<String> =
        (config.upstreamDns + config.fallbackDns + config.bootstrapDns)
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(24)
            .toList()

    fun encodeLoopbackDnsTestJson(config: DnsUpstreamConfig): String = buildString {
        append("{\"upstream_dns\":")
        appendJsonStringArray(loopbackDnsTestTargets(config))
        append(",\"bootstrap_dns\":")
        appendJsonStringArray(config.bootstrapDns)
        append('}')
    }

    fun parseLoopbackDnsTestResults(raw: String, requested: List<String>): List<DnsTestRow> {
        val map = parseStringMap(raw)
        if (map.isEmpty()) return emptyList()
        val seen = LinkedHashSet<String>()
        val rows = ArrayList<DnsTestRow>(requested.size)
        for (rawServer in requested) {
            val server = rawServer.trim()
            if (server.isEmpty() || !seen.add(server)) continue
            val result = map[server] ?: continue
            rows += DnsTestRow(server = server, ok = result.equals("OK", ignoreCase = true))
        }
        return rows
    }

    fun encodeDnsSaveJson(config: DnsUpstreamConfig, revision: String): String = buildString {
        append("{\"config\":{")
        append("\"upstream_dns\":")
        appendJsonStringArray(config.upstreamDns)
        append(",\"bootstrap_dns\":")
        appendJsonStringArray(config.bootstrapDns)
        append(",\"fallback_dns\":")
        appendJsonStringArray(config.fallbackDns)
        append(",\"upstream_mode\":")
        appendJsonString(config.upstreamMode)
        append("},\"revision\":")
        appendJsonString(revision)
        append('}')
    }

    fun encodeDnsRestoreJson(revision: String): String = buildString {
        append("{\"revision\":")
        appendJsonString(revision)
        append('}')
    }

    private val SPLIT_DNS_DOMAIN_LABEL = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$")

    fun countSplitDnsRules(upstreamText: String): Int =
        upstreamText.lineSequence().map { it.trim() }.count { it.startsWith("[/") }

    fun isValidUserDnsEndpoint(server: String): Boolean {
        if (server.isEmpty() || server.length > 2048 || server.any { it.isWhitespace() || it == '\u0000' }) {
            return false
        }
        val (host, portStr, hasScheme) = if (server.contains("://")) {
            val uri = try {
                java.net.URI(server)
            } catch (_: Exception) {
                return false
            }
            if (uri.userInfo != null || uri.fragment != null || uri.isOpaque) return false
            val scheme = uri.scheme?.lowercase() ?: return false
            if (scheme != "https" && scheme != "tls") return false
            if (scheme == "tls" && (!uri.path.isNullOrEmpty() || uri.query != null)) return false
            val h = uri.host?.removeSurrounding("[", "]") ?: return false
            if (h.isEmpty()) return false
            val p = when {
                uri.port > 0 -> uri.port.toString()
                scheme == "https" -> "443"
                else -> "853"
            }
            Triple(h, p, true)
        } else {
            val parsed = parseHostPortLiteral(server) ?: return false
            Triple(parsed.first, parsed.second, false)
        }
        val port = portStr.toIntOrNull() ?: return false
        if (port !in 1..65535) return false
        if (host.contains('%')) return false
        if (isIpLiteral(host)) {
            val addr = try {
                java.net.InetAddress.getByName(host)
            } catch (_: Exception) {
                return false
            }
            return !(addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isMulticastAddress)
        }
        if (!hasScheme || host.length > 253 || !host.contains('.')) return false
        val labels = host.split('.')
        return labels.all { label -> SPLIT_DNS_DOMAIN_LABEL.matches(label.lowercase()) }
    }

    private fun parseHostPortLiteral(raw: String): Pair<String, String>? {
        if (raw.startsWith("[")) {
            val close = raw.indexOf(']')
            if (close <= 1) return null
            val host = raw.substring(1, close)
            val rest = raw.substring(close + 1)
            if (!rest.startsWith(":") || rest.length < 2) return null
            return host to rest.substring(1)
        }
        val colonCount = raw.count { it == ':' }
        return when {
            colonCount == 0 -> raw to "53"
            colonCount == 1 -> {
                val idx = raw.indexOf(':')
                raw.substring(0, idx) to raw.substring(idx + 1)
            }
            else -> raw to "53"
        }
    }

    private fun isIpLiteral(host: String): Boolean {
        if (host.contains(':')) {
            return host.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }
        }
        val parts = host.split('.')
        if (parts.size != 4) return false
        return parts.all { p -> p.isNotEmpty() && p.all { it.isDigit() } && (p.toIntOrNull() ?: -1) in 0..255 }
    }

    private fun isValidSplitDomainSpec(spec: String): Boolean {
        if (spec.isEmpty()) return true
        return spec.split('/').all { rawDomain ->
            val domain = rawDomain.trim().lowercase().removePrefix("*.").trimEnd('.')
            domain.isNotEmpty() &&
                domain.length <= 253 &&
                domain.split('.').all { label -> SPLIT_DNS_DOMAIN_LABEL.matches(label) }
        }
    }

    private fun isValidUpstreamEntry(server: String): Boolean {
        val trimmed = server.trim()
        if (!trimmed.startsWith("[/")) return isValidUserDnsEndpoint(trimmed)
        val closeIdx = trimmed.indexOf("/]", startIndex = 2)
        if (closeIdx < 2) return false
        val spec = trimmed.substring(2, closeIdx)
        val target = trimmed.substring(closeIdx + 2)
        return isValidSplitDomainSpec(spec) && isValidUserDnsEndpoint(target)
    }

    fun validateDnsDraft(config: DnsUpstreamConfig): String? {
        if (config.upstreamDns.isEmpty()) return "至少填写一个上游 DNS"
        if (config.upstreamDns.size > 8 || config.bootstrapDns.size > 8 || config.fallbackDns.size > 8) {
            return "每组最多填写 8 个 DNS 地址"
        }
        val badUpstream = config.upstreamDns.firstOrNull { !isValidUpstreamEntry(it) }
        if (badUpstream != null) return "上游 DNS 地址无效：$badUpstream"
        if (config.upstreamDns.none { !it.trim().startsWith("[/") }) {
            return "至少保留一个不限域名的默认上游 DNS"
        }
        val badBootstrap = config.bootstrapDns.firstOrNull { raw ->
            val s = raw.trim()
            val parsed = parseHostPortLiteral(s)
            s.startsWith("[/") || s.contains("://") || !isValidUserDnsEndpoint(s) || parsed == null || !isIpLiteral(parsed.first)
        }
        if (badBootstrap != null) return "引导 DNS 请填写合法 IP 地址：$badBootstrap"
        val badFallback = config.fallbackDns.firstOrNull { raw ->
            val s = raw.trim()
            s.startsWith("[/") || !isValidUserDnsEndpoint(s)
        }
        if (badFallback != null) return "备用 DNS 地址无效或暂不支持分流：$badFallback"
        return null
    }

    fun appendSplitDnsRule(
        existingText: String,
        domainsInput: String,
        targetServer: String,
        unqualifiedOnly: Boolean,
    ): Pair<String?, String?> {
        val server = targetServer.trim()
        if (!isValidUserDnsEndpoint(server)) {
            return null to "目标 DNS 需为合法的 IP（可带端口）或 https:// / tls:// 地址，且不能指向回环地址。"
        }
        val rule = if (unqualifiedOnly) {
            "[//]$server"
        } else {
            val tokens = domainsInput
                .split(',', '，', '/', ' ', '\t', '\n', '\r')
                .asSequence()
                .map { it.trim().lowercase().removePrefix("*.").trimEnd('.') }
                .filter { it.isNotEmpty() }
                .distinct()
                .toList()
            if (tokens.isEmpty()) {
                return null to "请填写至少一个域名后缀（如 corp.lan）。"
            }
            val invalid = tokens.firstOrNull { d ->
                d.length > 253 || d.split('.').any { label -> !SPLIT_DNS_DOMAIN_LABEL.matches(label) }
            }
            if (invalid != null) {
                return null to "域名格式无效：$invalid"
            }
            "[/${tokens.joinToString("/")}/]$server"
        }
        val lines = existingText.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
        if (!lines.contains(rule)) {
            if (lines.size >= 8) {
                return null to "上游 DNS 最多配置 8 条地址。"
            }
            lines.add(rule)
        }
        return lines.joinToString("\n") to null
    }

    fun parseAiConfig(raw: String): AiConfigState? {
        val src = raw.trim()
        if (src.isEmpty() || !src.startsWith("{")) return null
        val configured = jsonBool(src, "configured") ?: false
        val endpoint = jsonString(src, "endpoint").ifBlank { "https://api.deepseek.com/chat/completions" }
        val model = jsonString(src, "model").ifBlank { "deepseek-flash" }
        val hasKey = jsonBool(src, "has_key") ?: configured
        return AiConfigState(
            configured = configured,
            endpoint = endpoint,
            model = model,
            hasKey = hasKey,
        )
    }

    fun normalizeAiEndpoint(raw: String): Pair<String?, String?> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null to "请填写接口地址"
        val lower = trimmed.lowercase()
        if (!lower.startsWith("https://") && !lower.startsWith("http://")) {
            return null to "接口地址必须以 https:// 或 http:// 开头"
        }
        if ('?' in trimmed || '#' in trimmed || '@' in trimmed.substringAfter("://").substringBefore('/')) {
            return null to "请填写不含账号或参数的接口地址"
        }
        if (lower.startsWith("http://")) {
            val hostPort = trimmed.removePrefix("http://").removePrefix("HTTP://").substringBefore('/')
            val host = if (hostPort.startsWith("[")) {
                hostPort.substringBefore(']') + "]"
            } else {
                hostPort.substringBefore(':')
            }
            val isLocal = host.equals("localhost", ignoreCase = true) ||
                host.equals("[::1]", ignoreCase = true) ||
                isPrivateIpv4(host)
            if (!isLocal) return null to "HTTP 仅可用于 localhost 或局域网 IP，公网请使用 HTTPS"
        }
        var url = trimmed.trimEnd('/')
        if (!url.endsWith("/chat/completions")) {
            url += "/chat/completions"
        }
        return url to null
    }

    private fun isPrivateIpv4(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        val octets = parts.map { it.toIntOrNull() ?: return false }
        if (octets.any { it !in 0..255 }) return false
        val a = octets[0]
        val b = octets[1]
        return a == 127 ||
            a == 10 ||
            (a == 192 && b == 168) ||
            (a == 172 && b in 16..31) ||
            (a == 100 && b in 64..127)
    }

    fun encodeAiConfigJson(endpoint: String, model: String, key: String): String = buildString {
        append("{\"endpoint\":")
        appendJsonString(endpoint)
        append(",\"model\":")
        appendJsonString(model)
        append(",\"key\":")
        appendJsonString(key)
        append('}')
    }

    fun encodeAiStartJson(
        domains: List<String>,
        endpoint: String,
        model: String,
        falsePositive: Boolean,
    ): String = buildString {
        append("{\"domains\":")
        appendJsonStringArray(domains)
        append(",\"endpoint\":")
        appendJsonString(endpoint)
        append(",\"model\":")
        appendJsonString(model)
        if (falsePositive) {
            append(",\"mode\":\"false_positive\"")
        }
        append('}')
    }

    /**
     * Builds the privacy-safe prompt for external AI assistants (matching WebUI `observationAIPrompt`).
     * Only normalized valid domains are included — never app labels, package names, IPs, or raw logs.
     */
    fun buildExternalAiPrompt(domains: List<String>): String? {
        val valid = normalizeUniqueValidDomains(domains)
        if (valid.isEmpty()) return null
        return buildString {
            append("请分析下面这些在短时 DNS 观察中出现的候选域名。观察期间可能混入后台应用请求，")
            append("请将每项谨慎分为“疑似广告/跟踪”“疑似正常服务”“无法判断”，说明判断依据，不要声称仅凭域名可以确定。")
            append("只返回输入中已有的域名，不要编造域名。最后只输出可导入的纯文本，不要代码围栏、解释文字或列表标记：\n")
            append("[拦截名单]\n")
            append("<仅放入有较强广告/跟踪证据的域名>\n\n")
            append("[放行名单]\n")
            append("<确认属于必要服务且用户希望放行的域名>\n\n")
            append("候选域名：\n")
            append(valid.joinToString("\n"))
        }
    }

    /** Formats normalized, deduplicated valid domains one per line for clipboard copy. */
    fun formatDomainsForCopy(domains: List<String>): String? {
        val valid = normalizeUniqueValidDomains(domains)
        return valid.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }

    private fun normalizeUniqueValidDomains(domains: List<String>): List<String> = domains
        .map { normalizeDomain(it) }
        .filter { isValidDomain(it) }
        .distinct()

    fun parseAiPoll(
        raw: String,
        expectedDomains: List<String>,
        falsePositive: Boolean,
    ): AiPollState {
        val src = raw.trim()
        if (src.isEmpty() || !src.startsWith("{")) {
            return AiPollState(status = "failed", error = "AI 组件返回格式无效，请升级模块")
        }
        val status = jsonString(src, "status")
        val modeRaw = jsonString(src, "mode")
        val mode = if (modeRaw == "false_positive") "false_positive" else if (falsePositive) "false_positive" else "analyze"
        val isReverse = mode == "false_positive"
        return when (status) {
            "queued", "running" -> AiPollState(status = status, mode = mode)
            "failed" -> AiPollState(
                status = "failed",
                mode = mode,
                error = jsonString(src, "error").ifBlank { "AI 分析失败，未修改名单" },
            )
            "success" -> {
                val allowedVerdicts = if (isReverse) {
                    setOf("false_positive", "likely_normal", "keep_blocked", "unknown")
                } else {
                    setOf("ad", "essential", "unknown")
                }
                val expectedSet = expectedDomains.map { normalizeDomain(it) }.toSet()
                val objs = extractArrayObjects(src, "results")
                val parsed = ArrayList<AiAnalysisItem>()
                val seen = HashSet<String>()
                for (obj in objs) {
                    val domain = normalizeDomain(jsonString(obj, "domain"))
                    val verdict = jsonString(obj, "verdict")
                    val reason = jsonString(obj, "reason")
                    if (domain !in expectedSet ||
                        !seen.add(domain) ||
                        verdict !in allowedVerdicts ||
                        reason.length > 240
                    ) {
                        return AiPollState(status = "failed", mode = mode, error = "AI 结果与候选不匹配，未修改名单")
                    }
                    parsed.add(AiAnalysisItem(domain = domain, verdict = verdict, reason = reason))
                }
                if (parsed.size != expectedSet.size) {
                    return AiPollState(status = "failed", mode = mode, error = "AI 结果与候选不匹配，未修改名单")
                }
                AiPollState(status = "success", mode = mode, results = parsed)
            }
            else -> AiPollState(status = "failed", mode = mode, error = "AI 任务状态无效")
        }
    }

    fun parseFeedbackReply(raw: String): FeedbackReply? {
        val line = raw.trim().lineSequence().map { it.trim() }.lastOrNull { it.startsWith("{") } ?: return null
        val ok = jsonBool(line, "ok") ?: false
        return FeedbackReply(
            ok = ok,
            id = jsonString(line, "id"),
            replyToken = jsonString(line, "reply_token"),
            path = jsonString(line, "path"),
            message = jsonString(line, "message"),
        )
    }

    fun parseFeedbackThreadStatus(raw: String): FeedbackThreadStatus? {
        val line = raw.trim().lineSequence().map { it.trim() }.lastOrNull { it.startsWith("{") } ?: return null
        val ok = jsonBool(line, "ok") ?: false
        val replies = extractArrayObjects(line, "replies").mapNotNull { obj ->
            val body = jsonString(obj, "body")
            if (body.isBlank()) return@mapNotNull null
            FeedbackThreadComment(
                id = jsonLong(obj, "id") ?: 0L,
                role = if (jsonString(obj, "role") == "user") "user" else "dev",
                body = body,
                createdAt = jsonString(obj, "created_at"),
            )
        }
        return FeedbackThreadStatus(
            ok = ok,
            id = jsonString(line, "id"),
            issueState = if (jsonString(line, "issue_state") == "closed") "closed" else "open",
            remainingFollowups = (jsonLong(line, "remaining_followups") ?: 5L).toInt().coerceAtLeast(0),
            replies = replies,
            message = jsonString(line, "message"),
        )
    }

    fun isValidBackupFilename(name: String): Boolean =
        Regex("^AdBlock-Pro-config-\\d{8}-\\d{6}(?:-\\d{1,10})?\\.tar\\.gz$").matches(name.trim())

    private fun StringBuilder.appendJsonString(value: String) {
        append('"')
        for (c in value) {
            when (c) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c.code < 32) {
                    append("\\u%04x".format(c.code))
                } else {
                    append(c)
                }
            }
        }
        append('"')
    }

    private fun StringBuilder.appendJsonStringArray(items: List<String>) {
        append('[')
        items.forEachIndexed { idx, s ->
            if (idx > 0) append(',')
            appendJsonString(s)
        }
        append(']')
    }

    internal fun extractArrayObjects(src: String, fieldName: String): List<String> {
        val key = "\"$fieldName\""
        val keyIdx = src.indexOf(key)
        if (keyIdx < 0) return emptyList()
        val colon = src.indexOf(':', keyIdx + key.length)
        if (colon < 0) return emptyList()
        var i = colon + 1
        while (i < src.length && src[i].isWhitespace()) i++
        if (i >= src.length || src[i] != '[') return emptyList()
        return extractTopLevelObjects(src, i + 1)
    }

    internal fun extractObjectBody(src: String, fieldName: String): String? {
        val key = "\"$fieldName\""
        val keyIdx = src.indexOf(key)
        if (keyIdx < 0) return null
        val colon = src.indexOf(':', keyIdx + key.length)
        if (colon < 0) return null
        var i = colon + 1
        while (i < src.length && src[i].isWhitespace()) i++
        if (i >= src.length || src[i] != '{') return null
        return extractTopLevelObjects(src, i).firstOrNull()
    }

    private fun extractStringArray(src: String, fieldName: String): List<String> {
        val key = "\"$fieldName\""
        val keyIdx = src.indexOf(key)
        if (keyIdx < 0) return emptyList()
        val colon = src.indexOf(':', keyIdx + key.length)
        if (colon < 0) return emptyList()
        var i = colon + 1
        while (i < src.length && src[i].isWhitespace()) i++
        if (i >= src.length || src[i] != '[') return emptyList()
        i++
        val out = ArrayList<String>()
        while (i < src.length) {
            while (i < src.length && (src[i].isWhitespace() || src[i] == ',')) i++
            if (i >= src.length || src[i] == ']') break
            if (src[i] == '"') {
                val (s, next) = readJsonStringWithEnd(src, i + 1)
                if (s.isNotEmpty()) out.add(s)
                i = next
            } else {
                break
            }
        }
        return out
    }

    private fun extractTopLevelObjects(src: String, startIndex: Int): List<String> {
        val out = ArrayList<String>()
        var i = startIndex
        var depth = 0
        var objStart = -1
        var inString = false
        var escaped = false
        while (i < src.length) {
            val c = src[i]
            if (inString) {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') inString = false
            } else {
                when (c) {
                    '"' -> inString = true
                    '{' -> {
                        if (depth == 0) objStart = i
                        depth++
                    }
                    '}' -> {
                        depth--
                        if (depth == 0 && objStart >= 0) {
                            out.add(src.substring(objStart, i + 1))
                            objStart = -1
                        }
                    }
                    ']' -> if (depth == 0) break
                }
            }
            i++
        }
        return out
    }

    private fun jsonString(obj: String, key: String): String {
        val keyToken = "\"$key\""
        var pos = obj.indexOf(keyToken)
        while (pos >= 0) {
            var i = pos + keyToken.length
            while (i < obj.length && obj[i].isWhitespace()) i++
            if (i < obj.length && obj[i] == ':') {
                i++
                while (i < obj.length && obj[i].isWhitespace()) i++
                if (i < obj.length && obj[i] == '"') {
                    return readJsonStringWithEnd(obj, i + 1).first
                }
                return ""
            }
            pos = obj.indexOf(keyToken, pos + keyToken.length)
        }
        return ""
    }

    private fun jsonLong(obj: String, key: String): Long? {
        val match = Regex("\"${Regex.escape(key)}\"\\s*:\\s*(-?[0-9]+)").find(obj)
        return match?.groupValues?.get(1)?.toLongOrNull()
    }

    private fun jsonBool(obj: String, key: String): Boolean? {
        val match = Regex("\"${Regex.escape(key)}\"\\s*:\\s*(true|false)").find(obj)
        return match?.groupValues?.get(1)?.toBoolean()
    }

    fun parseSelfCheckResult(json: String): SelfCheckResult? {
        val trimmed = json.trim()
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return null
        val verdict = jsonString(trimmed, "verdict")
        if (verdict.isEmpty()) return null
        val localObj = extractObjectBody(trimmed, "local_dns").orEmpty()
        return SelfCheckResult(
            ok = jsonBool(trimmed, "ok") ?: (verdict == "ok" || verdict == "degraded_with_fallback"),
            verdict = verdict,
            localDns = SelfCheckLocalDns(
                ok = jsonBool(localObj, "ok") ?: false,
                latencyMs = (jsonLong(localObj, "latency_ms") ?: 0L).coerceAtLeast(0L),
                error = jsonString(localObj, "error"),
            ),
            bootstrap = parseStringMap(extractObjectBody(trimmed, "bootstrap").orEmpty()),
            upstream = parseStringMap(extractObjectBody(trimmed, "upstream").orEmpty()),
            fallback = parseStringMap(extractObjectBody(trimmed, "fallback").orEmpty()),
            bootstrapOk = (jsonLong(trimmed, "bootstrap_ok") ?: 0L).toInt().coerceAtLeast(0),
            bootstrapTotal = (jsonLong(trimmed, "bootstrap_total") ?: 0L).toInt().coerceAtLeast(0),
            upstreamOk = (jsonLong(trimmed, "upstream_ok") ?: 0L).toInt().coerceAtLeast(0),
            upstreamTotal = (jsonLong(trimmed, "upstream_total") ?: 0L).toInt().coerceAtLeast(0),
            fallbackOk = (jsonLong(trimmed, "fallback_ok") ?: 0L).toInt().coerceAtLeast(0),
            fallbackTotal = (jsonLong(trimmed, "fallback_total") ?: 0L).toInt().coerceAtLeast(0),
        )
    }

    private fun parseStringMap(src: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        var i = 0
        while (i < src.length && src[i].isWhitespace()) i++
        if (i >= src.length || src[i] != '{') return out
        i++
        while (i < src.length) {
            while (i < src.length && (src[i].isWhitespace() || src[i] == ',')) i++
            if (i >= src.length || src[i] == '}') break
            if (src[i] != '"') return emptyMap()
            val (key, afterKey) = readJsonStringWithEnd(src, i + 1)
            i = afterKey
            while (i < src.length && src[i].isWhitespace()) i++
            if (i >= src.length || src[i] != ':') return emptyMap()
            i++
            while (i < src.length && src[i].isWhitespace()) i++
            if (i >= src.length || src[i] != '"') return emptyMap()
            val (value, afterVal) = readJsonStringWithEnd(src, i + 1)
            out[key] = value
            i = afterVal
        }
        return out
    }

    private fun readJsonStringWithEnd(src: String, start: Int): Pair<String, Int> {
        val sb = StringBuilder()
        var i = start
        while (i < src.length) {
            val c = src[i++]
            when (c) {
                '"' -> return sb.toString() to i
                '\\' -> {
                    if (i >= src.length) break
                    when (val esc = src[i++]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (i + 4 <= src.length) {
                                val code = src.substring(i, i + 4).toIntOrNull(16)
                                if (code != null) sb.append(code.toChar())
                                i += 4
                            }
                        }
                        else -> sb.append(esc)
                    }
                }
                else -> sb.append(c)
            }
        }
        return sb.toString() to i
    }

    private val NOTICE_ID_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
    private val NOTICE_URL_PATTERN = Regex("^https?://\\S+$")
    private val NOTICE_EXPIRES_PATTERN = Regex("^(\\d{4})-(\\d{2})-(\\d{2})T(\\d{2}):(\\d{2}):(\\d{2})Z$")
}
