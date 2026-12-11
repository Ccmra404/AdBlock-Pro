package com.ccmra.adblockpro.shortcut

/**
 * The only two actions a launcher shortcut may start, matched against the
 * action names declared in `res/xml/shortcuts.xml`. Anything else is ignored,
 * so the exported activity cannot be steered by another app's Intent.
 */
enum class ShortcutAction(val action: String) {
    ToggleTakeover("com.ccmra.adblockpro.action.TOGGLE_TAKEOVER"),
    ClearCache("com.ccmra.adblockpro.action.CLEAR_CACHE"),
    ;

    companion object {
        fun fromAction(action: String?): ShortcutAction? = entries.firstOrNull { it.action == action }
    }
}
