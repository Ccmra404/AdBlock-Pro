package com.ccmra.adblockpro.ui.screens

import com.ccmra.adblockpro.data.ObservationDomain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ObservationRowActionsTest {

    private fun domain(
        name: String,
        reason: String = "NotFilteredNotFound",
        filterId: String = "",
        ruleText: String = "",
    ) = ObservationDomain(
        domain = name,
        count = 1,
        reason = reason,
        filterId = filterId,
        ruleText = ruleText,
        source = "dns",
    )

    @Test
    fun `unblocked domain shows both block and allow actions`() {
        val actions = observationRowActions(domain("api.example.com"))

        assertEquals(ObservationRowActions(showBlock = true, showAllow = true), actions)
        assertTrue(actions.hasAny)
    }

    @Test
    fun `blocked domain hides block action and keeps allow action`() {
        val byReason = observationRowActions(
            domain("ads.example.com", reason = "FilteredBlackList", filterId = "12"),
        )
        assertEquals(ObservationRowActions(showBlock = false, showAllow = true), byReason)
        assertTrue(byReason.hasAny)

        val byFilterId = observationRowActions(
            domain("track.example.com", reason = "", filterId = "7"),
        )
        assertEquals(ObservationRowActions(showBlock = false, showAllow = true), byFilterId)
        assertTrue(byFilterId.hasAny)
    }

    @Test
    fun `whitelisted domain hides both actions and reports no actions`() {
        val filteredWhite = observationRowActions(
            domain("allow.example.com", reason = "FilteredWhiteList", filterId = "1"),
        )
        assertEquals(ObservationRowActions(showBlock = false, showAllow = false), filteredWhite)
        assertFalse(filteredWhite.hasAny)

        val notFilteredWhite = observationRowActions(
            domain("allow2.example.com", reason = "NotFilteredWhiteList", filterId = "2"),
        )
        assertEquals(ObservationRowActions(showBlock = false, showAllow = false), notFilteredWhite)
        assertFalse(notFilteredWhite.hasAny)
    }

    @Test
    fun `personal blacklist exact and parent suffix hide block action without partial label collision`() {
        val blacklist = normalizePersonalDomainSet(listOf("  ADS.EXAMPLE.COM. ", "", "   "))

        val exact = observationRowActions(domain("ads.example.com"), personalBlacklist = blacklist)
        assertEquals(ObservationRowActions(showBlock = false, showAllow = true), exact)

        val subdomain = observationRowActions(domain("sub.ads.example.com"), personalBlacklist = blacklist)
        assertEquals(ObservationRowActions(showBlock = false, showAllow = true), subdomain)

        val unrelatedSuffix = observationRowActions(domain("notads.example.com"), personalBlacklist = blacklist)
        assertEquals(ObservationRowActions(showBlock = true, showAllow = true), unrelatedSuffix)
    }

    @Test
    fun `personal whitelist hides both actions and overrides blocked snapshot or blacklist`() {
        val blacklist = normalizePersonalDomainSet(listOf("ads.example.com"))
        val whitelist = normalizePersonalDomainSet(listOf("example.com"))

        val blockedThenWhitelisted = observationRowActions(
            item = domain("sub.ads.example.com", reason = "FilteredBlackList", filterId = "12"),
            personalBlacklist = blacklist,
            personalWhitelist = whitelist,
        )
        assertEquals(ObservationRowActions(showBlock = false, showAllow = false), blockedThenWhitelisted)
        assertFalse(blockedThenWhitelisted.hasAny)
    }

    @Test
    fun `safe search rewrite is neither blocked nor whitelisted so both actions remain available`() {
        val actions = observationRowActions(
            domain("www.google.com", reason = "FilteredSafeSearch"),
        )
        assertEquals(ObservationRowActions(showBlock = true, showAllow = true), actions)
    }

    @Test
    fun `domain matching handles empty and trailing dot inputs safely`() {
        val list = normalizePersonalDomainSet(listOf("example.com."))
        assertFalse(domainMatchesPersonalList("", list))
        assertFalse(domainMatchesPersonalList("   ", list))
        assertFalse(domainMatchesPersonalList("example.com", emptySet()))
        assertTrue(domainMatchesPersonalList("SUB.EXAMPLE.COM.", list))
        assertFalse(domainMatchesPersonalList("badexample.com", list))
    }
}
