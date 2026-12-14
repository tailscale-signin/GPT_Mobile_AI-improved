package dev.chungjungsoo.gptmobile.data.research

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** Derived model replies remain scoped to one accepted root; reuse never proves grounding. */
internal class ResearchSemanticStageCache(private val now: () -> Long = System::currentTimeMillis) {
    companion object {
        val shared = ResearchSemanticStageCache()
        private const val MAX_ROOTS = 16
        private const val MAX_ENTRIES_PER_ROOT = 32
        private const val MAX_BYTES_PER_ROOT = 2 * 1024 * 1024
        private const val MAX_TOTAL_BYTES = 8 * 1024 * 1024
    }

    private data class Entry(val reply: ResearchModelReply, val expiresAt: Long, val bytes: Int)
    private class Root {
        val entries = linkedMapOf<String, Entry>()
        val running = mutableMapOf<String, CompletableDeferred<ResearchModelReply>>()
    }
    private val roots = linkedMapOf<String, Root>()
    private val lock = Any()

    /** Removes reuse authority without cancelling an already transmitted provider call. */
    fun clear(rootWorkId: String) {
        synchronized(lock) {
            roots.remove(rootWorkId)?.let { root ->
                root.entries.clear()
                root.running.values.forEach { it.completeExceptionally(CancellationException("RESEARCH_CACHE_INVALIDATED")) }
                root.running.clear()
            }
        }
    }

    internal fun retainedEntries(rootWorkId: String): Int = synchronized(lock) {
        expire()
        roots[rootWorkId]?.entries?.size ?: 0
    }

    suspend fun execute(
        rootWorkId: String,
        policy: ResearchIntelligencePolicy,
        envelope: CompiledResearchEnvelope,
        role: ResearchModelRole,
        modelKey: String,
        admission: suspend () -> Unit,
        produce: suspend () -> ResearchModelReply
    ): ResearchModelReply {
        admission()
        if (!policy.enabled || !policy.caching || envelope.stage == ResearchModelStage.REPORT || now() >= policy.deadlineAtMillis) return produce()
        val key = researchHash("${policy.digest()}|${envelope.digest}|${role.name}|$modelKey")
        val root: Root?
        val flight: CompletableDeferred<ResearchModelReply>?
        val hit: ResearchModelReply?
        val producer: Boolean
        synchronized(lock) {
            expire()
            root = roots[rootWorkId] ?: if (roots.size < MAX_ROOTS) Root().also { roots[rootWorkId] = it } else null
            hit = root?.entries?.get(key)?.reply
            val existing = root?.running?.get(key)
            producer = root != null && hit == null && existing == null && root.running.size < MAX_ENTRIES_PER_ROOT
            flight = existing ?: if (producer) CompletableDeferred<ResearchModelReply>().also { requireNotNull(root).running[key] = it } else null
            trim()
        }
        if (hit != null) {
            admission()
            return hit.copy(independent = false, cacheHit = true)
        }
        if (root == null || flight == null) return produce()
        if (!producer) {
            val reply = flight.await()
            admission()
            return reply.copy(independent = false, cacheHit = reusable(envelope.stage, reply))
        }
        try {
            val reply = produce().let { it.copy(producedAtMillis = it.producedAtMillis ?: now(), independent = false, cacheHit = false) }
            admission()
            synchronized(lock) {
                if (roots[rootWorkId] === root && now() < policy.deadlineAtMillis && reusable(envelope.stage, reply)) {
                    val bytes = reply.text.toByteArray(Charsets.UTF_8).size + 512
                    if (bytes <= MAX_BYTES_PER_ROOT) root.entries[key] = Entry(reply, policy.deadlineAtMillis, bytes)
                    trim()
                }
                root.running.remove(key)
                flight.complete(reply)
            }
            return reply
        } catch (failure: Throwable) {
            synchronized(lock) {
                root.running.remove(key)
                flight.completeExceptionally(failure)
            }
            throw failure
        }
    }

    private fun expire() {
        val time = now()
        roots.values.forEach { root -> root.entries.entries.removeAll { it.value.expiresAt <= time } }
        roots.entries.removeAll { it.value.entries.isEmpty() && it.value.running.isEmpty() }
    }

    private fun trim() {
        roots.values.forEach { root ->
            while (root.entries.size > MAX_ENTRIES_PER_ROOT || root.entries.values.sumOf { it.bytes } > MAX_BYTES_PER_ROOT) root.entries.remove(root.entries.keys.first())
        }
        while (roots.size > MAX_ROOTS || roots.values.sumOf { root -> root.entries.values.sumOf { it.bytes } } > MAX_TOTAL_BYTES) {
            val removable = roots.entries.firstOrNull { it.value.running.isEmpty() } ?: break
            roots.remove(removable.key)
        }
    }

    private fun reusable(stage: ResearchModelStage, reply: ResearchModelReply): Boolean {
        if (!reply.transportComplete || reply.transportFailure != null || reply.outputLimitReached || reply.invocationId.isNullOrBlank()) return false
        val text = reply.text.trim().let { value ->
            if (value.startsWith("```json\n") && value.endsWith("```")) value.removePrefix("```json\n").removeSuffix("```").trim() else value
        }
        val parsed = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return false
        if (!ResearchModelCoordinator.valid(stage, parsed)) return false
        if (stage != ResearchModelStage.EXTRACT) return true
        if (parsed.keys.any { it !in setOf("claims", "packetComplete") }) return false
        val complete = parsed["packetComplete"] as? JsonPrimitive ?: return false
        if (complete.isString || complete.booleanOrNull != true) return false
        return (parsed["claims"] as? JsonArray)?.all { row ->
            row is JsonObject &&
                listOf("sourceId", "questionId", "text", "quote").all { key ->
                    (row[key] as? JsonPrimitive)?.let { it.isString && it.content.isNotBlank() } == true
                }
        } == true
    }
}
