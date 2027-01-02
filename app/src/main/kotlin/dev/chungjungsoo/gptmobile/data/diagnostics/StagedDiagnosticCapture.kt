package dev.chungjungsoo.gptmobile.data.diagnostics

import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStreamWriter
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** Record producers must supply already-redacted values and checkBudget before loading each source page. */
enum class DiagnosticStageContent { EXECUTION, CONFIGURATION }

data class DiagnosticCaptureStage(
    val id: String,
    val fileName: String,
    val critical: Boolean = false,
    val lowMemorySafe: Boolean = false,
    val emptyReason: String = "NO_RETAINED_RECORDS",
    val resumableRecords: Boolean = false,
    val refreshOnResume: Boolean = false,
    val content: DiagnosticStageContent = DiagnosticStageContent.EXECUTION,
    // A successful, metadata-backed capture may have no events (e.g. no recorded crash).
    val eventOnly: Boolean = false,
    val capture: suspend (DiagnosticStageSink) -> Unit
)

data class DiagnosticCaptureOptions(
    val reducedMemory: Boolean = false,
    val bufferBytes: Int = 8192,
    val maxRecordBytes: Int = if (reducedMemory) 64 * 1024 else 512 * 1024,
    val maxStageBytes: Long = if (reducedMemory) 2L * 1024 * 1024 else 16L * 1024 * 1024,
    // Archive bytes stream to disk. Lower heap pressure must not invalidate an
    // unpublished cursor prefix captured with the normal memory policy.
    val maxArchiveBytes: Long = 64L * 1024 * 1024,
    val minimumHeadroomBytes: Long = if (reducedMemory) 1024L * 1024 else 4L * 1024 * 1024,
    val memorySampler: () -> DiagnosticExportMemory = DiagnosticExportMemory::sample,
    val guard: () -> Unit = {},
    val onSessionReady: (File) -> Unit = {},
    val traceStage: (String) -> (() -> Unit) = { {} },
    val resumable: Boolean = true,
    val deferArchiveHandoff: Boolean = false,
    val cooperativeHeapRecovery: Boolean = false,
    val releaseOptionalCaches: () -> Unit = {}
) {
    init {
        require(bufferBytes in 1024..64 * 1024 && maxRecordBytes in 1..1024 * 1024)
        require(maxStageBytes >= maxRecordBytes && maxArchiveBytes in 1024 * 1024L..256 * 1024 * 1024L)
        require(minimumHeadroomBytes >= 0)
    }
}

data class DiagnosticCaptureResult(
    val file: File,
    val sessionId: String,
    val complete: Boolean,
    val usefulRecords: Long,
    val retryRecommended: Boolean,
    val manifest: JsonObject
)

private class DiagnosticCaptureLimit(val reason: String) : IOException(reason)

/** No collector was entered; the next authorized capture can resume this section. */
private class DiagnosticCaptureParked(val afterStage: String) : IOException("JAVA_HEAP_PRESSURE")

/** Numeric source location only; record values and private identifiers never enter memory telemetry. */
internal data class DiagnosticSourceRecord(val table: String, val rowId: Long, val sourceBytes: Long, val maximumBytes: Int, val hydratedBytes: Int = 0) {
    fun json(): JsonObject = buildJsonObject {
        put("table", table)
        put("rowId", rowId)
        put("sourceBytes", sourceBytes)
        put("sourceByteScope", "STORED_DATABASE_ROW")
        if (hydratedBytes > 0) put("hydratedBytes", hydratedBytes)
        put("maximumSourceBytes", maximumBytes)
    }
}

