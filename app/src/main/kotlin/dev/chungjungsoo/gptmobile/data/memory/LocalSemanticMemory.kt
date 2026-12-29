package dev.chungjungsoo.gptmobile.data.memory

import android.content.Context
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.text.textembedder.TextEmbedder
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.RuntimePlugin
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.rag.VaultFact
import dev.melo.gptmobile.plugin.MemoryProtocol
import io.objectbox.BoxStore
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class SemanticMemoryStatus(val indexed: Int = 0, val total: Int = 0, val available: Boolean = true, val detail: String = "Ready · on-device sentence encoder")

/** No network client. All tokenization, embedding and HNSW queries execute on-device. */
@Singleton
class LocalSemanticMemory @Inject constructor(@ApplicationContext private val context: Context, private val memoryCipher: dev.chungjungsoo.gptmobile.data.memory.v2.AndroidMemoryCipher = dev.chungjungsoo.gptmobile.data.memory.v2.AndroidMemoryCipher()) {
    // A limited-parallelism IO dispatcher does not guarantee thread affinity.
    // ObjectBox cached readers and native embedder lifecycle stay on this one owner thread.
    private val ownerDispatcher = Executors.newSingleThreadExecutor { work ->
        Thread(work, "semantic-memory-owner").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val mutex = Mutex()
    private var store: BoxStore? = null
    private data class FactVector(val scope: String, val fingerprint: String, val vector: FloatArray)
    private val factVectors = linkedMapOf<String, FactVector>()
    private var legacyFactsPurged = false
    private val queryVectors = linkedMapOf<String, FloatArray>()
    private val companion = MemoryCompanion(context)
    private val modelIdentity by lazy {
        if (!RuntimePlugin.MEMORY.bundled) return@lazy MemoryProtocol.MODEL
        val digest = MessageDigest.getInstance("SHA-256")
        context.assets.open("memory/universal_sentence_encoder.tflite").use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }
    private val vectorCache by lazy {
        MemoryVectorCache(File(context.noBackupFilesDir, "memory-fact-cache-v1"), memoryCipher, "meaning-v2:$modelIdentity")
    }
    private var embedder: TextEmbedder? = null
    private val engineeringVectorCache by lazy {
        MemoryVectorCache(File(context.noBackupFilesDir, "github-engineering-vectors-v1"), memoryCipher, "github:$modelIdentity")
    }
    private var embedderGeneration = 0
    private var lastReleaseReason = "first_use"
    private var lastUsed = 0L
    private var retryAfter = 0L
    private val _status = MutableStateFlow(SemanticMemoryStatus())
    val status = _status.asStateFlow()

    private fun box() = (
        store ?: MyObjectBox.builder()
            .androidContext(context)
            .directory(File(context.noBackupFilesDir, "memory-vectors-use-qa-v1"))
            .maxSizeInKByte(128 * 1024)
            .build().also { store = it }
        ).boxFor(MemoryVector::class.java)

    private fun embed(text: String): FloatArray {
        lastUsed = android.os.SystemClock.elapsedRealtime()
        val vector = if (RuntimePlugin.MEMORY.bundled) {
            val firstInput = embedder == null
            val engine = embedder ?: createEmbedder().also { embedder = it }
            if (firstInput) AppLogRecorder.checkpoint("Memory", "EMBEDDING_FIRST_INPUT_STARTED")
            val result = engine.embed(MemoryProtocol.boundedInput(text)).embeddingResult().embeddings().first().floatEmbedding()
            require(result.size == MemoryProtocol.DIMENSIONS && result.all(Float::isFinite)) { "Embedding model dimensions changed." }
            if (firstInput) AppLogRecorder.checkpoint("Memory", "EMBEDDING_FIRST_INPUT_COMPLETED · dimensions=${result.size}")
            result
        } else {
            companion.embed(text)
        }
        // A completed native embed is positive recovery evidence after pressure cooldown.
        // Do not leave the status in a permanently paused state after the engine succeeds.
        if (!_status.value.available) {
            retryAfter = 0L
            _status.value = _status.value.copy(available = true, detail = "Ready · on-device sentence encoder")
        }
        return vector
    }

    private fun createEmbedder(): TextEmbedder {
        val createStartedMs = android.os.SystemClock.elapsedRealtime()
        MediaPipeJniContract.verify()
        AppLogRecorder.checkpoint("Memory", "EMBEDDING_ENGINE_STARTING · jniBindings=verified")
        return TextEmbedder.createFromOptions(
            context,
            TextEmbedder.TextEmbedderOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath("memory/universal_sentence_encoder.tflite").build())
                .build()
        ).also { engine ->
            embedderGeneration++
            AppLogRecorder.checkpoint("Memory", "EMBEDDING_ENGINE_CREATED · owner=${System.identityHashCode(this)} · engine=${System.identityHashCode(engine)} · generation=$embedderGeneration · coldStartMs=${android.os.SystemClock.elapsedRealtime() - createStartedMs} · processNativeAllocatedBytes=${android.os.Debug.getNativeHeapAllocatedSize()} · memoryAttribution=process_not_engine · cause=$lastReleaseReason · liveHandles=1 · backend=cpu_embedding · lazy=true")
        }
    }

