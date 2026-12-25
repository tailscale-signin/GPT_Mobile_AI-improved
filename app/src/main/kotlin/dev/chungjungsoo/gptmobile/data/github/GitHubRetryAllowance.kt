package dev.chungjungsoo.gptmobile.data.github

import android.util.AtomicFile
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal class GitHubRetryAllowanceExhausted(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

/** Durable physical read accounting, shared by HTTP retries and resumed tool calls. */
internal class GitHubRetryAllowance(
    private val file: File?,
    private val binding: String,
    private val now: () -> Long = System::currentTimeMillis
) {
    @Serializable private data class Operation(
        val deadline: Long,
        val targets: Map<String, Boolean> = emptyMap(),
        val targetAttempts: Map<String, Int> = emptyMap(),
        val retries: Int = 0,
        val physicalAttempts: Int = 0,
        val notBefore: Long = 0
    )

    @Serializable private data class State(val version: Int = 1, val binding: String, val operations: Map<String, Operation> = emptyMap())
    private var memory = State(binding = binding)
    private val storageKey = file?.canonicalPath
    private val lock = storageKey?.let { locks.getOrPut(it) { Any() } } ?: Any()

    private fun read(): State {
        if (storageKey != null && storageKey in deleted) throw GitHubRetryAllowanceExhausted("This task was deleted; no request was sent.")
        val source = file ?: return memory
        if (!source.exists() && !File(source.path + ".bak").exists()) return State(binding = binding)
        if (maxOf(source.length(), File(source.path + ".bak").length()) > 2 * 1024 * 1024) throw GitHubRetryAllowanceExhausted("Retry ledger exceeds its retained bound; no request was sent.")
        return try {
            Json.decodeFromString<State>(AtomicFile(source).openRead().bufferedReader().use { it.readText() }).also {
                require(it.version == 1 && it.binding == binding && it.operations.size <= 1024)
                require(
                    it.operations.values.all { row ->
                        row.retries in 0..2 &&
                            row.physicalAttempts >= 0 &&
                            row.targets.size <= 256 &&
                            row.targetAttempts.all { (target, attempt) -> target in row.targets && attempt in 1..row.physicalAttempts }
                    }
                )
            }
        } catch (error: Exception) {
            throw GitHubRetryAllowanceExhausted("Retry ledger is unavailable or belongs to another task; no request was sent.")
        }
    }

    private fun write(state: State) {
        if (storageKey != null && storageKey in deleted) throw GitHubRetryAllowanceExhausted("This task was deleted; no request was sent.")
        val target = file
        if (target == null) {
            memory = state
            return
        }
        val bytes = Json.encodeToString(state).toByteArray(Charsets.UTF_8)
        if (bytes.size > 2 * 1024 * 1024) throw GitHubRetryAllowanceExhausted("Retry ledger is full; no request was sent.")
        target.parentFile?.mkdirs()
        val atomic = AtomicFile(target)
        val stream = atomic.startWrite()
        try {
            stream.write(bytes)
            atomic.finishWrite(stream)
        } catch (error: Throwable) {
            atomic.failWrite(stream)
            throw error
        }
    }

    fun operation(identity: String, remainingMillis: Long): OperationScope = synchronized(lock) {
        if (remainingMillis <= 0) throw GitHubRetryAllowanceExhausted("The accepted task deadline expired; no request was sent.")
        val key = GitHubEvidenceBook.digest(binding + ":" + identity)
        val state = read()
        val retained = state.operations[key]
        val deadline = epochAfter(now(), remainingMillis.coerceAtMost(MAX_OPERATION_MILLIS))
        if (retained == null) {
            if (state.operations.size >= 1024) throw GitHubRetryAllowanceExhausted("Retry operation capacity reached; no request was sent.")
            write(state.copy(operations = state.operations + (key to Operation(deadline))))
        } else if (deadline < retained.deadline) {
            // A continuation may narrow its accepted parent allowance. Every
            // already-open scope observes this same durable deadline at claim.
            write(state.copy(operations = state.operations + (key to retained.copy(deadline = deadline))))
        }
        OperationScope(this, key)
    }

    /** Reopen an identity from the retained tool journal without granting a new deadline or retry. */
    fun resumeOperation(key: String, remainingMillis: Long): OperationScope = synchronized(lock) {
        if (remainingMillis <= 0 || !key.matches(Regex("[a-f0-9]{64}"))) {
            throw GitHubRetryAllowanceExhausted("The retained read retry allowance is unavailable; no request was sent.")
        }
        val state = read()
        val retained = state.operations[key]
            ?: throw GitHubRetryAllowanceExhausted("The retained read retry allowance is unavailable; no request was sent.")
        val deadline = epochAfter(now(), remainingMillis.coerceAtMost(MAX_OPERATION_MILLIS))
        if (deadline < retained.deadline) write(state.copy(operations = state.operations + (key to retained.copy(deadline = deadline))))
        OperationScope(this, key)
    }

    private data class Claim(val attempt: Int, val replay: Boolean)

    private fun claim(key: String, target: String): Claim = synchronized(lock) {
        val state = read()
        val row = state.operations.getValue(key)
        val time = now()
        if (time >= row.deadline || time < row.notBefore) throw GitHubRetryAllowanceExhausted("The retained read deadline or server cooldown prevents dispatch.")
        val digest = GitHubEvidenceBook.digest(target)
        val replay = row.targets[digest] == true
        if (replay && row.retries >= 2) throw GitHubRetryAllowanceExhausted("The operation's aggregate physical retry allowance is exhausted.")
        if (digest !in row.targets && row.targets.size >= 256) throw GitHubRetryAllowanceExhausted("The operation's physical request inventory is full.")
        val attempt = Math.addExact(row.physicalAttempts, 1)
        val next = row.copy(
            targets = row.targets + (digest to true),
            targetAttempts = row.targetAttempts + (digest to attempt),
            retries = row.retries + if (replay) 1 else 0,
            physicalAttempts = attempt
        )
        write(state.copy(operations = state.operations + (key to next)))
        Claim(attempt, replay)
    }

    /** Settle a claim whose address lookup failed. An earlier unanswered send keeps its own debt. */
    private fun neverSent(key: String, target: String, claim: Claim): Unit = synchronized(lock) {
        val state = read()
        val row = state.operations.getValue(key)
        val digest = GitHubEvidenceBook.digest(target)
        if (row.targetAttempts[digest] != claim.attempt || row.targets[digest] != true) return@synchronized
        val settled = if (claim.replay) row.copy(retries = (row.retries - 1).coerceAtLeast(0)) else row.copy(targets = row.targets + (digest to false))
        write(state.copy(operations = state.operations + (key to settled)))
    }

    private fun observed(key: String, target: String, status: Int, attempt: Int?): Unit = synchronized(lock) {
        // Successful/semantic responses finish an observation. A later explicit
        // poll is new work; a failed or unanswered target retains its retry debt.
        if (status !in 200..499 || status == 429 || status == 403) return@synchronized
        val state = read()
        val row = state.operations.getValue(key)
        val digest = GitHubEvidenceBook.digest(target)
        // An older completed response cannot discharge a newer unanswered send.
        // Legacy rows have no generation until their first newly claimed attempt.
        if (attempt != null && row.targetAttempts[digest] == attempt && row.targets[digest] == true) {
            write(state.copy(operations = state.operations + (key to row.copy(targets = row.targets + (digest to false)))))
        }
    }

    private fun retainCooldown(key: String, millis: Long, requireInlineRetry: Boolean): Unit = synchronized(lock) {
        val state = read()
        val row = state.operations.getValue(key)
        val until = maxOf(row.notBefore, epochAfter(now(), millis))
        // A continuation must retain the server's prohibition even when this
        // invocation cannot wait or the absolute operation deadline has expired.
        if (until != row.notBefore) write(state.copy(operations = state.operations + (key to row.copy(notBefore = until))))
        if (requireInlineRetry && (row.retries >= 2 || until >= row.deadline)) {
            throw GitHubRetryAllowanceExhausted("No physical retry fits the retained allowance and deadline.")
        }
    }

    private fun receipt(key: String): JsonObject = synchronized(lock) {
        val row = read().operations.getValue(key)
        buildJsonObject {
            put("schema", "github.retry-allowance.v1")
            put("root_operation", key)
            put("physical_attempts", row.physicalAttempts)
            put("retries_used", row.retries)
            put("retries_remaining", 2 - row.retries)
            put("deadline_ms", row.deadline)
            put("retry_not_before_ms", row.notBefore)
        }
    }

    internal class OperationScope(private val store: GitHubRetryAllowance, private val operationKey: String) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<OperationScope>
        private val dispatchIntents = AtomicInteger()
        private val latestClaims = ConcurrentHashMap<String, Int>()
        private val claims = ConcurrentHashMap<Int, Claim>()
        val rootOperationKey: String get() = operationKey
        val hasDispatchIntent: Boolean get() = dispatchIntents.get() > 0
        fun claim(target: String): Int {
            val claim = store.claim(operationKey, target)
            val attempt = claim.attempt
            claims[attempt] = claim
            latestClaims.merge(GitHubEvidenceBook.digest(target), attempt, ::maxOf)
            dispatchIntents.incrementAndGet()
            return attempt
        }
        fun observed(target: String, status: Int, attempt: Int? = latestClaims[GitHubEvidenceBook.digest(target)]) = store.observed(operationKey, target, status, attempt)
        fun neverSent(target: String, attempt: Int?) {
            claims.remove(attempt ?: return)?.let { store.neverSent(operationKey, target, it) }
        }
        fun retainCooldown(millis: Long) = store.retainCooldown(operationKey, millis, requireInlineRetry = false)
        fun defer(millis: Long) = store.retainCooldown(operationKey, millis, requireInlineRetry = true)
        fun receipt(): JsonObject = store.receipt(operationKey)
    }

    companion object {
        private const val MAX_OPERATION_MILLIS = 24 * 60 * 60 * 1000L
        private val locks = ConcurrentHashMap<String, Any>()
        private val deleted = ConcurrentHashMap.newKeySet<String>()

        private fun epochAfter(time: Long, millis: Long): Long {
            val duration = millis.coerceAtLeast(0)
            return if (time > Long.MAX_VALUE - duration) Long.MAX_VALUE else time + duration
        }

        fun delete(file: File) {
            val key = file.canonicalPath
            synchronized(locks.getOrPut(key) { Any() }) {
                deleted.add(key)
                AtomicFile(file).delete()
            }
        }
    }
}
