package dev.chungjungsoo.gptmobile.data.github

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.agent.ReplayJsonBytes
import dev.chungjungsoo.gptmobile.data.agent.ReplayUtf8
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable
data class GitHubTaskSnapshot(
    val accountId: String,
    val connectionUid: String,
    val conversationId: String,
    val taskId: String,
    val owner: String,
    val repo: String,
    val ref: String,
    val commitSha: String,
    val treeSha: String,
    val evidenceHandles: List<String> = emptyList(),
    val stagedPatchId: String? = null,
    val updatedAt: Long = System.currentTimeMillis()
)

internal class GitHubCheckpointStorageFailure(val reason: Reason, cause: Throwable? = null) :
    IllegalStateException(
        "GITHUB_CHECKPOINT_${reason.name}: The claim checkpoint could not be durably retained or read. Inspect application storage before continuing.",
        cause
    ) {
    enum class Reason { CAPACITY, IO, CORRUPT }
}

/** Encrypted cache bodies and separate hashed publication fences; temporary sessions stay in memory. */
@Singleton
class GitHubRepositoryStateStore private constructor(private val directoryProvider: () -> File?, private val vault: SecretVault?, private val publicationClaimLimit: Int = MAX_PUBLICATION_CLAIMS, private val protectedCapacityBytes: Long = MAX_PROTECTED_BYTES) {
    @Inject constructor(@ApplicationContext context: Context, vault: SecretVault) : this({ File(context.noBackupFilesDir, "github-repository-state") }, vault)
    constructor(directory: File? = null, publicationClaimLimit: Int = MAX_PUBLICATION_CLAIMS, protectedCapacityBytes: Long = MAX_PROTECTED_BYTES) : this({ directory }, null, publicationClaimLimit, protectedCapacityBytes)
    init {
        require(publicationClaimLimit > 0)
        require(protectedCapacityBytes in MAX_PROTECTED_RECORD_BYTES.toLong()..MAX_PROTECTED_BYTES)
    }
    internal val comparisonRefusals = GitHubComparisonRefusals()
    private val mutex = Mutex()
    private val directory: File? by lazy(directoryProvider)
    private val values = LinkedHashMap<String, JsonObject>(16, 0.75f, true)
    private val memoryCharges = mutableMapOf<String, Int>()
    private var memoryBytes = 0
    private val protectedValues = linkedMapOf<String, JsonObject>()
    private val reservations = mutableSetOf<String>()
    private var legacyReceiptsMigrated = false
    private val sourceWorkingSets = LinkedHashMap<String, Set<String>>(8, 0.75f, true)
    private val sourceUsage = mutableMapOf<String, Pair<Long, Int>>()

