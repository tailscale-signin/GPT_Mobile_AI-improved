package dev.chungjungsoo.gptmobile.data.network

import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** An exact saved read boundary. It grants neither provider replay nor a new task budget. */
@Serializable
data class GitHubTransportCheckpoint(val binding: String, val digest: String, val taskDeadlineMillis: Long? = null) {
    init {
        require(binding.matches(Regex("[a-f0-9]{64}")) && digest.matches(Regex("[a-f0-9]{64}")))
        require(taskDeadlineMillis == null || taskDeadlineMillis > 0)
    }

    val key: String get() = "github-transport:$binding"

    internal fun matches(checkpoint: JsonObject): Boolean =
        checkpoint["schema"] == JsonPrimitive(SCHEMA) &&
            checkpoint["binding"] == JsonPrimitive(binding) &&
            checkpoint["state"] == JsonPrimitive("WAITING_TOOL_TRANSPORT") &&
            checkpoint["resume_allowed"] == JsonPrimitive(true) &&
            checkpoint["request_replay_allowed"] == JsonPrimitive(false) &&
            checkpoint["requires_reconciliation"] == JsonPrimitive(false) &&
            (if (taskDeadlineMillis == null) "task_deadline_at_ms" !in checkpoint else checkpoint["task_deadline_at_ms"] == JsonPrimitive(taskDeadlineMillis)) &&
            MessageDigest.getInstance("SHA-256").digest(checkpoint.toString().toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) } == digest

    fun expired(nowMillis: Long): Boolean = taskDeadlineMillis?.let { nowMillis >= it } == true

    companion object {
        const val SCHEMA = "github.transport-wait.v1"
    }
}