/** No history-sized collection or encoded byte array is retained by this sink. */
class DiagnosticStageSink internal constructor(
    private val output: FileOutputStream,
    private val options: DiagnosticCaptureOptions,
    private val maxBytes: Long,
    private val minimumHeadroom: Long,
    initialProgress: JsonObject? = null,
    initialCursor: JsonObject? = null,
    private val saveProgress: ((JsonObject) -> Unit)? = null,
    private val recordDirectory: File
) {
    private val payloadReferences = DiagnosticPayloadReferences()
    internal val phaseTimings = DiagnosticCaptureTimings()

    internal suspend fun redactedRecord(value: JsonElement, maximumCharacters: Int, evidence: Boolean = true) {
        // Admission must precede serialization, not just the eventual record write.
        checkBudget()
        val source = sourceRecord
        if (source != null && DiagnosticCaptureMemoryPolicy.streamKnownRow(source.table, source.sourceBytes, source.hydratedBytes.toLong(), maximumCharacters, constrainedSourceReads)) {
            payloadReferences.write(value, phaseTimings) { safe ->
                logicalRecord {
                    DiagnosticRecordChunks.streamRedacted(safe, recordDirectory, maximumCharacters) { record(it, evidence) }
                }
            }
            streamingRedactedWritesCompleted++
            return
        }
        payloadReferences.writeEncoded(value, phaseTimings) { redacted ->
            logicalRecord {
                if (redacted.length <= maximumCharacters / 2) {
                    record(redacted, evidence)
                } else {
                    // Leave room for escaped characters and chunk metadata.
                    DiagnosticRecordChunks.encode(redacted, maximumCharacters / 8).forEach { record(it.toString(), evidence) }
                }
            }
        }
    }

    private val writer = BufferedWriter(OutputStreamWriter(output, Charsets.UTF_8), options.bufferBytes / 2)
    var records: Long = initialProgress?.number("records") ?: 0
        private set
    var bytes: Long = initialProgress?.number("bytes") ?: 0
        private set
    var evidenceRecords: Long = initialProgress?.number("evidenceRecords") ?: 0
        private set
    private var recordChain = initialProgress?.value("recordChainSha256") ?: DiagnosticRecordChunks.sha256("")
    private val omitted = linkedMapOf<String, Long>().apply {
        (initialProgress?.get("omissions") as? JsonObject)?.forEach { (key, value) ->
            (value as? JsonPrimitive)?.content?.toLongOrNull()?.takeIf { it > 0 }?.let { put(key, it) }
        }
    }
    val omissions: Map<String, Long> get() = omitted.toMap()
    var resumeCursor: JsonObject? = initialCursor ?: initialProgress?.get("cursor") as? JsonObject
        private set
    private var committed = progress()
    private var sourceRecord: DiagnosticSourceRecord? = null

    // Once pressure is observed, keep source pages small for the rest of this stage.
    // Do not oscillate after a GC or lower the hard admission floor/record limits.
    private var constrainedSourceReads = options.reducedMemory || options.cooperativeHeapRecovery
    private var streamingRedactedWritesCompleted = 0L
    private var recoveryPauses = 0
    private var recoveredAboveFloor = 0
    private var nextPauseAt = 0L
    internal val sourcePageSize: Int
        get() = if (constrainedSourceReads) 1 else 16
    internal var heapDeferral: JsonObject? = null
        private set
    private var minimumObservedHeadroomBytes: Long? = null
    private var budgetChecks = 0L

    internal fun sourceRecord(value: DiagnosticSourceRecord?) {
        sourceRecord = value
    }

    internal fun memoryGuardEvidence(): JsonObject = buildJsonObject {
        put("minimumRequiredHeadroomBytes", minimumHeadroom)
        put("minimumObservedHeadroomBytes", minimumObservedHeadroomBytes?.let(::JsonPrimitive) ?: JsonNull)
        put("budgetChecks", budgetChecks)
        put("cooperativePauses", recoveryPauses)
        put("recoveredAboveFloor", recoveredAboveFloor)
        put("sourceReadPageSize", sourcePageSize)
        // Counts completed streaming calls, not durable or accepted evidence records.
        put("streamingRedactedWritesCompleted", streamingRedactedWritesCompleted)
        put("scope", "Samples at this collector's budget checks. heapDeferral retains the rejecting sample; source collectors can defer independently.")
    }

    /** The byte boundary and source cursor are committed together after a complete logical row. */
    fun checkpoint(cursor: JsonObject) = phaseTimings.measure(DiagnosticCaptureTimings.Phase.CHECKPOINT) {
        val saved = progress(cursor)
        writer.flush()
        output.fd.sync()
        saveProgress?.invoke(saved)
        resumeCursor = cursor
        committed = saved
    }

    /** A multi-chunk logical record is either complete in this part or absent from it. */
    suspend fun logicalRecord(write: suspend () -> Unit) {
        val before = progress()
        try {
            write()
        } catch (failure: Throwable) {
            restore(before)
            throw failure
        }
    }

    internal fun discardUncommitted() {
        if (saveProgress != null) restore(committed)
    }

    internal fun progress(cursor: JsonObject? = resumeCursor): JsonObject = buildJsonObject {
        put("records", records)
        put("bytes", bytes)
        put("evidenceRecords", evidenceRecords)
        put("recordChainSha256", recordChain)
        put("omissions", JsonObject(omitted.mapValues { JsonPrimitive(it.value) }))
        put("cursor", cursor ?: JsonNull)
    }

    private fun restore(saved: JsonObject) {
        writer.flush()
        bytes = requireNotNull(saved.number("bytes"))
        output.channel.truncate(bytes)
        output.channel.position(bytes)
        records = requireNotNull(saved.number("records"))
        evidenceRecords = requireNotNull(saved.number("evidenceRecords"))
        recordChain = requireNotNull(saved.value("recordChainSha256"))
        resumeCursor = saved["cursor"] as? JsonObject
        omitted.clear()
        (saved["omissions"] as? JsonObject)?.forEach { (key, value) ->
            (value as? JsonPrimitive)?.content?.toLongOrNull()?.let { omitted[key] = it }
        }
    }

    fun omit(reason: String, count: Long = 1) {
        require(count > 0 && reason.matches(Regex("[A-Z][A-Z0-9_: -]{0,127}")))
        val key = if (omitted.size < 32 || reason in omitted) reason else "OTHER_OMISSIONS"
        omitted[key] = ((omitted[key] ?: 0) + count).coerceAtLeast(count)
    }

    suspend fun note(redactedRecord: String) = record(redactedRecord, evidence = false)

    suspend fun checkBudget() {
        currentCoroutineContext().ensureActive()
        options.guard()
        var memory = options.memorySampler()
        budgetChecks++
        minimumObservedHeadroomBytes = minOf(minimumObservedHeadroomBytes ?: Long.MAX_VALUE, memory.javaHeadroomBytes)
        // A journal has a frozen boundary and may already contain hundreds of rows.
        // Shed disposable caches *before* unwinding that stream. Give ART a bounded
        // opportunity to reclaim temporary decodes, then revalidate the live guard.
        val headroom = memory.javaHeadroomBytes
        val margin = minOf(8L * 1024 * 1024, memory.javaMaxBytes.coerceAtLeast(0) / 32)
        if (options.cooperativeHeapRecovery &&
            minimumHeadroom > 0 &&
            recoveryPauses < 3 &&
            headroom - minimumHeadroom < margin &&
            (headroom < minimumHeadroom || records >= nextPauseAt)
        ) {
            constrainedSourceReads = true
            recoveryPauses++
            nextPauseAt = records + 256
            try {
                options.releaseOptionalCaches()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Cache owners are optional. The measured heap still decides admission.
            }
            for (waitMillis in longArrayOf(16, 48, 96)) {
                delay(waitMillis)
                currentCoroutineContext().ensureActive()
                options.guard()
                memory = options.memorySampler()
                minimumObservedHeadroomBytes = minOf(minimumObservedHeadroomBytes ?: Long.MAX_VALUE, memory.javaHeadroomBytes)
                if (memory.javaHeadroomBytes >= minimumHeadroom) break
            }
            if (headroom < minimumHeadroom && memory.javaHeadroomBytes >= minimumHeadroom) recoveredAboveFloor++
        }
        if (DiagnosticCaptureMemoryPolicy.constrainSourceReads(memory, minimumHeadroom)) constrainedSourceReads = true
        if (memory.javaHeadroomBytes < minimumHeadroom) {
            heapDeferral = buildJsonObject {
                put("measurement", "AT_BUDGET_DEFERRAL")
                put("memory", memory.json())
                put("requiredHeadroomBytes", minimumHeadroom)
                put("sourceRecord", sourceRecord?.json() ?: JsonNull)
                put("committedBytes", committed["bytes"] ?: JsonPrimitive(0))
                put("cooperativeRecovery", options.cooperativeHeapRecovery)
            }
            throw JavaHeapWorkDeferred(
                operation = "diagnostic_capture",
                requiredHeadroomBytes = minimumHeadroom,
                observedHeadroomBytes = memory.javaHeadroomBytes
            )
        }
        if (bytes >= maxBytes) throw DiagnosticCaptureLimit("STAGE_OR_ARCHIVE_BYTE_LIMIT")
    }

    /** One newline-delimited complete record is the unit preserved after a later failure. */
    suspend fun record(redactedRecord: String, evidence: Boolean = true) {
        checkBudget()
        if (redactedRecord.isBlank()) return
        if ('\n' in redactedRecord || '\r' in redactedRecord) throw DiagnosticCaptureLimit("MULTILINE_RECORD_REQUIRES_SPLITTING")
        val size = utf8Bytes(redactedRecord) + 1
        if (size > options.maxRecordBytes) throw DiagnosticCaptureLimit("RECORD_BYTE_LIMIT")
        if (bytes + size > maxBytes) throw DiagnosticCaptureLimit("STAGE_OR_ARCHIVE_BYTE_LIMIT")
        phaseTimings.measure(DiagnosticCaptureTimings.Phase.WRITE) {
            writer.write(redactedRecord)
            writer.write("\n")
        }
        // The bounded writer drains at checkpoints, rollback and stage finish (also
        // on failure). Avoid a separate file write for every tiny journal event.
        bytes += size
        records++
        if (evidence) evidenceRecords++
        recordChain = DiagnosticRecordChunks.sha256("$recordChain:${DiagnosticRecordChunks.sha256(redactedRecord)}")
    }

    /** Does not use readLine, which can allocate an unbounded string for a damaged log. */
    suspend fun copyLines(file: File) {
        file.bufferedReader(Charsets.UTF_8, options.bufferBytes / 2).use { reader ->
            val block = CharArray(options.bufferBytes / 2)
            val line = StringBuilder(minOf(options.maxRecordBytes, 4096))
            while (true) {
                checkBudget()
                val count = reader.read(block)
                if (count < 0) break
                for (index in 0 until count) {
                    val character = block[index]
                    if (character == '\n') {
                        record(line.toString().removeSuffix("\r"))
                        line.setLength(0)
                    } else {
                        if (line.length >= options.maxRecordBytes) throw DiagnosticCaptureLimit("RECORD_BYTE_LIMIT")
                        line.append(character)
                    }
                }
            }
            if (line.isNotEmpty()) record(line.toString().removeSuffix("\r"))
        }
    }

    internal fun finish() {
        writer.flush()
        output.fd.sync()
    }

    private fun utf8Bytes(value: String): Long {
        var bytes = 0L
        var index = 0
        while (index < value.length) {
            val char = value[index]
            bytes += when {
                char.code < 0x80 -> 1
                char.code < 0x800 -> 2
                Character.isHighSurrogate(char) && index + 1 < value.length && Character.isLowSurrogate(value[index + 1]) -> {
                    index++
                    4
                }
                Character.isSurrogate(char) -> 1 // OutputStreamWriter replaces malformed UTF-16 with '?'.
                else -> 3
            }
            index++
        }
        return bytes
    }

    private fun JsonObject.value(key: String): String? = (get(key) as? JsonPrimitive)?.takeUnless { it == JsonNull }?.content
    private fun JsonObject.number(key: String): Long? = value(key)?.toLongOrNull()
}

/** Disk checkpoints are bounded, private working artifacts. Explicit retries reuse the same source identity. */
object StagedDiagnosticCapture {
    const val SCHEMA = "gptmobile.staged-diagnostics.v1"
    private const val MANIFEST_LIMIT = 256 * 1024
    private const val CHECKPOINT_LIMIT = 32 * 1024
    private val safeId = Regex("[a-z][a-z0-9_]{0,63}")
    private val safeFile = Regex("[a-z][a-z0-9_.-]{0,95}")
    private val sessionPattern = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")

