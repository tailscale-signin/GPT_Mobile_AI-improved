package dev.chungjungsoo.gptmobile.data.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeRuntimeDiagnosticClassificationTest {
    @Test fun sherpaVersionMetadataDoesNotCreateARecognitionFailure() {
        val record = "eventId=metadata-1 · monoNs=42 · W/sherpa-onnx(123): version: 3"
        val result = classifyDiagnostic("W", "Android", record)
        assertEquals("native_voice_configuration", result.category)
        assertFalse(result.actionable)
        assertEquals("info", result.severity)
    }

    @Test fun sherpaVersionFailuresAndRedactedOpaqueMessagesRemainVisible() {
        for (record in listOf("version: 3 unsupported", "version: 3\nfailed to load", "[\"private-path\"]")) {
            assertTrue(record, classifyDiagnostic("W", "Android", "W/sherpa-onnx(123): $record").actionable)
        }
        assertTrue(classifyDiagnostic("E", "Android", "E/sherpa-onnx(123): version: 3").actionable)
        assertTrue(classifyDiagnostic("W", "Android", "W/OtherNative(123): version: 3").actionable)
    }

    @Test fun optionalFastRpcLoggingRecordsRemainEvidenceWithoutCountingAnInferenceFailure() {
        for (record in listOf(
            "vendor/qcom/proprietary/adsprpc/src/log_config.c:380:file_watcher_thread: Couldn't find file dev.melo.gptmobile.improved.farf, errno (No such file or directory) at ;/vendor/lib/rfsa/adsp;",
            "vendor/qcom/proprietary/adsprpc/src/log_config.c:394:Warning: file_watcher_thread received exit for domain 3, file dev.melo.gptmobile.improved.farf"
        )) {
            val result = classifyDiagnostic("W", "Android", "W/dev.melo.gptmobile.improved(123): $record")
            assertEquals("native_optional_logging", result.category)
            assertFalse(result.actionable)
            assertEquals("native_execution_outcome_remains_separate", result.recovery)
        }
    }

    @Test fun notificationCleanupRequiresRetirementEvidenceAndIsNotSilentlyResolved() {
        for (record in listOf(
            "vendor/qcom/proprietary/adsprpc/src/fastrpc_notif.c:56:Error 0xc: notif_fastrpc_thread FastRPC notification worker thread exited for domain 3 (errno Success), notif_domain_deinit started 0",
            "vendor/qcom/proprietary/adsprpc/src/fastrpc_apps_user.c:2435: Error 0xffffffff: fastrpc_exit_notif_thread failed for domain 3 (errno: Invalid request code), ignore if ioctl not supported, try pthread kill "
        )) {
            val result = classifyDiagnostic("E", "Android", "E/dev.melo.gptmobile.improved(123): $record")
            assertEquals("native_driver_cleanup", result.category)
            assertTrue(result.actionable)
            assertEquals("warning", result.severity)
            assertEquals("confirm_same_operation_native_retirement_before_attributing_execution_failure", result.recovery)
        }
    }

    @Test fun runtimeFailuresAndFatalEventsCannotBorrowAnOptionalLoggingExemption() {
        for (record in listOf(
            "vendor/qcom/proprietary/adsprpc/src/log_config.c:608:Error : Unable to add watcher for folder /vendor/lib/rfsa/adsp : errno is Permission denied",
            "vendor/qcom/proprietary/adsprpc/src/fastrpc_apps_user.c:3844: Error 0xd: open_shell failed for domain 3 (errno Permission denied)",
            "vendor/qcom/proprietary/adsprpc/src/fastrpc_notif.c:56:Error 0xc: notif_fastrpc_thread FastRPC notification worker thread exited for domain 3 (errno Permission denied), notif_domain_deinit started 0"
        )) {
            val result = classifyDiagnostic("E", "Android", "E/dev.melo.gptmobile.improved(123): $record")
            assertTrue(result.actionable)
            assertEquals("error", result.severity)
        }
        val metadata = "W/sherpa-onnx(123): version: 3"
        assertEquals("critical", classifyDiagnostic("F", "Android", metadata).severity)
        assertEquals("critical", classifyDiagnostic("E", "AppCrash", metadata).severity)
        assertEquals("critical", classifyDiagnostic("E", "Android", "$metadata\nFATAL EXCEPTION: main").severity)
    }
}
