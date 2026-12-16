package com.ccmra.adblockpro.data

/**
 * Pure-Kotlin parsers for module script outputs (rule sources, personal domain
 * lists, operation history logs, maintenance notices, and user-friendly errors).
 * Zero Android framework imports so every parser is directly tested on the JVM.
 */
object AppDataParsers {

    private val DOMAIN_PATTERN = Regex(
        "^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+$",
    )

    fun isValidDomain(input: String): Boolean {
        val domain = input.trim().lowercase().trimEnd('.')
        return domain.length in 3..253 && DOMAIN_PATTERN.matches(domain)
    }

    fun normalizeDomain(input: String): String =
        input.trim().lowercase().trimEnd('.')

    fun parseRuleSources(raw: String): RuleSourcesSnapshot {
        var mode = "balanced"
        val items = ArrayList<RuleSource>()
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
            }
        }
        return RuleSourcesSnapshot(mode = mode, sources = items)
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
        "--update" -> "更新规则订阅"
        "--sync-shared" -> "同步共享抓包规则"
        "--apply-personal" -> "应用个人名单"
        "--pause" -> "暂停防护"
        "--resume" -> "恢复防护"
        "--rollback", "--rollback-history" -> "回滚规则快照"
        "--filtering" -> if (argument == "off") "关闭广告过滤" else "开启广告过滤"
        "--takeover" -> if (argument == "off") "关闭系统 DNS 接管" else "开启系统 DNS 接管"
        "--set-per-app-tproxy", "per-app-tproxy" ->
            if (argument == "off") "关闭分应用 TPROXY" else "开启分应用 TPROXY"
        "--set-httpdns", "httpdns" ->
            if (argument == "off") "关闭 HTTPDNS 快速降级" else "开启 HTTPDNS 快速降级"
        "--restart" -> "重启 DNS 核心"
        "--diagnose", "diagnose" -> "环境诊断"
        "--observe" -> "域名观察"
        "--dns-save" -> "保存上游 DNS 配置"
        "--dns-restore" -> "恢复默认 DNS 配置"
        "--dns-policy" -> "调整 DNS 引擎策略"
        "--backup-export" -> "导出配置备份"
        "--backup-restore" -> "恢复配置备份"
        "--factory-reset" -> "恢复默认设置"
        "clear-app-cache" -> "清理应用缓存"
        "add-blacklist" -> "加入拦截名单"
        "remove-blacklist" -> "移出拦截名单"
        "add-whitelist" -> "加入放行名单"
        "remove-whitelist" -> "移出放行名单"
        "set-mode" -> "切换拦截模式"
        "set-source" -> "切换规则源状态"
        "add-source" -> "添加自定义规则源"
        "remove-source" -> "移除规则源"
        "auto-update" -> "切换规则自动更新"
        "autostart" -> "切换开机自启"
        "vpn-compat" -> "切换 VPN 自动避让"
        "notice" -> "切换维护公告频道"
        else -> action.ifBlank { "模块操作" }
    }

    fun parseNotices(json: String): List<NoticeItem> {
        if (json.isBlank()) return emptyList()
        val noticesIdx = json.indexOf("\"notices\"")
        if (noticesIdx < 0) return emptyList()
        val arrStart = json.indexOf('[', noticesIdx)
        if (arrStart < 0) return emptyList()

        val objects = extractTopLevelObjects(json, arrStart + 1)
        return objects.mapNotNull { obj ->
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

    /** Translates raw HTTP / curl errors into friendly Chinese copy for the UI. */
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
            "root" in lower || "su" in lower && "不可用" in text -> "未获得 Root 授权，请检查授权管理器"
            else -> text
        }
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
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == '"') {
                    inString = false
                }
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
                    return readJsonString(obj, i + 1)
                }
                return ""
            }
            pos = obj.indexOf(keyToken, pos + keyToken.length)
        }
        return ""
    }

    private fun readJsonString(src: String, start: Int): String {
        val sb = StringBuilder()
        var i = start
        while (i < src.length) {
            val c = src[i++]
            when (c) {
                '"' -> return sb.toString()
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
        return sb.toString()
    }
}