    suspend fun capture(
        directory: File,
        sourceIdentity: String,
        stages: List<DiagnosticCaptureStage>,
        options: DiagnosticCaptureOptions = DiagnosticCaptureOptions(),
        resumeSessionId: String? = null
    ): DiagnosticCaptureResult = DiagnosticExportGate.run {
        options.guard()
        require(sourceIdentity.isNotBlank() && sourceIdentity.length <= 4096)
        require(options.resumable || resumeSessionId == null) { "DIAGNOSTIC_RESUME_NOT_SUPPORTED" }
        require(stages.size in 1..32 && stages.map { it.id }.distinct().size == stages.size)
        require(stages.map { it.fileName }.distinct().size == stages.size)
        require(stages.all { safeId.matches(it.id) && safeFile.matches(it.fileName) && it.fileName !in setOf("manifest.json", "session.json") && !it.fileName.endsWith(".partial") && !it.fileName.endsWith(".receipt.json") && !it.fileName.endsWith(".progress.json") })
        check(directory.mkdirs() || directory.isDirectory)
        val workRoot = File(directory, "diagnostic-capture-checkpoints").apply { check(mkdirs() || isDirectory) }
        pruneCheckpoints(workRoot, resumeSessionId)
        val identity = digestText(sourceIdentity)
        val plan = digestText(stages.joinToString("\n") { "${it.id}:${it.fileName}:${it.critical}:${it.lowMemorySafe}:${it.resumableRecords}:${it.refreshOnResume}" })
        val sessionId = resumeSessionId ?: UUID.randomUUID().toString()
        require(sessionPattern.matches(sessionId)) { "INVALID_DIAGNOSTIC_SESSION" }
        val session = File(workRoot, sessionId)
        require(session.canonicalFile.parentFile == workRoot.canonicalFile)
        val sessionFile = File(session, "session.json")
        val now = System.currentTimeMillis()
        val savedSession = if (resumeSessionId != null) {
            require(sessionFile.isFile) { "DIAGNOSTIC_SESSION_NOT_FOUND" }
            readObject(sessionFile, CHECKPOINT_LIMIT).also {
                require(it.text("sourceIdentityHash") == identity && it.text("stagePlanHash") == plan) { "DIAGNOSTIC_SOURCE_CHANGED" }
            }
        } else {
            check(session.mkdir())
            null
        }
        val start = savedSession?.long("startedAtMillis") ?: now
        val published = savedSession?.get("publishedArchive") as? JsonObject
        require(published?.get("handedOff") != JsonPrimitive(false)) { "DIAGNOSTIC_ARCHIVE_HANDOFF_PENDING" }
        require(savedSession?.get("requiresFreshEvidence") != JsonPrimitive(true)) { "NEW_CAPTURE_REQUIRED" }
        val nextPart = stages.any { it.resumableRecords } && published != null
        val archivePart = (savedSession?.long("archivePart") ?: 1L) + if (nextPart) 1 else 0
        val previousArchive = if (nextPart) published else savedSession?.get("previousArchive") as? JsonObject
        var effectiveOptions = if (savedSession?.get("cooperativeHeapRecovery") == JsonPrimitive(true)) options.copy(cooperativeHeapRecovery = true) else options
        atomicJson(
            sessionFile,
            buildJsonObject {
                put("schema", SCHEMA)
                put("sessionId", sessionId)
                put("sourceIdentityHash", identity)
                put("stagePlanHash", plan)
                put("startedAtMillis", start)
                put("updatedAtMillis", now)
                put("captureCompleted", false)
                put("archivePart", archivePart)
                put("previousArchive", previousArchive ?: JsonNull)
                put("cooperativeHeapRecovery", effectiveOptions.cooperativeHeapRecovery)
            }
        )
        options.guard()
        options.onSessionReady(session)
        val receipts = mutableListOf<JsonObject>()
        val stageElapsed = linkedMapOf<String, Long>()
        val collectionStarted = System.nanoTime()
        // Reserve useful evidence by capturing every cheap section before history can exhaust the archive budget.
        // Prioritize configuration without changing its guard or the caller's durable stage plan.
        val ordered = stages.sortedWith(
            compareBy<DiagnosticCaptureStage> { !it.critical }.thenBy { !it.lowMemorySafe }
                .thenBy { it.content != DiagnosticStageContent.CONFIGURATION }
                .thenBy {
                    when (it.id) {
                        "run_journal" -> 0
                        "timeline" -> 1
                        else -> 2
                    }
                }
        )
        val retainedPrefixes = if (resumeSessionId != null && !nextPart) {
            ordered.associate { stage -> stage.id to (readProgress(session, stage, archivePart)?.long("bytes") ?: 0L) }
        } else {
            emptyMap()
        }
        var pendingPrefixBytes = retainedPrefixes.values.sum()
        // These bytes have durable cursors but no delivered archive to reference.
        // Reserve all of them before a refreshed latest-state section or another
        // earlier collector can consume their space. Explicit smaller archive
        // limits still fail before any source collector is entered.
        require(pendingPrefixBytes <= options.maxArchiveBytes - MANIFEST_LIMIT) { "DIAGNOSTIC_RESUME_BUDGET_TOO_SMALL" }
        var parkedAfterStage: String? = null
        for (stage in ordered) {
            currentCoroutineContext().ensureActive()
            options.guard()
            pendingPrefixBytes -= retainedPrefixes[stage.id] ?: 0L
            val available = options.maxArchiveBytes - MANIFEST_LIMIT - receipts.sumOf { it.long("bytes") ?: 0 } - pendingPrefixBytes
            val stageStarted = System.nanoTime()
            val receipt = captureStage(
                session,
                stage,
                effectiveOptions,
                available.coerceAtLeast(0),
                archivePart,
                previousArchive,
                parkedAfterStage.takeUnless { stage.critical }
            )
            receipts += receipt
            if (receipt.text("omissionReason") == "JAVA_HEAP_PRESSURE") {
                // Capture remaining critical evidence, but do not enter each ordinary
                // collector merely to rediscover the same pressure. A single cache
                // release and fresh per-stage admission below decide whether to resume.
                if (parkedAfterStage == null) parkedAfterStage = stage.id
                if (!effectiveOptions.cooperativeHeapRecovery) {
                    // Preserve source limits and the existing durable stage identity.
                    effectiveOptions = options.copy(cooperativeHeapRecovery = true)
                    val saved = readObject(sessionFile, CHECKPOINT_LIMIT)
                    atomicJson(sessionFile, JsonObject(saved + ("cooperativeHeapRecovery" to JsonPrimitive(true))))
                }
            }
            stageElapsed[stage.id] = (System.nanoTime() - stageStarted).coerceAtLeast(0)
        }
        // Give every deferred stage a turn. A resumable stage that committed new rows
        // before a second heap deferral can use one final turn after the others.
        run {
            var cachesReleased = false
            val pending = ArrayDeque(receipts.indices.toList())
            while (pending.isNotEmpty()) {
                val index = pending.removeFirst()
                val prior = receipts[index]
                val stage = stages.firstOrNull { it.id == prior.text("id") } ?: continue
                val safeToRetry = prior.text("omissionReason") == "JAVA_HEAP_PRESSURE" &&
                    (stage.resumableRecords || (prior.long("evidenceRecords") ?: 0L) == 0L)
                if (!safeToRetry) continue
                currentCoroutineContext().ensureActive()
                options.guard()
                if (!cachesReleased) {
                    // Derived caches may be rebuilt by their owners. Source snapshots
                    // and committed cursors are never discarded by pressure recovery.
                    try {
                        options.releaseOptionalCaches()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Optional cache owners cannot discard an already captured
                        // failure envelope. The unchanged admission guard still wins.
                    }
                    cachesReleased = true
                }
                // Never start recovery below the same guard that just deferred the stage.
                // Check each stage independently because another retry may consume headroom.
                val retryThreshold = if (stage.critical || stage.lowMemorySafe) minOf(options.minimumHeadroomBytes, 1024L * 1024) else options.minimumHeadroomBytes
                val retryMemory = options.memorySampler()
                if (retryMemory.javaHeadroomBytes < retryThreshold) {
                    receipts[index] = JsonObject(
                        prior + buildJsonObject {
                            put("heapPressureRetrySkipped", "HEADROOM_BELOW_REQUIRED")
                            put("retryHeadroomBytes", retryMemory.javaHeadroomBytes)
                            put("retryRequiredHeadroomBytes", retryThreshold)
                        }
                    )
                    continue
                }
                val available = options.maxArchiveBytes - MANIFEST_LIMIT - receipts.sumOf { it.long("bytes") ?: 0 } + (prior.long("bytes") ?: 0)
                val retryStarted = System.nanoTime()
                // Keep source/record limits unchanged. Smaller source pages and yielding
                // between committed rows reduce bursts without omitting large records.
                val retried = captureStage(session, stage, effectiveOptions.copy(cooperativeHeapRecovery = true), available.coerceAtLeast(0), archivePart, previousArchive)
                stageElapsed[stage.id] = (stageElapsed[stage.id] ?: 0) + (System.nanoTime() - retryStarted).coerceAtLeast(0)
                val retryCount = (prior.long("heapPressureRetryCount") ?: 0) + 1
                receipts[index] = JsonObject(
                    retried + buildJsonObject {
                        put("heapPressureRetry", true)
                        put("heapPressureRetryCount", retryCount)
                        put("priorOmissionReason", "JAVA_HEAP_PRESSURE")
                        put("retryHeadroomBytes", retryMemory.javaHeadroomBytes)
                        put("retryRequiredHeadroomBytes", retryThreshold)
                        put("priorHeapDeferral", prior["heapDeferral"] ?: JsonNull)
                        put("priorMemoryGuard", prior["memoryGuard"] ?: JsonNull)
                    }
                )
                if (retryCount == 1L &&
                    stage.resumableRecords &&
                    !stage.refreshOnResume &&
                    retried.text("omissionReason") == "JAVA_HEAP_PRESSURE" &&
                    retried["cursor"] is JsonObject &&
                    retried["cursor"] != prior["cursor"] &&
                    (retried.long("evidenceRecords") ?: 0) > (prior.long("evidenceRecords") ?: 0)
                ) {
                    pending.addLast(index)
                }
            }
        }
        val collectionElapsed = (System.nanoTime() - collectionStarted).coerceAtLeast(0)
        val complete = receipts.all { it.text("status") in setOf("COMPLETED", "EMPTY") }
        val usefulRecords = receipts.sumOf { it.long("evidenceRecords") ?: 0 }
        val emptyCritical = receipts.any { it["critical"] == JsonPrimitive(true) && (it.long("evidenceRecords") ?: 0) == 0L }
        val preflight = DiagnosticEvidencePreflight.summary(receipts)
        val newCapture = preflight?.get("newCaptureRequired") == JsonPrimitive(true)
        val needsAttention = newCapture || !complete || emptyCritical || (usefulRecords == 0L && receipts.none(::linkedEvidence))
        val sourceLimitReview = !newCapture && DiagnosticCaptureRecovery.onlySourceLimits(receipts)
        val retry = needsAttention && !sourceLimitReview
        val continuationAvailable = options.resumable && receipts.any { it["resumableRecords"] == JsonPrimitive(true) && it["collectionCompleted"] != JsonPrimitive(true) && it["cursor"] is JsonObject }
        val retryableCollectionFailure = options.resumable && receipts.any { it["collectionCompleted"] == JsonPrimitive(false) && it.text("omissionReason") in setOf("SOURCE_IO_FAILURE", "SOURCE_CAPTURE_FAILURE", "CAPTURE_CANCELLED", "JAVA_HEAP_PRESSURE") }
        val manifest = buildJsonObject {
            put("schema", SCHEMA)
            put("sessionId", sessionId)
            put("sourceIdentityHash", identity)
            put("startedAtMillis", start)
            put("completedAtMillis", System.currentTimeMillis())
            put(
                "partCollectionTiming",
                buildJsonObject {
                    put("elapsedMillis", collectionElapsed / 1_000_000)
                    put("coordinationMillis", (collectionElapsed - stageElapsed.values.sum()).coerceAtLeast(0) / 1_000_000)
                    put("stageElapsedMillis", buildJsonObject { stageElapsed.forEach { (id, elapsed) -> put(id, elapsed / 1_000_000) } })
                }
            )
            put("captureCompleted", complete)
            put("needsAttention", needsAttention)
            put("archivePart", archivePart)
            put("previousArchive", previousArchive ?: JsonNull)
            put("externalPartsRequired", archivePart > 1)
            put("recordAtomicity", "A logical record and all of its chunks are retained together in one archive part. A durable source cursor advances only after their byte boundary is committed.")
            put("continuationAvailable", continuationAvailable)
            put("stageBytePolicy", "Ordinary stages use maxStageBytes. Cursor-backed stages automatically stream successive bounded records within maxArchiveBytes, then continue in the next archive part; earlier parts are referenced by digest, not duplicated.")
            val completedStageCount = receipts.count { it.text("status") in setOf("COMPLETED", "EMPTY") }
            put("captureCompletionPercent", completedStageCount * 100 / receipts.size)
            preflight?.let { put("exportPreflight", it) }
            put("captureCompletionBasis", "Stages collected or explicitly referenced without omissions divided by requested stages; this is not the percentage of application history captured. Earlier archive parts remain required where referenced.")
            put(
                "missingEvidence",
                JsonArray(
                    receipts.filter { it.text("status") !in setOf("COMPLETED", "EMPTY") || it["critical"] == JsonPrimitive(true) && (it.long("evidenceRecords") ?: 0) == 0L }.map { row ->
                        buildJsonObject {
                            put("stage", row["id"] ?: JsonNull)
                            put("status", row["status"] ?: JsonNull)
                            put("reason", row["omissionReason"] ?: JsonNull)
                            put("omissions", row["omissions"] ?: JsonObject(emptyMap()))
                        }
                    }
                )
            )
            put("snapshotConsistency", "Capture interval with per-stage timestamps and database row boundaries; independently captured or resumed sections may differ. Compare run and invocation timestamps before inferring a stuck lifecycle.")
            put("capturedFully", false)
            put("sourceCompleteness", "Retained app records only; deleted, evicted or uncaptured events and provider wire payloads are unavailable.")
            put("usefulRecords", usefulRecords)
            put("usefulRecordsScope", "Exported evidence JSONL records; chunks and repeated projections are counted separately. This is not a count of unique events or independent failures.")
            put("criticalEvidenceAvailable", receipts.any { it["critical"] == JsonPrimitive(true) && (it.long("evidenceRecords") ?: 0) > 0 })
            put("emptyCriticalEvidence", emptyCritical)
            put("evidenceAvailability", evidenceAvailability(receipts))
            put("invocationCoverage", DiagnosticInvocationCoverage.stage(receipts.firstOrNull { it.text("id") == "invocations" }))
            put("retryRecommended", retry)
            val canResume = continuationAvailable || retryableCollectionFailure
            put("resumable", canResume)
            put("resumeSupported", options.resumable)
            put(
                "recoveryAction",
                if (canResume) {
                    "RESUME_UNFINISHED_COLLECTION"
                } else if (sourceLimitReview) {
                    DiagnosticCaptureRecovery.SOURCE_LIMIT_REVIEW_REQUIRED
                } else if (retry) {
                    "NEW_CAPTURE_REQUIRED"
                } else {
                    "NONE"
                }
            )
            put(
                "recovery",
                when {
                    retry && continuationAvailable -> "Resume with this sessionId and unchanged source identity. Cursor-backed stages export the next tail without repeating an earlier part; keep earlier archives identified by previousArchive and continuedFrom digests. Reduced-memory retry is available."
                    retry && retryableCollectionFailure -> "Resume this session to retry failed collectors; completed stages remain referenced. Source evidence that was never recorded still requires a new capture after reproduction."
                    sourceLimitReview -> "No unfinished cursor is available."
                    newCapture -> "New capture required. Check application recording before reproducing the issue. Invocation rows depend on separate local recording and accounting, independent of network diagnostics. Starting a new capture cannot restore missing history. Keep this archive and its linked parts."
                    retry -> "No unfinished cursor is available. Missing or disabled source evidence cannot be recovered by resuming this snapshot. Enable the relevant recorder, reproduce the issue, then start a new capture. Retain this archive as evidence of what was available."
                    else -> "All requested stages reached a recorded terminal state; source completeness remains bounded by retention."
                } + if (DiagnosticCaptureRecovery.hasSourceLimits(receipts)) " ${DiagnosticCaptureRecovery.SOURCE_LIMIT_GUIDANCE}" else ""
            )
            put("reducedMemory", options.reducedMemory)
            put("cooperativeHeapRecovery", effectiveOptions.cooperativeHeapRecovery)
            put("collectionParkedForMemory", receipts.any { it.text("collectionDisposition") == "WAITING_MEMORY" })
            put("bufferBytes", options.bufferBytes)
            put("maxRecordBytes", options.maxRecordBytes)
            put("maxStageBytes", options.maxStageBytes)
            put("maxArchiveBytes", options.maxArchiveBytes)
            put("memoryAtCompletion", options.memorySampler().json())
            put("stages", JsonArray(receipts))
        }
        val manifestFile = File(session, "manifest.json")
        atomicJson(manifestFile, manifest, MANIFEST_LIMIT)
        val output = File(directory, "${if (needsAttention) "partial-diagnostics" else "diagnostics"}-$sessionId-part-$archivePart-${UUID.randomUUID()}.zip")
        val zipPart = File(directory, "${output.name}.partial")
        try {
            ZipOutputStream(zipPart.outputStream().buffered(options.bufferBytes)).use { zip ->
                receipts.forEach { row ->
                    currentCoroutineContext().ensureActive()
                    options.guard()
                    val source = File(session, row.text("fileName")!!)
                    zip.putNextEntry(ZipEntry(source.name))
                    if (source.isFile) {
                        source.inputStream().use { it.copyTo(zip, options.bufferBytes) }
                    } else {
                        // An individual stage may fail before opening its working file.
                        // Its empty entry and failure receipt must not discard healthy sections.
                        check(row.long("bytes") == 0L && row.long("records") == 0L) { "MISSING_DIAGNOSTIC_STAGE" }
                    }
                    zip.closeEntry()
                }
                zip.putNextEntry(ZipEntry("manifest.json"))
                manifestFile.inputStream().use { it.copyTo(zip, options.bufferBytes) }
                zip.closeEntry()
            }
            verify(zipPart, options.maxArchiveBytes)
            currentCoroutineContext().ensureActive()
            options.guard()
            check(zipPart.renameTo(output)) { "DIAGNOSTIC_ARCHIVE_PUBLISH_FAILED" }
        } finally {
            zipPart.delete()
        }
        atomicJson(
            sessionFile,
            buildJsonObject {
                put("schema", SCHEMA)
                put("sessionId", sessionId)
                put("sourceIdentityHash", identity)
                put("stagePlanHash", plan)
                put("startedAtMillis", start)
                put("updatedAtMillis", System.currentTimeMillis())
                put("captureCompleted", complete)
                put("needsAttention", needsAttention)
                put("cooperativeHeapRecovery", effectiveOptions.cooperativeHeapRecovery)
                put("retryRecommended", retry)
                put("resumable", manifest.getValue("resumable"))
                put("recoveryAction", manifest.getValue("recoveryAction"))
                put("requiresFreshEvidence", newCapture && manifest["resumable"] == JsonPrimitive(false))
                put("archivePart", archivePart)
                put("previousArchive", previousArchive ?: JsonNull)
                put(
                    "publishedArchive",
                    buildJsonObject {
                        put("fileName", output.name)
                        put("sha256", binaryDigest(output))
                        put("archivePart", archivePart)
                        put("handedOff", !options.deferArchiveHandoff)
                    }
                )
            }
        )
        DiagnosticCaptureResult(output, sessionId, complete, usefulRecords, retry, manifest)
    }

