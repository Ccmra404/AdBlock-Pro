package com.ccmra.adblockpro.ui.screens

import com.ccmra.adblockpro.data.FeedbackThreadComment
import com.ccmra.adblockpro.data.FeedbackThreadStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class FeedbackHistoryStoreTest {

    @Test
    fun `round-trips encoded tickets and tracks unread dev replies`() {
        var tickets = prependFeedbackTicket(
            current = emptyList(),
            id = "FB-20270101-0001",
            replyToken = "v1.42." + "a".repeat(32),
            kind = "ad_leak",
            description = "第一行\t第二列\n换行",
            nowMs = 1798790000000L,
        )
        tickets = applyFeedbackStatus(
            current = tickets,
            status = FeedbackThreadStatus(
                ok = true,
                id = "FB-20270101-0001",
                issueState = "open",
                remainingFollowups = 4,
                replies = listOf(
                    FeedbackThreadComment(id = 1L, role = "dev", body = "已修复 %100", createdAt = "2027-01-01T10:00:00Z"),
                    FeedbackThreadComment(id = 2L, role = "user", body = "确认收到", createdAt = "2027-01-01T10:05:00Z"),
                ),
            ),
            nowMs = 1798790100000L,
            markRead = false,
        )
        assertEquals(1, countUnreadFeedbackReplies(tickets))

        val decoded = decodeFeedbackTickets(encodeFeedbackTickets(tickets))
        assertEquals(tickets, decoded)
        assertEquals(1, countUnreadFeedbackReplies(decoded))

        val read = markAllFeedbackTicketsRead(decoded)
        assertEquals(0, countUnreadFeedbackReplies(read))
        assertEquals(1, read.first().seenDevCount)
    }
}
