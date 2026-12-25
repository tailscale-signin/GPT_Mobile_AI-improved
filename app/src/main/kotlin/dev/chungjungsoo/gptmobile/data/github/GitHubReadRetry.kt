package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.network.ConnectivityWait
import dev.chungjungsoo.gptmobile.data.network.NetworkFailureKind
import dev.chungjungsoo.gptmobile.data.network.isLocalPrivacyPolicyRejection
import dev.chungjungsoo.gptmobile.data.network.networkFailureKind
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Only reads may be replayed. A lost write response must be reconciled by its existing receipt. */
internal object GitHubReadRetry {
    private const val LOOKUP_WAIT_MILLIS = 4_000L
    private const val OFFLINE_WAIT_MILLIS = 20_000L

    /** One replayable HTTP read; nested or concurrent reads keep distinct recovery scopes. */
    internal class Scope : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Scope>

        var attempt: Int = 0
            private set
        private var circuitFailureRecorded = false
        private data class Request(val target: String, val claim: Int?)
        private val requests = linkedMapOf<String, Request>()
        private val responses = linkedMapOf<String, Pair<Request, Int>>()

        @Synchronized fun started(requestId: String, target: String, claim: Int?) {
            requests[requestId] = Request(target, claim)
        }

        @Synchronized fun observed(requestId: String?, status: Int) {
            val id = requestId ?: requests.keys.singleOrNull() ?: return
            requests.remove(id)?.let { responses[id] = it to status }
        }

        /** A lookup that found no address proves the outstanding claims of this attempt were never sent. */
        fun neverSent(allowance: GitHubRetryAllowance.OperationScope?) {
            val outstanding = synchronized(this) { requests.values.toList().also { requests.clear() } }
            outstanding.forEach { request -> allowance?.neverSent(request.target, request.claim) }
        }
        fun delivered(allowance: GitHubRetryAllowance.OperationScope?) {
            val completed = synchronized(this) { responses.toMap() }
            completed.values.forEach { (request, status) -> allowance?.observed(request.target, status, request.claim) }
        }

        @Synchronized fun nextAttempt() {
            attempt++
            // Headers from a failed body read do not settle that target. Only
            // responses belonging to the fully delivered attempt may do so.
            requests.clear()
            responses.clear()
        }