    private suspend fun captureStage(
        session: File,
        stage: DiagnosticCaptureStage,
        options: DiagnosticCaptureOptions,
        available: Long,
        archivePart: Long,
        previousArchive: JsonObject?,
        parkedAfterStage: String? = null
    ): JsonObject {
        val existing = readReceipt(session, stage)
        require(!stage.resumableRecords || archivePart == 1L || existing != null) { "DIAGNOSTIC_CONTINUATION_CHECKPOINT_INVALID" }
        val olderPart = existing != null && (existing.long("archivePart") ?: 1) < archivePart
        // A latest-state projection must refresh its data and source cursors together.
        val continueOlderPart = stage.resumableRecords && !stage.refreshOnResume && olderPart
        val sourceReference = if (stage.refreshOnResume) {
            null
        } else if (existing?.get("sourceReference") is JsonObject) {
            existing["sourceReference"] as JsonObject
        } else if (continueOlderPart && existing["collectionCompleted"] == JsonPrimitive(true)) {
            stageReference(requireNotNull(existing), requireNotNull(previousArchive))
        } else {
            null
        }
        val limit = if (stage.resumableRecords) available else minOf(options.maxStageBytes, available)
        if (!stage.refreshOnResume &&
            sourceReference == null &&
            existing != null &&
            existing.text("status") == "COMPLETED" &&
            (!stage.resumableRecords || !olderPart) &&
            (existing.long("bytes") ?: Long.MAX_VALUE) <= limit &&
            validStageFile(session, existing)
        ) {
            return JsonObject(existing + ("reusedCheckpoint" to JsonPrimitive(true)))
        }
        val started = System.currentTimeMillis()
        val startedNanos = System.nanoTime()
        val memoryBefore = options.memorySampler()
        val progressFile = File(session, "${stage.id}.progress.json")
        val receiptFile = File(session, "${stage.id}.receipt.json")
        val part = File(session, "${stage.fileName}.partial")
        val destination = File(session, stage.fileName)
        val progress = readProgress(session, stage, archivePart)
        // An unpublished committed prefix has no external archive to reference yet.
        // Preserve it when a smaller retry cannot hold it, rather than restarting its source.
        require(progress == null || (progress.long("bytes") ?: Long.MAX_VALUE) <= limit) { "DIAGNOSTIC_RESUME_BUDGET_TOO_SMALL" }
        val initialCursor = progress?.get("cursor") as? JsonObject ?: if (continueOlderPart) existing["cursor"] as? JsonObject else null
        val continuedFrom = progress?.get("continuedFrom") as? JsonObject ?: if (continueOlderPart) {
            stageReference(requireNotNull(existing), requireNotNull(previousArchive))
        } else {
            null
        }
        if (progress != null) {
            if (!part.isFile) check(destination.renameTo(part)) { "DIAGNOSTIC_CHECKPOINT_RESUME_FAILED" }
            java.io.RandomAccessFile(part, "rw").use { it.setLength(requireNotNull(progress.long("bytes"))) }
        }
        var failure: Throwable? = null
        var sink: DiagnosticStageSink? = null
        var collectorInvoked = false
        try {
            FileOutputStream(part, progress != null).use { output ->
                sink = DiagnosticStageSink(
                    output,
                    options,
                    limit,
                    if (stage.critical || stage.lowMemorySafe) minOf(options.minimumHeadroomBytes, 1024L * 1024) else options.minimumHeadroomBytes,
                    progress,
                    initialCursor,
                    if (stage.resumableRecords) {
                        { state ->
                            atomicJson(
                                progressFile,
                                JsonObject(
                                    state + mapOf(
                                        "id" to JsonPrimitive(stage.id),
                                        "archivePart" to JsonPrimitive(archivePart),
                                        "continuedFrom" to (continuedFrom ?: JsonNull)
                                    )
                                )
                            )
                        }
                    } else {
                        null
                    },
                    recordDirectory = requireNotNull(part.parentFile)
                )
                val target = requireNotNull(sink)
                try {
                    if (initialCursor != null && progress == null) {
                        (existing?.get("omissions") as? JsonObject)?.forEach { (reason, count) ->
                            (count as? JsonPrimitive)?.content?.toLongOrNull()?.takeIf { it > 0 }?.let { target.omit(reason, it) }
                        }
                        target.checkpoint(initialCursor)
                    }
                    if (parkedAfterStage != null && sourceReference == null) throw DiagnosticCaptureParked(parkedAfterStage)
                    target.checkBudget()
                    if (sourceReference != null) {
                        target.note(
                            buildJsonObject {
                                put("kind", "diagnostic_stage_reference")
                                put("source", sourceReference)
                                put("meaning", "This completed source stage is in the identified earlier archive part; its payload is not duplicated here.")
                            }.toString()
                        )
                        initialCursor?.let(target::checkpoint)
                    } else {
                        val endTrace = options.traceStage(stage.id)
                        try {
                            collectorInvoked = true
                            stage.capture(target)
                        } finally {
                            endTrace()
                        }
                    }
                } catch (problem: Throwable) {
                    target.discardUncommitted()
                    throw problem
                } finally {
                    target.finish()
                }
            }
        } catch (cancelled: CancellationException) {
            failure = cancelled
        } catch (pressure: OutOfMemoryError) {
            failure = pressure
        } catch (problem: Exception) {
            failure = problem
        }
        options.guard()
        val records = sink?.records ?: 0
        val evidenceRecords = sink?.evidenceRecords ?: 0
        val omissions = sink?.omissions.orEmpty()
        val bytes = sink?.bytes ?: 0
        if (part.isFile) {
            java.io.RandomAccessFile(part, "rw").use { output ->
                output.setLength(bytes)
                output.fd.sync()
            }
            check(part.renameTo(destination)) { "DIAGNOSTIC_STAGE_PUBLISH_FAILED" }
        } else if (destination.isFile) {
            check(destination.delete())
        }
        val status = when {
            failure == null && sourceReference != null -> existing?.text("status") ?: "COMPLETED"
            failure == null && omissions.isNotEmpty() -> "PARTIAL"
            failure == null && stage.critical && evidenceRecords == 0L -> "EMPTY"
            failure == null && records > 0 -> "COMPLETED"
            failure == null -> "EMPTY"
            failure is DiagnosticCaptureParked -> "PARTIAL"
            records > 0 -> "PARTIAL"
            else -> "FAILED"
        }
        val reason = when (val problem = failure) {
            null -> when {
                sourceReference != null -> existing?.text("omissionReason")
                omissions.isNotEmpty() -> "RETAINED_SOURCE_OMISSIONS"
                records == 0L || stage.critical && evidenceRecords == 0L -> stage.emptyReason.take(128)
                else -> null
            }
            is CancellationException -> "CAPTURE_CANCELLED"
            is OutOfMemoryError, is JavaHeapWorkDeferred, is DiagnosticCaptureParked -> "JAVA_HEAP_PRESSURE"
            is DiagnosticCaptureLimit -> problem.reason
            is IOException -> "SOURCE_IO_FAILURE"
            else -> "SOURCE_CAPTURE_FAILURE"
        }
        val summary = if (destination.isFile) measure(destination, options.maxArchiveBytes) else FileMeasure(0, 0, digestText(""), readability = DiagnosticEvidencePreflight.forFile(stage.fileName)?.counts())
        check(summary.bytes == bytes && summary.records == records) { "DIAGNOSTIC_STAGE_VALIDATION_FAILED" }
        val memoryAfter = options.memorySampler()
        val receipt = buildJsonObject {
            put("id", stage.id)
            put("fileName", stage.fileName)
            put("status", status)
            put("collectionCompleted", failure == null)
            put("collectorInvoked", collectorInvoked)
            if (failure is DiagnosticCaptureParked) {
                put("collectionDisposition", "WAITING_MEMORY")
                put("parkedAfterStage", failure.afterStage)
            }
            put("phaseTimings", sink?.phaseTimings?.json() ?: JsonNull)
            put(
                "availability",
                if (failure != null || omissions.isNotEmpty()) if (records == 0L) "UNAVAILABLE" else "PARTIAL" else if (sourceReference != null) {
                    "REFERENCED"
                } else if (evidenceRecords == 0L && records > 0L) {
                    if (stage.content == DiagnosticStageContent.CONFIGURATION) "CONFIGURATION_ONLY" else "METADATA_ONLY"
                } else if (evidenceRecords == 0L) {
                    "EMPTY_RETAINED"
                } else {
                    "AVAILABLE"
                }
            )
            // Priority controls collection order. A local evidence requirement applies
            // only to sections whose observations should actually occur in this part.
            val expectedEmpty = stage.eventOnly &&
                status == "EMPTY" &&
                records > 0 &&
                failure == null &&
                omissions.isEmpty() &&
                (collectorInvoked || existing?.get("expectedEmpty") == JsonPrimitive(true))
            val linked = status == "COMPLETED" && (sourceReference?.long("evidenceRecords") ?: 0) > 0
            put("critical", stage.critical && !expectedEmpty && !linked)
            if (stage.critical && (expectedEmpty || linked)) put("criticalCollectionPriority", true)
            if (expectedEmpty) put("expectedEmpty", true)
            put("records", records)
            put("evidenceRecords", evidenceRecords)
            put("metadataRecords", records - evidenceRecords)
            put("content", stage.content.name)
            put("omissions", JsonObject(omissions.mapValues { JsonPrimitive(it.value) }))
            put("bytes", bytes)
            put("sha256", summary.sha256)
            put("recordChainSha256", summary.recordChainSha256)
            summary.readability?.let { put("readability", it) }
            put("startedAtMillis", started)
            put("completedAtMillis", System.currentTimeMillis())
            put("durationMillis", (System.nanoTime() - startedNanos).coerceAtLeast(0) / 1_000_000)
            put("omissionReason", reason?.let(::JsonPrimitive) ?: JsonNull)
            put("errorClass", failure?.takeUnless { it is DiagnosticCaptureParked }?.javaClass?.simpleName?.take(96)?.let(::JsonPrimitive) ?: JsonNull)
            put("reusedCheckpoint", progress != null)
            put("archivePart", archivePart)
            put("resumableRecords", stage.resumableRecords)
            put("cursor", sink?.resumeCursor ?: initialCursor ?: JsonNull)
            put("continuedFrom", continuedFrom ?: JsonNull)
            put("sourceReference", sourceReference ?: JsonNull)
            put("memoryBefore", memoryBefore.json())
            put("memoryAfter", memoryAfter.json())
            put("processMemoryInterval", memoryAfter.intervalSince(memoryBefore))
            put("heapDeferral", sink?.heapDeferral ?: JsonNull)
            put("cooperativeHeapRecovery", options.cooperativeHeapRecovery)
            put("memoryGuard", sink?.memoryGuardEvidence() ?: JsonNull)
        }
        atomicJson(receiptFile, receipt)
        if (failure is CancellationException) throw failure
        return receipt
    }