    /** Incremental and bounded; a large restored vault is completed over successive turns or Rebuild. */
    suspend fun synchronize(facts: List<VaultFact>, batchSize: Int = 128) = withContext(ownerDispatcher) {
        mutex.withLock {
            if (retryDeferred()) return@withLock
            try {
                if (!legacyFactsPurged) {
                    val legacy = box()
                    legacy.remove(*legacy.all.filterNot { it.factId.startsWith("doc:") }.map { it.id }.toLongArray())
                    legacyFactsPurged = true
                }
                val desired = facts.associateBy { it.id }
                val keys = facts.associate { it.id to vectorCache.key(it.id, it.scope, fingerprint(it)) }
                vectorCache.retain(keys.values.toSet())
                factVectors.keys.retainAll(desired.keys)
                val changed = facts.filter { factVectors[it.id]?.let { cached -> cached.fingerprint == fingerprint(it) && cached.scope == it.scope } != true }
                val batch = changed.take(batchSize.coerceIn(1, 16384))
                batch.forEach { fact ->
                    currentCoroutineContext().ensureActive()
                    val key = keys.getValue(fact.id)
                    val vector = vectorCache.read(key) ?: embed(text(fact)).also { vectorCache.write(key, it) }
                    factVectors[fact.id] = FactVector(fact.scope, fingerprint(fact), vector)
                }
                val indexed = facts.size - changed.size + batch.size
                _status.value = SemanticMemoryStatus(indexed, facts.size, detail = if (indexed == facts.size) "Ready · protected in-memory fact search" else "Search updating · $indexed of ${facts.size}")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                unavailable(failure)
            } catch (failure: LinkageError) {
                unavailable(failure)
            }
        }
    }

