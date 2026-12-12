package dev.chungjungsoo.gptmobile.data.diagnostics

import java.util.concurrent.CopyOnWriteArrayList

object AppLogRecorder {
    val events = CopyOnWriteArrayList<String>()
    fun operationCaptureEpoch(): Long? = 1L
    fun recordCaptured(capture: Long, tag: String, message: String, level: String) {
        record(tag, message, level)
    }
    fun record(tag: String, message: String, level: String = "I") {
        events += "$tag $level $message"
    }
}
fun structuredDiagnosticEventMessage(event: String, fields: Map<String, Any?>) = "$event $fields"
