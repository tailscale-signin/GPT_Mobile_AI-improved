package dev.chungjungsoo.gptmobile.data.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidProcessExitEvidenceTest {
    @Test fun exitHistoryComesFromAndroidAndLeavesOutDescriptions() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(JsonPrimitive("EMPTY"), androidProcessExitHistory(context)["availability"])
        shadowOf(context.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(
            ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder()
                .setPid(42).setProcessName(context.packageName).setReason(ApplicationExitInfo.REASON_LOW_MEMORY)
                .setTimestamp(1_798_565_000_000).setImportance(400).setRss(512_000).setPss(0).setDescription("private description").build()
        )
        val history = androidProcessExitHistory(context)
        val exit = history.getValue("exits").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("AVAILABLE"), history["availability"])
        assertEquals(JsonPrimitive("REASON_LOW_MEMORY"), exit["reason"])
        assertEquals(JsonPrimitive(1_798_565_000_000), exit["occurredAtMillis"])
        assertEquals(JsonPrimitive(512_000 * 1024L), exit["rssBytes"])
        assertEquals(JsonPrimitive(true), exit["mainProcess"])
        assertFalse("A size that Android did not measure is not zero", "pssBytes" in exit)
        assertFalse(history.toString().contains("private description"))
    }

    @Test fun userRequestedExitIsNotAnAppCrashEvenBesideAPlatformFinalizerException() {
        val exit = Json.parseToJsonElement(structuredDiagnosticLine("2026-11-08T14:08:08Z I/ProcessExit: reasonCode=10 · processId=42 · workerExitConfirmed=true", "android_exit_history")).jsonObject
        assertEquals(JsonPrimitive("REASON_USER_REQUESTED"), exit["osExitReasonName"])
        assertEquals(JsonPrimitive(false), exit["processCrashConfirmed"])
        assertEquals(JsonPrimitive(false), exit["countAsIssue"])
        val exception = classifyDiagnostic("E", "Android", "E/System (42): Uncaught exception thrown by finalizer")
        assertEquals("platform_finalizer_exception", exception.category)
        assertFalse(exception.actionable)
        assertFalse(exception.category == "fatal")
    }

    @Test fun actualCrashAndAnrReasonsRemainFailuresWhileSignalCauseStaysUnknown() {
        fun exit(reason: Int) = Json.parseToJsonElement(structuredDiagnosticLine("2026-11-08T14:08:08Z I/ProcessExit: reasonCode=$reason", "android_exit_history")).jsonObject
        assertEquals(JsonPrimitive(true), exit(ApplicationExitInfo.REASON_CRASH)["processCrashConfirmed"])
        assertEquals(JsonPrimitive(true), exit(ApplicationExitInfo.REASON_CRASH_NATIVE)["countAsIssue"])
        assertEquals(JsonPrimitive("historical_anr"), exit(ApplicationExitInfo.REASON_ANR)["category"])
        assertEquals(JsonNull, exit(ApplicationExitInfo.REASON_SIGNALED)["processCrashConfirmed"])
        assertEquals(JsonPrimitive(false), exit(ApplicationExitInfo.REASON_USER_STOPPED)["processCrashConfirmed"])
    }
}
