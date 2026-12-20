package dev.chungjungsoo.gptmobile.data.crawl

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.longOrNull

@Serializable
data class CrawlScope(val profileUid: String, val chatId: Int, val turnId: String, val revision: String, val persistent: Boolean) {
    val evidenceScope: String get() = crawlHash("$profileUid:$chatId:$revision:$persistent")
}

@Serializable
data class CrawlTarget(val url: String, val depth: Int = 0)

@Serializable
@OptIn(ExperimentalSerializationApi::class)
data class CrawlPage(
    val url: String,
    val finalUrl: String = url,
    val title: String = "",
    val content: String,
    val links: List<String> = emptyList(),
    val engine: String,
    val truncated: Boolean = false,
    @EncodeDefault val retrievedAt: Long = System.currentTimeMillis(),
    val metadata: kotlinx.serialization.json.JsonObject = kotlinx.serialization.json.JsonObject(emptyMap()),
    @EncodeDefault val sourceId: String = crawlHash("$url\n$finalUrl\n$engine\n$retrievedAt\n${crawlHash(content)}"),
    @EncodeDefault val contentHash: String = crawlHash(content),
    val analysis: CrawlerPageAnalysis? = null,
    val httpCache: kotlinx.serialization.json.JsonObject? = null,
    /** Original acquisition identity, retained when a job creates its own cited findings. */
    @EncodeDefault val captureId: String = sourceId
)

@Serializable
data class CrawlFailure(val url: String, val engine: String, val reason: String, val retryAfterAtMillis: Long? = null)

@Serializable
data class CrawlJob(
    val id: String,
    val scope: CrawlScope,
    val engineIds: List<String>,
    val mode: String,
    val maxPages: Int,
    val maxDepth: Int,
    val hosts: Set<String>,
    val frontier: List<CrawlTarget>,
    val visited: Set<String> = emptySet(),
    val inFlight: Set<String> = emptySet(),
    val pageIds: List<String> = emptyList(),
    val failures: List<CrawlFailure> = emptyList(),
    val state: String = "PAUSED",
    val updatedAt: Long = System.currentTimeMillis(),
    val notice: String = "",
    val query: String = "",
    val intelligencePolicy: String = "",
    val intelligence: CrawlerIntelligenceProgress = CrawlerIntelligenceProgress(),
    val pendingAnalysis: Set<String> = emptySet(),
    val acquisitionWorkers: Int = 2,
    val caching: Boolean = true,
    val readerAttempts: Int = 0,
    val cacheHits: Int = 0,
    val retainedBytes: Long = 0,
    val requestKey: String = "",
    val readerHealth: Map<String, CrawlerReaderHealth> = emptyMap(),
    val recoveredReads: Int = 0,
    val partialSourceIds: Set<String> = emptySet(),
    val missingSourceIds: Set<String> = emptySet(),
    val readerCircuits: Map<String, CrawlerReaderCircuit> = emptyMap(),
    val gateway: GatewayCrawlProgress? = null
)

/** Job-local observations, not a grant of authority or proof of physical HTTP requests. */
@Serializable
data class CrawlerReaderHealth(
    val attempts: Int = 0,
    val complete: Int = 0,
    val partial: Int = 0,
    val failed: Int = 0,
    val policyStops: Int = 0,
    val contractRejections: Int = 0,
    val contractSkips: Int = 0,
    val transientFailures: Int = 0,
    val circuitSkips: Int = 0
) {
    val settledCount: Int get() = complete + partial + failed + policyStops + contractRejections

    // Site restrictions and interrupted attempts do not imply a reader outage.
    internal val preference: Double get() = (1.0 + complete + partial * 0.25) / (2.0 + complete + partial + failed + contractRejections)
}

/** Origin- and job-scoped retry gate; never overrides the source's Retry-After policy. */
@Serializable
data class CrawlerReaderCircuit(
    val consecutiveFailures: Int = 0,
    val retryAtMillis: Long = 0,
    val probeUntilMillis: Long = 0
) {
    internal fun blocked(now: Long): Boolean = maxOf(retryAtMillis, probeUntilMillis) > now

    internal fun admit(now: Long): CrawlerReaderCircuit =
        if (consecutiveFailures >= 2) copy(probeUntilMillis = now + 90_000L) else this

    internal fun failed(now: Long): CrawlerReaderCircuit {
        val count = (consecutiveFailures.coerceIn(0, 8) + 1).coerceAtMost(8)
        val delay = if (count < 2) 0L else (15_000L shl (count - 2)).coerceAtMost(120_000L)
        return CrawlerReaderCircuit(count, if (delay == 0L) 0L else now + delay)
    }

    internal fun neutral(): CrawlerReaderCircuit = copy(probeUntilMillis = 0)
}

