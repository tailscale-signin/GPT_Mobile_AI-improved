package dev.chungjungsoo.gptmobile.presentation.ui.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticRecordingWarningTest {
    @Test fun inactiveRecordingPromptsForConsentWithoutSuggestingAPrivacyOverride() {
        assertNull(diagnosticRecordingWarning(recording = true, privateSession = false))
        assertTrue(requireNotNull(diagnosticRecordingWarning(false, false)).contains("Track app logs"))
        for (enabled in listOf(true, false)) {
            val warning = requireNotNull(diagnosticRecordingWarning(enabled, true))
            assertTrue(warning.contains("paused"))
            assertFalse(warning.contains("enable"))
        }
    }

    @Test fun readableOlderLinesCannotHideDisabledRecordingOrDrops() {
        val manifest = Json.parseToJsonElement(
            """{"exportPreflight":{"criticalLogs":{"state":"READABLE","counts":{"trackingEnabledAtCapture":false,"inspectedRecords":3,"readableRecords":3,"criticalDropsAtCapture":12}}}}"""
        ).jsonObject
        val summary = diagnosticExportSummary(manifest)
        assertTrue(summary.contains("3 readable lines"))
        assertTrue(summary.contains("recording off at capture"))
        assertTrue(summary.contains("12 critical events dropped"))
    }
}
