package com.ccmra.adblockpro.ui.screens

import android.content.Context
import com.ccmra.adblockpro.data.FeedbackThreadComment
import com.ccmra.adblockpro.data.FeedbackThreadStatus
import com.ccmra.adblockpro.data.FeedbackTicketRecord

internal const val MAX_STORED_FEEDBACK_TICKETS = 20

internal fun prependFeedbackTicket(
    current: List<FeedbackTicketRecord>,
    id: String,
    replyToken: String,
    kind: String,
    description: String,
    nowMs: Long = System.currentTimeMillis(),
    maxTickets: Int = MAX_STORED_FEEDBACK_TICKETS,
): List<FeedbackTicketRecord> {
    if (id.isBlank() || maxTickets <= 0) return current
    val preview = description.trim().replace(Regex("\\s+"), " ").take(80)
    val fresh = FeedbackTicketRecord(
        id = id.trim(),
        replyToken = replyToken.trim(),
        kind = kind,
        preview = preview,
        createdAtMs = nowMs,
    )
    return (listOf(fresh) + current.filterNot { it.id == fresh.id }).take(maxTickets)
}

internal fun applyFeedbackStatus(
    current: List<FeedbackTicketRecord>,
    status: FeedbackThreadStatus,
    nowMs: Long = System.currentTimeMillis(),
    markRead: Boolean = false,
): List<FeedbackTicketRecord> {
    if (!status.ok || status.id.isBlank()) return current
    val devCount = status.replies.count { it.role == "dev" }
    return current.map { ticket ->
        if (ticket.id != status.id) return@map ticket
        val known = maxOf(ticket.knownDevCount, devCount)
        val seen = if (markRead) known else minOf(ticket.seenDevCount, known)
        ticket.copy(
            issueState = status.issueState,
            seenDevCount = seen,
            knownDevCount = known,
            remainingFollowups = status.remainingFollowups,
            lastCheckedAtMs = nowMs,
            replies = status.replies,
        )
    }
}

internal fun markAllFeedbackTicketsRead(current: List<FeedbackTicketRecord>): List<FeedbackTicketRecord> =
    current.map { ticket ->
        if (ticket.knownDevCount > ticket.seenDevCount) ticket.copy(seenDevCount = ticket.knownDevCount) else ticket
    }

internal fun countUnreadFeedbackReplies(current: List<FeedbackTicketRecord>): Int =
    current.sumOf { it.unreadCount }

internal fun encodeFeedbackTickets(tickets: List<FeedbackTicketRecord>): String {
    if (tickets.isEmpty()) return ""
    val sb = StringBuilder()
    for (t in tickets.take(MAX_STORED_FEEDBACK_TICKETS)) {
        if (t.id.isBlank()) continue
        if (sb.isNotEmpty()) sb.append('\n')
        sb.append("T\t")
            .append(escapeField(t.id)).append('\t')
            .append(escapeField(t.replyToken)).append('\t')
            .append(escapeField(t.kind)).append('\t')
            .append(escapeField(t.preview)).append('\t')
            .append(t.createdAtMs).append('\t')
            .append(escapeField(t.issueState)).append('\t')
            .append(t.seenDevCount).append('\t')
            .append(t.knownDevCount).append('\t')
            .append(t.remainingFollowups).append('\t')
            .append(t.lastCheckedAtMs)
        for (c in t.replies) {
            sb.append('\n')
                .append("C\t")
                .append(c.id).append('\t')
                .append(escapeField(c.role)).append('\t')
                .append(escapeField(c.createdAt)).append('\t')
                .append(escapeField(c.body))
        }
    }
    return sb.toString()
}

internal fun decodeFeedbackTickets(
    raw: String?,
    maxTickets: Int = MAX_STORED_FEEDBACK_TICKETS,
): List<FeedbackTicketRecord> {
    if (raw.isNullOrBlank() || maxTickets <= 0) return emptyList()
    val tickets = ArrayList<FeedbackTicketRecord>()
    var activeComments: ArrayList<FeedbackThreadComment>? = null
    for (line in raw.lineSequence()) {
        val cols = line.split('\t')
        when (cols.firstOrNull()) {
            "T" -> {
                if (cols.size < 11) continue
                if (tickets.size >= maxTickets) {
                    activeComments = null
                    continue
                }
                val id = unescapeField(cols[1]).trim()
                if (id.isEmpty()) continue
                val comments = ArrayList<FeedbackThreadComment>()
                tickets.add(
                    FeedbackTicketRecord(
                        id = id,
                        replyToken = unescapeField(cols[2]).trim(),
                        kind = unescapeField(cols[3]).trim().ifEmpty { "other" },
                        preview = unescapeField(cols[4]),
                        createdAtMs = cols[5].toLongOrNull() ?: 0L,
                        issueState = if (unescapeField(cols[6]) == "closed") "closed" else "open",
                        seenDevCount = cols[7].toIntOrNull()?.coerceAtLeast(0) ?: 0,
                        knownDevCount = cols[8].toIntOrNull()?.coerceAtLeast(0) ?: 0,
                        remainingFollowups = cols[9].toIntOrNull()?.coerceAtLeast(0) ?: 5,
                        lastCheckedAtMs = cols[10].toLongOrNull() ?: 0L,
                        replies = comments,
                    ),
                )
                activeComments = comments
            }
            "C" -> {
                val target = activeComments ?: continue
                if (cols.size < 5) continue
                val body = unescapeField(cols[4])
                if (body.isBlank()) continue
                target.add(
                    FeedbackThreadComment(
                        id = cols[1].toLongOrNull() ?: 0L,
                        role = if (unescapeField(cols[2]) == "user") "user" else "dev",
                        createdAt = unescapeField(cols[3]),
                        body = body,
                    ),
                )
            }
        }
    }
    return tickets
}

private fun escapeField(value: String): String {
    val sb = StringBuilder(value.length)
    for (ch in value) {
        when (ch) {
            '%' -> sb.append("%25")
            '\t' -> sb.append("%09")
            '\n' -> sb.append("%0A")
            '\r' -> sb.append("%0D")
            else -> sb.append(ch)
        }
    }
    return sb.toString()
}

private fun unescapeField(value: String): String {
    if ('%' !in value) return value
    val sb = StringBuilder(value.length)
    var i = 0
    while (i < value.length) {
        if (value[i] == '%' && i + 2 < value.length) {
            val decoded = when (value.substring(i + 1, i + 3).uppercase()) {
                "25" -> '%'
                "09" -> '\t'
                "0A" -> '\n'
                "0D" -> '\r'
                else -> null
            }
            if (decoded != null) {
                sb.append(decoded)
                i += 3
                continue
            }
        }
        sb.append(value[i])
        i++
    }
    return sb.toString()
}

internal object FeedbackHistoryPrefs {
    private const val PREFS_NAME = "abp_feedback_history"
    private const val KEY_TICKETS = "tickets_v1"

    fun load(context: Context): List<FeedbackTicketRecord> =
        runCatching {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            decodeFeedbackTickets(prefs.getString(KEY_TICKETS, null))
        }.getOrDefault(emptyList())

    fun save(context: Context, tickets: List<FeedbackTicketRecord>) {
        runCatching {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putString(KEY_TICKETS, encodeFeedbackTickets(tickets)).apply()
        }
    }
}
