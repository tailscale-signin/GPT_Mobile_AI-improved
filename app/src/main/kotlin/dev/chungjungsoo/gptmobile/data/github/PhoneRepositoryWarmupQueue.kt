package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticExportGate
import dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Durable scheduling hints only. Every batch rechecks current native GitHub authority. */
internal class PhoneRepositoryWarmupQueue(
    private val store: GitHubRepositoryStateStore,
    private val authority: suspend (GitHubConversationContext, Int) -> String?,
    private val foregroundBusy: () -> Boolean,
    private val index: suspend (GitHubConversationContext) -> JsonObject,
    private val schedule: suspend (String, String, Boolean, Boolean) -> Unit,
    private val cancel: (String) -> Unit,
    private val cachedIndex: (suspend (GitHubConversationContext) -> JsonObject?)? = null,
    private val scheduleCached: (suspend (String, String, Boolean, Boolean) -> Unit)? = null,
    private val status: (suspend (GitHubConversationContext) -> JsonObject)? = null,
    private val deferredReason: () -> Next? = {
        when {
            DiagnosticExportGate.isActive -> Next.DEFERRED_EXPORT
            !DiagnosticExportGate.preparationAllowed -> Next.DEFERRED_CAPACITY
            foregroundBusy() -> Next.DEFERRED_FOREGROUND
            else -> null
        }
    },
    private val scheduleDeferred: (suspend (String, String, Boolean) -> Unit)? = null
) {
    enum class Next {
        STOP,
        CONTINUE,
        NETWORK,
        RETRY,
        DEFERRED_FOREGROUND,
        DEFERRED_EXPORT,
        DEFERRED_CAPACITY;

        val deferred: Boolean get() = this in setOf(DEFERRED_FOREGROUND, DEFERRED_EXPORT, DEFERRED_CAPACITY)
        val condition: String get() = when (this) {
            DEFERRED_FOREGROUND -> "FOREGROUND_WORK_RELEASED"
            DEFERRED_EXPORT -> "DIAGNOSTIC_EXPORT_FINISHED"
            DEFERRED_CAPACITY -> "PREPARATION_CAPACITY_AVAILABLE"
            NETWORK -> "NETWORK_AVAILABLE"
            RETRY -> "FAILURE_BACKOFF_EXPIRED"
            CONTINUE -> "SAVED_FRONTIER_AVAILABLE"
            STOP -> "TERMINAL_OR_SELECTION_CHANGED"
        }
    }

    private val selections = Mutex()
    private val batches = Mutex()
    internal val canResume: Boolean get() = !batches.isLocked && deferredReason() == null && dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkGate.hasPreparationCapacity

    suspend fun select(
        previous: GitHubConversationContext?,
        context: GitHubConversationContext?,
        chatId: Int,
        privacyLocked: Boolean?,
        isCurrent: () -> Boolean = { true }
    ) = selections.withLock {
        if (!isCurrent()) return@withLock
        val key = context?.let(::workKey)
        val selected = context?.copy(stagedFileCount = null, recentCommits = emptyList(), observedAtMillis = null)
        val prior = previous?.copy(stagedFileCount = null, recentCommits = emptyList(), observedAtMillis = null)
        previous?.let(::workKey)?.takeIf { it != key || prior != selected || privacyLocked != false }?.let { stop(it) }
        if (context == null) return@withLock
        if (privacyLocked != false) {
            stop(requireNotNull(key))
            return@withLock
        }
        val admitted = authority(requireNotNull(selected), chatId)
        if (!isCurrent()) return@withLock
        if (admitted == null) {
            stop(requireNotNull(key))
            return@withLock
        }
        val encoded = encode(selected)
        val id = planId(admitted, chatId, encoded)
        val current = store.read(SCOPE, "selected:$key")?.text("id")
        val saved = store.read(SCOPE, "plan:$id")
        if (current == id && saved?.text("status") in setOf("COMPLETE", "PARTIAL", "PAUSED")) return@withLock
        if (saved == null) {
            store.write(
                SCOPE,
                "plan:$id",
                buildJsonObject {
                    put("id", id)
                    put("context", encoded)
                    put("authority", admitted)
                    put("chat_id", chatId)
                    put("status", "PENDING")
                    put("frontier", -1)
                    put("indexed", -1)
                    put("inventory", -1)
                    put("no_progress", 0)
                    put("failures", 0)
                    put("priority_revision", 0)
                }
            )
        } else if (current != id && saved.text("status") == "PAUSED") {
            // A cleared or replaced selection is an explicit new opportunity.
            // Keep prepared coverage while granting one fresh bounded retry window.
            store.write(
                SCOPE,
                "plan:$id",
                JsonObject(
                    saved + buildJsonObject {
                        put("status", "PENDING")
                        put("no_progress", 0)
                        put("failures", 0)
                    }
                )
            )
        }
        if (!isCurrent()) return@withLock
        store.write(SCOPE, "selected:$key", buildJsonObject { put("id", id) })
        (scheduleCached ?: schedule)(requireNotNull(key), id, current != id, false)
    }

    /** Only a currently selected, admitted plan can acquire task/PR preparation hints. */
    suspend fun prioritize(context: GitHubConversationContext, paths: Collection<String>): Boolean = selections.withLock {
        val key = workKey(context)
        val id = store.read(SCOPE, "selected:$key")?.text("id") ?: return@withLock false
        val plan = store.read(SCOPE, "plan:$id") ?: return@withLock false
        val selected = decode(plan["context"] as? JsonObject) ?: return@withLock false
        if (!context.sameWorkspace(selected) || context.commitSha != selected.commitSha || !admitted(key, id, plan, selected)) return@withLock false
        val terminal = plan.text("status") in setOf("COMPLETE", "PARTIAL", "PAUSED")
        if (!RepositorySourcePriority.prioritize(store, plan.text("authority"), selected, paths, restart = terminal)) return@withLock false
        if (!admitted(key, id, plan, selected)) return@withLock false
        store.write(
            SCOPE,
            "plan:$id",
            JsonObject(
                plan + buildJsonObject {
                    put("status", "PENDING")
                    put("no_progress", 0)
                    put("cached_no_progress", 0)
                    put("frontier", -1)
                    put("cached_frontier", -1)
                    put("failures", 0)
                    put("priority_revision", plan.number("priority_revision") + 1)
                }
            )
        )
        (scheduleCached ?: schedule)(key, id, true, false)
        true
    }

    /** One source batch, no inference, repository writes, or unbounded worker loop. */
    suspend fun runBatch(key: String, id: String, cachedOnly: Boolean = false): Next {
        val next = runBatchUnchecked(key, id, cachedOnly)
        if (validKey(key) && validKey(id)) {
            selections.withLock {
                val retained = store.read(SCOPE, "plan:$id")
                if (retained != null && current(key, id)) {
                    store.update(SCOPE, "plan:$id") { plan ->
                        JsonObject(
                            (plan ?: retained) + buildJsonObject {
                                put("last_batch_outcome", next.name)
                                put("next_eligible_condition", next.condition)
                                put("deferral_is_failure", false)
                            }
                        )
                    }
                }
            }
        }
        return next
    }

    private suspend fun runBatchUnchecked(key: String, id: String, cachedOnly: Boolean): Next {
        if (!validKey(key) || !validKey(id)) return Next.STOP
        if (!batches.tryLock()) return Next.DEFERRED_CAPACITY
        var preparation: AutoCloseable? = null
        try {
            val plan = store.read(SCOPE, "plan:$id") ?: return Next.STOP
            val context = decode(plan["context"] as? JsonObject) ?: return Next.STOP
            if (plan.text("id") != id || planId(plan.text("authority"), plan.number("chat_id"), encode(context)) != id) return Next.STOP
            if (workKey(context) != key || !admitted(key, id, plan, context)) return Next.STOP
            if (plan.text("status") in setOf("COMPLETE", "PARTIAL", "PAUSED")) return Next.STOP
            deferredReason()?.let { return it }
            val sourceLease = DiagnosticExportGate.tryPreparation() ?: return deferredReason() ?: Next.DEFERRED_CAPACITY
            preparation = sourceLease
            val budget = PhoneRepositoryWarmupBudget(cachedOnly) { DiagnosticExportGate.preparationAllowed && !foregroundBusy() && admitted(key, id, plan, context) }
            val response = try {
                withTimeoutOrNull(25_000) {
                    sourceLease.run {
                        withContext(budget) {
                            budget.check()
                            if (cachedOnly) cachedIndex?.invoke(context) else index(context)
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (!admitted(key, id, plan, context)) return Next.STOP
                if (preparationDeferred(failure)) return deferredReason() ?: Next.DEFERRED_CAPACITY
                null
            }
            if (!admitted(key, id, plan, context)) return Next.STOP
            if (response == null) {
                if (cachedOnly) return Next.NETWORK
                // The indexer checkpoints each completed source before its bounded
                // deadline. Reconcile that durable frontier before counting a
                // timeout as a failed batch; otherwise three productive but slow
                // batches can pause a large repository at an arbitrary prefix.
                if (!DiagnosticExportGate.preparationAllowed || foregroundBusy()) return deferredReason() ?: Next.DEFERRED_CAPACITY
                val observed = try {
                    status?.let { reader ->
                        withTimeoutOrNull(20_000) {
                            // Reconcile under the same preparation lease and authority as
                            // the original batch, never as a new foreground read.
                            sourceLease.run {
                                withContext(budget) {
                                    budget.check()
                                    reader(context)
                                }
                            }
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    if (!admitted(key, id, plan, context)) return Next.STOP
                    if (preparationDeferred(failure)) return deferredReason() ?: Next.DEFERRED_CAPACITY
                    null
                }
                if (!admitted(key, id, plan, context)) return Next.STOP
                deferredReason()?.let { return it }
                if (observed != null) {
                    val observedGraph = observed["graph"] as? JsonObject
                    if (observedGraph == null ||
                        observedGraph.text("source") != "phone" ||
                        !observedGraph.text("repository").equals(context.repository.fullName, true) ||
                        observedGraph.text("branch") != context.ref ||
                        !observedGraph.text("commit_sha").equals(context.commitSha, true)
                    ) {
                        update(key, id, plan, buildJsonObject { put("status", "PAUSED") })
                        return Next.STOP
                    }
                    val frontier = observed.number("prepared_through", plan.number("frontier", -1))
                    val indexed = observedGraph.number("processed_files", plan.number("indexed", -1))
                    val inventory = observed.number("total_paths", plan.number("inventory", -1))
                    val advanced = frontier > plan.number("frontier", -1) ||
                        indexed > plan.number("indexed", -1) ||
                        inventory > plan.number("inventory", -1)
                    val failures = if (advanced) 0 else plan.number("failures") + 1
                    val stagnant = if (advanced) 0 else plan.number("no_progress") + 1
                    val eligible = observed.number("eligible_paths", -1)
                    val frontierPending = frontier in 0 until eligible
                    val preparationPending = observed["preparation_finished"] != JsonPrimitive(true)
                    val more = observed["has_more"] == JsonPrimitive(true) || preparationPending && frontierPending
                    val nextStatus = when {
                        more && failures >= 3 -> "PAUSED"
                        more -> "PENDING"
                        observedGraph["coverage_complete"] == JsonPrimitive(true) -> "COMPLETE"
                        else -> "PARTIAL"
                    }
                    update(
                        key,
                        id,
                        plan,
                        buildJsonObject {
                            put("status", nextStatus)
                            put("frontier", frontier)
                            put("indexed", indexed)
                            put("inventory", inventory)
                            put("no_progress", stagnant)
                            put("failures", failures)
                        }
                    )
                    return when {
                        more && advanced -> Next.CONTINUE
                        more && nextStatus == "PENDING" -> Next.RETRY
                        else -> Next.STOP
                    }
                }
                val failures = plan.number("failures") + 1
                update(
                    key,
                    id,
                    plan,
                    buildJsonObject {
                        put("failures", failures)
                        put("status", if (failures >= 3) "PAUSED" else "PENDING")
                    }
                )
                return if (failures >= 3) Next.STOP else Next.RETRY
            }
            val graph = response["graph"] as? JsonObject
            if (graph == null ||
                graph.text("source") != "phone" ||
                !graph.text("repository").equals(context.repository.fullName, true) ||
                graph.text("branch") != context.ref ||
                !graph.text("commit_sha").equals(context.commitSha, true)
            ) {
                update(key, id, plan, buildJsonObject { put("status", "PAUSED") })
                return Next.STOP
            }
            val frontier = response.number("prepared_through", -1)
            val indexed = graph.number("processed_files", -1)
            val inventory = response.number("total_paths", -1)
            val frontierKey = if (cachedOnly) "cached_frontier" else "frontier"
            val stagnantKey = if (cachedOnly) "cached_no_progress" else "no_progress"
            val advanced = frontier > plan.number(frontierKey, -1) || indexed > plan.number("indexed", -1) || inventory > plan.number("inventory", -1)
            val stagnant = if (advanced) 0 else plan.number(stagnantKey) + 1
            // A previously complete graph can still need the new literal filter.
            val more = if (cachedOnly) {
                response["cached_preparation_complete"] != JsonPrimitive(true)
            } else {
                response["has_more"] == JsonPrimitive(true) ||
                    response["preparation_finished"] != JsonPrimitive(true) &&
                    frontier in 0 until response.number("eligible_paths")
            }
            val network = cachedOnly && (!more || stagnant >= 3) && (response["network_pending"] == JsonPrimitive(true) || graph["coverage_complete"] != JsonPrimitive(true))
            val status = when {
                network -> "PENDING"
                more && stagnant >= 3 -> "PAUSED"
                more -> "PENDING"
                graph["coverage_complete"] == JsonPrimitive(true) -> "COMPLETE"
                else -> "PARTIAL"
            }
            update(
                key,
                id,
                plan,
                buildJsonObject {
                    put("status", status)
                    put(frontierKey, frontier)
                    put("indexed", indexed)
                    put("inventory", inventory)
                    put(stagnantKey, stagnant)
                    put("failures", 0)
                }
            )
            return if (network) {
                Next.NETWORK
            } else if (status == "PENDING") {
                Next.CONTINUE
            } else {
                Next.STOP
            }
        } finally {
            preparation?.close()
            batches.unlock()
            dev.chungjungsoo.gptmobile.data.diagnostics.BackgroundPreparationSignal.changed()
        }
    }

    suspend fun continueWork(key: String, id: String, cachedOnly: Boolean = false) {
        if (validKey(key) && validKey(id) && current(key, id)) (if (cachedOnly) scheduleCached ?: schedule else schedule)(key, id, false, true)
    }

    suspend fun deferWork(key: String, id: String, cachedOnly: Boolean) {
        if (validKey(key) && validKey(id) && current(key, id)) {
            scheduleDeferred?.invoke(key, id, cachedOnly) ?: continueWork(key, id, cachedOnly)
        }
    }

    private fun preparationDeferred(failure: Throwable): Boolean =
        generateSequence(failure) { it.cause }.take(8).any { it is PhoneRepositoryWarmupDeferred || it is JavaHeapWorkDeferred }

    private suspend fun admitted(key: String, id: String, plan: JsonObject, context: GitHubConversationContext): Boolean = try {
        current(key, id) && store.read(SCOPE, "plan:$id")?.number("priority_revision") == plan.number("priority_revision") && authority(context, plan.number("chat_id")) == plan.text("authority")
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    private suspend fun current(key: String, id: String) = store.read(SCOPE, "selected:$key")?.text("id") == id

    private suspend fun update(key: String, id: String, plan: JsonObject, changes: JsonObject) = selections.withLock {
        if (current(key, id)) {
            store.update(SCOPE, "plan:$id") {
                if (it != null && it.number("priority_revision") != plan.number("priority_revision")) it else JsonObject((it ?: plan) + changes)
            }
        }
    }

    private suspend fun stop(key: String) {
        store.remove(SCOPE, "selected:$key")
        cancel(key)
    }

    private fun encode(context: GitHubConversationContext) = buildJsonObject {
        put("connection", context.connectionUid)
        put("owner", context.owner)
        put("repo", context.repo)
        put("ref", context.ref)
        put("commit", context.commitSha)
        put("profile", context.mainProfileUid)
        put("prepare", context.prepareIndex)
        put("auto_approve", context.toolsAutomaticallyAllowed)
    }

    private fun decode(value: JsonObject?): GitHubConversationContext? = value?.let {
        runCatching {
            GitHubConversationContext(it.text("connection"), it.text("owner"), it.text("repo"), it.text("ref"), it.text("commit"), it.text("profile"), it["prepare"] == JsonPrimitive(true), it["auto_approve"] == JsonPrimitive(true))
        }.getOrNull()
    }

    companion object {
        private const val SCOPE = "phone-source-warmup-v1"
        private fun validKey(value: String) = value.matches(Regex("[a-f0-9]{64}"))
        private fun workKey(context: GitHubConversationContext) = GitHubRepositoryStateStore.digest(JsonArray(listOf(context.connectionUid, context.mainProfileUid).map(::JsonPrimitive)).toString())
        private fun planId(authority: String, chatId: Int, context: JsonObject) = GitHubRepositoryStateStore.digest("${GitHubLiteralCandidateIndex.VERSION}:${PhoneRepositoryGraph.PARSER_VERSION}:${RepositorySourcePriority.VERSION}:$authority:$chatId:$context")
        private fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull.orEmpty()
        private fun JsonObject.number(name: String, default: Int = 0) = (get(name) as? JsonPrimitive)?.intOrNull ?: default
    }
}
