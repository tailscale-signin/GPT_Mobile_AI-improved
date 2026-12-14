package dev.chungjungsoo.gptmobile.data.diagnostics

import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** The most recent persisted journal boundary is context, never a claim about the crash's cause. */
@Serializable
internal data class DurableCrashBoundary(
    val eventIdHash: String,
    val runIdHash: String,
    val invocationIdHash: String?,
    val processSessionHash: String,
    val sequence: Long,
    val capturedAtMillis: Long,
    val kind: String,
    val stage: String?,
    val attribution: String = "LAST_DURABLE_EVENT_CAUSALITY_UNPROVEN"
)

@Serializable
internal data class CausalCrashEnvelope(
    val schemaVersion: Int = 1,
    val episodeId: String,
    val processSessionId: String,
    val processId: Int,
    val capturedAtMillis: Long,
    val appCommit: String?,
    val fingerprint: String,
    val threadHash: String,
    val lastDurableBoundary: DurableCrashBoundary?,
    val stackSummary: String,
    val captureScope: String = "BOUNDED_REDACTED_THROWABLE_GRAPH"
) {
    companion object {
        fun capture(episodeId: String, processSessionId: String, processId: Int, capturedAtMillis: Long, appCommit: String?, failure: Throwable, threadName: String, boundary: DurableCrashBoundary?): CausalCrashEnvelope {
            require(!DiagnosticFatalFailureHandler.isFatal(failure))
            // Arbitrary exception messages, source file paths and thread names never enter storage.
            val summary = crashDiagnosticSummary(failure, if (threadName == "main") "main" else "worker")
            return CausalCrashEnvelope(
                episodeId = episodeId,
                processSessionId = processSessionId,
                processId = processId,
                capturedAtMillis = capturedAtMillis,
                appCommit = appCommit?.takeIf { it.matches(Regex("[a-fA-F0-9]{40}")) }?.lowercase(),
                fingerprint = crashIdentityHash("throwable", summary),
                threadHash = crashIdentityHash("thread", threadName),
                lastDurableBoundary = boundary,
                stackSummary = summary
            )
        }
    }
}

internal fun crashIdentityHash(namespace: String, value: String): String = MessageDigest.getInstance("SHA-256")
    .digest("crash-envelope-v1:$namespace\u0000$value".toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

/** Independent of the async log ring: write/fsync/atomic rename completes before platform termination. */
internal class CausalCrashEnvelopeStore(private val directory: File) {
    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    @Synchronized
    fun write(envelope: CausalCrashEnvelope) {
        require(envelope.episodeId.matches(episodeId))
        val bytes = json.encodeToString(envelope).toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_ENVELOPE_BYTES)
        check(directory.isDirectory || directory.mkdirs())
        val target = File(directory, "${envelope.episodeId}.json")
        if (target.isFile) return // Redundant reporting of this exact process episode is not a new crash.
        val partial = File(directory, "${envelope.episodeId}.partial")
        try {
            FileOutputStream(partial).use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            try {
                Files.move(partial.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(partial.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            retainedFiles().drop(MAX_ENVELOPES).forEach { it.delete() }
        } finally {
            partial.delete()
        }
    }

    @Synchronized
    fun read(): List<CausalCrashEnvelope> = retainedFiles().take(MAX_ENVELOPES).mapNotNull { file ->
        if (file.length() !in 1..MAX_ENVELOPE_BYTES.toLong()) return@mapNotNull null
        runCatching { json.decodeFromString<CausalCrashEnvelope>(file.readText(Charsets.UTF_8)) }.getOrNull()
            ?.takeIf { it.episodeId == file.nameWithoutExtension && it.schemaVersion == 1 && it.fingerprint.matches(hash) && it.threadHash.matches(hash) }
    }

    @Synchronized
    fun clear() {
        directory.listFiles().orEmpty().filter { it.nameWithoutExtension.matches(episodeId) && it.extension in setOf("json", "partial") }.forEach { it.delete() }
    }

    private fun retainedFiles() = directory.listFiles().orEmpty().filter { it.isFile && it.extension == "json" && it.nameWithoutExtension.matches(episodeId) }.sortedByDescending { it.lastModified() }

    companion object {
        const val MAX_ENVELOPES = 8
        const val MAX_ENVELOPE_BYTES = 32 * 1024
        private val episodeId = Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")
        private val hash = Regex("[a-f0-9]{64}")
    }
}
