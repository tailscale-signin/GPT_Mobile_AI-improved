package dev.chungjungsoo.gptmobile.data.github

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
    private val schedule: (String, String, Boolean, Boolean) -> Unit,
    private val cancel: (String) -> Unit
) {
    enum class Next { STOP, CONTINUE, RETRY }

    private val selections = Mutex()
    private val batches = Mutex()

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
        schedule(requireNotNull(key), id, current != id, false)
    }

    /** One source batch, no inference, repository writes, or unbounded worker loop. */
    suspend fun runBatch(key: String, id: String): Next {
        if (!validKey(key) || !validKey(id)) return Next.STOP
        if (!batches.tryLock()) return Next.RETRY
        try {
            val plan = store.read(SCOPE, "plan:$id") ?: return Next.STOP
            val context = decode(plan["context"] as? JsonObject) ?: return Next.STOP
            if (plan.text("id") != id || planId(plan.text("authority"), plan.number("chat_id"), encode(context)) != id) return Next.STOP
            if (workKey(context) != key || !admitted(key, id, plan, context)) return Next.STOP
            if (plan.text("status") in setOf("COMPLETE", "PARTIAL", "PAUSED")) return Next.STOP
            if (foregroundBusy()) return Next.RETRY
            val response = try {
                withTimeoutOrNull(25_000) {
                    withContext(PhoneRepositoryWarmupBudget { !foregroundBusy() && admitted(key, id, plan, context) }) {
                        index(context)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (!admitted(key, id, plan, context)) return Next.STOP
                if (generateSequence<Throwable>(failure) { it.cause }.take(8).any { it is PhoneRepositoryWarmupDeferred }) return Next.RETRY
                null
            }
            if (!admitted(key, id, plan, context)) return Next.STOP
            if (response == null) {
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
            val advanced = frontier > plan.number("frontier", -1) || indexed > plan.number("indexed", -1) || inventory > plan.number("inventory", -1)
            val stagnant = if (advanced) 0 else plan.number("no_progress") + 1
            // A previously complete graph can still need the new literal filter.
            val more = response["has_more"] == JsonPrimitive(true) ||
                response["preparation_finished"] != JsonPrimitive(true) &&
                frontier in 0 until response.number("eligible_paths")
            val status = when {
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
                    put("frontier", frontier)
                    put("indexed", indexed)
                    put("inventory", inventory)
                    put("no_progress", stagnant)
                    put("failures", 0)
                }
            )
            return if (status == "PENDING") Next.CONTINUE else Next.STOP
        } finally {
            batches.unlock()
        }
    }

    suspend fun continueWork(key: String, id: String) {
        if (validKey(key) && validKey(id) && current(key, id)) schedule(key, id, false, true)
    }

    private suspend fun admitted(key: String, id: String, plan: JsonObject, context: GitHubConversationContext): Boolean = try {
        current(key, id) && authority(context, plan.number("chat_id")) == plan.text("authority")
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    private suspend fun current(key: String, id: String) = store.read(SCOPE, "selected:$key")?.text("id") == id

    private suspend fun update(key: String, id: String, plan: JsonObject, changes: JsonObject) = selections.withLock {
        if (current(key, id)) store.write(SCOPE, "plan:$id", JsonObject(plan + changes))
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
        put("auto_approve", context.autoApproveTools)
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
        private fun planId(authority: String, chatId: Int, context: JsonObject) = GitHubRepositoryStateStore.digest("${GitHubLiteralCandidateIndex.VERSION}:${PhoneRepositoryGraph.PARSER_VERSION}:$authority:$chatId:$context")
        private fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull.orEmpty()
        private fun JsonObject.number(name: String, default: Int = 0) = (get(name) as? JsonPrimitive)?.intOrNull ?: default
    }
}
