package com.ccmra.adblockpro.ui.screens

import com.ccmra.adblockpro.R
import com.ccmra.adblockpro.web.StartupFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupGuideSpecTest {

    @Test
    fun `waiting stage marks root loading with no bottom action buttons`() {
        val spec = buildStartupGuideSpec(StartupGuideStage.WaitingForRoot)

        assertEquals(StartupTone.ACCENT, spec.tone)
        assertTrue(spec.pulsing)
        assertEquals(
            listOf(
                StepNodeStatus.LOADING to true,
                StepNodeStatus.IDLE to false,
                StepNodeStatus.IDLE to false,
            ),
            spec.nodes.map { it.status to it.active },
        )
        assertTrue(spec.showManagerQuickRow)
        assertFalse(spec.showMissingManagerFallbackRow)
        assertEquals(2, spec.steps.size)
        assertNull(spec.primaryActionRes)
        assertNull(spec.secondaryDocsActionRes)
        assertNotNull(spec.helpLabelRes)
    }

    @Test
    fun `root denied fails step one with fallback manager row and single primary button`() {
        val spec = buildStartupGuideSpec(StartupGuideStage.Failed(StartupFailure.ROOT_DENIED))

        assertEquals(StartupTone.RED, spec.tone)
        assertEquals(
            listOf(
                StepNodeStatus.FAIL to true,
                StepNodeStatus.IDLE to false,
                StepNodeStatus.IDLE to false,
            ),
            spec.nodes.map { it.status to it.active },
        )
        assertTrue(spec.showManagerQuickRow)
        assertTrue(spec.showMissingManagerFallbackRow)
        assertEquals(2, spec.steps.size)
        assertEquals(R.string.startup_root_denied_action, spec.primaryActionRes)
        assertNull(spec.secondaryDocsActionRes)
        assertEquals(4, spec.sheetItems.size)
    }

    @Test
    fun `root timeout warns step one with re-request action and no secondary button`() {
        val spec = buildStartupGuideSpec(StartupGuideStage.Failed(StartupFailure.ROOT_TIMEOUT))

        assertEquals(StartupTone.AMBER, spec.tone)
        assertEquals(
            listOf(
                StepNodeStatus.WARN to true,
                StepNodeStatus.IDLE to false,
                StepNodeStatus.IDLE to false,
            ),
            spec.nodes.map { it.status to it.active },
        )
        assertTrue(spec.showManagerQuickRow)
        assertFalse(spec.showMissingManagerFallbackRow)
        assertEquals(2, spec.steps.size)
        assertEquals(R.string.startup_root_timeout_action, spec.primaryActionRes)
        assertNull(spec.secondaryDocsActionRes)
        assertEquals(3, spec.sheetItems.size)
    }

    @Test
    fun `module unavailable passes root fails module and shows official docs button`() {
        val spec = buildStartupGuideSpec(StartupGuideStage.Failed(StartupFailure.MODULE_UNAVAILABLE))

        assertEquals(StartupTone.AMBER, spec.tone)
        assertEquals(
            listOf(
                StepNodeStatus.OK to false,
                StepNodeStatus.FAIL to true,
                StepNodeStatus.IDLE to false,
            ),
            spec.nodes.map { it.status to it.active },
        )
        assertTrue(spec.showManagerQuickRow)
        assertEquals(R.string.startup_quick_open_manager_module, spec.managerRowTitleRes)
        assertEquals(2, spec.steps.size)
        assertEquals(R.string.startup_module_unavailable_action, spec.primaryActionRes)
        assertEquals(R.string.startup_module_unavailable_docs_action, spec.secondaryDocsActionRes)
        assertTrue(spec.sheetItems.any { it.titleRes == R.string.startup_sheet_curl_legacy_title })
    }

    @Test
    fun `module pending reboot passes root warns module and hides docs button`() {
        val spec = buildStartupGuideSpec(StartupGuideStage.Failed(StartupFailure.MODULE_PENDING_REBOOT))

        assertEquals(StartupTone.AMBER, spec.tone)
        assertTrue(spec.pulsing)
        assertEquals(
            listOf(
                StepNodeStatus.OK to false,
                StepNodeStatus.WARN to true,
                StepNodeStatus.IDLE to false,
            ),
            spec.nodes.map { it.status to it.active },
        )
        assertTrue(spec.showManagerQuickRow)
        assertEquals(2, spec.steps.size)
        assertEquals(R.string.startup_module_pending_reboot_action, spec.primaryActionRes)
        assertNull(spec.secondaryDocsActionRes)
        assertEquals(2, spec.sheetItems.size)
    }

    @Test
    fun `asset load failed passes root and module hides manager row and shows docs button`() {
        val spec = buildStartupGuideSpec(StartupGuideStage.Failed(StartupFailure.ASSET_LOAD_FAILED))

        assertEquals(StartupTone.RED, spec.tone)
        assertEquals(
            listOf(
                StepNodeStatus.OK to false,
                StepNodeStatus.OK to false,
                StepNodeStatus.FAIL to true,
            ),
            spec.nodes.map { it.status to it.active },
        )
        assertFalse(spec.showManagerQuickRow)
        assertFalse(spec.showMissingManagerFallbackRow)
        assertEquals(2, spec.steps.size)
        assertNull(spec.helpLabelRes)
        assertTrue(spec.sheetItems.isEmpty())
        assertEquals(R.string.startup_asset_load_failed_action, spec.primaryActionRes)
        assertEquals(R.string.startup_asset_load_failed_docs_action, spec.secondaryDocsActionRes)
    }

    @Test
    fun `every startup stage defines exactly three stepper nodes and two guide steps`() {
        val stages = listOf(StartupGuideStage.WaitingForRoot) +
            StartupFailure.entries.map { StartupGuideStage.Failed(it) }

        stages.forEach { stage ->
            val spec = buildStartupGuideSpec(stage)
            assertEquals("node count for $stage", 3, spec.nodes.size)
            assertEquals("step count for $stage", 2, spec.steps.size)
        }
    }
}
