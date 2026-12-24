package com.ccmra.adblockpro.widget

import com.ccmra.adblockpro.data.CoreStatus
import com.ccmra.adblockpro.data.WidgetStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class AdBlockWidgetModelTest {

    private fun core(
        filtering: Boolean? = true,
        total: Long = 67_890L,
        blocked: Long = 12_345L,
    ) = CoreStatus(
        displayName = "AdBlockPro DNS",
        version = "0.1.0",
        rules = 15000,
        cacheEntries = 412,
        rssBytes = 12_000_000L,
        filteringEnabled = filtering,
        queriesTotal = total,
        queriesBlocked = blocked,
        avgDurationMs = 1.0,
    )

    private fun WidgetDisplayModel.allText() = listOf(statusText, countsText, actionLabel)

    @Test
    fun `active state shows protection and pauses takeover`() {
        val model = buildWidgetDisplayModel(WidgetStatus(takeover = true, core = core()))
        assertEquals("防护中", model.statusText)
        assertEquals("已拦 12,345 · 查询 67,890", model.countsText)
        assertEquals("暂停", model.actionLabel)
        assertEquals(WidgetActionKind.TOGGLE_TAKEOVER, model.actionKind)
        assertFalse(model.allText().any { it.contains("%") })
    }

    @Test
    fun `filtering paused shows state and opens app`() {
        val model = buildWidgetDisplayModel(
            WidgetStatus(takeover = true, core = core(filtering = false)),
        )
        assertEquals("过滤已暂停", model.statusText)
        assertEquals("打开", model.actionLabel)
        assertEquals(WidgetActionKind.OPEN_APP, model.actionKind)
    }

    @Test
    fun `vpn and proxy bypass states open app instead of forcing takeover`() {
        val expected = mapOf(
            "vpn" to "VPN 旁路",
            "netproxy_tun" to "NetProxy 旁路",
            "netproxy_ebpf" to "NetProxy 旁路",
            "unknown" to "代理未知",
            "resume_wait" to "等待恢复",
        )
        expected.forEach { (state, label) ->
            val model = buildWidgetDisplayModel(
                WidgetStatus(takeover = true, core = core(), vpnCompatState = state),
            )
            assertEquals(label, model.statusText)
            assertEquals("打开", model.actionLabel)
            assertEquals(WidgetActionKind.OPEN_APP, model.actionKind)
        }
    }

    @Test
    fun `bypass errors show matching state and open app`() {
        val vpnError = buildWidgetDisplayModel(
            WidgetStatus(takeover = true, core = core(), vpnCompatState = "error"),
        )
        assertEquals("旁路异常", vpnError.statusText)
        assertEquals(WidgetActionKind.OPEN_APP, vpnError.actionKind)

        val wifiError = buildWidgetDisplayModel(
            WidgetStatus(takeover = true, core = core(), wifiPause = "error"),
        )
        assertEquals("Wi-Fi 异常", wifiError.statusText)
        assertEquals(WidgetActionKind.OPEN_APP, wifiError.actionKind)
    }

    @Test
    fun `trusted wifi pause shows wifi state and opens app`() {
        val wifi = buildWidgetDisplayModel(
            WidgetStatus(takeover = true, core = core(), wifiPause = "wifi"),
        )
        assertEquals("Wi-Fi 暂停", wifi.statusText)
        assertEquals("打开", wifi.actionLabel)
        assertEquals(WidgetActionKind.OPEN_APP, wifi.actionKind)

        val resumeWait = buildWidgetDisplayModel(
            WidgetStatus(takeover = true, core = core(), wifiPause = "resume_wait"),
        )
        assertEquals("等待恢复", resumeWait.statusText)
        assertEquals(WidgetActionKind.OPEN_APP, resumeWait.actionKind)
    }

    @Test
    fun `watchdog trip shows fuse state and opens app`() {
        val model = buildWidgetDisplayModel(
            WidgetStatus(takeover = true, core = null, watchdogTripped = true),
        )
        assertEquals("核心已熔断", model.statusText)
        assertEquals("无法读取统计", model.countsText)
        assertEquals("打开", model.actionLabel)
        assertEquals(WidgetActionKind.OPEN_APP, model.actionKind)
    }

    @Test
    fun `takeover off shows paused and toggles takeover`() {
        val model = buildWidgetDisplayModel(WidgetStatus(takeover = false, core = core()))
        assertEquals("已暂停", model.statusText)
        assertEquals("已拦 12,345 · 查询 67,890", model.countsText)
        assertEquals("开启", model.actionLabel)
        assertEquals(WidgetActionKind.TOGGLE_TAKEOVER, model.actionKind)
    }

    @Test
    fun `unavailable states show unavailable and open app`() {
        val noCore = buildWidgetDisplayModel(WidgetStatus(takeover = null, core = null))
        assertEquals("不可用", noCore.statusText)
        assertEquals("无法读取统计", noCore.countsText)
        assertEquals("打开", noCore.actionLabel)
        assertEquals(WidgetActionKind.OPEN_APP, noCore.actionKind)

        val unknownTakeover = buildWidgetDisplayModel(WidgetStatus(takeover = null, core = core()))
        assertEquals("不可用", unknownTakeover.statusText)
        assertEquals("打开", unknownTakeover.actionLabel)
        assertEquals(WidgetActionKind.OPEN_APP, unknownTakeover.actionKind)
    }

    @Test
    fun `counts use thousands separators and never show percent`() {
        val model = buildWidgetDisplayModel(
            WidgetStatus(takeover = true, core = core(total = 1_234_567L, blocked = 98_765L)),
        )
        assertEquals("已拦 98,765 · 查询 1,234,567", model.countsText)
        assertFalse(model.allText().any { it.contains("%") })

        val zero = buildWidgetDisplayModel(
            WidgetStatus(takeover = true, core = core(total = 0L, blocked = 0L)),
        )
        assertEquals("已拦 0 · 查询 0", zero.countsText)
        assertFalse(zero.allText().any { it.contains("%") })
    }
}