    // Publication fences are authority, not cache. A pruned receipt must never
    // turn the same execution into a new write. Markers contain only hashed IDs.
    private val publicationClaims = LinkedHashSet<String>()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /** Existence only: index coverage must not decode every retained source body. */
    suspend fun contains(scope: String, key: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val identity = "$scope:$key"
            if (protectedValues.containsKey(identity)) return@withLock true
            if (protectedFile(identity)?.isFile == true) return@withLock true
            if (savedViewFile(identity, key)?.isFile == true) return@withLock true
            if (sourceFile(identity, key)?.isFile == true) return@withLock true
            if (values.containsKey(identity)) return@withLock true
            val legacy = directory?.let { File(it, digest(identity) + ".record") }
            if (legacy?.isFile == true && legacy.length() in 1..MAX_RECORD_BYTES.toLong()) return@withLock true
            claimCheckpoint(identity, key) != null
        }
    }

    /** Inventory checks share one dispatcher hop and lock; no source body is decoded. */
    internal suspend fun presentKeys(scope: String, keys: Collection<String>, requireRetained: Boolean = false): Set<String> = withContext(Dispatchers.IO) {
        val active = kotlinx.coroutines.currentCoroutineContext()
        mutex.withLock {
            keys.filterTo(linkedSetOf()) { key ->
                active.ensureActive()
                val identity = "$scope:$key"
                ((!requireRetained || directory == null) && (values.containsKey(identity) || protectedValues.containsKey(identity))) ||
                    protectedFile(identity)?.let { it.isFile && (!requireRetained || it.length() in 1..MAX_PROTECTED_RECORD_BYTES.toLong()) } == true ||
                    savedViewFile(identity, key)?.let { it.isFile && (!requireRetained || it.length() in 1..MAX_RECORD_BYTES.toLong()) } == true ||
                    sourceFile(identity, key)?.let { it.isFile && (!requireRetained || it.length() in 1..MAX_RECORD_BYTES.toLong()) } == true ||
                    directory?.let { File(it, digest(identity) + ".record").let { file -> file.isFile && file.length() in 1..MAX_RECORD_BYTES.toLong() } } == true ||
                    claimCheckpoint(identity, key) != null
            }
        }
    }

    /** A memory hit does not prove that a cache body survived persistent-store pruning. */
    internal suspend fun containsRetainedBody(scope: String, key: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val identity = "$scope:$key"
            val dir = directory
            if (dir == null) {
                values.containsKey(identity)
            } else {
                savedViewFile(identity, key)?.let {
                    if (it.isFile && it.length() in 1..MAX_RECORD_BYTES.toLong()) return@withLock true
                }
                sourceFile(identity, key)?.let {
                    if (it.isFile && it.length() in 1..MAX_RECORD_BYTES.toLong()) return@withLock true
                }
                File(dir, digest(identity) + ".record").let { it.isFile && it.length() in 1..MAX_RECORD_BYTES.toLong() }
            }
        }
    }

    suspend fun read(scope: String, key: String): JsonObject? = withContext(Dispatchers.IO) {
        mutex.withLock { readLocked(scope, key) }
    }

    /** Cache generations must observe another client's durable invalidation, not a memory copy. */
    internal suspend fun readSourceGeneration(scope: String, key: String): JsonObject? = withContext(Dispatchers.IO) {
        require(key.startsWith("source-diff:authority:"))
        mutex.withLock {
            if (directory != null) {
                val identity = "$scope:$key"
                values.remove(identity)
                memoryBytes -= memoryCharges.remove(identity) ?: 0
            }
            readLocked(scope, key)
        }
    }

    suspend fun write(scope: String, key: String, value: JsonObject) = withContext(Dispatchers.IO) {
        mutex.withLock {
            writeWithCheckpointErrors(key) { writeLocked(scope, key, value) }
        }
    }

    internal suspend fun retainSavedViewBody(scope: String, id: String, create: () -> JsonObject): JsonObject = withContext(Dispatchers.IO) {
        mutex.withLock {
            val key = "saved-view-body:$id"
            val identity = "$scope:$key"
            readLocked(scope, key) ?: run {
                val legacy = directory?.let { File(it, digest(identity) + ".record") }
                check(savedViewFile(identity, key)?.exists() != true && legacy?.exists() != true) {
                    "GITHUB_SAVED_RESULT_BODY_UNREADABLE: preserve the original read receipt."
                }
                create().also { writeLocked(scope, key, it) }
            }
        }
    }

    /**
     * Restore a body only after the caller has verified its immutable source and
     * saved layout against the issued access record. A readable body is never
     * overwritten, including one installed by a concurrent recovery.
     */
    internal suspend fun restoreVerifiedSavedViewBody(scope: String, id: String, body: JsonObject): JsonObject = withContext(Dispatchers.IO) {
        require(runCatching { java.util.UUID.fromString(id) }.isSuccess)
        mutex.withLock {
            val key = "saved-view-body:$id"
            val identity = "$scope:$key"
            readLocked(scope, key) ?: body.also {
                // writeSavedViewLocked uses a synced temporary file and atomic
                // rename. This also repairs an unreadable authenticated record.
                writeSavedViewLocked(identity, key, it)
            }
        }
    }

    /** Update metadata without losing another session's selected revision or evidence handles. */
    suspend fun update(scope: String, key: String, transform: (JsonObject?) -> JsonObject): JsonObject = withContext(Dispatchers.IO) {
        mutex.withLock {
            transform(readLocked(scope, key)).also { value ->
                writeWithCheckpointErrors(key) { writeLocked(scope, key, value) }
            }
        }
    }

    private suspend fun writeWithCheckpointErrors(key: String, write: suspend () -> Unit) {
        try {
            write()
        } catch (failure: java.io.IOException) {
            if (isClaimCheckpoint(key)) throw GitHubCheckpointStorageFailure(GitHubCheckpointStorageFailure.Reason.IO, failure)
            throw failure
        }
    }

    private suspend fun readLocked(scope: String, key: String): JsonObject? {
        migrateLegacyReceipts()
        val identity = "$scope:$key"
        protectedValues[identity]?.let { return it }
        val protected = protectedFile(identity)?.takeIf { it.isFile }
        if (protected != null) {
            if (protected.length() !in 1..MAX_PROTECTED_RECORD_BYTES.toLong()) return claimCheckpoint(identity, key)
            return runCatching { json.parseToJsonElement(crypt(identity, protected.readBytes(), false).decodeToString()) as? JsonObject }.getOrNull() ?: claimCheckpoint(identity, key)
        }
        savedViewFile(identity, key)?.takeIf { it.isFile }?.let { file ->
            if (file.length() !in 1..MAX_RECORD_BYTES.toLong()) {
                if (isClaimCheckpoint(key)) throw GitHubCheckpointStorageFailure(GitHubCheckpointStorageFailure.Reason.CORRUPT)
                return null
            }
            val restored = try {
                json.parseToJsonElement(crypt(identity, file.readBytes(), false).decodeToString()) as? JsonObject
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: java.io.IOException) {
                if (isClaimCheckpoint(key)) throw GitHubCheckpointStorageFailure(GitHubCheckpointStorageFailure.Reason.IO, failure)
                null
            } catch (failure: Exception) {
                if (isClaimCheckpoint(key)) throw GitHubCheckpointStorageFailure(GitHubCheckpointStorageFailure.Reason.CORRUPT, failure)
                null
            } ?: run {
                if (isClaimCheckpoint(key)) throw GitHubCheckpointStorageFailure(GitHubCheckpointStorageFailure.Reason.CORRUPT)
                return null
            }
            remember(identity, restored, file.length().toInt())
            return restored
        }
        sourceFile(identity, key)?.takeIf { it.isFile }?.let { file ->
            if (file.length() !in 1..MAX_RECORD_BYTES.toLong()) return null
            values[identity]?.let {
                file.setLastModified(System.currentTimeMillis())
                return it
            }
            var plainBytes = 0
            val restored = runCatching {
                val plain = sourcePlain(crypt(identity, file.readBytes(), false))
                plainBytes = plain.size
                json.parseToJsonElement(plain.decodeToString()) as? JsonObject
            }.getOrNull() ?: return null
            file.setLastModified(System.currentTimeMillis())
            remember(identity, restored, plainBytes)
            return restored
        }
        values[identity]?.let { cached ->
            if (isSavedViewKey(key) && directory != null) {
                writeSavedViewLocked(identity, key, cached)
            } else if (sourceFile(identity, key) != null) {
                writeSourceLocked(identity, key, cached, cached.toString().encodeToByteArray())
            }
            return cached
        }
        val file = directory?.let { File(it, digest(identity) + ".record") } ?: return claimCheckpoint(identity, key)
        if (!file.isFile) return claimCheckpoint(identity, key)
        if (file.length() !in 1..MAX_RECORD_BYTES.toLong()) {
            if (isClaimCheckpoint(key)) throw GitHubCheckpointStorageFailure(GitHubCheckpointStorageFailure.Reason.CORRUPT)
            return claimCheckpoint(identity, key)
        }
        val value = try {
            val raw = file.readBytes()
            json.parseToJsonElement(crypt(identity, raw, false).decodeToString()) as? JsonObject
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: java.io.IOException) {
            if (isClaimCheckpoint(key)) throw GitHubCheckpointStorageFailure(GitHubCheckpointStorageFailure.Reason.IO, failure)
            return null
        } catch (failure: Exception) {
            if (isClaimCheckpoint(key)) throw GitHubCheckpointStorageFailure(GitHubCheckpointStorageFailure.Reason.CORRUPT, failure)
            return claimCheckpoint(identity, key)
        } ?: run {
            if (isClaimCheckpoint(key)) throw GitHubCheckpointStorageFailure(GitHubCheckpointStorageFailure.Reason.CORRUPT)
            return claimCheckpoint(identity, key)
        }
        if (isSavedViewKey(key)) {
            // Legacy cache-backed saved results are migrated before LRU pruning.
            writeSavedViewLocked(identity, key, value)
        } else if (sourceFile(identity, key) != null) {
            // Preserve the encrypted identity/AAD while lazily moving old source caches.
            writeSourceLocked(identity, key, value, value.toString().encodeToByteArray())
        } else {
            remember(identity, value, file.length().toInt())
        }
        file.setLastModified(System.currentTimeMillis())
        return value
    }

    private suspend fun writeLocked(scope: String, key: String, value: JsonObject) {
        migrateLegacyReceipts()
        val identity = "$scope:$key"
        if (isSavedViewKey(key)) {
            writeSavedViewLocked(identity, key, value)
            return
        }
        require(ReplayJsonBytes.countUpTo(value, MAX_RECORD_BYTES - 28) <= MAX_RECORD_BYTES - 28) { "GitHub state record exceeds its byte budget." }
        if (CLAIM_KEY.matches(key)) {
            require(ReplayJsonBytes.countUpTo(value, MAX_PROTECTED_RECORD_BYTES - 28) <= MAX_PROTECTED_RECORD_BYTES - 28) {
                "GITHUB_RECEIPT_CAPACITY: critical receipt exceeds its reserved allowance; reconcile the existing claim."
            }
        }
        val plain = value.toString().encodeToByteArray()
        require(plain.size <= MAX_RECORD_BYTES - 28) { "GitHub state record exceeds its byte budget." }
        if (CLAIM_KEY.matches(key)) {
            writeProtectedLocked(identity, key, value, plain)
            return
        }
        if (sourceTier(key) != null) {
            writeSourceLocked(identity, key, value, plain)
            return
        }
        retainPublicationClaim(identity, key)
        val (protectedBytes, protectedCount) = protectedUsage()
        if (protectedBytes + plain.size + 28 > MAX_DISK_BYTES || protectedCount >= MAX_RECORDS) {
            // Read caches can be session-only when the durable tier is full.
            // containsRetainedBody still reports false, so saved-view receipts
            // cannot claim persistence that did not happen.
            remember(identity, value, plain.size)
            return
        }
        directory?.let { dir ->
            check(dir.isDirectory || dir.mkdirs())
            val target = File(dir, digest(identity) + ".record")
            val temp = File.createTempFile("record-", ".tmp", dir)
            try {
                temp.outputStream().use {
                    it.write(crypt(identity, plain, true))
                    it.flush()
                    it.fd.sync()
                }
                check(temp.renameTo(target)) { "Could not atomically retain GitHub task state." }
            } finally {
                temp.delete()
            }
            pruneCachedRecords(target)
        }
        remember(identity, value, plain.size)
    }

    suspend fun remove(scope: String, key: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            require(!CLAIM_KEY.matches(key)) { "Execution receipts require explicit app-data erasure; cache cleanup cannot remove them." }
            val identity = "$scope:$key"
            values.remove(identity)
            memoryBytes -= memoryCharges.remove(identity) ?: 0
            savedViewFile(identity, key)?.delete()
            sourceFile(identity, key)?.delete()
            sourceTier(key)?.let(sourceUsage::remove)
            directory?.let { File(it, digest(identity) + ".record").delete() }
            Unit
        }
    }

    private fun protectedFile(identity: String): File? = directory?.let { File(File(it, "execution-receipts"), digest(identity) + ".record") }

    private fun sourceTier(key: String): String? = when {
        key.startsWith("blob:") || key.startsWith("source-diff:") -> "source-blobs"
        key.startsWith("phone-graph:") || key.startsWith("source-symbols:") || key.startsWith("source-literal:") || key.startsWith("task-context:") -> "source-index"
        else -> null
    }

    private fun sourceFile(identity: String, key: String): File? = sourceTier(key)?.let { tier ->
        directory?.let { File(File(it, tier), digest(identity) + ".record") }
    }

    /** Source/index eviction never competes with execution, saved-result or user-input retention. */
    private suspend fun writeSourceLocked(identity: String, key: String, value: JsonObject, plain: ByteArray) {
        val target = sourceFile(identity, key)
        if (target == null) {
            remember(identity, value, plain.size)
            return
        }
        val dir = requireNotNull(target.parentFile)
        check(dir.isDirectory || dir.mkdirs()) { "GITHUB_SOURCE_CACHE_UNAVAILABLE: source storage unavailable" }
        val usage = sourceUsage.getOrPut(dir.name) {
            val entries = dir.listFiles { it.extension == "record" }.orEmpty()
            entries.sumOf { it.length() } to entries.size
        }
        val previousBytes = target.takeIf { it.isFile }?.length() ?: 0L
        val temporary = File.createTempFile("source-", ".tmp", dir)
        try {
            java.io.FileOutputStream(temporary).use { stream ->
                val compressed = ByteArrayOutputStream().use { output ->
                    output.write(byteArrayOf(71, 72, 83, 49))
                    GZIPOutputStream(output).use { it.write(plain) }
                    output.toByteArray()
                }
                stream.write(crypt(identity, if (compressed.size < plain.size) compressed else plain, true))
                stream.fd.sync()
            }
            check(temporary.renameTo(target)) { "Could not atomically retain repository source." }
            java.nio.channels.FileChannel.open(dir.toPath(), java.nio.file.StandardOpenOption.READ).use { it.force(true) }
            // Delete the legacy body only after the replacement is durable.
            directory?.let { File(it, digest(identity) + ".record").delete() }
            sourceUsage[dir.name] = usage.first - previousBytes + target.length() to usage.second + if (previousBytes == 0L) 1 else 0
            pruneSourceRecords(dir, target)
        } catch (failure: Exception) {
            // An atomic rename may have succeeded before a later fsync failed.
            sourceUsage.remove(dir.name)
            throw failure
        } finally {
            temporary.delete()
        }
        remember(identity, value, plain.size)
    }

    /** Compression lives inside encryption; old uncompressed tier records remain readable. */
    private fun sourcePlain(bytes: ByteArray): ByteArray {
        if (bytes.size < 4 || !bytes.copyOfRange(0, 4).contentEquals(byteArrayOf(71, 72, 83, 49))) return bytes
        return GZIPInputStream(ByteArrayInputStream(bytes, 4, bytes.size - 4)).use { input ->
            ByteArrayOutputStream().use { output ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(output.size() + count <= MAX_RECORD_BYTES - 28) { "Repository source record exceeds its decoded bound." }
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
        }
    }

    private fun pruneSourceRecords(dir: File, keep: File) {
        val index = dir.name == "source-index"
        val byteLimit = if (index) MAX_SOURCE_INDEX_BYTES else MAX_SOURCE_BLOB_BYTES
        val recordLimit = if (index) MAX_SOURCE_INDEX_RECORDS else MAX_SOURCE_BLOB_RECORDS
        val usage = sourceUsage[dir.name] ?: return
        if (usage.first <= byteLimit && usage.second <= recordLimit) return
        val pinned = sourceWorkingSets.values.flatten().toSet()
        val entries = dir.listFiles { it.extension == "record" }.orEmpty()
            .sortedWith(compareBy<File> { it.nameWithoutExtension in pinned }.thenBy { it.lastModified() })
        var bytes = entries.sumOf { it.length() }
        var count = entries.size
        for (entry in entries) {
            if (bytes <= byteLimit && count <= recordLimit) break
            if (entry == keep) continue
            val length = entry.length()
            if (entry.delete()) {
                bytes -= length
                count--
            }
        }
        sourceUsage[dir.name] = bytes to count
    }

    /** A bounded preference, not an unbounded pin: hard disk quotas always win. */
    internal suspend fun retainSourceWorkingSet(scope: String, keys: Collection<String>) = withContext(Dispatchers.IO) {
        mutex.withLock {
            sourceWorkingSets[scope] = keys.filter { sourceTier(it) != null }.take(96).map { digest("$scope:$it") }.toSet()
            while (sourceWorkingSets.size > 8) sourceWorkingSets.remove(sourceWorkingSets.keys.first())
        }
    }

    internal suspend fun sourceStorageStatus(): JsonObject = withContext(Dispatchers.IO) {
        mutex.withLock {
            fun count(tier: String) = directory?.let { File(it, tier).listFiles { file -> file.extension == "record" }.orEmpty().size } ?: 0
            buildJsonObject {
                put("persistent", directory != null)
                put("source_records", count("source-blobs"))
                put("index_records", count("source-index"))
                put("source_capacity_bytes", MAX_SOURCE_BLOB_BYTES)
                put("index_capacity_bytes", MAX_SOURCE_INDEX_BYTES)
                put("source_capacity_records", MAX_SOURCE_BLOB_RECORDS)
                put("index_capacity_records", MAX_SOURCE_INDEX_RECORDS)
                put("scope", "ACCOUNT_REPOSITORY_IMMUTABLE_BLOBS")
                put("usage_scope", "DEVICE_CACHE_TOTALS")
                put("eviction", "BOUNDED_WORKING_SET_THEN_LRU")
                put("execution_receipts_separate", true)
            }
        }
    }

    private fun isClaimCheckpoint(key: String): Boolean =
        key.startsWith("claim_extraction_current_") || key.startsWith("claim_extraction_window_")

    private fun isSavedViewKey(key: String): Boolean =
        key.startsWith("saved-view-body:") || key.startsWith("saved-view-access:") || key.startsWith("user-input:") || key.startsWith("choice-receipts:") || isClaimCheckpoint(key)

    private fun savedViewFile(identity: String, key: String): File? =
        if (isSavedViewKey(key)) {
            directory?.let {
                File(
                    File(
                        it,
                        if (isClaimCheckpoint(key)) {
                            "claim-checkpoints"
                        } else if (key.startsWith("user-input:")) {
                            "user-input"
                        } else if (key.startsWith("choice-receipts:")) {
                            "choice-receipts"
                        } else {
                            "saved-results"
                        }
                    ),
                    digest(identity) + ".record"
                )
            }
        } else {
            null
        }

    /** Durable reads and user inputs have separate quotas; LRU pruning cannot discard either. */
    private suspend fun writeSavedViewLocked(identity: String, key: String, value: JsonObject) {
        val limit = MAX_RECORD_BYTES - 28
        require(ReplayJsonBytes.countUpTo(value, limit) <= limit) { "GitHub state record exceeds its byte budget." }
        // Preserve the existing compact JSON serialization and AES-GCM wire format.
        // Measure before encoding, and do not retain a second full plaintext or ciphertext array.
        val plain = value.toString()
        val plainBytes = ReplayUtf8.byteCount(plain)
        require(plainBytes <= limit) { "GitHub state record exceeds its byte budget." }
        val file = savedViewFile(identity, key)
        if (file == null) {
            remember(identity, value, plainBytes.toInt())
            return
        }
        val dir = requireNotNull(file.parentFile)
        if (!dir.isDirectory && !dir.mkdirs() && isClaimCheckpoint(key)) {
            throw GitHubCheckpointStorageFailure(GitHubCheckpointStorageFailure.Reason.IO)
        }
        check(dir.isDirectory || dir.mkdirs()) { "GITHUB_SAVED_RESULT_CAPACITY: saved-view storage unavailable" }
        val entries = dir.listFiles { candidate -> candidate.extension == "record" }.orEmpty()
        val previousBytes = file.takeIf { it.isFile }?.length() ?: 0L
        val storedBytes = entries.sumOf { it.length() }
        val nextBytes = plainBytes + 28L
        val input = key.startsWith("user-input:")
        val choices = key.startsWith("choice-receipts:")
        val capacity = if (input) {
            MAX_USER_INPUT_BYTES
        } else if (choices) {
            MAX_CHOICE_RECEIPT_BYTES
        } else {
            MAX_SAVED_VIEW_BYTES
        }
        val records = if (input) 64 else MAX_SAVED_VIEW_RECORDS
        val fits =
            storedBytes - previousBytes + nextBytes <= capacity &&
                (previousBytes > 0 || entries.size < records)
        if (!fits && isClaimCheckpoint(key)) throw GitHubCheckpointStorageFailure(GitHubCheckpointStorageFailure.Reason.CAPACITY)
        check(fits) {
            if (input || choices) {
                "GITHUB_USER_INPUT_CAPACITY: the choice could not be saved. Existing answers remain retained; retry after freeing application storage."
            } else {
                "GITHUB_SAVED_RESULT_CAPACITY: durable saved result quota reached. " +
                    "Preserve the original read receipt and use a fresh authorized read; never replay a mutation."
            }
        }
        val temp = File.createTempFile("saved-result-", ".tmp", dir)
        try {
            java.io.FileOutputStream(temp).use { stream ->
                writeSavedViewCiphertext(identity, plain, stream)
                stream.fd.sync()
            }
            check(temp.length() == plainBytes + if (vault == null) 0L else 28L) { "Saved result ciphertext length mismatch." }
            if (!temp.renameTo(file)) throw java.io.IOException("Could not atomically preserve the GitHub saved result.")
            java.nio.channels.FileChannel.open(dir.toPath(), java.nio.file.StandardOpenOption.READ).use {
                it.force(true)
            }
        } finally {
            temp.delete()
        }
        remember(identity, value, plainBytes.toInt())
    }

    /** Same IV + ciphertext + authentication tag layout as existing records. */
    private suspend fun writeSavedViewCiphertext(identity: String, plain: String, stream: OutputStream) {
        val secrets = vault
        if (secrets == null) {
            ReplayUtf8.forEachEncodedChunk(plain) { stream.write(it) }
            return
        }
        val key = secrets.read(KEY) ?: ByteArray(32).also {
            SecureRandom().nextBytes(it)
            secrets.put(KEY, it)
        }
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
            cipher.updateAAD(identity.encodeToByteArray())
            check(cipher.iv.size == 12) { "Unexpected saved result encryption IV length." }
            stream.write(cipher.iv)
            ReplayUtf8.forEachEncodedChunk(plain) { chunk ->
                cipher.update(chunk)?.let { stream.write(it) }
            }
            stream.write(cipher.doFinal())
        } finally {
            key.fill(0)
        }
    }

    /** Reservations are installed before the publication fence and before any HTTP dispatch. */
    private suspend fun writeProtectedLocked(identity: String, key: String, value: JsonObject, plain: ByteArray) {
        require(plain.size + 28 <= MAX_PROTECTED_RECORD_BYTES) { "GITHUB_RECEIPT_CAPACITY: critical receipt exceeds its reserved allowance; reconcile the existing claim." }
        val target = protectedFile(identity)
        val running = value["status"] in setOf(kotlinx.serialization.json.JsonPrimitive("RUNNING"), kotlinx.serialization.json.JsonPrimitive("RECONCILE_REQUIRED"))
        val reservation = target?.let { File(it.parentFile, it.nameWithoutExtension + ".reserved") }
        val wasReserved = if (reservation == null) identity in reservations else reservation.isFile
        val priorBytes = target?.takeIf { it.isFile }?.length() ?: protectedValues[identity]?.toString()?.encodeToByteArray()?.size?.toLong()?.plus(28) ?: 0
        val priorCharge = maxOf(priorBytes, if (wasReserved) MAX_PROTECTED_RECORD_BYTES.toLong() else 0)
        val nextCharge = if (running) MAX_PROTECTED_RECORD_BYTES.toLong() else plain.size + 28L
        val (used, count) = protectedUsage()
        check((used - priorCharge + nextCharge <= protectedCapacityBytes || priorCharge > 0 && nextCharge <= priorCharge) && (priorCharge > 0 || count < MAX_RECORDS)) {
            "GITHUB_RECEIPT_CAPACITY: durable critical-receipt capacity reached. Existing write receipts remain available; no new write was dispatched."
        }
        if (target == null) {
            retainPublicationClaim(identity, key)
            if (running) reservations += identity else reservations -= identity
            protectedValues[identity] = value
            return
        }
        val dir = requireNotNull(target.parentFile)
        check(dir.isDirectory || dir.mkdirs())
        if (running && !wasReserved) {
            java.io.FileOutputStream(requireNotNull(reservation)).use { it.fd.sync() }
            java.nio.channels.FileChannel.open(dir.toPath(), java.nio.file.StandardOpenOption.READ).use { it.force(true) }
        }
        pruneCachedRecords()
        // A full protected tier cannot issue a claim and cannot evict another
        // mutation's result. Completed rows release unused reserved bytes.
        retainPublicationClaim(identity, key)
        val temp = File.createTempFile("receipt-", ".tmp", dir)
        try {
            java.io.FileOutputStream(temp).use {
                it.write(crypt(identity, plain, true))
                it.fd.sync()
            }
            check(temp.renameTo(target)) { "Could not atomically retain critical GitHub receipt." }
            java.nio.channels.FileChannel.open(dir.toPath(), java.nio.file.StandardOpenOption.READ).use { it.force(true) }
            if (!running) reservation?.delete()
            pruneCachedRecords()
        } finally {
            temp.delete()
        }
    }

    private fun pruneCachedRecords(keep: File? = null) {
        val dir = directory ?: return
        val (protectedBytes, protectedCount) = protectedUsage()
        val records = dir.listFiles { file -> file.extension == "record" }.orEmpty().sortedBy { it.lastModified() }
        var total = records.sumOf { it.length() }
        var count = records.size
        for (record in records) {
            if (total <= MAX_DISK_BYTES - protectedBytes && count <= MAX_RECORDS - protectedCount) break
            if (record == keep) continue
            val size = record.length()
            if (record.delete()) {
                total -= size
                count--
            }
        }
    }

    private fun protectedUsage(): Pair<Long, Int> {
        val dir = directory?.let { File(it, "execution-receipts") }
        if (dir == null) {
            val ids = protectedValues.keys + reservations
            return ids.sumOf { id ->
                maxOf(protectedValues[id]?.toString()?.encodeToByteArray()?.size?.toLong()?.plus(28) ?: 0, if (id in reservations) MAX_PROTECTED_RECORD_BYTES.toLong() else 0)
            } to ids.size
        }
        val files = dir.listFiles { file -> file.extension in setOf("record", "reserved") }.orEmpty().groupBy { it.nameWithoutExtension }
        return files.values.sumOf { group ->
            maxOf(group.filter { it.extension == "record" }.sumOf { it.length() }, if (group.any { it.extension == "reserved" }) MAX_PROTECTED_RECORD_BYTES.toLong() else 0)
        } to files.size
    }

    /** Upgrade old encrypted execution bodies before ordinary cache pruning can reach them. */
    private fun migrateLegacyReceipts() {
        if (legacyReceiptsMigrated) return
        val dir = directory
        if (dir != null) {
            val claims = File(dir, "publication-claims")
            val protected = File(dir, "execution-receipts")
            val records = dir.listFiles { file -> file.name.matches(Regex("[a-f0-9]{64}[.]record")) }.orEmpty()
            for ((prefix, group) in records.groupBy { it.name.take(2) }) {
                // At most one archive prefix is decoded at a time. Encrypted
                // bodies move unchanged; their identity/AAD remains identical.
                val archived = archivedClaims(claims, prefix)
                for (record in group) {
                    val id = record.nameWithoutExtension
                    if (!File(claims, "$id.claim").isFile && id !in archived) continue
                    check(protected.isDirectory || protected.mkdirs())
                    val target = File(protected, record.name)
                    check(record.length() <= MAX_PROTECTED_RECORD_BYTES) { "Legacy GitHub critical receipt exceeds its recovery bound; preserve it for reconciliation." }
                    if (!target.exists()) check(record.renameTo(target)) { "Could not protect the legacy GitHub execution receipt." }
                }
            }
            if (protected.isDirectory) {
                java.nio.channels.FileChannel.open(protected.toPath(), java.nio.file.StandardOpenOption.READ).use { it.force(true) }
                java.nio.channels.FileChannel.open(dir.toPath(), java.nio.file.StandardOpenOption.READ).use { it.force(true) }
            }
        }
        legacyReceiptsMigrated = true
    }

    /** Cache cleanup removes bodies, never authority. Only explicit app-data erasure removes fences. */
    private fun claimCheckpoint(identity: String, key: String): JsonObject? {
        if (!CLAIM_KEY.matches(key)) return null
        val id = digest(identity)
        if (id !in publicationClaims && directory?.let { File(File(it, "publication-claims"), "$id.claim").isFile || archivedClaims(File(it, "publication-claims"), id.take(2)).contains(id) } != true) return null
        return buildJsonObject {
            put("schema_version", 1)
            put("execution_id", key.substringAfter(':'))
            put("status", "RECONCILE_REQUIRED")
            put("receipt_available", false)
            put("reason", "The publication fence remains, but its cached receipt is unavailable. Reconcile remote state; do not repeat this write.")
        }
    }

    private fun retainPublicationClaim(identity: String, key: String) {
        if (!CLAIM_KEY.matches(key)) return
        val id = digest(identity)
        if (id in publicationClaims) return
        val marker = directory?.let { File(it, "publication-claims") }?.let { dir ->
            check(dir.isDirectory || dir.mkdirs())
            File(dir, "$id.claim")
        }
        if (marker?.isFile != true && (marker == null || id !in archivedClaims(marker.parentFile!!, id.take(2)))) {
            var count = marker?.parentFile?.listFiles { file -> file.extension == "claim" }?.size ?: publicationClaims.size
            if (marker != null && count >= publicationClaimLimit) {
                compactClaims(marker.parentFile!!)
                count = marker.parentFile!!.listFiles { file -> file.extension == "claim" }?.size ?: 0
            }
            check(count < publicationClaimLimit) { "GITHUB_PUBLICATION_CLAIM_CAPACITY: durable write-fence capacity reached. Read-only operations remain available; no new write was dispatched. Existing fences were not discarded." }
            if (marker != null) {
                check(marker.createNewFile()) { "Publication fence changed; reconcile the saved execution before retrying." }
                java.io.FileOutputStream(marker, true).use { it.fd.sync() }
                java.nio.channels.FileChannel.open(marker.parentFile!!.toPath(), java.nio.file.StandardOpenOption.READ).use { it.force(true) }
            }
        }
        publicationClaims += id
        if (directory != null) while (publicationClaims.size > 4096) publicationClaims.remove(publicationClaims.first())
    }

    private fun archivedClaims(dir: File, prefix: String): Set<String> {
        val file = File(dir, "$prefix.archive")
        if (!file.exists()) return emptySet()
        val lines = file.readLines()
        val body = lines.dropLast(1)
        check(body.all { it.matches(Regex("[a-f0-9]{64}")) } && lines.lastOrNull() == "sha256:" + digest(body.joinToString("\n"))) { "GITHUB_PUBLICATION_ARCHIVE_INVALID: write fences require recovery. No new write was dispatched." }
        return body.toSet()
    }

    /** Install and sync the complete deduplication index before deleting any individual marker. */
    private fun compactClaims(dir: File) {
        dir.listFiles { file -> file.name.matches(Regex("[a-f0-9]{64}[.]claim")) }.orEmpty().groupBy { it.name.take(2) }.forEach { (prefix, files) ->
            val ids = (archivedClaims(dir, prefix) + files.map { it.nameWithoutExtension }).sorted()
            val body = ids.joinToString("\n")
            val temp = File.createTempFile("claims-", ".tmp", dir)
            try {
                java.io.FileOutputStream(temp).use { stream ->
                    stream.write((body + "\nsha256:" + digest(body) + "\n").encodeToByteArray())
                    stream.fd.sync()
                }
                check(temp.renameTo(File(dir, "$prefix.archive"))) { "Could not archive publication fences safely." }
                java.nio.channels.FileChannel.open(dir.toPath(), java.nio.file.StandardOpenOption.READ).use { it.force(true) }
                files.forEach { check(it.delete()) { "Publication fence archived; marker cleanup needs retry." } }
            } finally {
                temp.delete()
            }
        }
    }

    suspend fun publicationCapacity(): JsonObject = withContext(Dispatchers.IO) {
        mutex.withLock {
            val dir = directory?.let { File(it, "publication-claims") }
            buildJsonObject {
                put("active", dir?.listFiles { it.extension == "claim" }?.size ?: publicationClaims.size)
                put("active_capacity", publicationClaimLimit)
                put("archived", dir?.listFiles { it.extension == "archive" }?.sumOf { archivedClaims(dir, it.nameWithoutExtension).size } ?: 0)
                put("automatic_safe_compaction", directory != null)
                put("deduplication_preserved", true)
                put("critical_receipt_bytes", protectedUsage().first)
                put("critical_receipt_capacity_bytes", protectedCapacityBytes)
                put("critical_receipts_evictable", false)
            }
        }
    }

    private fun remember(identity: String, value: JsonObject, serializedBytes: Int) {
        // Account for retained UTF-16 and JSON nodes conservatively. Eviction uses
        // the stored charge instead of serializing every old body again.
        val charge = (serializedBytes.toLong() * 4 + identity.length * 2L + 192L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        values.remove(identity)
        memoryBytes -= memoryCharges.remove(identity) ?: 0
        if (directory != null && charge > MAX_MEMORY_ENTRY_BYTES) return
        values[identity] = value
        memoryCharges[identity] = charge
        memoryBytes += charge
        val limit = if (directory == null) MAX_SESSION_MEMORY_BYTES else MAX_MEMORY_BYTES
        while (values.size > 256 || memoryBytes > limit) {
            val oldest = values.keys.first()
            values.remove(oldest)
            memoryBytes -= memoryCharges.remove(oldest) ?: 0
        }
    }

    internal suspend fun cachedMemoryCharge(): Int = mutex.withLock { memoryBytes }

    private suspend fun crypt(identity: String, bytes: ByteArray, encrypt: Boolean): ByteArray {
        val secrets = vault ?: return bytes
        val key = secrets.read(KEY) ?: if (encrypt) {
            ByteArray(32).also {
                SecureRandom().nextBytes(it)
                secrets.put(KEY, it)
            }
        } else {
            error("GitHub state key is unavailable.")
        }
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            if (encrypt) {
                cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
            } else {
                require(bytes.size >= 28)
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            }
            cipher.updateAAD(identity.encodeToByteArray())
            if (encrypt) cipher.iv + cipher.doFinal(bytes) else cipher.doFinal(bytes, 12, bytes.size - 12)
        } finally {
            key.fill(0)
        }
    }

    companion object {
        const val MAX_RECORD_BYTES = 7 * 1024 * 1024
        const val MAX_DISK_BYTES = 48L * 1024 * 1024
        const val MAX_SAVED_VIEW_BYTES = 48L * 1024 * 1024
        const val MAX_SAVED_VIEW_RECORDS = 1024
        const val MAX_USER_INPUT_BYTES = 2L * 1024 * 1024
        const val MAX_CHOICE_RECEIPT_BYTES = 16L * 1024 * 1024
        internal const val MAX_MEMORY_BYTES = 8 * 1024 * 1024
        private const val MAX_MEMORY_ENTRY_BYTES = 1024 * 1024
        private const val MAX_SESSION_MEMORY_BYTES = 32 * 1024 * 1024
        const val MAX_RECORDS = 1536
        const val MAX_SOURCE_BLOB_BYTES = 192L * 1024 * 1024
        const val MAX_SOURCE_INDEX_BYTES = 128L * 1024 * 1024
        const val MAX_SOURCE_BLOB_RECORDS = 20_000
        const val MAX_SOURCE_INDEX_RECORDS = 40_000
        const val MAX_PUBLICATION_CLAIMS = 16_384
        const val MAX_PROTECTED_BYTES = 16L * 1024 * 1024
        const val MAX_PROTECTED_RECORD_BYTES = 160 * 1024
        private val CLAIM_KEY = Regex("(?:execution|fixture):[a-f0-9]{64}")
        private const val KEY = "github-repository-state-v1"
        fun digest(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray()).toHexString()
    }
}

