package com.ccmra.adblockpro.data

/** One DNS / SNI observation entry returned by `GET /api/v1/querylog`. */
data class QueryLogEntry(
    val domain: String,
    val qtype: String,
    val blocked: Boolean,
    val reason: String,
    val rule: String,
    val cname: String,
    val clientUid: Int,
    val elapsedMs: String,
    val time: String,
    val source: String,
    val status: String = "",
    val filterId: Long = 0L,
    val upstream: String = "",
    val clientProto: String = "",
) {
    val rewritten: Boolean
        get() = reason in REWRITE_REASONS

    val whitelisted: Boolean
        get() = reason.startsWith("FilteredWhiteList", ignoreCase = true) ||
            reason.startsWith("NotFilteredWhiteList", ignoreCase = true)
}

private val REWRITE_REASONS = setOf("Rewrite", "RewriteEtcHosts", "RewriteRule", "Rewritten")

/** Parsed payload of `GET /api/v1/querylog`. */
data class QueryLogPayload(
    val oldest: String,
    val entries: List<QueryLogEntry>,
)

/**
 * Pure-Kotlin JSON parser for `GET /api/v1/querylog` responses.
 *
 * Uses no `org.json` or Android framework types so unit tests run directly on
 * the plain JVM.
 */
object QueryLogParser {

    fun parse(body: String): List<QueryLogEntry> = parsePayload(body)?.entries.orEmpty()

    fun parsePayload(body: String): QueryLogPayload? {
        if (body.isBlank()) return null
        val root = StrictJsonParser(body).parse() as? JsonValue.Obj ?: return null
        val oldest = root.string("oldest")
        val dataNode = root.fields["data"]
        val entries = when (dataNode) {
            null, JsonValue.Null -> emptyList()
            is JsonValue.Arr -> dataNode.items.mapNotNull { item ->
                (item as? JsonValue.Obj)?.let(::parseEntry)
            }
            else -> return null
        }
        return QueryLogPayload(oldest = oldest, entries = entries)
    }

    private fun parseEntry(obj: JsonValue.Obj): QueryLogEntry? {
        val question = obj.fields["question"] as? JsonValue.Obj
        val domain = question?.string("name").orEmpty().trim().trimEnd('.')
        if (domain.isEmpty()) return null

        val qtype = question?.string("type").orEmpty()
        val reason = obj.string("reason")
        val whitelisted = reason.startsWith("FilteredWhiteList", ignoreCase = true) ||
            reason.startsWith("NotFilteredWhiteList", ignoreCase = true)
        val blocked = !reason.equals("FilteredSafeSearch", ignoreCase = true) &&
            !whitelisted &&
            reason.startsWith("Filtered", ignoreCase = true)
        val rule = obj.string("rule").ifEmpty { firstRuleText(obj.fields["rules"]) }
        val filterId = obj.long("filterId").takeIf { it > 0L } ?: firstFilterListId(obj.fields["rules"])
        val cname = obj.string("cname").trim().trimEnd('.')
        val clientUid = obj.int("client_uid").coerceAtLeast(0)
        val elapsedMs = obj.stringOrNumber("elapsedMs")
        val time = obj.string("time")
        val source = obj.string("source")
        val status = obj.string("status")
        val upstream = obj.string("upstream")
        val clientProto = obj.string("client_proto")

        return QueryLogEntry(
            domain = domain,
            qtype = qtype,
            blocked = blocked,
            reason = reason,
            rule = rule,
            cname = cname,
            clientUid = clientUid,
            elapsedMs = elapsedMs,
            time = time,
            source = source,
            status = status,
            filterId = filterId,
            upstream = upstream,
            clientProto = clientProto,
        )
    }

    private fun firstRuleText(node: JsonValue?): String {
        val arr = node as? JsonValue.Arr ?: return ""
        for (item in arr.items) {
            val text = (item as? JsonValue.Obj)?.string("text").orEmpty()
            if (text.isNotEmpty()) return text
        }
        return ""
    }

    private fun firstFilterListId(node: JsonValue?): Long {
        val arr = node as? JsonValue.Arr ?: return 0L
        for (item in arr.items) {
            val id = (item as? JsonValue.Obj)?.long("filter_list_id") ?: 0L
            if (id > 0L) return id
        }
        return 0L
    }
}

private sealed interface JsonValue {
    data class Obj(val fields: Map<String, JsonValue>) : JsonValue {
        fun string(key: String): String = (fields[key] as? Str)?.value.orEmpty()

        fun stringOrNumber(key: String): String = when (val v = fields[key]) {
            is Str -> v.value
            is Num -> v.raw
            else -> ""
        }