    // Only the bundle verifier may confirm that these linked observations are present.
    // The local evidence count must stay at zero for a reference-only section.
    private fun linkedEvidence(row: JsonObject): Boolean {
        val reference = row["sourceReference"] as? JsonObject ?: return false
        return row.text("status") == "COMPLETED" && (reference.long("evidenceRecords") ?: 0) > 0
    }

    private fun stageReference(receipt: JsonObject, archive: JsonObject): JsonObject = buildJsonObject {
        put("archive", archive)
        put("stage", receipt["id"] ?: JsonNull)
        put("fileName", receipt["fileName"] ?: JsonNull)
        put("sha256", receipt["sha256"] ?: JsonNull)
        put("records", receipt["records"] ?: JsonNull)
        put("evidenceRecords", receipt["evidenceRecords"] ?: JsonPrimitive(0))
        put("bytes", receipt["bytes"] ?: JsonNull)
        put("omissions", receipt["omissions"] ?: JsonObject(emptyMap()))
    }

    /** A failed copy/share preparation must deliver its existing part before advancing source cursors. */
    fun pendingArchive(directory: File, sourceIdentity: String, sessionId: String): DiagnosticCaptureResult? {
        require(sessionPattern.matches(sessionId)) { "INVALID_DIAGNOSTIC_SESSION" }
        val session = File(directory, "diagnostic-capture-checkpoints/$sessionId")
        val saved = readObject(File(session, "session.json"), CHECKPOINT_LIMIT)
        require(saved.text("sourceIdentityHash") == digestText(sourceIdentity)) { "DIAGNOSTIC_SOURCE_CHANGED" }
        val published = saved["publishedArchive"] as? JsonObject ?: return null
        if (published["handedOff"] != JsonPrimitive(false)) return null
        val name = requireNotNull(published.text("fileName"))
        require(name == File(name).name && name.endsWith(".zip") && sessionId in name) { "INVALID_DIAGNOSTIC_ARCHIVE" }
        val archive = File(directory, name)
        require(archive.isFile && archive.canonicalFile.parentFile == directory.canonicalFile) { "DIAGNOSTIC_PENDING_ARCHIVE_UNAVAILABLE" }
        require(archive.length() in 1..256L * 1024 * 1024) { "DIAGNOSTIC_ARCHIVE_BYTE_LIMIT" }
        require(binaryDigest(archive) == published.text("sha256")) { "DIAGNOSTIC_PENDING_ARCHIVE_CORRUPT" }
        val manifest = verify(archive, 256L * 1024 * 1024)
        require(manifest.text("sessionId") == sessionId && manifest.text("sourceIdentityHash") == saved.text("sourceIdentityHash")) { "DIAGNOSTIC_SOURCE_CHANGED" }
        return DiagnosticCaptureResult(
            archive,
            sessionId,
            manifest["captureCompleted"] == JsonPrimitive(true),
            requireNotNull(manifest.long("usefulRecords")),
            manifest["retryRecommended"] == JsonPrimitive(true),
            manifest
        )
    }