internal fun crawlerCircuitKey(readerId: String, url: String): String {
    val uri = java.net.URI(url)
    val scheme = uri.scheme.lowercase(java.util.Locale.ROOT)
    val host = requireNotNull(uri.host).lowercase(java.util.Locale.ROOT)
    val port = if (uri.port >= 0) {
        uri.port
    } else if (scheme == "https") {
        443
    } else {
        80
    }
    return crawlHash("crawler-circuit:v1:$readerId:$scheme:$host:$port")
}

internal fun rankCrawlerReaders(ids: List<String>, health: Map<String, CrawlerReaderHealth>): List<String> =
    ids.sortedWith(
        compareBy<String> { if (it == "native") 0 else 1 }
            .thenByDescending { health[it]?.preference ?: 0.5 }
    )

/** Per-object commits on IO. A committed page is durable before its job receipt references it. */
class CrawlStore(private val root: File, private val maximumBytes: Long = 128L * 1024 * 1024) {
    private val maintenance = dev.chungjungsoo.gptmobile.data.research.ResearchStorageGate()
    private val quota = Mutex()
    private val usage = java.util.concurrent.atomic.AtomicLong(-1)
    private val revokedChats = ConcurrentHashMap<Int, Long>()
    private val locks = Array(64) { Mutex() }
    private val temporaryJobs = ConcurrentHashMap<String, CrawlJob>()
    private val temporaryPages = ConcurrentHashMap<String, CrawlPage>()
    private val temporaryAnalyses = ConcurrentHashMap<String, CrawlerAnalysisCheckpoint>()
    private val mutable = MutableStateFlow<List<CrawlJob>>(emptyList())
    val jobs = mutable.asStateFlow()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private fun lock(id: String) = locks[(id.hashCode() and Int.MAX_VALUE) % locks.size]
    private fun path(kind: String, id: String): File {
        require(id.matches(Regex("[a-f0-9]{64}"))) { "Invalid crawler record identity" }
        return File(root, "$kind/$id.json")
    }
    suspend fun read(id: String): CrawlJob? = withContext(Dispatchers.IO) {
        temporaryJobs[id] ?: lock(id).withLock { path("jobs", id).takeIf(File::exists)?.readText()?.let { json.decodeFromString<CrawlJob>(it) } }
    }
    suspend fun update(id: String, change: (CrawlJob?) -> CrawlJob): CrawlJob = withContext(Dispatchers.IO) {
        lock(id).withLock {
            val previous = temporaryJobs[id] ?: path("jobs", id).takeIf(File::exists)?.readText()?.let { json.decodeFromString<CrawlJob>(it) }
            val next = change(previous).copy(updatedAt = System.currentTimeMillis())
            require(next.id == id)
            check((next.scope.turnId.substringAfterLast(':').toLongOrNull() ?: Long.MIN_VALUE) > (revokedChats[next.scope.chatId] ?: Long.MIN_VALUE)) { "Crawler conversation was deleted or made temporary" }
            if (previous == null) check((File(root, "jobs").listFiles()?.size ?: 0) + temporaryJobs.size < 1000) { "Crawler job limit reached; delete old jobs to continue" }
            if (next.scope.persistent) write(path("jobs", id), json.encodeToString(next)) else temporaryJobs[id] = next
            mutable.update { current -> (current.filterNot { it.id == id } + next).sortedByDescending { it.updatedAt }.take(100) }
            next
        }
    }
    suspend fun page(scope: CrawlScope, id: String): CrawlPage? = withContext(Dispatchers.IO) {
        val key = crawlHash("${scope.evidenceScope}:$id")
        temporaryPages[key] ?: lock(key).withLock { path("pages", key).takeIf(File::exists)?.readText()?.let { decodePage(it, id) } }
    }
    private fun decodePage(encoded: String, id: String): CrawlPage? = runCatching {
        val fields = json.parseToJsonElement(encoded) as JsonObject
        fun text(name: String) = (fields[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val content = requireNotNull(text("content"))
        val retrievedAt = (fields["retrievedAt"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it > 0 }
        val sourceId = text("sourceId")
        require(sourceId == null || sourceId == id) { "Stored crawler source identity changed" }
        val contentHash = crawlHash(content)
        // Legacy records may omit a hash, but an explicit mismatched hash is corruption.
        require("contentHash" !in fields || text("contentHash") == contentHash) { "Stored crawler content hash mismatch" }
        val captureId = text("captureId") ?: sourceId
        val completeIdentity = retrievedAt != null && sourceId == id && text("contentHash") == contentHash && captureId?.matches(Regex("[a-f0-9]{64}")) == true
        // Older codecs omitted dynamic defaults. Keep the known record identity without inventing a new capture age.
        json.decodeFromJsonElement<CrawlPage>(
            JsonObject(
                fields + mapOf(
                    "retrievedAt" to JsonPrimitive(retrievedAt ?: 0L),
                    "sourceId" to JsonPrimitive(id),
                    "contentHash" to JsonPrimitive(contentHash),
                    "captureId" to JsonPrimitive(if (completeIdentity) requireNotNull(captureId) else "")
                )
            )
        )
    }.getOrNull()

    private suspend fun capture(scope: CrawlScope, page: CrawlPage, jobId: String) = withContext(Dispatchers.IO) {
        require(page.content.toByteArray().size <= 256_000) { "Crawler page exceeds the evidence limit" }
        require(page.contentHash == crawlHash(page.content)) { "Crawler content identity does not match its capture" }
        val key = crawlHash("${scope.evidenceScope}:${page.sourceId}")
        lock(key).withLock {
            val previous = temporaryPages[key] ?: path("pages", key).takeIf(File::exists)?.readText()?.let { decodePage(it, page.sourceId) }
            require(previous == null || previous.copy(analysis = page.analysis) == page) { "Committed crawler capture fields are immutable" }
            if (previous != null && previous.analysis != page.analysis && (page.sourceId == page.captureId || page.captureId.isBlank())) {
                check(list(scope).none { it.id != jobId && page.sourceId in it.pageIds }) { "Legacy shared findings cannot be changed; start a new crawler job" }
            }
            if (!scope.persistent) {
                check(temporaryPages.size < 500 || temporaryPages.containsKey(key)) { "Temporary crawler evidence is full" }
                temporaryPages[key] = page
            } else {
                val encoded = json.encodeToString(page)
                val bytes = encoded.toByteArray().size.toLong() - path("pages", key).length()
                if (usage.get() < 0) quota.withLock { if (usage.get() < 0) usage.set(File(root, "pages").listFiles()?.sumOf { it.length() } ?: 0) }
                while (true) {
                    val previous = usage.get()
                    check(previous + bytes <= maximumBytes) { "Crawler storage is full; delete old jobs to continue" }
                    if (usage.compareAndSet(previous, previous + bytes)) break
                }
                try {
                    write(path("pages", key), encoded)
                } catch (error: Exception) {
                    usage.addAndGet(-bytes)
                    throw error
                }
            }
        }
    }
    suspend fun cached(scope: CrawlScope, url: String, now: Long = System.currentTimeMillis(), maxAgeMillis: Long = 300_000, engineIds: Set<String>? = null): CrawlPage? = withContext(Dispatchers.IO) {
        if (maxAgeMillis <= 0) return@withContext null
        val candidates = list(scope).flatMap { it.pageIds }.distinct().take(500)
        var newest: CrawlPage? = null
        for (id in candidates) {
            val saved = page(scope, id)?.takeIf {
                it.url == url &&
                    !it.truncated &&
                    it.captureId.matches(Regex("[a-f0-9]{64}")) &&
                    (engineIds == null || it.engine in engineIds) &&
                    now >= it.retrievedAt &&
                    now - it.retrievedAt < maxAgeMillis &&
                    it.contentHash == crawlHash(it.content) &&
                    CrawlHttpCache.reusable(it, now)
            }
            if (saved != null && (newest == null || saved.retrievedAt > newest.retrievedAt)) newest = saved
        }
        newest
    }
    internal suspend fun analysis(id: String, scope: CrawlScope): CrawlerAnalysisCheckpoint? = withContext(Dispatchers.IO) {
        lock(id).withLock {
            val record = temporaryAnalyses[id] ?: path("analyses", id).takeIf(File::exists)?.readText()?.let { json.decodeFromString<CrawlerAnalysisCheckpoint>(it) }
            record?.takeIf { it.evidenceScope == scope.evidenceScope && it.chatId == scope.chatId }
        }
    }
    internal suspend fun saveAnalysis(id: String, scope: CrawlScope, record: CrawlerAnalysisCheckpoint) = maintenance.withReadLock {
        withContext(Dispatchers.IO) {
            require(record.evidenceScope == scope.evidenceScope && record.chatId == scope.chatId)
            lock(id).withLock {
                check((scope.turnId.substringAfterLast(':').toLongOrNull() ?: Long.MIN_VALUE) > (revokedChats[scope.chatId] ?: Long.MIN_VALUE)) { "Crawler conversation no longer exists" }
                val encoded = json.encodeToString(record)
                require(encoded.toByteArray().size <= 96_000) { "Crawler analysis exceeds its storage allowance" }
                if (scope.persistent) {
                    check(path("analyses", id).exists() || (File(root, "analyses").listFiles()?.size ?: 0) < 1000) { "Crawler analysis storage is full" }
                    write(path("analyses", id), encoded)
                } else {
                    check(temporaryAnalyses.size < 500 || temporaryAnalyses.containsKey(id)) { "Temporary crawler analysis storage is full" }
                    temporaryAnalyses[id] = record
                }
            }
        }
    }
    suspend fun list(scope: CrawlScope? = null): List<CrawlJob> = withContext(Dispatchers.IO) {
        val disk = File(root, "jobs").listFiles().orEmpty().filter { it.extension == "json" }.mapNotNull { file -> runCatching { json.decodeFromString<CrawlJob>(file.readText()) }.getOrNull() }
        val all = (disk + temporaryJobs.values).sortedByDescending { it.updatedAt }
        mutable.value = all.take(100)
        all.filter { scope == null || it.scope.evidenceScope == scope.evidenceScope }
    }
    suspend fun commitPage(id: String, page: CrawlPage?, change: (CrawlJob) -> CrawlJob): CrawlJob = maintenance.withReadLock {
        val job = requireNotNull(read(id))
        if (job.state == "CANCELLED") return@withReadLock job
        if (page != null) capture(job.scope, page, id)
        update(id) { change(requireNotNull(it)) }
    }
    suspend fun delete(id: String) = maintenance.withLock {
        withContext(Dispatchers.IO) {
            lock(id).withLock {
                temporaryJobs.remove(id)
                path("jobs", id).delete()
            }
            val retained = list().flatMap { job -> job.pageIds.map { crawlHash("${job.scope.evidenceScope}:$it") } }.toSet()
            File(root, "pages").listFiles().orEmpty().filter { it.nameWithoutExtension !in retained }.forEach { file -> lock(file.nameWithoutExtension).withLock { file.delete() } }
            temporaryPages.keys.removeIf { it !in retained }
            usage.set(File(root, "pages").listFiles()?.sumOf { it.length() } ?: 0)
        }
    }
    suspend fun forgetChat(chatId: Int) {
        // MessageV2.createdAt and the turn identity use epoch seconds.
        revokedChats[chatId] = System.currentTimeMillis() / 1000
        list().filter { it.scope.chatId == chatId }.forEach { job ->
            MultiCrawlerTool.stop(job.id)
            delete(job.id)
        }
        maintenance.withLock {
            withContext(Dispatchers.IO) {
                temporaryAnalyses.entries.removeIf { it.value.chatId == chatId }
                File(root, "analyses").listFiles().orEmpty().forEach { file ->
                    lock(file.nameWithoutExtension).withLock {
                        if (runCatching { json.decodeFromString<CrawlerAnalysisCheckpoint>(file.readText()).chatId == chatId }.getOrDefault(false)) file.delete()
                    }
                }
            }
        }
    }
    private fun write(file: File, value: String) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, "${file.name}.pending")
        java.io.FileOutputStream(temp).use {
            it.write(value.toByteArray())
            it.fd.sync()
        }
        try {
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
    companion object {
        private val instances = ConcurrentHashMap<String, CrawlStore>()
        fun forDirectory(files: File): CrawlStore = instances.computeIfAbsent(files.absolutePath) { CrawlStore(File(files, "crawler-evidence-v1")) }
    }
}
fun crawlHash(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