        fun int(key: String): Int = when (val v = fields[key]) {
            is Num -> v.raw.toIntOrNull() ?: 0
            is Str -> v.value.toIntOrNull() ?: 0
            else -> 0
        }

        fun long(key: String): Long = when (val v = fields[key]) {
            is Num -> v.raw.toLongOrNull() ?: 0L
            is Str -> v.value.toLongOrNull() ?: 0L
            else -> 0L
        }
    }

    data class Arr(val items: List<JsonValue>) : JsonValue
    data class Str(val value: String) : JsonValue
    data class Num(val raw: String) : JsonValue
    data class Bool(val value: Boolean) : JsonValue
    data object Null : JsonValue
}

private class StrictJsonParser(private val source: String) {
    private var index = 0

    fun parse(): JsonValue? {
        skipWhitespace()
        val value = readValue(depth = 0) ?: return null
        skipWhitespace()
        return if (index == source.length) value else null
    }

    private fun readValue(depth: Int): JsonValue? {
        if (depth > MAX_JSON_DEPTH) return null
        skipWhitespace()
        val c = peek() ?: return null
        return when {
            c == '{' -> readObject(depth + 1)
            c == '[' -> readArray(depth + 1)
            c == '"' -> readString()?.let(JsonValue::Str)
            c == '-' || c in '0'..'9' -> readNumber()?.let(JsonValue::Num)
            c == 't' -> if (consumeLiteral("true")) JsonValue.Bool(true) else null
            c == 'f' -> if (consumeLiteral("false")) JsonValue.Bool(false) else null
            c == 'n' -> if (consumeLiteral("null")) JsonValue.Null else null
            else -> null
        }
    }

    private fun readObject(depth: Int): JsonValue.Obj? {
        if (!consume('{')) return null
        skipWhitespace()
        val fields = LinkedHashMap<String, JsonValue>()
        if (consume('}')) return JsonValue.Obj(fields)
        while (true) {
            skipWhitespace()
            val key = readString() ?: return null
            skipWhitespace()
            if (!consume(':')) return null
            val value = readValue(depth) ?: return null
            fields[key] = value
            skipWhitespace()
            if (consume(',')) continue
            if (consume('}')) return JsonValue.Obj(fields)
            return null
        }
    }

    private fun readArray(depth: Int): JsonValue.Arr? {
        if (!consume('[')) return null
        skipWhitespace()
        val items = ArrayList<JsonValue>()
        if (consume(']')) return JsonValue.Arr(items)
        while (true) {
            val value = readValue(depth) ?: return null
            items.add(value)
            skipWhitespace()
            if (consume(',')) continue
            if (consume(']')) return JsonValue.Arr(items)
            return null
        }
    }

    private fun readString(): String? {
        if (!consume('"')) return null
        val out = StringBuilder()
        while (index < source.length) {
            val c = source[index++]
            when (c) {
                '"' -> return out.toString()
                '\\' -> {
                    if (index >= source.length) return null
                    when (val escaped = source[index++]) {
                        '"', '\\', '/' -> out.append(escaped)
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'u' -> {
                            if (index + 4 > source.length) return null
                            val code = source.substring(index, index + 4).toIntOrNull(16) ?: return null
                            out.append(code.toChar())
                            index += 4
                        }
                        else -> return null
                    }
                }
                else -> {
                    if (c < ' ') return null
                    out.append(c)
                }
            }
        }
        return null
    }

    private fun readNumber(): String? {
        val start = index
        if (peek() == '-') index++
        var digits = 0
        while (isDigit()) {
            index++
            digits++
        }
        if (digits == 0) return null
        if (peek() == '.') {
            index++
            var fraction = 0
            while (isDigit()) {
                index++
                fraction++
            }
            if (fraction == 0) return null
        }
        if (peek() == 'e' || peek() == 'E') {
            index++
            if (peek() == '+' || peek() == '-') index++
            var exponent = 0
            while (isDigit()) {
                index++
                exponent++
            }
            if (exponent == 0) return null
        }
        return source.substring(start, index)
    }

    private fun skipWhitespace() {
        while (index < source.length && source[index].isWhitespace()) index++
    }

    private fun peek(): Char? = if (index < source.length) source[index] else null

    private fun isDigit(): Boolean {
        val c = peek() ?: return false
        return c in '0'..'9'
    }

    private fun consume(ch: Char): Boolean {
        if (index < source.length && source[index] == ch) {
            index++
            return true
        }
        return false
    }

    private fun consumeLiteral(literal: String): Boolean {
        if (!source.startsWith(literal, index)) return false
        index += literal.length
        return true
    }
}

private const val MAX_JSON_DEPTH = 32