    suspend fun search(query: String, scope: String, limit: Int = 80, includePersonal: Boolean = true, inheritedScopes: Set<String> = emptySet(), eligibleFacts: List<VaultFact>? = null, cachedOnly: Boolean = false): Map<String, Double> = withContext(ownerDispatcher) {
        mutex.withLock {
            if (retryDeferred()) return@withLock emptyMap()
            try {
                if (query.isBlank()) return@withLock emptyMap()
                if (!scope.startsWith("document:")) {
                    val eligible = eligibleFacts?.associate { it.id to fingerprint(it) }
                    val allowed = inheritedScopes + scope + if (includePersonal) setOf("personal") else emptySet()
                    fun eligibleRecord(id: String, record: FactVector) =
                        record.scope in allowed && (eligible == null || eligible[id] == record.fingerprint)
                    // Don't start a companion or encode a spoken draft when it cannot match anything.
                    if (factVectors.none { (id, record) -> eligibleRecord(id, record) }) return@withLock emptyMap()
                    val key = dev.chungjungsoo.gptmobile.data.research.researchHash(MemoryProtocol.boundedInput(query))
                    if (cachedOnly && key !in queryVectors) return@withLock emptyMap()
                    val vector = queryVectors[key] ?: embed(query).also {
                        queryVectors[key] = it
                        while (queryVectors.size > 16) queryVectors.remove(queryVectors.keys.first())
                    }
                    return@withLock factVectors.entries.filter { (id, record) -> eligibleRecord(id, record) }.map { (id, record) ->
                        val dot = vector.indices.sumOf { vector[it].toDouble() * record.vector[it] }
                        val norm = kotlin.math.sqrt(vector.sumOf { it.toDouble() * it } * record.vector.sumOf { it.toDouble() * it })
                        id to if (norm > 0) (dot / norm).coerceIn(-1.0, 1.0) else 0.0
                    }.sortedByDescending { it.second }.take(limit.coerceIn(1, 256)).toMap()
                }
                var allowedScope = if (includePersonal) MemoryVector_.scope.equal("personal").or(MemoryVector_.scope.equal(scope)) else MemoryVector_.scope.equal(scope)
                inheritedScopes.forEach { allowedScope = allowedScope.or(MemoryVector_.scope.equal(it)) }
                box().query(allowedScope.and(MemoryVector_.embedding.nearestNeighbors(embed(query), limit.coerceIn(1, 256))))
                    .build().use { search -> search.findWithScores().associate { it.get().factId to (1.0 - it.score).coerceIn(-1.0, 1.0) } }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                unavailable(failure)
                emptyMap()
            } catch (failure: LinkageError) {
                unavailable(failure)
                emptyMap()
            }
        }
    }

    /** A separate encrypted namespace; never mixes repository vectors with personal facts. */
    suspend fun rankEngineering(query: String, scope: String, records: Map<String, String>): Map<String, Double>? =
        rankEngineeringOwned(query, scope, records, false)

    /** Only the actual isolated measurement owner may prepare its synthetic public context. */
    suspend fun rankBenchmarkContext(query: String, scope: String, records: Map<String, String>): Map<String, Double>? {
        if (!benchmarkSemanticContextOwner(scope)) return null
        return rankEngineeringOwned(query, scope, records, true)
    }

