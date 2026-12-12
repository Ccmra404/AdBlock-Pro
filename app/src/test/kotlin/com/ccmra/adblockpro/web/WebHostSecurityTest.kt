package com.ccmra.adblockpro.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebAssetPathTest {

    @Test
    fun `serves the index for the virtual origin root`() {
        assertEquals("index.html", WebAssetPath.normalize("https://adblockpro.local/"))
        assertEquals("index.html", WebAssetPath.normalize("https://adblockpro.local/index.html"))
        assertEquals("index.html", WebAssetPath.normalize("https://adblockpro.local/index.html?v=1"))
        assertEquals("index.html", WebAssetPath.normalize("https://adblockpro.local/index.html#logs"))
    }

    @Test
    fun `maps plain relative paths unchanged`() {
        assertEquals("app.js", WebAssetPath.normalize("https://adblockpro.local/app.js"))
        assertEquals("assets/icon.svg", WebAssetPath.normalize("https://adblockpro.local/assets/icon.svg"))
    }

    @Test
    fun `rejects foreign origins and schemes`() {
        assertNull(WebAssetPath.normalize("https://example.com/app.js"))
        assertNull(WebAssetPath.normalize("https://adblockpro.local.example.com/app.js"))
        assertNull(WebAssetPath.normalize("http://adblockpro.local/app.js"))
        assertNull(WebAssetPath.normalize("file:///data/adb/modules/bindhosts_personal/webroot/index.html"))
        assertNull(WebAssetPath.normalize("javascript:alert(1)"))
        assertNull(WebAssetPath.normalize(""))
    }

    @Test
    fun `rejects path traversal`() {
        assertNull(WebAssetPath.normalize("https://adblockpro.local/../app.js"))
        assertNull(WebAssetPath.normalize("https://adblockpro.local/a/../../app.js"))
        assertNull(WebAssetPath.normalize("https://adblockpro.local/..\\app.js"))
        assertNull(WebAssetPath.normalize("https://adblockpro.local/./app.js"))
    }

    @Test
    fun `rejects encoded, absolute and non-whitelisted bytes`() {
        assertNull(WebAssetPath.normalize("https://adblockpro.local/%2e%2e%2fapp.js"))
        assertNull(WebAssetPath.normalize("https://adblockpro.local//app.js"))
        assertNull(WebAssetPath.normalize("https://adblockpro.local/assets/"))
        assertNull(WebAssetPath.normalize("https://adblockpro.local/index.html\u0000"))
        assertNull(WebAssetPath.normalize("https://adblockpro.local/app.js;rm -rf /"))
        assertEquals("index.html", WebAssetPath.normalize("https://adblockpro.local/index.html?next=../x"))
    }

    @Test
    fun `returns a mime type per extension`() {
        assertEquals("text/html; charset=utf-8", WebAssetPath.mimeType("index.html"))
        assertEquals("application/javascript; charset=utf-8", WebAssetPath.mimeType("app.js"))
        assertEquals("text/css; charset=utf-8", WebAssetPath.mimeType("style.css"))
        assertEquals("image/svg+xml", WebAssetPath.mimeType("icon.svg"))
        assertEquals("image/png", WebAssetPath.mimeType("logo.PNG"))
        assertEquals("application/json", WebAssetPath.mimeType("data.json"))
        assertEquals("application/octet-stream", WebAssetPath.mimeType("LICENSE"))
    }
}

class KsuCallbackTest {

    @Test
    fun `accepts the names kernelsu js generates`() {
        assertTrue(KsuCallbacks.isValid("ksu_exec_1765000000000_0"))
        assertTrue(KsuCallbacks.isValid("ksu_exec_1_2_3"))
    }

    @Test
    fun `rejects names that could break out of the javascript call`() {
        assertFalse(KsuCallbacks.isValid("ksu_exec_1);alert(1);//"))
        assertFalse(KsuCallbacks.isValid("ksu_exec_1';alert(1)"))
        assertFalse(KsuCallbacks.isValid("window.ksu_exec_1"))
        assertFalse(KsuCallbacks.isValid("KSU_EXEC_1"))
        assertFalse(KsuCallbacks.isValid("ksu_exec_abc"))
        assertFalse(KsuCallbacks.isValid("ksu_exec_"))
        assertFalse(KsuCallbacks.isValid(""))
    }
}
