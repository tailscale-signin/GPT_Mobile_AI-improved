package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.agent.tool.ResearchAcquisitionPlan
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/** Persistence boundary; production uses the existing encrypted state store on its IO dispatcher. */
internal interface SearchPerformanceStorage {
    suspend fun read(): JsonObject?
    suspend fun write(value: JsonObject)
    suspend fun remove()
}

/** Local, encrypted, bounded route preferences. These statistics never grant retrieval authority. */
object SearchPerformanceLearning {
    data class Status(val ready: Boolean = false, val routes: Int = 0, val observations: Int = 0, val persisted: Boolean = false, val enabled: Boolean = false)
    internal data class Ticket(val generation: Long, val key: String, val readerKey: String? = null, val pooledKey: String? = null, val networkClass: String = "unknown")

    private val book = SearchPerformanceBook()
    private val stateLock = Any()
    private val storageLock = Mutex()
    private val writes = Channel<Unit>(Channel.CONFLATED)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutableStatus = MutableStateFlow(Status())
    val status = mutableStatus.asStateFlow()

    @Volatile private var generation = 0L

    @Volatile private var storage: SearchPerformanceStorage? = null

    @Volatile private var attachment: Any? = null

    @Volatile private var restored = false

    @Volatile private var canRetain: () -> Boolean = { false }

    @Volatile private var networkClass: () -> String = { "unknown" }

    init {
        scope.launch {
            for (ignored in writes) {
                // Coalesce concurrent reader completions without queueing one disk write per page.
                delay(250)
                persist()
            }
        }
    }

    suspend fun attach(store: GitHubRepositoryStateStore, canRetain: () -> Boolean = { true }, networkClass: () -> String = { "unknown" }) {
        attach(
            object : SearchPerformanceStorage {
                override suspend fun read() = store.read(SCOPE, KEY)
                override suspend fun write(value: JsonObject) {
                    store.write(SCOPE, KEY, value)
                }
                override suspend fun remove() {
                    store.remove(SCOPE, KEY)
                }
            },
            canRetain,
            networkClass,
            store
        )
    }

