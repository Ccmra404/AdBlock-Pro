package com.ccmra.adblockpro.web

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BundledWebAssetsTest {

    @Test
    fun `reads only validated bundled asset paths`() {
        val opened = mutableListOf<String>()
        val reader = WebAssetReader { path ->
            opened += path
            when (path) {
                "index.html" -> "index".toByteArray()
                "assets/icon.svg" -> "<svg/>".toByteArray()
                else -> null
            }
        }

        assertArrayEquals("index".toByteArray(), reader.read("index.html")!!)
        assertArrayEquals("<svg/>".toByteArray(), reader.read("assets/icon.svg")!!)
        assertEquals(listOf("index.html", "assets/icon.svg"), opened)
    }

    @Test
    fun `refuses unsafe paths before touching the asset opener`() {
        val opened = mutableListOf<String>()
        val reader = WebAssetReader { path ->
            opened += path
            byteArrayOf(1)
        }

        val refused = listOf(
            "",
            "../secret",
            "/index.html",
            "./index.html",
            "assets/",
            "assets//icon.svg",
            "assets/../index.html",
            "app.js;rm -rf /",
            "%2e%2e%2fapp.js",
            "index.html\u0000",
        )
        for (path in refused) {
            assertNull("path should be refused: $path", reader.read(path))
        }
        assertTrue("unsafe paths must not reach AssetManager", opened.isEmpty())
    }

    @Test
    fun `a missing or empty asset maps to null`() {
        assertNull(WebAssetReader { null }.read("index.html"))
        assertNull(WebAssetReader { ByteArray(0) }.read("index.html"))
    }
}