    /** Call only after the archive is durable at the user-facing export destination. */
    fun acknowledgeArchiveHandoff(directory: File, result: DiagnosticCaptureResult, retainArchive: Boolean = false) {
        require(sessionPattern.matches(result.sessionId)) { "INVALID_DIAGNOSTIC_SESSION" }
        val sessionFile = File(directory, "diagnostic-capture-checkpoints/${result.sessionId}/session.json")
        val saved = readObject(sessionFile, CHECKPOINT_LIMIT)
        val published = requireNotNull(saved["publishedArchive"] as? JsonObject)
        require(published.text("fileName") == result.file.name && saved.text("sourceIdentityHash") == result.manifest.text("sourceIdentityHash")) { "DIAGNOSTIC_ARCHIVE_HANDOFF_CHANGED" }
        if (retainArchive) {
            val index = File(sessionFile.parentFile, "retained-archives.json")
            val retained = retainedArchives(directory, sessionFile.parentFile).filter { it.isFile && it.name != result.file.name }.toMutableList()
            retained += result.file
            val removed = mutableListOf<File>()
            while (retained.size > 64 || retained.size > 1 && retained.sumOf { it.length() } > 256L * 1024 * 1024) removed += retained.removeAt(0)
            atomicJson(index, buildJsonObject { put("fileNames", JsonArray(retained.map { JsonPrimitive(it.name) })) })
            removed.forEach { it.delete() }
        }
        atomicJson(sessionFile, JsonObject(saved + ("publishedArchive" to JsonObject(published + ("handedOff" to JsonPrimitive(true))))))
        if (!retainArchive) result.file.delete()
    }

