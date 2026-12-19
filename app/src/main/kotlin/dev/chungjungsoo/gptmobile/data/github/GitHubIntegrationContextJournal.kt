package dev.chungjungsoo.gptmobile.data.github

import java.security.MessageDigest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** An immutable task-owned context survives receipt paging and process restart. */
internal class GitHubIntegrationContextJournal(
    private val binding: String,
    private val repository: String,
    private val load: suspend (String) -> JsonObject?,
    private val save: suspend (String, JsonObject) -> Unit,
    private val exists: suspend (String) -> Boolean = { false }
) {
    private val key = "integration_context_" + MessageDigest.getInstance("SHA-256").digest(binding.toByteArray()).joinToString("") { "%02x".format(it) }.take(24)
    private val mutex = Mutex()
    private var context: JsonObject? = null

    suspend fun restore() = mutex.withLock { restoreLocked() }

    private suspend fun restoreLocked() {
        if (context != null) return
        val saved = load(key)
        check(saved != null || !exists(key)) { "Retained immutable integration context is unreadable" }
        if (saved == null) return
        check(GitHubIntegrationRunContext.valid(saved) && saved["binding"] == JsonPrimitive(binding) && saved["repository"] == JsonPrimitive(repository)) {
            "Immutable integration context is unavailable or changed"
        }
        context = saved
    }

    suspend fun contextualize(receipt: JsonObject, apiVersion: String, contract: JsonObject?): JsonObject = mutex.withLock {
        restoreLocked()
        check(receipt["binding"] == JsonPrimitive(binding)) { "Evidence task binding changed" }
        if (context == null && receipt["repository"] == JsonPrimitive(repository) && receipt["repository_role"] != JsonPrimitive("READ_SOURCE")) {
            GitHubIntegrationRunContext.capture(receipt, apiVersion, contract)?.let { captured ->
                // A failed persistence operation cannot become qualifying in-memory context.
                save(key, captured)
                context = captured
            }
        }
        context?.let { JsonObject(receipt + ("execution_context" to it)) } ?: receipt
    }
}
