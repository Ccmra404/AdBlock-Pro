package com.ccmra.adblockpro.ui.screens

import com.ccmra.adblockpro.data.ActiveSubscription
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleHealthAuditTest {

    private fun sub(
        id: Long,
        name: String,
        listType: String = "block",
        enabled: Boolean = true,
        rulesCount: Int? = 1000,
        status: String = "ok",
        duplicateRules: Int = 0,
    ) = ActiveSubscription(
        id = id,
        name = name,
        url = "https://example.com/$id.txt",
        sourceUrl = "https://example.com/$id.txt",
        listType = listType,
        enabled = enabled,
        rulesCount = rulesCount,
        lastUpdated = "2026-12-25T12:00:00Z",
        status = status,
        isLocalMirror = false,
        duplicateRules = duplicateRules,
    )

    @Test
    fun `flags broken, high-overlap and weekly zero-hit blocklists in priority order`() {
        val subs = listOf(
            sub(1L, "秋风规则", rulesCount = 14000, duplicateRules = 20),
            sub(2L, "冗余大规则", rulesCount = 900, duplicateRules = 12000),
            sub(3L, "吃灰规则", rulesCount = 3000, duplicateRules = 10),
            sub(4L, "缺失缓存规则", rulesCount = 0, status = "cache_missing"),
            sub(5L, "放行白名单", listType = "allow", rulesCount = 500, duplicateRules = 600),
            sub(6L, "已停用规则", enabled = false, rulesCount = 500, duplicateRules = 9000),
        )
        val findings = auditRuleHealth(subs, mapOf("1" to 120L, "2" to 5L))

        assertEquals(3, findings.size)
        assertEquals(RuleHealthKind.BROKEN, findings[0].kind)
        assertEquals(4L, findings[0].subscription?.id)
        assertFalse(findings[0].canDisable)

        assertEquals(RuleHealthKind.HIGH_OVERLAP, findings[1].kind)
        assertEquals(2L, findings[1].subscription?.id)
        assertTrue(findings[1].canDisable)

        assertEquals(RuleHealthKind.ZERO_HIT, findings[2].kind)
        assertEquals(3L, findings[2].subscription?.id)
        assertTrue(findings[2].canDisable)

        assertTrue(findings.none { it.title.contains("%") || it.detail.contains("%") })
    }

    @Test
    fun `warns when five or more block subscriptions are enabled simultaneously`() {
        val subs = (1L..5L).map { id ->
            sub(id, "规则 $id", rulesCount = 4000, duplicateRules = 200)
        } + listOf(
            sub(6L, "放行规则", listType = "allow", rulesCount = 500),
            sub(7L, "已停用规则", enabled = false, rulesCount = 5000),
        )
        val findings = auditRuleHealth(subs, emptyMap())

        assertEquals(1, findings.size)
        assertEquals(RuleHealthKind.EXCESS_SUBSCRIPTIONS, findings[0].kind)
        assertEquals(null, findings[0].subscription)
        assertFalse(findings[0].canDisable)
        assertTrue(findings[0].title.contains("5 个拦截订阅"))
        assertTrue(findings[0].detail.contains("1,000"))
        assertFalse(findings[0].title.contains("%") || findings[0].detail.contains("%"))
    }

    @Test
    fun `suppresses zero-hit hint when weekly total hits are below threshold`() {
        val subs = listOf(
            sub(1L, "主规则", rulesCount = 5000),
            sub(2L, "辅助规则", rulesCount = 1000),
        )
        val findings = auditRuleHealth(subs, mapOf("1" to 12L))
        assertTrue(findings.isEmpty())
    }

    @Test
    fun `ignores pending_remove subscriptions when counting blocklists and health findings`() {
        val subs = (1L..4L).map { id ->
            sub(id, "规则 $id", rulesCount = 4000, duplicateRules = 200)
        } + sub(5L, "待移除规则", rulesCount = 0, status = "pending_remove")
        val findings = auditRuleHealth(subs, emptyMap())
        assertTrue(findings.isEmpty())
    }
}