    fun findResumableSession(directory: File, sourceIdentity: String): String? {
        val expected = digestText(sourceIdentity)
        return File(directory, "diagnostic-capture-checkpoints").listFiles().orEmpty()
            .filter { it.isDirectory && sessionPattern.matches(it.name) }
            .mapNotNull { folder ->
                runCatching { readObject(File(folder, "session.json"), CHECKPOINT_LIMIT) }.getOrNull()
                    ?.takeIf {
                        val handoffPending = (it["publishedArchive"] as? JsonObject)?.get("handedOff") == JsonPrimitive(false)
                        val sourceReviewOnly = it["resumable"] == JsonPrimitive(false) &&
                            it["retryRecommended"] == JsonPrimitive(false) &&
                            it["recoveryAction"] == JsonPrimitive(DiagnosticCaptureRecovery.SOURCE_LIMIT_REVIEW_REQUIRED)
                        it.text("sourceIdentityHash") == expected &&
                            (handoffPending || it["requiresFreshEvidence"] != JsonPrimitive(true) && !sourceReviewOnly && (it["captureCompleted"] != JsonPrimitive(true) || it["retryRecommended"] == JsonPrimitive(true)))
                    }
                    ?.let { folder.name to (it.long("updatedAtMillis") ?: 0) }
            }.maxByOrNull { it.second }?.first
    }