        /** Physical retries belong to one logical read and trip a circuit at most once. */
        @Synchronized fun claimCircuitFailure(): Boolean {
            if (circuitFailureRecorded) return false
            circuitFailureRecorded = true
            return true
        }
    }

    open class HttpFailure(val status: Int, val retryAfter: String?, requestPath: String? = null) : IOException("GitHub HTTP $status: temporarily unavailable; request failed or recovery was deferred.") {
        // Only the originating API path is model-facing. Never retain query
        // parameters, fragments, redirect URLs, authorization headers or bodies.
        val endpoint: String? = safeEndpoint(requestPath)
    }

    fun safeEndpoint(path: String?): String? = path?.substringBefore('?')?.substringBefore('#')?.takeIf {
        it.startsWith("/") &&
            !it.startsWith("//") &&
            it.length <= 512 &&
            it.none { character -> character.isWhitespace() || character.code < 32 || character.code == 127 || character == '\\' }
    }

    fun transientStatus(status: Int): Boolean = status in setOf(500, 502, 503, 504)

    fun retryAfterMillis(value: String?, now: Long = System.currentTimeMillis()): Long? = value?.trim()?.let {
        it.toLongOrNull()?.takeIf { seconds -> seconds >= 0 }?.let { seconds -> seconds.coerceAtMost(Long.MAX_VALUE / 1000) * 1000 }
            ?: runCatching { (ZonedDateTime.parse(it, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - now).coerceAtLeast(0) }.getOrNull()
    }

    suspend fun <T> run(readOnly: Boolean = true, request: suspend () -> T): T {
        val accounting = currentCoroutineContext()[GitHubDispatchAccounting]
        if (!readOnly) return retry(readOnly, request)
        accounting?.bindRetryAllowance(currentCoroutineContext()[GitHubRetryAllowance.OperationScope])
        // Circuit admission is independent of diagnostic accounting. Background
        // reads must also count all physical retries as one logical operation.
        val scope = Scope()
        var recovered = false
        var completed = false
        try {
            val result = withContext(scope) {
                // Carry terminal failures as values across the context boundary.
                // Coroutine stack recovery can otherwise copy an IOException wrapper.
                try {
                    Result.success(retry(readOnly, request, scope::nextAttempt) { recovered = true })
                } catch (failure: Exception) {
                    currentCoroutineContext().ensureActive()
                    Result.failure(failure)
                }
            }.getOrThrow()
            scope.delivered(currentCoroutineContext()[GitHubRetryAllowance.OperationScope])
            completed = true
            return result
        } finally {
            accounting?.completeReadRetry(scope, recovered && completed)
        }
    }

    private suspend fun <T> retry(readOnly: Boolean, request: suspend () -> T, onAttempt: () -> Unit = {}, onRecovered: () -> Unit = {}): T {
        var retries = 0
        var circuitWaited = false
        while (true) {
            currentCoroutineContext().ensureActive()
            try {
                onAttempt()
                val result = request()
                currentCoroutineContext().ensureActive()
                if (retries > 0 || circuitWaited) onRecovered()
                return result
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (open: GitHubRequestCircuit.Open) {
                currentCoroutineContext().ensureActive()
                val allowance = currentCoroutineContext()[GitHubRetryAllowance.OperationScope]
                if (readOnly && open.retryAfterMs > 0) allowance?.retainCooldown(open.retryAfterMs)
                // Keep the original tool call and authority while the credential's
                // circuit cools down. Writes and long waits require explicit recovery.
                // A second open observation cannot extend this bounded read allowance.
                if (!readOnly || circuitWaited || open.retryAfterMs !in 1L..GitHubTransportRecovery.MAX_WAIT_MILLIS) throw open
                circuitWaited = true
                allowance?.defer(open.retryAfterMs)
                delay(open.retryAfterMs)
            } catch (failure: IOException) {
                currentCoroutineContext().ensureActive()
                val allowance = currentCoroutineContext()[GitHubRetryAllowance.OperationScope]
                val serverDelay = (failure as? HttpFailure)?.let { retryAfterMillis(it.retryAfter) } ?: 0L
                if (readOnly && serverDelay > 0) allowance?.retainCooldown(serverDelay)
                if (readOnly && failure !is HttpFailure && networkFailureKind(failure) == NetworkFailureKind.DNS) currentCoroutineContext()[Scope]?.neverSent(allowance)
                if (failure.isLocalPrivacyPolicyRejection() || !readOnly || retries >= 2) throw failure
                if (failure is HttpFailure) {
                    // A throttled read can use one explicit short server wait.
                    // Missing deadlines and longer waits stay with durable recovery.
                    val throttled = failure.status == 429 && serverDelay in 1L..GitHubTransportRecovery.MAX_WAIT_MILLIS && retries == 0
                    if (!throttled && failure.status != 408 && !transientStatus(failure.status)) throw failure
                }
                val kind = networkFailureKind(failure)
                if (kind in setOf(NetworkFailureKind.TLS, NetworkFailureKind.CANCELLED)) throw failure
                if (failure !is HttpFailure && kind == NetworkFailureKind.DNS) {
                    // Nothing reached GitHub, so the saved retry allowance stays available for the task's
                    // durable wait. Android reports when a network is back; do not guess with short sleeps.
                    val offline = ConnectivityWait.offline()
                    val reconnected = ConnectivityWait.untilChanged(if (offline) OFFLINE_WAIT_MILLIS else LOOKUP_WAIT_MILLIS shl retries)
                    if (offline && !reconnected && ConnectivityWait.offline()) throw failure
                    retries++
                    continue
                }
                // Leave long server cooldowns to the task's durable waiting state; never retry early.
                if (serverDelay > GitHubTransportRecovery.MAX_WAIT_MILLIS) throw failure
                val wait = maxOf((1000L shl retries) + if (allowance != null) kotlin.random.Random.nextLong(0, 251) else 0L, serverDelay)
                allowance?.defer(wait)
                delay(wait)
                retries++
            }
        }
    }
}
