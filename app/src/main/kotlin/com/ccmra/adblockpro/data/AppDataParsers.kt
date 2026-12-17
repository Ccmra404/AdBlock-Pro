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

    private val SDK_SIGNATURES: List<Pair<String, List<String>>> = listOf(
        "字节穿山甲/巨量" to listOf("pangolin-sdk-toutiao.com", "pangolin-sdk-toutiao-b.com", "pglstatp-toutiao.com", "pglstatp-toutiao-b.com"),
        "字节跳动统计" to listOf("zijieapi.com"),
        "腾讯广点通" to listOf("gdt.qq.com"),
        "友盟统计" to listOf("umeng.com", "umengcloud.com"),
        "快手联盟" to listOf("ad.kuaishou.com", "adserver.kuaishou.com", "e.kuaishou.com", "union.kuaishou.com", "adx.kuaishou.com"),
        "百度联盟" to listOf("cpro.baidu.com", "pos.baidu.com", "cbjs.baidu.com", "mobads.baidu.com", "mobads-logs.baidu.com", "eclick.baidu.com"),
        "百度统计" to listOf("hm.baidu.com"),
        "阿里广告/统计" to listOf("tanx.com", "alimama.com", "mmstat.com"),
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
                        items.add(
                            RuleSource(
                                id = cols[1].trim(),
                                name = cols[2].trim(),
                                url = cols[3].trim(),
                                enabled = cols[4].trim() == "enabled",
                                kind = cols.getOrNull(5)?.trim().orEmpty(),
                                removable = cols.getOrNull(6)?.trim() == "removable",
                            ),
                        )
                    }
                }
                "pending_add" -> cols.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let(pendingAdds::add)
                "pending_remove" -> cols.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let(pendingRemoves::add)
            }
        }
        return RuleSourcesSnapshot(
            mode = mode,
            sources = items,
            pendingAdds = pendingAdds,
            pendingRemoves = pendingRemoves,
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
                val sourceUrl = if (listType == "block") targetToSource[url].orEmpty() else ""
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
                    ),
                )
            }
        }
        readArray("filters", "block")
        readArray("whitelist_filters", "allow")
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
    fun parseDnsPolicy(raw: String, httpdnsBlocked: Boolean = false): DnsPolicyInfo {
        val map = LinkedHashMap<String, String>()
        for (line in raw.lineSequence()) {
            val t = line.trim()
            val eq = t.indexOf('=')
            if (eq > 0) map[t.substring(0, eq).trim()] = t.substring(eq + 1).trim()
        }
        return DnsPolicyInfo(
            available = map["available"] == "1",
            blockMode = map["block_mode"]?.takeIf { it in setOf("ip", "nxdomain", "refused") } ?: "ip",
            optimisticCache = map["optimistic_cache"] == "on",
            blockDohCanary = map["block_doh_canary"] == "on",
            blockDot853 = map["block_dot_853"] == "on",
            blockHttpDns = httpdnsBlocked || map["block_httpdns"] == "on",
        )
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
        val (title, detail) = when (reason) {
            "FilteredBlackList" -> "已命中拦截规则" to "请查看命中规则，确认是否属于误拦截。"
            "NotFilteredWhiteList" -> "已命中放行规则" to "该域名已被本地过滤服务放行。"
            "NotFilteredNotFound" -> "未命中过滤规则" to "本地规则未拦截该域名。"
            "FilteredSafeBrowsing" -> "安全浏览拦截" to "本地服务将该域名判定为安全风险。"
            "FilteredParental" -> "家长控制拦截" to "该域名被家长控制策略拦截。"
            "FilteredInvalid" -> "无效域名" to "本地服务未将该域名作为普通域名放行。"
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
        )
    }

    /** Parses `webui-job.sh observe-result <id>` TSV lines (`domain\tcount\t...\treason\tfilter_id\trule\tsource`). */
    fun parseObservationResult(raw: String): List<ObservationDomain> {
        val byDomain = LinkedHashMap<String, ObservationDomain>()
        for (line in raw.lineSequence()) {
            val trimmed = line.trimEnd('\r')
            if (trimmed.isBlank() || trimmed.startsWith("#")) continue
            val cols = trimmed.split('\t')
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
        return byDomain.values.sortedByDescending { it.count }
    }

    fun parseDomainList(raw: String): List<String> = raw.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("!") }
        .distinct()
        .toList()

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
            )
        }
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

    private fun extractArrayObjects(src: String, fieldName: String): List<String> {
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
}
