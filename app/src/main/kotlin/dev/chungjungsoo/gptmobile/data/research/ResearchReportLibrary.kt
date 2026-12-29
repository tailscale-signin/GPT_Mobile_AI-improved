package dev.chungjungsoo.gptmobile.data.research

import android.content.Context
import dev.chungjungsoo.gptmobile.data.memory.v2.AndroidMemoryCipher
import dev.chungjungsoo.gptmobile.data.memory.v2.MemoryCipher
import dev.chungjungsoo.gptmobile.data.memory.v2.MemoryCipherContext
import dev.chungjungsoo.gptmobile.data.model.ResearchContentScope
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryReceipt
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream

/** A report owns its answer, citation passages and verdicts. It never grants permission to reuse them. */
data class SavedResearchReport(
    val question: String,
    val rootWorkId: String,
    val chatId: Int,
    val runId: String,
    val revision: Long,
    val snapshot: ResearchSnapshot,
    val text: String,
    val receipt: ResearchDeliveryReceipt,
    val savedAtMillis: Long,
    val messageId: Int? = null,
    val topic: String = "Unfiled",
    val complete: Boolean = false,
    val parentId: String? = null,
    val unread: Boolean = false,
    val effortPreset: dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort? = null,
    val sourceScope: ResearchContentScope? = null
) {
    val id: String get() = savedResearchReportId(chatId, rootWorkId, runId, messageId, receipt.revisionId)
}

internal fun savedResearchReportId(chatId: Int, rootWorkId: String, runId: String, messageId: Int?, revisionId: String): String =
    researchHash(listOf(chatId, rootWorkId, runId, messageId, revisionId).joinToString("\u0000"))

/** Progress cards refer to one settled attempt. A retry can inherit the previous checkpoint. */
internal data class ResearchReportKey(val chatId: Int, val rootWorkId: String, val runId: String, val revisionId: String) {
    fun matches(report: SavedResearchReport): Boolean =
        chatId == report.chatId && rootWorkId == report.rootWorkId && runId == report.runId && revisionId == report.receipt.revisionId
}

internal fun ResearchExecutionRecord.publishedReportKey(): ResearchReportKey? {
    if (attempt.state !in setOf(ResearchAttemptState.COMPLETED, ResearchAttemptState.PARTIAL)) return null
    val digest = attempt.checkpointId?.takeIf { it.isNotBlank() } ?: return null
    val runId = receipts.lastOrNull {
        it.attemptId == attempt.attemptId && it.generation == attempt.generation && it.state == attempt.state
    }?.runId?.takeIf { it.isNotBlank() } ?: return null
    return ResearchReportKey(accepted.chatId, accepted.rootWorkId, runId, digest)
}

@Serializable
internal data class ResearchReportSummary(
    val id: String,
    val chatId: Int,
    val rootWorkId: String,
    val runId: String,
    val question: String,
    val topic: String,
    val revision: Long,
    val savedAtMillis: Long,
    val readable: Int,
    val target: Int,
    val complete: Boolean,
    val parentId: String?,
    val unread: Boolean,
    val effortPreset: dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort? = null,
    val sourceScope: ResearchContentScope? = null
)

@Serializable
internal data class ResearchLibraryIndex(
    val topics: List<String> = listOf("Unfiled"),
    val reports: List<ResearchReportSummary> = emptyList(),
    val removed: Set<String> = emptySet(),
    val schemaVersion: Int = 1
) {
    fun matching(query: String, topic: String?): List<ResearchReportSummary> {
        val term = query.trim()
        return reports.filter {
            (topic == null || it.topic == topic) && (it.question.contains(term, ignoreCase = true) || it.topic.contains(term, ignoreCase = true))
        }
    }
}

@Serializable
private data class ResearchReportBody(
    val question: String,
    val text: String,
    val receipt: ResearchDeliveryReceipt,
    val messageId: Int?,
    val snapshot: JsonObject
)

/** Only opaque, in-process IDs are used for the transient archive warning. */
internal object ResearchArchiveWrites {
    private val failedIds = MutableStateFlow<List<String>>(emptyList())
    val failures = failedIds.asStateFlow()

