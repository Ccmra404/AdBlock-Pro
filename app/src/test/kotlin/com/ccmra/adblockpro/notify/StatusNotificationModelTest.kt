package com.ccmra.adblockpro.notify

import com.ccmra.adblockpro.data.CoreStatus
import com.ccmra.adblockpro.data.WidgetStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class StatusNotificationModelTest {

    private fun core(
        filtering: Boolean = true,
        total: Long = 6980L,
        blocked: Long = 1284L,
        cache: Int = 412,
    ) = CoreStatus(
        displayName = "AdBlockPro DNS",
        version = "0.1.0",
        rules = 15000,
        cacheEntries = cache,
        rssBytes = 12_000_000L,
        filteringEnabled = filtering,
        queriesTotal = total,
        queriesBlocked = blocked,
        avgDurationMs = 1.0,
    )

    @Test
    fun `maps all six notification states cleanly`() {
        val active = resolveNotificationModel(WidgetStatus(takeover = true, core = core()))
        assertEquals("防护中", active.subText)
        assertEquals("已拦截 1,284 次", active.title)
        assertEquals("总查询 6,980 · 缓存 412 条", active.text)
        assertEquals(listOf("暂停接管", "清理缓存"), active.actions.map { it.label })

        val empty = resolveNotificationModel(WidgetStatus(takeover = true, core = core(total = 0, blocked = 0)))
        assertEquals("防护已就绪 · 尚无拦截记录", empty.title)

        val filteringOff = resolveNotificationModel(WidgetStatus(takeover = true, core = core(filtering = false)))
        assertEquals("过滤已暂停", filteringOff.subText)
        assertEquals("DNS 正常解析 · 暂不拦截", filteringOff.title)
        assertEquals(listOf("打开控制台", "清理缓存"), filteringOff.actions.map { it.label })

        val vpnBypass = resolveNotificationModel(WidgetStatus(takeover = true, core = core(), vpnCompatState = "vpn"))
        assertEquals("VPN 旁路", vpnBypass.subText)
        assertEquals("已自动让出 DNS 接管", vpnBypass.title)

        val wifiBypass = resolveNotificationModel(WidgetStatus(takeover = true, core = core(), wifiPause = "wifi"))
        assertEquals("可信 Wi-Fi", wifiBypass.subText)

        val netproxyBypass = resolveNotificationModel(WidgetStatus(takeover = true, core = core(), vpnCompatState = "netproxy_tun"))
        assertEquals("NetProxy 旁路", netproxyBypass.subText)

        val unknownProxy = resolveNotificationModel(WidgetStatus(takeover = true, core = core(), vpnCompatState = "unknown"))
        assertEquals("代理未知", unknownProxy.subText)

        val resumeWait = resolveNotificationModel(WidgetStatus(takeover = true, core = core(), wifiPause = "resume_wait"))
        assertEquals("等待恢复", resumeWait.subText)

        val vpnError = resolveNotificationModel(WidgetStatus(takeover = true, core = core(), vpnCompatState = "error"))
        assertEquals("旁路异常", vpnError.subText)
        assertEquals(listOf("打开检查"), vpnError.actions.map { it.label })

        val wifiError = resolveNotificationModel(WidgetStatus(takeover = true, core = core(), wifiPause = "error"))
        assertEquals("Wi-Fi 异常", wifiError.subText)
        assertEquals(listOf("打开检查"), wifiError.actions.map { it.label })

        val takeoverUnknown = resolveNotificationModel(WidgetStatus(takeover = null, core = core()))
        assertEquals("接管未知", takeoverUnknown.subText)
        assertEquals(listOf("打开检查"), takeoverUnknown.actions.map { it.label })

        val takeoverOff = resolveNotificationModel(WidgetStatus(takeover = false, core = core()))
        assertEquals("接管已关", takeoverOff.subText)
        assertEquals(listOf("恢复接管", "清理缓存"), takeoverOff.actions.map { it.label })

        val fused = resolveNotificationModel(WidgetStatus(takeover = true, core = null, watchdogTripped = true))
        assertEquals("已熔断", fused.subText)
        assertEquals("核心异常，已自动恢复直连", fused.title)
        assertEquals(listOf("查看原因"), fused.actions.map { it.label })

        val stopped = resolveNotificationModel(WidgetStatus(takeover = null, core = null))
        assertEquals("未运行", stopped.subText)
        assertEquals("DNS 防护暂不可用", stopped.title)
        assertEquals(listOf("打开检查"), stopped.actions.map { it.label })
    }
}
