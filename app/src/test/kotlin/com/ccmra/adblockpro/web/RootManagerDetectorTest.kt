package com.ccmra.adblockpro.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RootManagerDetectorTest {

    @Test
    fun `returns null when no known manager is launchable`() {
        assertNull(RootManagerDetector.detect { false })
    }

    @Test
    fun `follows documented priority order when multiple managers exist`() {
        val installed = setOf(
            "com.topjohnwu.magisk",
            "me.bmax.apatch",
            "com.sukisu.ultra",
            "com.rifsxd.ksunext",
            "me.weishu.kernelsu",
        )
        assertEquals(
            RootManagerInfo("KernelSU", "me.weishu.kernelsu"),
            RootManagerDetector.detect { it in installed },
        )

        val withoutKsu = installed - "me.weishu.kernelsu"
        assertEquals(
            RootManagerInfo("KernelSU Next", "com.rifsxd.ksunext"),
            RootManagerDetector.detect { it in withoutKsu },
        )

        val withoutKsuNext = withoutKsu - "com.rifsxd.ksunext"
        assertEquals(
            RootManagerInfo("SukiSU Ultra", "com.sukisu.ultra"),
            RootManagerDetector.detect { it in withoutKsuNext },
        )

        val withoutSukisu = withoutKsuNext - "com.sukisu.ultra"
        assertEquals(
            RootManagerInfo("APatch", "me.bmax.apatch"),
            RootManagerDetector.detect { it in withoutSukisu },
        )

        val onlyMagisk = setOf("com.topjohnwu.magisk")
        assertEquals(
            RootManagerInfo("Magisk", "com.topjohnwu.magisk"),
            RootManagerDetector.detect { it in onlyMagisk },
        )
    }

    @Test
    fun `ignores unknown or hidden randomized manager packages`() {
        val randomized = setOf("com.random.hidden.mgr", "io.other.app")
        assertNull(RootManagerDetector.detect { it in randomized })
    }

    @Test
    fun `known managers list keeps exact package names and order`() {
        assertEquals(
            listOf(
                "me.weishu.kernelsu",
                "com.rifsxd.ksunext",
                "com.sukisu.ultra",
                "me.bmax.apatch",
                "com.topjohnwu.magisk",
            ),
            RootManagerDetector.KNOWN_MANAGERS.map { it.packageName },
        )
    }
}