    suspend fun save(id: String, write: suspend () -> Boolean): Boolean {
        repeat(3) { attempt ->
            try {
                val saved = write()
                failedIds.update { it - id }
                return saved
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (failure !is java.io.IOException || attempt == 2) {
                    failedIds.update { ((it - id) + id).takeLast(32) }
                    throw failure
                }
                kotlinx.coroutines.delay(150L * (attempt + 1))
            }
        }
        return false
    }
}

/** Keep report versions separate from the replaceable study cache and the task outbox.
 * Readers load only index rows until a particular report is opened. Body first, index last.
 */
class ResearchReportLibrary internal constructor(private val directory: File, private val cipher: MemoryCipher) {
    constructor(context: Context) : this(File(context.noBackupFilesDir, "research-reports"), deviceCipher)

    private companion object {
        val deviceCipher by lazy { AndroidMemoryCipher() }
        val mutex = Mutex()
        val changes = MutableStateFlow(0L)
        val json = Json { ignoreUnknownKeys = true }
        const val CHUNK = 512 * 1024
        const val INDEX = "catalog"
    }

    internal val revisions get() = changes.asStateFlow()

    private suspend fun <T> access(block: (ResearchLibraryIndex) -> T) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val index = if (file(INDEX).exists()) read<ResearchLibraryIndex>(INDEX) else ResearchLibraryIndex()
            check(index.schemaVersion == 1)
            block(index)
        }
    }

    internal suspend fun index(): ResearchLibraryIndex = access { it }

    internal suspend fun openPublication(key: ResearchReportKey): SavedResearchReport? = access { index ->
        val report = index.reports.asSequence()
            .filter { it.chatId == key.chatId && it.rootWorkId == key.rootWorkId && it.runId == key.runId }
            .map(::decode)
            .firstOrNull(key::matches) ?: return@access null
        markRead(index, report)
    }

    internal suspend fun open(id: String, expectedChatId: Int? = null, expectedMessageId: Int? = null): SavedResearchReport? = access { index ->
        val row = index.reports.singleOrNull { it.id == id } ?: return@access null
        if (expectedChatId != null && row.chatId != expectedChatId) return@access null
        val report = decode(row)
        if (expectedMessageId != null && report.messageId != expectedMessageId) return@access null
        markRead(index, report)
    }

    private fun markRead(index: ResearchLibraryIndex, report: SavedResearchReport): SavedResearchReport {
        if (!report.unread) return report
        val id = report.id
        commit(index.copy(reports = index.reports.map { if (it.id == id) it.copy(unread = false) else it }))
        return report.copy(unread = false)
    }

    internal suspend fun retain(report: SavedResearchReport, parentId: String?, allowed: () -> Boolean): Boolean = access { index ->
        if (!allowed()) return@access false
        require(report.chatId > 0 && report.runId.isNotBlank() && report.rootWorkId.isNotBlank() && report.revision > 0)
        require(report.text.isNotBlank() && report.receipt.matchesRevision(report.text))
        require(report.snapshot.taskChatId in setOf(0, report.chatId))
        require(report.snapshot.rootWorkId.isBlank() || report.snapshot.rootWorkId == report.rootWorkId)
        val id = report.id
        if (id in index.removed) return@access false
        if (index.reports.any { it.id == id }) return@access true
        val previous = index.reports.firstOrNull { it.chatId == report.chatId && it.rootWorkId == report.rootWorkId }
            ?: index.reports.singleOrNull { it.id == parentId && it.question == report.question.take(512) }?.takeIf { decode(it).question == report.question }
        val readable = report.snapshot.sources.readableWorkCount()
        val row = ResearchReportSummary(
            id = id, chatId = report.chatId, rootWorkId = report.rootWorkId, runId = report.runId,
            question = report.question.take(512), topic = previous?.topic ?: "Unfiled",
            revision = maxOf(report.revision, (previous?.revision ?: 0L) + 1L),
            savedAtMillis = report.savedAtMillis, readable = readable, target = report.snapshot.targetSources,
            complete = report.complete && report.receipt.accepted && readable > 0,
            parentId = previous?.id, unread = report.unread, effortPreset = report.effortPreset,
            sourceScope = report.sourceScope
        )
        // A captured passage is self-contained. Drop transient provider and cache paths.
        val evidence = report.snapshot.copy(
            sources = report.snapshot.sources.map { it.copy(accessUrl = "", bodyChunks = emptyList()) },
            frontierCursors = emptyMap(),
            pendingQueries = emptyList(),
            delegationPlan = null,
            toolEvents = emptyList(),
            modelEvents = emptyList()
        )
        write(id, ResearchReportBody(report.question, report.text, report.receipt, report.messageId, evidence.json()))
        if (!allowed()) {
            Files.deleteIfExists(file(id).toPath())
            return@access false
        }
        commit(index.copy(reports = listOf(row) + index.reports))
        true
    }

    internal suspend fun createTopic(value: String): String = access { index ->
        val topic = value.trim()
        require(topic.isNotEmpty() && topic.length <= 64 && topic.none { it.isISOControl() } && !topic.equals("All", true))
        index.topics.firstOrNull { it.equals(topic, true) } ?: topic.also {
            commit(index.copy(topics = index.topics + topic))
        }
    }

    internal suspend fun move(id: String, topic: String) = access { index ->
        require(topic in index.topics && index.reports.any { it.id == id })
        commit(index.copy(reports = index.reports.map { if (it.id == id) it.copy(topic = topic) else it }))
    }

    internal suspend fun remove(id: String) = removeMatching { it.id == id }

    internal suspend fun deleteChat(chatId: Int) = removeMatching { it.chatId == chatId }

    private suspend fun removeMatching(matches: (ResearchReportSummary) -> Boolean) = access { index ->
        val removed = index.reports.filter(matches).map { it.id }
        if (removed.isEmpty()) return@access
        // Tombstones prevent duplicate settlement events restoring a removed report.
        commit(index.copy(reports = index.reports.filterNot(matches), removed = index.removed + removed))
        removed.forEach { Files.deleteIfExists(file(it).toPath()) }
    }

    private fun decode(row: ResearchReportSummary): SavedResearchReport {
        val body = read<ResearchReportBody>(row.id)
        check(body.receipt.matchesRevision(body.text))
        val snapshot = requireNotNull(ResearchSnapshot.parse(body.snapshot))
        return SavedResearchReport(
            body.question, row.rootWorkId, row.chatId, row.runId, row.revision, snapshot, body.text, body.receipt,
            row.savedAtMillis, body.messageId, row.topic, row.complete, row.parentId, row.unread, row.effortPreset, row.sourceScope
        ).also { check(it.id == row.id) }
    }

    private fun commit(index: ResearchLibraryIndex) {
        write(INDEX, index)
        changes.update { it + 1 }
    }

    private fun file(id: String): File {
        require(id == INDEX || id.matches(Regex("[a-f0-9]{64}")))
        return File(directory, "$id.record")
    }

    private fun binding(id: String, part: Int, total: Int) =
        MemoryCipherContext("research-report-v1", id, part.toLong(), "library/$total")

    // The app cipher bounds individual payloads to one MiB. Authenticate order and length
    // separately for each block so even a 100-source report stays within that boundary.
    @OptIn(ExperimentalSerializationApi::class)
    private inline fun <reified T> write(id: String, value: T) {
        val buffer = ByteArrayOutputStream()
        GZIPOutputStream(buffer).use { json.encodeToStream(value, it) }
        val bytes = buffer.toByteArray()
        val parts = (bytes.size + CHUNK - 1) / CHUNK
        check(directory.mkdirs() || directory.isDirectory)
        val target = file(id)
        val pending = File(directory, "$id.pending")
        try {
            FileOutputStream(pending).use { fileStream ->
                val stream = DataOutputStream(fileStream)
                stream.writeInt(parts)
                repeat(parts) { part ->
                    val chunk = bytes.copyOfRange(part * CHUNK, minOf(bytes.size, (part + 1) * CHUNK))
                    val sealed = cipher.encrypt(chunk, binding(id, part, parts))
                    stream.writeInt(sealed.size)
                    stream.write(sealed)
                }
                stream.flush()
                fileStream.fd.sync()
            }
            Files.move(pending.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            pending.delete()
        }
    }

    @OptIn(ExperimentalSerializationApi::class)
    private inline fun <reified T> read(id: String): T {
        val input = file(id)
        val buffer = ByteArrayOutputStream()
        DataInputStream(input.inputStream().buffered()).use { stream ->
            val parts = stream.readInt()
            require(parts > 0 && parts <= input.length() / 4)
            repeat(parts) { part ->
                val length = stream.readInt()
                require(length in 1..(CHUNK + 128))
                val sealed = ByteArray(length)
                stream.readFully(sealed)
                buffer.write(cipher.decrypt(sealed, binding(id, part, parts)))
            }
            require(stream.read() == -1)
        }
        return GZIPInputStream(ByteArrayInputStream(buffer.toByteArray())).use { json.decodeFromStream<T>(it) }
    }
}

