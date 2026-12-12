package com.ccmra.adblockpro.web

/** `webroot/kernelsu.js` names its callbacks `ksu_exec_<timestamp>_<counter>`. */
internal object KsuCallbacks {
    private val PATTERN = Regex("^ksu_exec_[0-9_]+$")

    fun isValid(name: String): Boolean = PATTERN.matches(name)
}