    private suspend fun rankEngineeringOwned(query: String, scope: String, records: Map<String, String>, isolatedOwner: Boolean): Map<String, Double>? = withContext(ownerDispatcher) {
        mutex.withLock {
            if (retryDeferred() || dev.chungjungsoo.gptmobile.data.localruntime.InferenceAdmission.isExclusiveBusy && !isolatedOwner) return@withLock null
            require(scope.startsWith("github:") && records.size <= 48)
            try {
                val queryVector = embed(query)
                records.mapValues { (id, text) ->
                    currentCoroutineContext().ensureActive()
                    val vector = engineeringVectorCache.getOrEmbed(id, scope, text, ::embed)
                    val norm = kotlin.math.sqrt(queryVector.sumOf { it.toDouble() * it } * vector.sumOf { it.toDouble() * it })
                    if (norm > 0) queryVector.indices.sumOf { queryVector[it].toDouble() * vector[it] } / norm else 0.0
                }.also { engineeringVectorCache.bound(4096) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                unavailable(failure)
                null
            } catch (failure: LinkageError) {
                unavailable(failure)
                null
            }
        }
    }

    /** Synthetic evaluation embeds only the supplied fictional corpus, without changing indexes. */
    suspend fun scoreSynthetic(query: String, facts: List<VaultFact>): Map<String, Double>? = withContext(ownerDispatcher) {
        mutex.withLock {
            if (retryDeferred() || dev.chungjungsoo.gptmobile.data.localruntime.InferenceAdmission.isExclusiveBusy) return@withLock null
            try {
                val queryVector = embed(query)
                facts.associate { fact ->
                    currentCoroutineContext().ensureActive()
                    val vector = embed(text(fact))
                    val norm = kotlin.math.sqrt(queryVector.sumOf { it.toDouble() * it } * vector.sumOf { it.toDouble() * it })
                    fact.id to if (norm > 0) queryVector.indices.sumOf { queryVector[it].toDouble() * vector[it] } / norm else 0.0
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                unavailable(failure)
                null
            } catch (failure: LinkageError) {
                unavailable(failure)
                null
            }
        }
    }

    suspend fun indexDocument(document: dev.chungjungsoo.gptmobile.data.knowledge.KnowledgeDocument, chunks: List<dev.chungjungsoo.gptmobile.data.knowledge.KnowledgeChunk>) = withContext(ownerDispatcher) {
        mutex.withLock {
            if (retryDeferred()) return@withLock
            try {
                val box = box()
                val prefix = "doc:${document.id}:"
                val existing = box.query(MemoryVector_.factId.startsWith(prefix)).build().use { it.find() }.associateBy { it.factId }
                val scope = document.projectId?.let { "document:project:$it" } ?: "document:chat:${document.chatId}"
                val desired = chunks.map { "doc:${it.id}" }.toSet()
                box.remove(*existing.values.filter { it.factId !in desired }.map { it.id }.toLongArray())
                // No suspension while native readers/cursors are in use; cancellation is checked per chunk.
                chunks.forEach { chunk ->
                    currentCoroutineContext().ensureActive()
                    val hash = MessageDigest.getInstance("SHA-256").digest(chunk.text.encodeToByteArray()).joinToString("") { "%02x".format(it) }
                    val old = existing["doc:${chunk.id}"]
                    if (old?.fingerprint != hash || old.scope != scope) {
                        box.put(MemoryVector(old?.id ?: 0, "doc:${chunk.id}", scope, hash, embed(chunk.text)))
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                unavailable(failure)
            } catch (failure: LinkageError) {
                unavailable(failure)
            }
        }
    }

    suspend fun removeDocument(id: String) = withContext(ownerDispatcher) {
        mutex.withLock { box().query(MemoryVector_.factId.startsWith("doc:$id:")).build().use { it.remove() } }
    }

    suspend fun searchDocuments(query: String, chatId: Int, projectId: String?): Map<String, Double> {
        val scopes = listOfNotNull("document:chat:$chatId", projectId?.let { "document:project:$it" })
        return scopes.flatMap { search(query, it, 48, includePersonal = false).entries }
            .associate { it.key.removePrefix("doc:") to it.value }
    }

    /** Fact maintenance must never remove document RAG vectors from this shared index. */
    suspend fun clearFacts() = withContext(ownerDispatcher) {
        mutex.withLock {
            factVectors.clear()
            queryVectors.clear()
            clearEncryptedFactCache()
            if (store != null || File(context.noBackupFilesDir, "memory-vectors-use-qa-v1").exists()) {
                val vectors = box()
                vectors.remove(*vectors.all.filterNot { it.factId.startsWith("doc:") }.map { it.id }.toLongArray())
            }
            retryAfter = 0L
            _status.value = SemanticMemoryStatus()
        }
    }

    suspend fun clear() = withContext(ownerDispatcher) {
        mutex.withLock {
            factVectors.clear()
            queryVectors.clear()
            clearEncryptedFactCache()
            // Deletion failures must be visible; never report forgotten vectors as removed.
            if (store != null || File(context.noBackupFilesDir, "memory-vectors-use-qa-v1").exists()) box().removeAll()
            closeEmbedder("memory_cleared")
            retryAfter = 0L
            _status.value = SemanticMemoryStatus()
        }
    }

    /** Shares the app's idle/pressure lifecycle without interrupting native inference. */
    suspend fun releaseWhenIdle(idleMillis: Long = 180_000L, memoryPressure: Boolean = false, trimSignal: Int? = null) = withContext(ownerDispatcher) {
        if (!mutex.tryLock()) return@withContext
        try {
            val idleAge = android.os.SystemClock.elapsedRealtime() - lastUsed
            if (idleAge >= idleMillis) {
                val releaseReason = MemoryTrimPolicy.releaseReason(memoryPressure, trimSignal, idleMillis)
                if (embedder != null) {
                    dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record(
                        "Memory",
                        "EMBEDDING_RELEASE_POLICY · reason=$releaseReason · trimSignal=${trimSignal ?: "unreported"} · idleAgeMs=$idleAge · requiredIdleMs=$idleMillis · processCountersAreEngineFootprint=false"
                    )
                }
                // Preserve the existing trim cooldown without claiming every background
                // release proves low memory. Explicit reopen and idle release remain immediate.
                if (memoryPressure) {
                    retryAfter = maxOf(retryAfter, android.os.SystemClock.elapsedRealtime() + MemoryTrimPolicy.REACQUIRE_COOLDOWN_MS)
                    val detail = if (releaseReason == "background_trim") "Semantic recall paused after background cleanup; exact and topic recall remain active" else "Semantic recall paused for memory recovery; exact and topic recall remain active"
                    _status.value = _status.value.copy(available = false, detail = detail)
                }
                closeEmbedder(releaseReason)
                if (memoryPressure || idleMillis <= 0) {
                    factVectors.clear()
                    queryVectors.clear()
                    _status.value = _status.value.copy(indexed = 0)
                }
                store?.closeThreadResources()
                store?.close()
                store = null
            }
        } finally {
            mutex.unlock()
        }
    }

    private fun unavailable(failure: Throwable) {
        // Retrying every profile and recall cannot repair a broken release schema.
        // Other initialization errors get a cooldown; an explicit rebuild can retry.
        val schemaFailure = generateSequence(failure) { it.cause }.take(12).any {
            it is LinkageError || it.message.orEmpty().let { message -> "not found" in message && "Known fields" in message }
        }
        retryAfter = if (schemaFailure) Long.MAX_VALUE else android.os.SystemClock.elapsedRealtime() + 60_000L
        runCatching { closeEmbedder("initialization_failure") }
        AppLogRecorder.record("Memory", "SEMANTIC_ENGINE_FAILED · cause=${failure.javaClass.simpleName}", "E")
        _status.value = _status.value.copy(available = false, detail = "Semantic engine unavailable · exact and topic recall remain active")
    }

    private fun closeEmbedder(reason: String) {
        queryVectors.clear()
        companion.close()
        val engine = embedder ?: return
        try {
            engine.close()
            val systemMemory = android.app.ActivityManager.MemoryInfo().also { info ->
                (context.getSystemService(android.content.Context.ACTIVITY_SERVICE) as? android.app.ActivityManager)?.getMemoryInfo(info)
            }
            AppLogRecorder.checkpoint("Memory", "EMBEDDING_ENGINE_RELEASED · generation=$embedderGeneration · reason=$reason · liveHandles=0 · processPssKb=${android.os.Debug.getPss()} · nativeHeapAllocatedBytes=${android.os.Debug.getNativeHeapAllocatedSize()} · systemAvailBytes=${systemMemory.availMem} · lowMemory=${systemMemory.lowMemory} · lowMemoryThresholdBytes=${systemMemory.threshold} · memoryAttribution=process_not_engine")
        } finally {
            embedder = null
            lastReleaseReason = reason
        }
    }

    private fun clearEncryptedFactCache() {
        File(context.noBackupFilesDir, "memory-fact-cache-v1").listFiles().orEmpty().forEach {
            check(it.delete() || !it.exists()) { "Cannot remove cached memory vector." }
        }
    }

    private fun retryDeferred() = !RuntimePlugin.MEMORY.available || android.os.SystemClock.elapsedRealtime() < retryAfter

    private fun text(fact: VaultFact): String {
        val meaning = fact.meaning ?: return "${fact.fact.entity.name} ${fact.fact.relation.relationType.lowercase().replace('_', ' ')} ${fact.fact.target.name}"
        return listOfNotNull(
            fact.fact.entity.name,
            fact.fact.relation.relationType.lowercase().replace('_', ' '),
            fact.fact.target.name,
            meaning.kind.lowercase().replace('_', ' '),
            meaning.intent,
            meaning.rationale,
            meaning.expectedBehavior,
            meaning.failure
        ).joinToString(" ")
    }
    private fun fingerprint(fact: VaultFact) = MessageDigest.getInstance("SHA-256").digest(text(fact).encodeToByteArray()).joinToString("") { "%02x".format(it) }
}