    /** Fully inflates every entry, verifies names, records, bytes and digests within a hard total bound. */
    fun verify(archive: File, maxBytes: Long = 64L * 1024 * 1024): JsonObject {
        val observed = linkedMapOf<String, FileMeasure>()
        var manifest: JsonObject? = null
        var remaining = maxBytes
        ZipInputStream(archive.inputStream().buffered(8192)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                require(!entry.isDirectory && safeFile.matches(entry.name) && entry.name !in observed) { "CORRUPT_DIAGNOSTIC_ENTRY" }
                if (entry.name == "manifest.json") {
                    val bytes = readBounded(zip, minOf(MANIFEST_LIMIT.toLong(), remaining).toInt())
                    manifest = Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject
                    observed[entry.name] = FileMeasure(bytes.size.toLong(), 0, "")
                } else {
                    observed[entry.name] = measure(zip, remaining, fileName = entry.name)
                }
                remaining -= observed.getValue(entry.name).bytes
                require(remaining >= 0) { "DIAGNOSTIC_ARCHIVE_BYTE_LIMIT" }
            }
        }
        val saved = requireNotNull(manifest) { "MISSING_DIAGNOSTIC_MANIFEST" }
        require(saved.text("schema") == SCHEMA) { "UNSUPPORTED_DIAGNOSTIC_SCHEMA" }
        val stages = saved["stages"] as? JsonArray ?: error("MISSING_DIAGNOSTIC_STAGES")
        require(stages.size in 1..32)
        val names = hashSetOf<String>()
        var count = 0L
        stages.forEach { item ->
            val row = item.jsonObject
            val name = requireNotNull(row.text("fileName"))
            require(name != "manifest.json" && safeFile.matches(name) && names.add(name))
            val expectedBytes = requireNotNull(row.long("bytes"))
            val expectedRecords = requireNotNull(row.long("records"))
            val evidence = requireNotNull(row.long("evidenceRecords"))
            require(expectedBytes >= 0 && expectedRecords >= 0 && evidence in 0..expectedRecords)
            val actual = requireNotNull(observed[name]) { "MISSING_DIAGNOSTIC_STAGE" }
            require(actual.bytes == expectedBytes && actual.records == expectedRecords && actual.sha256 == row.text("sha256")) { "DIAGNOSTIC_STAGE_MISMATCH" }
            if ("exportPreflight" in saved) {
                require(row["readability"] == actual.readability) { "DIAGNOSTIC_READABILITY_MISMATCH" }
                require(row.text("recordChainSha256") == actual.recordChainSha256) { "DIAGNOSTIC_RECORD_CHAIN_MISMATCH" }
            }
            val status = row.text("status")
            if (row["expectedEmpty"] == JsonPrimitive(true)) {
                val validEmpty = status == "EMPTY" &&
                    expectedRecords > 0 &&
                    evidence == 0L &&
                    row["collectionCompleted"] == JsonPrimitive(true) &&
                    row["critical"] == JsonPrimitive(false) &&
                    (row["omissions"] as? JsonObject)?.isEmpty() == true
                require(validEmpty) { "INVALID_EXPECTED_EMPTY_STAGE" }
            }
            require(status in setOf("COMPLETED", "EMPTY", "PARTIAL", "FAILED"))
            require(status != "COMPLETED" || expectedRecords > 0) { "EMPTY_DIAGNOSTICS_CANNOT_BE_COMPLETE" }
            require(status != "EMPTY" || evidence == 0L && row.text("omissionReason") != null)
            count += evidence
        }
        require(observed.keys == names + "manifest.json")
        require(saved.long("usefulRecords") == count)
        val rows = stages.map { it.jsonObject }
        val complete = rows.all { it.text("status") in setOf("COMPLETED", "EMPTY") }
        val criticalAvailable = rows.any { it["critical"] == JsonPrimitive(true) && (it.long("evidenceRecords") ?: 0) > 0 }
        val emptyCritical = rows.any { it["critical"] == JsonPrimitive(true) && (it.long("evidenceRecords") ?: 0) == 0L }
        require(saved["captureCompleted"] == JsonPrimitive(complete) && saved["capturedFully"] == JsonPrimitive(false))
        require(saved["criticalEvidenceAvailable"] == JsonPrimitive(criticalAvailable) && saved["emptyCriticalEvidence"] == JsonPrimitive(emptyCritical))
        saved["evidenceAvailability"]?.let { require(it == evidenceAvailability(rows)) { "DIAGNOSTIC_EVIDENCE_AVAILABILITY_MISMATCH" } }
        // Archives written before this additive field remain readable. When present,
        // its counts and availability must match the immutable section receipts.
        saved["invocationCoverage"]?.let { require(it == DiagnosticInvocationCoverage.stage(rows.firstOrNull { row -> row.text("id") == "invocations" })) { "DIAGNOSTIC_INVOCATION_COVERAGE_MISMATCH" } }
        val newCapture = saved["exportPreflight"]?.let {
            require(it == DiagnosticEvidencePreflight.summary(rows)) { "DIAGNOSTIC_PREFLIGHT_MISMATCH" }
            require(saved.long("captureCompletionPercent") == rows.count { row -> row.text("status") in setOf("COMPLETED", "EMPTY") } * 100L / rows.size)
            it.jsonObject["newCaptureRequired"] == JsonPrimitive(true)
        } == true
        if (newCapture && saved["resumable"] == JsonPrimitive(false)) require(saved.text("recoveryAction") == "NEW_CAPTURE_REQUIRED")
        val needsAttention = newCapture || !complete || emptyCritical || (count == 0L && rows.none(::linkedEvidence))
        saved["needsAttention"]?.let { require(it == JsonPrimitive(needsAttention)) { "DIAGNOSTIC_ATTENTION_STATE_MISMATCH" } }
        val expectedRetry = newCapture || needsAttention && !DiagnosticCaptureRecovery.onlySourceLimits(rows)
        // Legacy v1 archives used retryRecommended for every incomplete section,
        // including source omissions that collection cannot recover. Keep those
        // archives readable while new manifests distinguish review from retry.
        val legacyRetry = saved["needsAttention"] == null && saved["retryRecommended"] == JsonPrimitive(needsAttention)
        require(saved["retryRecommended"] == JsonPrimitive(expectedRetry) || legacyRetry)
        return saved
    }

    private fun evidenceAvailability(rows: List<JsonObject>): JsonObject = buildJsonObject {
        val critical = rows.filter { it["critical"] == JsonPrimitive(true) }
        val available = critical.filter { (it.long("evidenceRecords") ?: 0) > 0 }
        val empty = critical.filter { (it.long("evidenceRecords") ?: 0) == 0L }
        val incomplete = critical.filter { it.text("status") !in setOf("COMPLETED", "EMPTY") }
        put("criticalSectionCount", critical.size)
        put("criticalSectionsWithEvidence", available.size)
        put("criticalSectionsWithoutEvidence", empty.size)
        put("incompleteCriticalSections", incomplete.size)
        put("availableCriticalSections", JsonArray(available.map { it["id"] ?: JsonNull }))
        put("emptyCriticalSections", JsonArray(empty.map { it["id"] ?: JsonNull }))
        put("applicationLogRecords", rows.filter { it.text("id") in setOf("critical_logs", "recent_logs") }.sumOf { it.long("evidenceRecords") ?: 0 })
        put("scope", "Available means at least one retained observation, not complete coverage; empty refers to another critical section and can coexist with available evidence.")
    }

    private fun pruneCheckpoints(root: File, retainedSession: String?) {
        val expiry = System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000
        val candidates = root.listFiles().orEmpty().filter {
            it.isDirectory &&
                sessionPattern.matches(it.name) &&
                it.name != retainedSession &&
                it.canonicalFile.parentFile == root.canonicalFile
        }.sortedByDescending { File(it, "session.json").lastModified() }
        candidates.forEachIndexed { index, folder ->
            if (index >= 3 || folder.lastModified() < expiry) {
                val retained = retainedArchives(root.parentFile, folder)
                folder.deleteRecursively()
                retained.forEach { it.delete() }
            }
        }
    }

    /** Only explicitly retained working parts expire with their session; caller-owned exports do not. */
    private fun retainedArchives(directory: File, session: File): List<File> = runCatching {
        (readObject(File(session, "retained-archives.json"), CHECKPOINT_LIMIT)["fileNames"] as? JsonArray).orEmpty()
            .take(64).mapNotNull { (it as? JsonPrimitive)?.content }
            .filter { it == File(it).name && session.name in it && it.endsWith(".zip") }
            .map { File(directory, it) }.filter { it.canonicalFile.parentFile == directory.canonicalFile }
    }.getOrDefault(emptyList())

    private fun readReceipt(session: File, stage: DiagnosticCaptureStage): JsonObject? = runCatching {
        readObject(File(session, "${stage.id}.receipt.json"), CHECKPOINT_LIMIT).takeIf { it.text("id") == stage.id && it.text("fileName") == stage.fileName }
    }.getOrNull()

    private fun readProgress(session: File, stage: DiagnosticCaptureStage, archivePart: Long): JsonObject? {
        if (!stage.resumableRecords || stage.refreshOnResume) return null
        val part = File(session, "${stage.fileName}.partial")
        val destination = File(session, stage.fileName)
        return runCatching { readObject(File(session, "${stage.id}.progress.json"), CHECKPOINT_LIMIT) }.getOrNull()?.takeIf {
            it.long("archivePart") == archivePart &&
                it.text("id") == stage.id &&
                it["cursor"] is JsonObject &&
                validProgressFile(if (part.isFile) part else destination, it)
        }
    }

    private fun validStageFile(session: File, row: JsonObject): Boolean = runCatching {
        val name = requireNotNull(row.text("fileName"))
        require(safeFile.matches(name))
        val measured = measure(File(session, name), 256L * 1024 * 1024)
        measured.bytes == row.long("bytes") && measured.records == row.long("records") && measured.sha256 == row.text("sha256") && measured.readability == row["readability"]
    }.getOrDefault(false)

    private fun validProgressFile(file: File, progress: JsonObject): Boolean = runCatching {
        val bytes = requireNotNull(progress.long("bytes"))
        val records = requireNotNull(progress.long("records"))
        val evidence = requireNotNull(progress.long("evidenceRecords"))
        require(bytes in 0..256L * 1024 * 1024 && records >= 0 && evidence in 0..records && file.length() >= bytes)
        val measured = file.inputStream().use { measure(it, bytes, stopAfter = bytes) }
        measured.bytes == bytes && measured.records == records && measured.recordChainSha256 == progress.text("recordChainSha256")
    }.getOrDefault(false)

    private fun readObject(file: File, limit: Int): JsonObject = file.inputStream().use { Json.parseToJsonElement(readBounded(it, limit).decodeToString(throwOnInvalidSequence = true)).jsonObject }

    private fun atomicJson(file: File, data: JsonObject, limit: Int = CHECKPOINT_LIMIT) {
        val text = data.toString()
        val bytes = text.toByteArray(Charsets.UTF_8)
        require(bytes.size <= limit) { "DIAGNOSTIC_MANIFEST_BYTE_LIMIT" }
        val pending = File(file.parentFile, "${file.name}.partial")
        try {
            FileOutputStream(pending).use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            check(pending.renameTo(file)) { "DIAGNOSTIC_CHECKPOINT_PUBLISH_FAILED" }
        } finally {
            pending.delete()
        }
    }

    private data class FileMeasure(val bytes: Long, val records: Long, val sha256: String, val recordChainSha256: String = digestText(""), val readability: JsonObject? = null)

    private fun measure(file: File, limit: Long): FileMeasure = file.inputStream().use { measure(it, limit, fileName = file.name) }

    private fun measure(input: java.io.InputStream, limit: Long, stopAfter: Long? = null, fileName: String? = null): FileMeasure {
        val preflight = DiagnosticEvidencePreflight.forFile(fileName)
        val digest = MessageDigest.getInstance("SHA-256")
        val lineDigest = MessageDigest.getInstance("SHA-256")
        var chain = digestText("")
        val buffer = ByteArray(8192)
        var bytes = 0L
        var records = 0L
        var last = -1
        while (true) {
            if (stopAfter != null && bytes == stopAfter) break
            val requested = stopAfter?.let { minOf(buffer.size.toLong(), it - bytes).toInt() } ?: buffer.size
            val count = input.read(buffer, 0, requested)
            if (count < 0) break
            bytes += count
            require(bytes <= limit) { "DIAGNOSTIC_ARCHIVE_BYTE_LIMIT" }
            digest.update(buffer, 0, count)
            var lineStart = 0
            for (index in 0 until count) {
                if (buffer[index] == '\n'.code.toByte()) {
                    preflight?.append(buffer, lineStart, index, complete = true)
                    lineDigest.update(buffer, lineStart, index - lineStart)
                    chain = digestText("$chain:${hex(lineDigest.digest())}")
                    records++
                    lineStart = index + 1
                }
            }
            if (lineStart < count) {
                preflight?.append(buffer, lineStart, count, complete = false)
                lineDigest.update(buffer, lineStart, count - lineStart)
            }
            if (count > 0) last = buffer[count - 1].toInt()
        }
        require(bytes == 0L || last == '\n'.code) { "INCOMPLETE_DIAGNOSTIC_RECORD" }
        return FileMeasure(bytes, records, hex(digest.digest()), chain, preflight?.counts())
    }

    private fun binaryDigest(file: File): String = file.inputStream().use { input ->
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
        hex(digest.digest())
    }

    private fun readBounded(input: java.io.InputStream, limit: Int): ByteArray {
        require(limit >= 0)
        val output = java.io.ByteArrayOutputStream(minOf(4096, limit))
        val buffer = ByteArray(4096)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(output.size() + count <= limit) { "DIAGNOSTIC_METADATA_BYTE_LIMIT" }
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private fun digestText(value: String): String = hex(MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)))
    private fun hex(bytes: ByteArray): String = DiagnosticRecordChunks.hex(bytes)
    private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.takeUnless { it == JsonNull }?.content
    private fun JsonObject.long(name: String): Long? = text(name)?.toLongOrNull()
}