/**
 * Process-local scheduling hints. No response, source text or credential is
 * retained. A hint can only suppress an optional bulk GET. The caller still
 * obtains the pinned inventory under the current task's authorization.
 */
internal class GitHubComparisonRefusals(private val nanos: () -> Long = System::nanoTime) {
    private val refusals = linkedMapOf<String, Long>()

    fun identity(account: String, connection: String, conversation: String, repository: String, base: String, head: String): String? {
        if (account.isBlank() || connection.isBlank() || conversation.isBlank()) return null
        val parts = listOf(account, connection, conversation, repository.lowercase(), base.lowercase(), head.lowercase())
        return GitHubRepositoryStateStore.digest(JsonArray(parts.map { JsonPrimitive(it) }).toString())
    }

    @Synchronized
    fun rejected(key: String?) {
        if (key == null) return
        refusals.remove(key)
        refusals[key] = nanos()
        if (refusals.size > 64) refusals.remove(refusals.keys.first())
    }

    @Synchronized
    fun recentlyRejected(key: String?): Boolean {
        if (key == null) return false
        val time = refusals[key] ?: return false
        if (nanos() - time in 0L until TTL_NANOS) return true
        refusals.remove(key)
        return false
    }

    companion object {
        const val TTL_NANOS = 600_000_000_000L
    }
}