internal fun canArchiveResearchReport(
    persistent: Boolean,
    activePrivacy: Boolean,
    temporary: Boolean?,
    privacyLocked: Boolean?
): Boolean = persistent && !activePrivacy && temporary == false && privacyLocked == false

/** Only terminal, message-bound revisions can enter the library. An early finish remains partial. */
internal fun settledResearchReport(
    settled: ResearchExecutionRecord,
    expected: ResearchAttempt,
    runId: String,
    messageId: Int,
    text: String,
    receipt: ResearchDeliveryReceipt?,
    evidence: ResearchSnapshot?,
    complete: Boolean,
    unread: Boolean
): SavedResearchReport? {
    val attempt = settled.attempt
    if (attempt.attemptId != expected.attemptId || attempt.generation != expected.generation) return null
    val key = settled.publishedReportKey() ?: return null
    if (messageId <= 0 || text.isBlank() || key.runId != runId || key.revisionId != researchHash(text)) return null
    val task = settled.accepted
    if (task.targetSources <= 0) return null
    val snapshot = evidence ?: ResearchSnapshot(task.taskText, phase = "No evidence")
    if (snapshot.taskChatId !in setOf(0, task.chatId) || snapshot.rootWorkId.isNotBlank() && snapshot.rootWorkId != task.rootWorkId) return null
    if (receipt != null && !receipt.matchesRevision(text)) return null
    val accepted = complete && attempt.state == ResearchAttemptState.COMPLETED
    // A Combined answer has its own checked digest. Preserve that identity and the available
    // evidence, without inventing a research packet or an independent reviewer.
    val display = receipt ?: ResearchDeliveryReceipt(
        reportValidity = if (accepted) dev.chungjungsoo.gptmobile.data.research.delivery.ResearchReportValidity.ACCEPTED else dev.chungjungsoo.gptmobile.data.research.delivery.ResearchReportValidity.INCOMPLETE,
        evidenceAvailable = snapshot.sources.any { it.readable },
        packetDigest = "",
        revisionId = key.revisionId,
        sourceIds = snapshot.sources.map { it.id },
        claimIds = snapshot.claims.map { researchHash(it.sourceId + it.text + it.quote) }
    )
    return SavedResearchReport(
        question = task.taskText, rootWorkId = task.rootWorkId, chatId = task.chatId, runId = runId,
        revision = attempt.generation + 1L,
        snapshot = snapshot.copy(rootWorkId = task.rootWorkId, taskChatId = task.chatId, targetSources = task.targetSources),
        text = text, receipt = display, savedAtMillis = attempt.updatedAt, messageId = messageId,
        // The settlement assessment already checks fixed goals and adaptive coverage.
        complete = accepted && display.accepted && snapshot.sources.any { it.readable }, unread = unread, effortPreset = task.effortPreset,
        sourceScope = ResearchContentScope.entries.singleOrNull { it.name == task.sourceScope }
    )
}
