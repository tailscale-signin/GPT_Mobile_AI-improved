package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.rag.FactVaultSettings
import dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Request-local consent for connected evidence, including a revoke/regrant while queued. */
internal class ConnectedMemoryRecallConsent(
    private val generation: String,
    settings: FactVaultSettings,
    tools: List<ResolvedAgentTool>,
    private val readConsent: suspend () -> FactVaultSnapshot?,
    private val readGeneration: suspend () -> String?
) {
    private val selected = ConnectedMemoryRecall.select(tools, settings)
    private val settingsDigest = digest(settings)
    private val started = AtomicBoolean(false)
    val revision = hash(Json.encodeToString(listOf(generation, settingsDigest) + selected.map { "${it.connectionUid}:${it.realToolName}:${it.modelToolName}" }))

    init {
        require(selected.isNotEmpty() && selected.size <= 3) { "Connected recall requires selected search connections." }
    }

    suspend fun beginRecall() {
        check(isCurrent()) { STALE }
        started.set(true)
    }

    suspend fun isCurrent(): Boolean {
        if (readGeneration() != generation) return false
        val consent = readConsent() ?: return false
        if (!consent.enabled || digest(consent.settings) != settingsDigest) return false
        if (ConnectedMemoryRecall.select(selected, consent.settings).map { it.connectionUid } != selected.map { it.connectionUid }) return false
        for (tool in selected) if (tool.canReuseResult?.invoke() == false) return false
        // Reading canonical consent and connector permissions can suspend. Equal settings
        // after a revoke/regrant must not make an earlier evidence packet reusable.
        return readGeneration() == generation
    }

    suspend fun validatePrepared() {
        if (started.get()) check(isCurrent()) { STALE }
    }

    private companion object {
        const val STALE = "MEMORY_STALE: Connected memory consent or selection changed while queued. Prepare the request again."
        fun hash(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        fun digest(settings: FactVaultSettings) = hash(Json.encodeToString(settings.copy(externalMemoryConnections = settings.externalMemoryConnections.toSortedSet(), externalMemoryScopes = settings.externalMemoryScopes.toSortedMap())))
    }
}
