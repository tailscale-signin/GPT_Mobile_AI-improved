package dev.chungjungsoo.gptmobile.data.diagnostics

import android.util.AtomicFile
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Keeps the public UUID join even after a prompt is dismissed, without copying user report text. */
internal class IssueReportCorrelationIndex(private val file: File) {
    @Serializable
    private data class Entry(
        val reportId: String,
        val source: String,
        val version: String,
        val build: Int,
        val commit: String,
        val retainedAtMillis: Long,
        val feature: String? = null,
        val errorCode: String? = null,
        val context: IssueReportContext? = null,
        val errorType: String? = null,
        val frames: List<String> = emptyList(),
        val crashEvidence: JsonObject? = null
    )

    private val mutex = locks.computeIfAbsent(file.absolutePath) { Mutex() }
    private val serializer = ListSerializer(Entry.serializer())

    suspend fun retain(report: IssueReport, crashEvidence: JsonObject? = null) = withContext(Dispatchers.IO) {
        require(report.reportId.matches(REPORT_ID)) { "Report identity is invalid." }
        report.approvedPayload()
        mutex.withLock {
            val previous = read()
            val existing = previous.firstOrNull { it.reportId == report.reportId }
            val causal = JvmCrashCausalEvidence.validate(crashEvidence) ?: existing?.crashEvidence
            val entry = Entry(report.reportId, report.source, report.version, report.build, report.commit, existing?.retainedAtMillis ?: System.currentTimeMillis(), report.feature, report.errorCode, report.context, report.errorType, report.frames, causal)
            check(existing == null || existing.copy(errorType = null, frames = emptyList(), crashEvidence = null) == entry.copy(errorType = null, frames = emptyList(), crashEvidence = null)) { "A saved report identity cannot change its incident evidence." }
            check(existing?.errorType == null || existing.errorType == entry.errorType)
            check(existing?.frames.isNullOrEmpty() || existing?.frames == entry.frames)
            check(existing?.crashEvidence == null || existing.crashEvidence == causal || existing.crashEvidence == causal?.let { JsonObject(it - "process_exit") }) { "A crash identity cannot change its captured stack." }
            if (existing == entry) return@withLock
            write((previous.filterNot { it.reportId == report.reportId } + entry).takeLast(MAX_ENTRIES))
        }
    }

    suspend fun snapshot(): List<JsonObject> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val retained = read()
            fun recurrence(entry: Entry): String? = (entry.context?.diagnostics?.values?.get("incident_recurrence_group_hash") as? JsonPrimitive)
                ?.takeIf { it.isString && it.content.length == 64 && it.content.all { char -> char in '0'..'9' || char in 'a'..'f' } }?.contentOrNull
            val groups = retained.mapNotNull { entry -> recurrence(entry)?.let { Triple(entry.commit, entry.build, it) } }.groupingBy { it }.eachCount()
            retained.map { entry ->
                buildJsonObject {
                    put("kind", "issue_report_correlation")
                    put("scope", "APP_REPORT_HISTORY_NOT_CONVERSATION_ATTRIBUTION")
                    put("reportId", entry.reportId)
                    put("source", entry.source)
                    put("version", entry.version)
                    put("build", entry.build)
                    put("commit", entry.commit)
                    put("retainedAtMillis", entry.retainedAtMillis)
                    entry.feature?.let { put("feature", it) }
                    entry.errorCode?.let { put("errorCode", it) }
                    entry.errorType?.let { put("errorType", it) }
                    if (entry.frames.isNotEmpty()) put("frames", kotlinx.serialization.json.JsonArray(entry.frames.map(::JsonPrimitive)))
                    entry.crashEvidence?.let { put("crashEvidence", it) }
                    if (entry.errorCode == "JVM_CRASH") put("crashEvidenceStatus", if (entry.crashEvidence == null) "CAUSAL_STACK_NOT_RETAINED" else "CAPTURED_WITHOUT_ROOT_CAUSE_ATTRIBUTION")
                    recurrence(entry)?.let { signature ->
                        put("recurrenceGroupHash", signature)
                        put("retainedOccurrences", groups.getValue(Triple(entry.commit, entry.build, signature)))
                        put("recurrenceScope", "SAME_BUILD_SIGNATURE_IN_RETAINED_HISTORY")
                        put("recurrenceEstablishesDuplicate", false)
                    }
                    entry.context?.let { put("context", IssueReport.json.encodeToJsonElement(IssueReportContext.serializer(), it)) }
                    put("evidenceAvailability", if (entry.context == null) "LEGACY_CONTEXT_NOT_RETAINED" else "INCIDENT_CONTEXT_PROJECTED")
                }
            }
        }
    }

    private fun read(): List<Entry> {
        if (!file.isFile && !File(file.path + ".bak").isFile) return emptyList()
        check(maxOf(file.length(), File(file.path + ".bak").length()) <= MAX_BYTES) { "Report correlation index exceeds its bounded capacity." }
        return AtomicFile(file).openRead().use { input ->
            IssueReport.json.decodeFromString(serializer, input.bufferedReader().readText())
        }.also { entries ->
            check(entries.size <= MAX_ENTRIES && entries.map { it.reportId }.distinct().size == entries.size && entries.all { it.reportId.matches(REPORT_ID) }) { "Report correlation index has invalid identities." }
        }
    }

    private fun write(entries: List<Entry>) {
        var retained = entries
        var bytes = IssueReport.json.encodeToString(serializer, retained).encodeToByteArray()
        while (bytes.size > MAX_BYTES && retained.size > 1) {
            retained = retained.drop(1)
            bytes = IssueReport.json.encodeToString(serializer, retained).encodeToByteArray()
        }
        check(bytes.size <= MAX_BYTES) { "Report correlation index exceeds its bounded capacity." }
        check(file.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
        val atomic = AtomicFile(file)
        val output = atomic.startWrite()
        try {
            output.write(bytes)
            atomic.finishWrite(output)
        } catch (error: Throwable) {
            atomic.failWrite(output)
            throw error
        }
    }

    companion object {
        private const val MAX_ENTRIES = 64
        private const val MAX_BYTES = 256 * 1024L
        private val REPORT_ID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
        private val locks = ConcurrentHashMap<String, Mutex>()
    }
}
