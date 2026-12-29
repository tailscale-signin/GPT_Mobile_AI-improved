package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExecutionOwner
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.OwnedAgentTool
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** App-assisted acquisition can use another lead if a peer's page forbids reuse. */
internal class PreferAlternatePage : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PreferAlternatePage>
}

/**
 * Shares identical read-only tool executions across concurrent AI runs handling
 * the same user turn. Results are cached only briefly so multi-chat peers can
 * reuse fresh data without turning the broker into a long-lived response cache.
 */
class SharedToolCallBroker(
    private val ttlMillis: Long = DEFAULT_TTL_MILLIS,
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    private val maxResultBytes: Long = 1L * 1024 * 1024,
    private val maxRetainedBytes: Long = 8L * 1024 * 1024,
    private val wallMillis: () -> Long = System::currentTimeMillis
) : dev.chungjungsoo.gptmobile.data.diagnostics.IntelligenceMemoryOwner {
    private data class Key(
        val scopeId: String,
        val toolIdentity: String,
        val canonicalArguments: String,
        val inFlightOnly: Boolean
    )

    private data class Entry(
        val result: Deferred<AgentToolResult>,
        var subscribers: Int = 0,
        val retentionEpoch: Long,
        var completedAtMillis: Long? = null,
        var retainedBytes: Long? = null
    )

    // All map/accounting changes are short and under this lock. Payload traversal and
    // producer cancellation never hold it. Active subscribers are never evicted.
    private val entries = hashMapOf<Key, Entry>()
    private val idle = linkedMapOf<Key, Entry>()
    private var retainedBytes = 0L
    private var retentionEpoch = 0L

    init {
        require(ttlMillis >= 0 && maxResultBytes >= 0 && maxRetainedBytes >= 0)
        SharedToolMemoryPressure.register(this)
        dev.chungjungsoo.gptmobile.data.diagnostics.IntelligenceMemoryPressure.register(this)
    }

    internal data class Retention(val entries: Int, val bytes: Long, val activeEntries: Int)

    internal fun retention(): Retention = synchronized(entries) {
        purgeExpired(nowMillis())
        Retention(idle.size, retainedBytes, entries.size - idle.size)
    }

    /** Drop only idle cache references. In-flight results still reach every subscriber. */
    fun trimMemory() = synchronized(entries) {
        retentionEpoch++
        idle.keys.forEach(entries::remove)
        idle.clear()
        retainedBytes = 0L
    }

    override fun releaseOptionalMemory(): Long = synchronized(entries) {
        val weight = retainedBytes
        trimMemory()
        weight
    }

    fun wrap(
        scopeId: String?,
        toolIdentity: String,
        shareableReadOnly: Boolean,
        tool: AgentTool,
        canReuseResult: (suspend () -> Boolean)? = null
    ): AgentTool {
        if (scopeId.isNullOrBlank() || !shareableReadOnly) return tool
        return wrapScoped({ scopeId }, toolIdentity, tool, canReuseResult = canReuseResult)
    }

    internal fun wrapScoped(
        scope: suspend () -> String,
        toolIdentity: String,
        tool: AgentTool,
        freshness: suspend (JsonObject) -> Long = { Long.MAX_VALUE },
        canReuseResult: (suspend () -> Boolean)?
    ): AgentTool {
        return object : OwnedAgentTool {
            init {
                dev.chungjungsoo.gptmobile.data.agent.LocalToolTransport.inherit(this, tool)
            }

            override val definition = tool.definition
            override val searchValidationOwner get() = tool.searchValidationOwner
            override val managesExecutionBudget = tool.managesExecutionBudget
            override val coordinatesChildWork = tool.coordinatesChildWork
            override val executionOwner = (tool as? OwnedAgentTool)?.executionOwner ?: AgentToolExecutionOwner.CLIENT

            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                if (canReuseResult != null && !canReuseResult()) throw SecurityException("Tool permission changed")
                if (arguments.keys.any { it in setOf("fresh", "no_cache", "verify_live", "view_cursor", "view_query") } ||
                    GitHubOperationTool.operationName(definition.name) != null &&
                    !GitHubOperationTool.immutableRead(definition.name, arguments) ||
                    currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.permissions.PersonalDataContext]?.snapshot()?.isNotEmpty() == true
                ) {
                    return tool.execute(callId, arguments)
                }
                val lifetime = freshness(arguments)
                if (lifetime <= 0L) return tool.execute(callId, arguments)
                val result = executeShared(
                    scopeId = scope(),
                    toolIdentity = toolIdentity,
                    callId = callId,
                    arguments = arguments,
                    inFlightOnly = lifetime < ttlMillis
                ) {
                    tool.execute(callId, arguments)
                }
                if (canReuseResult != null && !canReuseResult()) throw SecurityException("Tool permission changed")
                if (!result.sharedResult || pageReusable(toolIdentity, result)) return result
                // A private or uncacheable body cannot be delivered to a follower.
                // When discovery has more leads, prefer one to an immediate duplicate
                // download. A direct request for this exact URL retains its own read.
                if (!successfulPublicResult(result) ||
                    toolIdentity.startsWith("builtin:read_url") &&
                    currentCoroutineContext()[PreferAlternatePage] != null
                ) {
                    return AgentToolResult(
                        callId,
                        ToolResultContent.Text("The shared result is unavailable. No additional request was sent."),
                        true,
                        sharedResult = true,
                        errorCode = "SHARED_READ_UNAVAILABLE",
                        dispatched = false
                    )
                }
                // A response may forbid reuse even if its URL matched an in-flight read.
                val fresh = tool.execute(callId, arguments)
                if (canReuseResult != null && !canReuseResult()) throw SecurityException("Tool permission changed")
                return fresh
            }
        }
    }

    internal suspend fun executeShared(
        scopeId: String,
        toolIdentity: String,
        callId: String,
        arguments: JsonObject,
        inFlightOnly: Boolean = false,
        execute: suspend () -> AgentToolResult
    ): AgentToolResult {
        val key = Key(scopeId, toolIdentity, canonicalJson(arguments), inFlightOnly)

        val context = currentCoroutineContext()
        var shared = false
        val entry = synchronized(entries) {
            val now = nowMillis()
            purgeExpired(now)
            // A completed producer can still have a subscriber waiting to resume.
            // Keep that subscriber's result, but do not reuse it past its freshness limit.
            val existing = entries[key]?.takeUnless { it.isExpired(now) }
            val selected = if (existing != null) {
                shared = true
                removeIdle(key)
                existing
            } else {
                // The physical read belongs to all subscribers, never to the first waiter.
                // Every caller enters through its own admitted tool/authority wrapper.
                lateinit var created: Entry
                val producer = CoroutineScope(context.minusKey(Job)).async(start = CoroutineStart.LAZY) {
                    try {
                        val result = execute().copy(statisticsProducerId = context[dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolStatisticsContext]?.invocationId)
                        val bytes = if (inFlightOnly || !pageReusable(toolIdentity, result)) {
                            null
                        } else {
                            SharedToolRetention.bytes(
                                result,
                                listOf(key.scopeId, key.toolIdentity, key.canonicalArguments),
                                minOf(maxResultBytes, maxRetainedBytes)
                            )
                        }
                        synchronized(entries) {
                            created.completedAtMillis = nowMillis()
                            created.retainedBytes = bytes
                            // No subsequent subscriber may join a completed mutable read,
                            // even while the original waiters are still resuming.
                            if (bytes == null) entries.remove(key, created)
                        }
                        result
                    } catch (error: Throwable) {
                        synchronized(entries) { entries.remove(key, created) }
                        throw error
                    }
                }
                created = Entry(producer, retentionEpoch = retentionEpoch)
                entries[key] = created
                created
            }
            selected.subscribers++
            selected
        }
        try {
            entry.result.start()
            val result = entry.result.await()
            if (!shared) return result
            return result.copy(
                callId = callId,
                dispatched = false,
                sharedResult = true,
                searchValidationEvidence = null,
                repeatAdmissionEvidence = null,
                inventoryPaginationEvidence = null,
                admissionValidator = null
            )
        } finally {
            val cancelProducer = synchronized(entries) {
                entry.subscribers--
                (entry.subscribers == 0 && !entry.result.isCompleted).also { cancel ->
                    if (cancel) entries.remove(key, entry)
                    if (entry.subscribers == 0 && entry.result.isCompleted) {
                        val bytes = entry.retainedBytes
                        if (entries[key] === entry) {
                            if (bytes != null && entry.retentionEpoch == retentionEpoch && !entry.isExpired(nowMillis())) {
                                idle[key] = entry
                                retainedBytes += bytes
                            } else {
                                entries.remove(key)
                            }
                        }
                        purgeExpired(nowMillis())
                        trimCompleted()
                    }
                }
            }
            // Join native/network cleanup before the last subscriber releases its owner.
            if (cancelProducer) withContext(NonCancellable) { entry.result.cancelAndJoin() }
        }
    }

    private fun successfulPublicResult(result: AgentToolResult) = !result.isError &&
        result.errorCode == null &&
        !result.outputBudgetExhausted &&
        !result.toolCallBudgetExhausted &&
        !result.combinedWorkBudgetExhausted &&
        result.personalData.isEmpty() &&
        result.media.isEmpty() &&
        result.savedPageReading == null

    private fun pageReusable(toolIdentity: String, result: AgentToolResult): Boolean {
        if (!successfulPublicResult(result)) return false
        if (!toolIdentity.startsWith("builtin:read_url")) return true
        val payload = ((result.retainedContent ?: result.content) as? ToolResultContent.Json)?.value as? JsonObject ?: return false
        if (payload["truncated"] == JsonPrimitive(true) || payload["status"] != JsonPrimitive("read")) return false
        val url = (payload["url"] as? JsonPrimitive)?.content ?: return false
        if (runCatching { java.net.URI(url).host.equals("web.archive.org", ignoreCase = true) }.getOrDefault(true)) return false
        val policy = payload["httpCache"] as? JsonObject ?: return false
        val now = wallMillis()
        val retrievedAt = (policy["validatedAt"] as? JsonPrimitive)?.content?.toDoubleOrNull()
            ?.takeIf { it.isFinite() && it > 0 }?.let { (it * 1000).toLong() } ?: return false
        return dev.chungjungsoo.gptmobile.data.crawl.CrawlHttpCache.reusable(retrievedAt, policy, now)
    }

    private fun purgeExpired(now: Long) {
        val iterator = idle.entries.iterator()
        while (iterator.hasNext()) {
            val (key, entry) = iterator.next()
            if (entry.isExpired(now)) {
                retainedBytes -= checkNotNull(entry.retainedBytes)
                entries.remove(key, entry)
                iterator.remove()
            }
        }
    }

    private fun removeIdle(key: Key) {
        idle.remove(key)?.let { retainedBytes -= checkNotNull(it.retainedBytes) }
    }

    // Insertion order is least-recently-used: an acquired idle result leaves this
    // map and rejoins at its tail when the last subscriber releases it.
    private fun trimCompleted() {
        val iterator = idle.entries.iterator()
        while ((idle.size > MAX_COMPLETED_ENTRIES || retainedBytes > maxRetainedBytes) && iterator.hasNext()) {
            val (key, entry) = iterator.next()
            retainedBytes -= checkNotNull(entry.retainedBytes)
            entries.remove(key, entry)
            iterator.remove()
        }
    }

    private fun Entry.isExpired(now: Long): Boolean =
        result.isCompleted && completedAtMillis?.let { now - it !in 0 until ttlMillis } == true

    private fun canonicalJson(element: JsonElement): String = when (element) {
        is JsonObject ->
            element.entries
                .sortedBy { it.key }
                .joinToString(prefix = "{", postfix = "}", separator = ",") { (key, value) ->
                    "${quote(key)}:${canonicalJson(value)}"
                }

        is JsonArray -> element.joinToString(prefix = "[", postfix = "]", separator = ",") { value ->
            canonicalJson(value)
        }
        else -> element.toString()
    }

    private fun quote(value: String): String = JsonPrimitive(value).toString()

    private companion object {
        const val DEFAULT_TTL_MILLIS = 30_000L
        const val MAX_COMPLETED_ENTRIES = 32
    }
}
