package com.ccmra.adblockpro.web

import org.json.JSONArray

/**
 * Package names crossing `window.ksu` are validated before they reach
 * `PackageManager`, so a page can only ever look up names shaped like the ones
 * `webroot/kernelsu.js` filters on both sides of the bridge.
 */
internal object PackageNames {

    private val PATTERN = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")

    /** `kernelsu.js` sends batches of 40; the cap only bounds a hostile caller. */
    private const val MAX_NAMES = 256

    fun isValid(name: String): Boolean = name.length <= 255 && PATTERN.matches(name)

    /** Keeps the first occurrence of every valid, non-duplicate name. Never throws. */
    fun sanitize(values: List<Any?>): List<String> {
        val names = ArrayList<String>(values.size)
        for (value in values) {
            val name = value as? String ?: continue
            if (!isValid(name) || names.contains(name)) continue
            names.add(name)
            if (names.size >= MAX_NAMES) break
        }
        return names
    }

    fun parse(json: String?): List<String> {
        if (json.isNullOrBlank()) return emptyList()
        val array = try {
            JSONArray(json)
        } catch (_: Exception) {
            return emptyList()
        }
        return sanitize((0 until array.length()).map { array.opt(it) })
    }
}
