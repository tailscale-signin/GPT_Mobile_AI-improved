package dev.chungjungsoo.gptmobile.data.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The operating system's exit reason is evidence about this exit, not a nearby logged exception. */
internal data class AndroidProcessExitEvidence(val name: String, val cause: String, val crashConfirmed: Boolean?)

internal fun androidProcessExitEvidence(reason: Int): AndroidProcessExitEvidence = when (reason) {
    ApplicationExitInfo.REASON_USER_REQUESTED -> AndroidProcessExitEvidence("REASON_USER_REQUESTED", "USER_REQUESTED", false)
    ApplicationExitInfo.REASON_USER_STOPPED -> AndroidProcessExitEvidence("REASON_USER_STOPPED", "USER_STOPPED", false)
    ApplicationExitInfo.REASON_EXIT_SELF -> AndroidProcessExitEvidence("REASON_EXIT_SELF", "PROCESS_EXIT_SELF", false)
    ApplicationExitInfo.REASON_CRASH -> AndroidProcessExitEvidence("REASON_CRASH", "OS_REPORTED_JAVA_CRASH", true)
    ApplicationExitInfo.REASON_CRASH_NATIVE -> AndroidProcessExitEvidence("REASON_CRASH_NATIVE", "OS_REPORTED_NATIVE_CRASH", true)
    ApplicationExitInfo.REASON_ANR -> AndroidProcessExitEvidence("REASON_ANR", "OS_REPORTED_ANR", false)
    ApplicationExitInfo.REASON_LOW_MEMORY -> AndroidProcessExitEvidence("REASON_LOW_MEMORY", "OS_LOW_MEMORY", false)
    ApplicationExitInfo.REASON_SIGNALED -> AndroidProcessExitEvidence("REASON_SIGNALED", "UNKNOWN_CAUSE", null)
    ApplicationExitInfo.REASON_PERMISSION_CHANGE -> AndroidProcessExitEvidence("REASON_PERMISSION_CHANGE", "PERMISSION_CHANGE", false)
    ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> AndroidProcessExitEvidence("REASON_INITIALIZATION_FAILURE", "INITIALIZATION_FAILURE", null)
    ApplicationExitInfo.REASON_DEPENDENCY_DIED -> AndroidProcessExitEvidence("REASON_DEPENDENCY_DIED", "DEPENDENCY_EXIT", null)
    ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> AndroidProcessExitEvidence("REASON_EXCESSIVE_RESOURCE_USAGE", "EXCESSIVE_RESOURCE_USAGE", false)
    ApplicationExitInfo.REASON_OTHER -> AndroidProcessExitEvidence("REASON_OTHER", "OS_REASON_CODE", null)
    else -> AndroidProcessExitEvidence("REASON_UNKNOWN", "UNKNOWN_CAUSE", null)
}

/**
 * Why earlier processes of this app ended, straight from Android. The system keeps this list itself, so it is
 * available even when app logging was off at the time. Descriptions and traces stay out of the record.
 */
internal fun androidProcessExitHistory(context: Context): JsonObject = buildJsonObject {
    put("kind", "android_process_exits")
    val exits = try {
        context.getSystemService(ActivityManager::class.java)?.getHistoricalProcessExitReasons(context.packageName, 0, MAX_EXITS)
    } catch (_: Exception) {
        null
    }
    put(
        "availability",
        when {
            exits == null -> "UNAVAILABLE"
            exits.isEmpty() -> "EMPTY"
            else -> "AVAILABLE"
        }
    )
    put("scope", "Recent process ends as recorded by Android, newest first. A low-memory kill in the background is normal. Compare times with the affected run before drawing a conclusion.")
    put(
        "exits",
        JsonArray(
            exits.orEmpty().map { exit ->
                buildJsonObject {
                    val evidence = androidProcessExitEvidence(exit.reason)
                    put("reason", evidence.name)
                    put("cause", evidence.cause)
                    put("occurredAtMillis", exit.timestamp)
                    put("process", exit.pid)
                    put("mainProcess", exit.processName == context.packageName)
                    put("status", exit.status)
                    put("importance", exit.importance)
                    // Android reports kilobytes, and zero when it did not measure.
                    if (exit.pss > 0) put("pssBytes", exit.pss * 1024L)
                    if (exit.rss > 0) put("rssBytes", exit.rss * 1024L)
                }
            }
        )
    )
}

private const val MAX_EXITS = 8
