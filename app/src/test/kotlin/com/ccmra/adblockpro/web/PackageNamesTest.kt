package com.ccmra.adblockpro.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PackageNamesTest {

    @Test
    fun `accepts the names kernelsu js sends`() {
        assertTrue(PackageNames.isValid("com.coolapk.market"))
        assertTrue(PackageNames.isValid("com.android.chrome"))
        assertTrue(PackageNames.isValid("a.b"))
        assertTrue(PackageNames.isValid("org.example.app_2"))
    }

    @Test
    fun `rejects names that are not a package id`() {
        assertFalse(PackageNames.isValid(""))
        assertFalse(PackageNames.isValid("market"))
        assertFalse(PackageNames.isValid("com..market"))
        assertFalse(PackageNames.isValid(".market"))
        assertFalse(PackageNames.isValid("com.9market"))
        assertFalse(PackageNames.isValid("com.market-2"))
        assertFalse(PackageNames.isValid("com.market/x"))
        assertFalse(PackageNames.isValid("com.market'; rm -rf /"))
        assertFalse(PackageNames.isValid("com." + "a".repeat(260)))
    }

    @Test
    fun `keeps valid unique names and drops the rest`() {
        val names = PackageNames.sanitize(
            listOf(
                "com.coolapk.market",
                42,
                null,
                "com.coolapk.market",
                "not a package",
                "com.android.chrome",
                mapOf("packageName" to "com.evil.app"),
            ),
        )

        assertEquals(listOf("com.coolapk.market", "com.android.chrome"), names)
    }

    @Test
    fun `caps a hostile list and tolerates empty input`() {
        val flood = (0 until 400).map { "com.example.app$it" }

        assertEquals(256, PackageNames.sanitize(flood).size)
        assertTrue(PackageNames.parse("").isEmpty())
        assertTrue(PackageNames.parse(null).isEmpty())
    }
}
