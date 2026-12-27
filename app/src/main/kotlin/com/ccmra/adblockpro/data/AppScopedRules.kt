package com.ccmra.adblockpro.data

/** Parsed representation of one per-app DNS override rule line. */
data class AppScopedRuleEntry(
    val domain: String,
    val allow: Boolean,
    val raw: String,
)

/**
 * Pure-Kotlin helpers for `GET /api/v1/filtering/app_rules` and
 * `POST /api/v1/filtering/set_app_rules`.
 */
object AppScopedRules {

    fun parseAppRulesResponse(body: String): Map<Int, List<String>> {
        if (body.isBlank()) return emptyMap()
        val keyMatch = Regex("\"app_rules\"\\s*:\\s*\\{").find(body) ?: return emptyMap()
        val objStart = keyMatch.range.last
        val objEnd = findMatchingBrace(body, objStart)
        if (objEnd <= objStart) return emptyMap()

        val result = LinkedHashMap<Int, List<String>>()
        var i = objStart + 1
        while (i < objEnd) {
            while (i < objEnd && (body[i] <= ' ' || body[i] == ',')) i++
            if (i >= objEnd || body[i] != '"') break
            val (rawUid, afterUid) = readJsonString(body, i + 1, objEnd) ?: break
            var pos = afterUid
            while (pos < objEnd && body[pos] <= ' ') pos++
            if (pos >= objEnd || body[pos] != ':') break
            pos++
            while (pos < objEnd && body[pos] <= ' ') pos++
            if (pos >= objEnd) break
            if (body[pos] != '[') {
                // Skip null or unexpected scalar value safely.
                while (pos < objEnd && body[pos] != ',') pos++
                i = pos + 1
                continue
            }
            val arrEnd = findMatchingBracket(body, pos, objEnd)
            if (arrEnd <= pos) break
            val uid = rawUid.trim().toIntOrNull()
            if (uid != null && uid > 0) {
                val rules = parseJsonStringArray(body, pos + 1, arrEnd)
                if (rules.isNotEmpty()) {
                    result[uid] = rules
                }
            }
            i = arrEnd + 1
        }
        return result
    }

    fun parseRuleEntry(raw: String): AppScopedRuleEntry? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("!") || trimmed.startsWith("#")) return null
        val allow = trimmed.startsWith("@@")
        val stripped = (if (allow) trimmed.removePrefix("@@") else trimmed)
            .removePrefix("||")
            .substringBefore('$')
            .removeSuffix("^")
            .trim()
        val domain = AppDataParsers.normalizeDomain(stripped)
        if (domain.isEmpty()) return null
        return AppScopedRuleEntry(domain = domain, allow = allow, raw = trimmed)
    }

    fun formatRule(domain: String, allow: Boolean): String {
        val norm = AppDataParsers.normalizeDomain(domain)
        if (norm.isEmpty()) return ""
        return if (allow) "@@||$norm^" else "||$norm^"
    }

    /** Returns `true` if allowed for this app, `false` if blocked, `null` if no per-app rule exists. */
    fun findDomainVerdict(rules: List<String>, domain: String): Boolean? {
        val target = AppDataParsers.normalizeDomain(domain)
        if (target.isEmpty()) return null
        var verdict: Boolean? = null
        for (raw in rules) {
            val parsed = parseRuleEntry(raw) ?: continue
            if (parsed.domain == target) {
                verdict = parsed.allow
            }
        }
        return verdict
    }

    fun upsertDomainRule(existing: List<String>, domain: String, allow: Boolean): List<String> {
        val target = AppDataParsers.normalizeDomain(domain)
        if (target.isEmpty()) return existing
        val formatted = formatRule(target, allow)
        val filtered = existing.filter { raw ->
            val parsed = parseRuleEntry(raw)
            parsed == null || parsed.domain != target
        }
        return filtered + formatted
    }

    fun removeDomainRule(existing: List<String>, domain: String): List<String> {
        val target = AppDataParsers.normalizeDomain(domain)
        if (target.isEmpty()) return existing
        return existing.filter { raw ->
            val parsed = parseRuleEntry(raw)
            parsed == null || parsed.domain != target
        }
    }

    private val PACKAGE_NAME_PATTERN = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")

    /**
     * Formats `<userId>:<packageName>` (matching `abp-dns` and `app-filter.sh`)
     * for automatic UID rebinding across app reinstalls and backup restores.
     */
    fun formatPackageBinding(uid: Int, packageName: String?): String? {
        if (uid <= 0) return null
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isEmpty() || pkg.length > 255 || !PACKAGE_NAME_PATTERN.matches(pkg)) return null
        val userId = uid / 100_000
        if (userId < 0 || userId > 21_473) return null
        return "$userId:$pkg"
    }

    fun buildSetPayload(uid: Int, rules: List<String>, packageBinding: String? = null): String {
        val sb = StringBuilder(64 + rules.size * 24)
        sb.append("{\"uid\":").append(uid)
        val pkg = packageBinding?.trim()?.takeIf { it.isNotEmpty() && rules.isNotEmpty() }
        if (pkg != null) {
            sb.append(",\"package\":\"")
            appendJsonEscaped(sb, pkg)
            sb.append('"')
        }
        sb.append(",\"rules\":[")
        rules.forEachIndexed { idx, rule ->
            if (idx > 0) sb.append(',')
            sb.append('"')
            appendJsonEscaped(sb, rule)
            sb.append('"')
        }
        sb.append("]}")
        return sb.toString()
    }

    private fun appendJsonEscaped(sb: StringBuilder, text: String) {
        for (ch in text) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> sb.append(ch)
            }
        }
    }

    private fun parseJsonStringArray(src: String, start: Int, end: Int): List<String> {
        val out = ArrayList<String>()
        var i = start
        while (i < end) {
            while (i < end && (src[i] <= ' ' || src[i] == ',')) i++
            if (i >= end || src[i] != '"') break
            val (str, nextIdx) = readJsonString(src, i + 1, end) ?: break
            val trimmed = str.trim()
            if (trimmed.isNotEmpty()) out.add(trimmed)
            i = nextIdx
        }
        return out
    }

    private fun readJsonString(src: String, start: Int, limit: Int): Pair<String, Int>? {
        val sb = StringBuilder()
        var i = start
        while (i < limit) {
            val c = src[i]
            if (c == '\\' && i + 1 < limit) {
                when (val next = src[i + 1]) {
                    '"', '\\', '/' -> sb.append(next)
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    else -> sb.append(next)
                }
                i += 2
                continue
            }
            if (c == '"') return sb.toString() to (i + 1)
            sb.append(c)
            i++
        }
        return null
    }

    private fun findMatchingBrace(src: String, openIdx: Int): Int {
        var depth = 0
        var inStr = false
        var escape = false
        for (i in openIdx until src.length) {
            val c = src[i]
            if (inStr) {
                if (escape) {
                    escape = false
                } else if (c == '\\') {
                    escape = true
                } else if (c == '"') {
                    inStr = false
                }
                continue
            }
            when (c) {
                '"' -> inStr = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        return -1
    }

    private fun findMatchingBracket(src: String, openIdx: Int, limit: Int): Int {
        var depth = 0
        var inStr = false
        var escape = false
        for (i in openIdx until limit) {
            val c = src[i]
            if (inStr) {
                if (escape) {
                    escape = false
                } else if (c == '\\') {
                    escape = true
                } else if (c == '"') {
                    inStr = false
                }
                continue
            }
            when (c) {
                '"' -> inStr = true
                '[' -> depth++
                ']' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        return -1
    }
}
