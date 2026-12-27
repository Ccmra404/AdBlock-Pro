package com.ccmra.adblockpro.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppScopedRulesTest {

    @Test
    fun parsesAppRulesMapAndIgnoresInvalidOrEmptyEntries() {
        val raw = """{"app_rules":{"10201":["@@||cdn.example.com^","||ads.foo.cn^"],"0":["||bad.example^"],"10202":[]}}"""
        val parsed = AppScopedRules.parseAppRulesResponse(raw)
        assertEquals(mapOf(10201 to listOf("@@||cdn.example.com^", "||ads.foo.cn^")), parsed)
    }

    @Test
    fun upsertsReplacesConflictsAndRemovesCleanly() {
        var list = emptyList<String>()
        list = AppScopedRules.upsertDomainRule(list, "CDN.Example.COM.", allow = true)
        assertEquals(listOf("@@||cdn.example.com^"), list)
        assertEquals(true, AppScopedRules.findDomainVerdict(list, "cdn.example.com"))

        // Switching allow -> block replaces the existing entry without duplicates
        list = AppScopedRules.upsertDomainRule(list, "cdn.example.com", allow = false)
        assertEquals(listOf("||cdn.example.com^"), list)
        assertEquals(false, AppScopedRules.findDomainVerdict(list, "CDN.EXAMPLE.COM"))

        list = AppScopedRules.removeDomainRule(list, "cdn.example.com")
        assertEquals(emptyList<String>(), list)
        assertNull(AppScopedRules.findDomainVerdict(list, "cdn.example.com"))
    }

    @Test
    fun buildsValidJsonPayload() {
        val payload = AppScopedRules.buildSetPayload(10201, listOf("@@||a.example^", "||b.example^"))
        assertEquals("""{"uid":10201,"rules":["@@||a.example^","||b.example^"]}""", payload)

        val bound = AppScopedRules.buildSetPayload(10201, listOf("@@||a.example^"), "0:com.example.app")
        assertEquals("""{"uid":10201,"package":"0:com.example.app","rules":["@@||a.example^"]}""", bound)

        // Clearing rules omits package field cleanly
        val cleared = AppScopedRules.buildSetPayload(10201, emptyList(), "0:com.example.app")
        assertEquals("""{"uid":10201,"rules":[]}""", cleared)
    }

    @Test
    fun formatsPackageBindingForPrimaryAndWorkProfileUsers() {
        assertEquals("0:com.coolapk.market", AppScopedRules.formatPackageBinding(10256, "com.coolapk.market"))
        assertEquals("10:com.example.work", AppScopedRules.formatPackageBinding(1_010_256, " com.example.work "))
        assertNull(AppScopedRules.formatPackageBinding(0, "com.example.app"))
        assertNull(AppScopedRules.formatPackageBinding(10256, "not a package"))
        assertNull(AppScopedRules.formatPackageBinding(10256, null))
    }
}
