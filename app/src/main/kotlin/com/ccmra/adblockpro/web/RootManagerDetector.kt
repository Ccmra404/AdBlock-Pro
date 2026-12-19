package com.ccmra.adblockpro.web

import android.content.Context
import android.content.Intent

internal data class RootManagerInfo(
    val displayName: String,
    val packageName: String,
)

/**
 * Read-only detection of common Root manager apps using the existing
 * `QUERY_ALL_PACKAGES` permission (no extra permissions required).
 */
internal object RootManagerDetector {

    val KNOWN_MANAGERS: List<RootManagerInfo> = listOf(
        RootManagerInfo("KernelSU", "me.weishu.kernelsu"),
        RootManagerInfo("KernelSU Next", "com.rifsxd.ksunext"),
        RootManagerInfo("SukiSU Ultra", "com.sukisu.ultra"),
        RootManagerInfo("APatch", "me.bmax.apatch"),
        RootManagerInfo("Magisk", "com.topjohnwu.magisk"),
    )

    /** Pure overload for JVM unit tests. */
    fun detect(isLaunchable: (packageName: String) -> Boolean): RootManagerInfo? =
        KNOWN_MANAGERS.firstOrNull { isLaunchable(it.packageName) }

    fun detect(context: Context): RootManagerInfo? {
        val pm = context.packageManager ?: return null
        return detect { pkg ->
            runCatching { pm.getLaunchIntentForPackage(pkg) != null }.getOrDefault(false)
        }
    }

    fun openManager(context: Context, manager: RootManagerInfo): Boolean {
        val pm = context.packageManager ?: return false
        val intent = runCatching { pm.getLaunchIntentForPackage(manager.packageName) }.getOrNull()
            ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