    internal suspend fun attach(store: SearchPerformanceStorage, canRetain: () -> Boolean = { true }, networkClass: () -> String = { "unknown" }, identity: Any = store) {
        storageLock.withLock {
            val epoch = generation
            this.canRetain = canRetain
            this.networkClass = networkClass
            if (attachment !== identity) restored = false
            attachment = identity
            storage = store
            if (!restored && permitted()) {
                try {
                    val saved = store.read()
                    synchronized(stateLock) {
                        if (epoch == generation && permitted()) {
                            if (saved != null) book.restore(saved)
                            restored = true
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Unavailable optional preferences cannot block fresh authorized search.
                }
            }
            updateStatus()
        }
        writes.trySend(Unit)
    }

    /** Reset fences all in-flight old observations and serializes deletion after any earlier write. */
    suspend fun reset() {
        synchronized(stateLock) {
            generation++
            book.clear()
            ResearchAcquisitionPlan.pagePerformance.clear()
            updateStatus(false)
        }
        withContext(NonCancellable) {
            storageLock.withLock {
                storage?.remove()
                restored = true
                updateStatus(false)
            }
        }
    }

    internal fun epoch(): Long = generation

    fun refreshPolicy() = updateStatus()

    private fun permitted(): Boolean {
        val enabled = runCatching(canRetain).getOrDefault(false)
        if (mutableStatus.value.enabled != enabled) mutableStatus.value = mutableStatus.value.copy(enabled = enabled)
        return enabled
    }
    private fun network() = SearchPerformanceBook.network(runCatching(networkClass).getOrDefault("unknown"))
    internal fun networkIdentity(): String = network()

    internal fun beginEngine(identity: String, mode: String, task: String, allowed: Boolean): Ticket? {
        val bucket = network()
        return begin(engineKey(identity, mode, task, bucket), allowed, bucket)?.copy(pooledKey = engineKey(identity, "pooled", task, bucket))
    }

    internal fun engineEstimate(identity: String, mode: String, task: String, allowed: Boolean): SearchPerformanceBook.Estimate? {
        if (!allowed || !permitted()) return null
        val bucket = network()
        book.estimate(engineKey(identity, mode, task, bucket))?.let { return it }
        // Broad research supplies cautious usefulness priors, never another search mode's latency distribution.
        return book.estimate(engineKey(identity, "pooled", task, bucket))?.copy(
            predictedMillis = 1_500L,
            p50Millis = null,
            p90Millis = null,
            p95Millis = null,
            pooled = true
        )
    }

    private fun engineKey(identity: String, mode: String, task: String, network: String): String = SearchPerformanceBook.key(
        "engine-v1",
        identity,
        mode,
        task,
        Locale.getDefault().language,
        network
    )

    internal fun beginPage(url: String, reader: String = "direct", contentType: String = "html", allowed: Boolean, mode: String = "INSTANT"): Ticket? {
        val host = SearchPerformanceBook.host(url) ?: return null
        val bucket = network()
        val pageKey = SearchPerformanceBook.key("page-v2", host, reader, contentType, bucket, mode)
        val readerKey = SearchPerformanceBook.key("reader-v1", reader, contentType, bucket)
        val prior = if (mode == "PRO" || mode == "ULTRA") SearchPerformanceBook.key("page-prior", host, reader, contentType, bucket) else null
        return begin(pageKey, allowed, bucket)?.copy(readerKey = readerKey, pooledKey = prior)
    }

    private fun begin(key: String, allowed: Boolean, network: String): Ticket? = synchronized(stateLock) {
        if (allowed && permitted()) Ticket(generation, key, networkClass = network) else null
    }

    internal fun record(ticket: Ticket?, outcome: SearchPerformanceOutcome, elapsedMillis: Long, quality: Int = 0, allowed: Boolean = true, readerFailure: Boolean = false, directHtmlUrl: String? = null) {
        if (ticket == null || outcome == SearchPerformanceOutcome.LOCAL_FAILURE || !allowed || !permitted()) return
        if (ticket.networkClass != network()) return
        if (network() == "offline" && outcome !in setOf(SearchPerformanceOutcome.USEFUL, SearchPerformanceOutcome.IRRELEVANT, SearchPerformanceOutcome.EMPTY)) return
        synchronized(stateLock) {
            if (ticket.generation != generation || !permitted()) return
            // A parser failure belongs to its reader, not to the original publisher.
            if (!readerFailure) {
                book.record(ticket.key, outcome, elapsedMillis, quality)
                // Only the physical reader knows whether the result came from the network.
                // Use the same reset fence and network class for the short-lived Instant hints.
                if (directHtmlUrl != null && outcome != SearchPerformanceOutcome.CANCELLED) {
                    ResearchAcquisitionPlan.pagePerformance.observe(directHtmlUrl, elapsedMillis, outcome == SearchPerformanceOutcome.USEFUL, ticket.networkClass)
                }
            }
            ticket.readerKey?.let { book.record(it, outcome, elapsedMillis, quality) }
            ticket.pooledKey?.let { book.record(it, outcome, elapsedMillis, quality) }
            updateStatus(false)
        }
        writes.trySend(Unit)
    }

    /** Lower values prefer quicker eligible HTML sources. Relevance and source suitability must be applied first. */
    fun pagePriority(url: String, allowed: Boolean = true, mode: String = "INSTANT"): Long {
        val estimate = pageEstimate(url, allowed, mode) ?: return 0L
        if (estimate.pooled) return ((70 - estimate.usefulRate) * 10L).coerceIn(-300L, 700L)
        // Neutral is the cold-start prediction. Strong failures outweigh a superficially quick response.
        return ((estimate.predictedMillis - 1_500L) + (80 - estimate.usefulRate) * 40L).coerceIn(-1_500L, 12_000L)
    }

    fun predictedPageMillis(url: String, allowed: Boolean = true, mode: String = "INSTANT"): Long? =
        pageEstimate(url, allowed, mode)?.takeIf { !it.pooled && it.usefulRate >= 70 && it.quality >= 65 }?.predictedMillis

    private fun pageEstimate(url: String, allowed: Boolean, mode: String): SearchPerformanceBook.Estimate? {
        if (!allowed || !permitted()) return null
        val host = SearchPerformanceBook.host(url) ?: return null
        val bucket = network()
        return book.estimate(SearchPerformanceBook.key("page-v2", host, "direct", "html", bucket, mode))
            ?: book.estimate(SearchPerformanceBook.key("page-prior", host, "direct", "html", bucket))?.copy(pooled = true)
    }

    private suspend fun persist() = storageLock.withLock {
        val store = storage ?: return@withLock
        if (!permitted()) return@withLock
        val state = synchronized(stateLock) { generation to book.snapshot() }
        try {
            // reset() waits for this writer and then deletes it; an old queued notification always snapshots current state.
            if (state.first == generation && permitted()) {
                store.write(state.second)
                if (state.first == generation) updateStatus(true)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            updateStatus(false)
        }
    }

    private fun updateStatus(persisted: Boolean = mutableStatus.value.persisted) {
        val (routes, samples) = book.counts()
        mutableStatus.value = Status(storage != null, routes, samples, persisted, permitted())
    }

    private const val SCOPE = "web-search-performance-v1"
    private const val KEY = "route-observations"
}
