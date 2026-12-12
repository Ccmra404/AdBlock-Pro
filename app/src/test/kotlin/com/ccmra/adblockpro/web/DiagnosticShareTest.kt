package com.ccmra.adblockpro.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticShareTest {

    @Test
    fun `accepts the archives scripts diag-export sh writes`() {
        assertEquals(
            "adblock-pro-diag-20261212-101112.zip",
            DiagnosticShare.archiveName("/sdcard/Download/AdBlock Pro/adblock-pro-diag-20261212-101112.zip"),
        )
        assertEquals(
            "adblock-pro-diag-20261212-101112-2.tar.gz",
            DiagnosticShare.archiveName("/sdcard/Download/AdBlock Pro/adblock-pro-diag-20261212-101112-2.tar.gz"),
        )
        assertEquals(
            "application/zip",
            DiagnosticShare.mimeType("adblock-pro-diag-20261212-101112.zip"),
        )
        assertEquals(
            "application/gzip",
            DiagnosticShare.mimeType("adblock-pro-diag-20261212-101112.tar.gz"),
        )
    }

    @Test
    fun `rejects any other path so the bridge never shares arbitrary files`() {
        assertNull(DiagnosticShare.archiveName(null))
        assertNull(DiagnosticShare.archiveName(""))
        assertNull(DiagnosticShare.archiveName("/sdcard/Download/AdBlock Pro/admin.auth"))
        assertNull(DiagnosticShare.archiveName("/data/adb/adblockpro/abp-dns.json"))
        assertNull(DiagnosticShare.archiveName("adblock-pro-diag-20261212-101112.docx"))
        assertNull(DiagnosticShare.archiveName("adblock-pro-diag-20261212.zip"))
        assertNull(DiagnosticShare.archiveName("adblock-pro-diag-20261212-101112-12345.zip"))
        assertNull(DiagnosticShare.archiveName("/tmp/../adblock-pro-diag-20261212-101112.zip/admin.auth"))
        assertNull(DiagnosticShare.archiveName("adblock-pro-diag-20261212-101112.zip%00.txt"))
    }

    @Test
    fun `requires the promised archive magic`() {
        val zip = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00)
        val gzip = byteArrayOf(0x1F, 0x8B.toByte(), 0x08, 0x00)
        assertTrue(DiagnosticShare.hasArchiveMagic("a.zip", zip))
        assertTrue(DiagnosticShare.hasArchiveMagic("a.tar.gz", gzip))
        assertFalse(DiagnosticShare.hasArchiveMagic("a.zip", gzip))
        assertFalse(DiagnosticShare.hasArchiveMagic("a.tar.gz", zip))
        assertFalse(DiagnosticShare.hasArchiveMagic("a.zip", byteArrayOf(0x50, 0x4B)))
        assertFalse(DiagnosticShare.hasArchiveMagic("a.txt", zip))
    }
}
