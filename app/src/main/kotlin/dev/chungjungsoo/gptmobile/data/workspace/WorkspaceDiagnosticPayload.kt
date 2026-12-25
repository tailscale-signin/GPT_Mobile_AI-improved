package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticCaptureTimings
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticRecordChunks
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticValueProjector
import dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkDeferred
import dev.chungjungsoo.gptmobile.data.diagnostics.diagnosticJsonShapeFailure
import dev.chungjungsoo.gptmobile.data.diagnostics.diagnosticNodeBudget
import dev.chungjungsoo.gptmobile.data.diagnostics.redactChatDebugData
import java.io.ByteArrayInputStream
import java.io.InputStreamReader
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromStream

internal data class WorkspaceDiagnosticPayload(
    val protected: Boolean,
    val payload: JsonElement? = null,
    val omissionReason: String? = null,
    val decodedBytes: Int = 0,
    val criteria: WorkspaceDiagnosticCriteria? = null
)

/** Reads at most one bounded receipt, validating authority both before and after decryption. */
@OptIn(ExperimentalSerializationApi::class)
internal suspend fun readWorkspaceDiagnosticPayload(
    chatId: Int,
    metadata: JsonObject,
    maximumBytes: Int,
    beforeRead: suspend () -> Unit,
    authorized: suspend () -> Boolean,
    storedSize: suspend (String) -> Long?,
    read: suspend (String) -> ByteArray?,
    omitted: (String) -> Unit,
    projector: DiagnosticValueProjector? = null,
    timings: dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticCaptureTimings? = null,
    compactOnOversize: Boolean = false,
    reuse: WorkspaceDiagnosticReuse? = null,
    sourceIdentity: String? = null,
    revision: suspend (String) -> String? = { null }
): WorkspaceDiagnosticPayload {
    require(maximumBytes in 1024..1_048_576)
    fun <T> measure(phase: DiagnosticCaptureTimings.Phase, work: () -> T): T = if (timings == null) work() else timings.measure(phase, work)
    suspend fun <T> measureSuspending(phase: DiagnosticCaptureTimings.Phase, work: suspend () -> T): T = if (timings == null) work() else timings.measureSuspending(phase, work)
    val normalized = metadata["protectedBodyChunks"]
    if (normalized != null && (metadata["bodyFormat"] != JsonPrimitive("CONTENT_ADDRESSED_SCOPED_V1") || "protectedChunks" in metadata)) return WorkspaceDiagnosticPayload(true, omissionReason = "PROTECTED_REFERENCE_INVALID")
    val chunks = normalized ?: metadata["protectedChunks"]
    val single = metadata["protectedReference"]
    if (chunks == null && (single == null || single.toString() == "null")) return WorkspaceDiagnosticPayload(false)
    fun missing(reason: String) = WorkspaceDiagnosticPayload(true, omissionReason = reason)
    beforeRead()
    if (chatId <= 0 || !measureSuspending(DiagnosticCaptureTimings.Phase.PROTECTED_AUTHORIZATION, authorized)) {
        reuse?.clear()
        return missing("PROTECTED_SOURCE_UNAVAILABLE")
    }
    val references = when {
        chunks is JsonArray && chunks.size in 1..25 -> chunks.map { (it as? JsonPrimitive)?.contentOrNull }
        chunks != null -> return missing("PROTECTED_REFERENCE_INVALID")
        single is JsonPrimitive && single.isString -> listOf(single.content)
        else -> return missing("PROTECTED_REFERENCE_INVALID")
    }
    val scope = Regex("workspace-memory-$chatId-[A-Za-z0-9_-]{1,90}")
    if (references.any { it == null || !scope.matches(it) } || references.distinct().size != references.size) {
        return missing("PROTECTED_REFERENCE_SCOPE_MISMATCH")
    }
    val expectedDigest = if (chunks != null) (metadata["digest"] as? JsonPrimitive)?.contentOrNull else null
    if (chunks != null && (expectedDigest == null || !expectedDigest.matches(Regex("[a-f0-9]{64}")))) {
        return missing("PROTECTED_DIGEST_UNAVAILABLE")
    }
    var physicalBytes = 0L
    for (reference in references) {
        beforeRead()
        val size = try {
            measureSuspending(DiagnosticCaptureTimings.Phase.PROTECTED_STORAGE_STAT) { storedSize(requireNotNull(reference)) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (deferred: JavaHeapWorkDeferred) {
            throw deferred
        } catch (_: Exception) {
            return missing("PROTECTED_STORAGE_UNAVAILABLE")
        } ?: return missing("PROTECTED_SIZE_UNAVAILABLE")
        // AndroidSecretVault stores at most 64 KiB plus its authenticated envelope.
        if (size !in 1..(64 * 1024L + 64)) return missing("PROTECTED_CHUNK_SIZE_LIMIT")
        physicalBytes += size
        if (physicalBytes > maximumBytes.toLong() + references.size * 64L && !compactOnOversize) return missing("PROTECTED_PAYLOAD_BYTE_LIMIT")
        if (physicalBytes > 1_500_000L + references.size * 64L) return missing("PROTECTED_PAYLOAD_BYTE_LIMIT")
    }
    suspend fun currentReuseKey(): String? {
        if (reuse == null || sourceIdentity == null || expectedDigest == null) return null
        val revisions = mutableListOf<String>()
        for (reference in references) {
            beforeRead()
            val identity = try {
                measureSuspending(DiagnosticCaptureTimings.Phase.PROTECTED_STORAGE_REVISION) { revision(requireNotNull(reference)) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (deferred: JavaHeapWorkDeferred) {
                throw deferred
            } catch (_: Exception) {
                null
            } ?: return null
            if (!identity.matches(Regex("[a-f0-9]{64}"))) return null
            revisions += identity
        }
        return DiagnosticRecordChunks.sha256(listOf(chatId, sourceIdentity, maximumBytes, compactOnOversize, expectedDigest, references, revisions).joinToString("\n"))
    }
    val reuseKey = if (projector?.complete == false) null else currentReuseKey()
    if (reuseKey != null) {
        reuse?.get(reuseKey)?.let { hit ->
            beforeRead()
            if (!measureSuspending(DiagnosticCaptureTimings.Phase.PROTECTED_AUTHORIZATION, authorized)) {
                reuse.clear()
                return missing("PROTECTED_SOURCE_CHANGED")
            }
            val safe = (projector ?: DiagnosticValueProjector(maximumBytes, omitted)).element(requireNotNull(hit.payload.payload))
            beforeRead()
            if (!measureSuspending(DiagnosticCaptureTimings.Phase.PROTECTED_AUTHORIZATION, authorized) || currentReuseKey() != reuseKey) {
                reuse.clear()
                return missing("PROTECTED_SOURCE_CHANGED")
            }
            hit.omissions.forEach(omitted)
            timings?.hydrationReused()
            return hit.payload.copy(payload = safe)
        }
    }
    val retainedOmissions = mutableListOf<String>()
    fun reportOmission(reason: String) {
        if (retainedOmissions.size < 32) retainedOmissions += reason
        omitted(reason)
    }
    suspend fun retain(result: WorkspaceDiagnosticPayload): WorkspaceDiagnosticPayload {
        if (reuseKey == null || result.payload == null || projector?.complete == false) return result
        if (currentReuseKey() != reuseKey) {
            reuse?.clear()
            return missing("PROTECTED_SOURCE_CHANGED")
        }
        beforeRead()
        if (!measureSuspending(DiagnosticCaptureTimings.Phase.PROTECTED_AUTHORIZATION, authorized)) {
            reuse?.clear()
            return missing("PROTECTED_SOURCE_CHANGED")
        }
        reuse?.retain(reuseKey, result, retainedOmissions)
        return result
    }
    if (physicalBytes > maximumBytes.toLong() + references.size * 64L) {
        if (expectedDigest == null) return missing("PROTECTED_PAYLOAD_BYTE_LIMIT")
        return retain(
            readProtectedDiagnosticProjection(
                references.map(::requireNotNull),
                expectedDigest,
                maximumBytes,
                beforeRead,
                authorized,
                { reference -> measureSuspending(DiagnosticCaptureTimings.Phase.PROTECTED_READ_DECRYPT) { read(reference) } },
                ::reportOmission,
                projector
            )
        )
    }
    // Authenticated vault envelopes are larger than their plaintext. Size the
    // scratch buffer from measured entries instead of allocating the full 1 MiB
    // export allowance for every small workspace receipt. Reads still fail
    // closed if the source grows after measurement, and all buffers are cleared.
    val output = ByteArray(minOf(maximumBytes.toLong(), physicalBytes).toInt())
    var used = 0
    try {
        for (reference in references) {
            beforeRead()
            val chunk = try {
                measureSuspending(DiagnosticCaptureTimings.Phase.PROTECTED_READ_DECRYPT) { read(requireNotNull(reference)) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (deferred: JavaHeapWorkDeferred) {
                throw deferred
            } catch (_: Exception) {
                return missing("PROTECTED_STORAGE_UNAVAILABLE")
            } ?: return missing("PROTECTED_CHUNK_MISSING")
            try {
                if (chunk.size > 64 * 1024 || chunk.size > output.size - used) return missing("PROTECTED_PAYLOAD_BYTE_LIMIT")
                chunk.copyInto(output, used)
                used += chunk.size
            } finally {
                chunk.fill(0)
            }
        }
        if (expectedDigest != null) {
            val digest = measure(DiagnosticCaptureTimings.Phase.PROTECTED_DIGEST) {
                DiagnosticRecordChunks.hex(MessageDigest.getInstance("SHA-256").apply { update(output, 0, used) }.digest())
            }
            if (digest != expectedDigest) return missing("PROTECTED_DIGEST_MISMATCH")
        }
        val nodes = diagnosticNodeBudget(maximumBytes)
        // Only authenticated bytes with a freshly verified digest can reuse shape validation.
        // Projection, redaction and authorization still run for this row and its own budgets.
        if (expectedDigest == null || timings?.hasVerifiedShape(nodes, expectedDigest) != true) {
            val shapeFailure = try {
                val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                measure(DiagnosticCaptureTimings.Phase.PROTECTED_SHAPE) {
                    InputStreamReader(ByteArrayInputStream(output, 0, used), decoder).use { reader ->
                        diagnosticJsonShapeFailure(reader, nodes)
                    }
                }
            } catch (_: CharacterCodingException) {
                return missing("PROTECTED_PAYLOAD_INVALID_UTF8")
            }
            if (shapeFailure != null) return missing(shapeFailure)
            if (expectedDigest != null) timings?.retainVerifiedShape(nodes, expectedDigest)
        }
        val value = try {
            measure(DiagnosticCaptureTimings.Phase.PROTECTED_JSON_PARSE) {
                ByteArrayInputStream(output, 0, used).use { Json.decodeFromStream(JsonElement.serializer(), it) as? JsonObject }
            }
        } catch (_: IllegalArgumentException) {
            null
        } ?: return missing("PROTECTED_PAYLOAD_INVALID_JSON")
        beforeRead()
        if (!measureSuspending(DiagnosticCaptureTimings.Phase.PROTECTED_AUTHORIZATION, authorized)) return missing("PROTECTED_SOURCE_CHANGED")
        val criteria = if (compactOnOversize && expectedDigest != null) {
            WorkspaceDiagnosticCriteria.fromSource(expectedDigest, value["acceptance_ledger"] as? JsonObject, WorkspaceDiagnosticReferences.from(value))
        } else {
            null
        }
        criteria?.omissionReason?.takeUnless { it == "PROTECTED_CRITERIA_NOT_RECORDED" }?.let(::reportOmission)
        val ledger = value["acceptance_ledger"] as? JsonObject
        val normalized = if (criteria == null) value else JsonObject(value + listOfNotNull(ledger?.let { "acceptance_ledger" to JsonObject(it - "diagnostic_pages") }).toMap() + ("diagnostic_criterion_index" to criteria.summary()))
        val projected = measure(DiagnosticCaptureTimings.Phase.PROTECTED_PROJECTION) {
            (projector ?: DiagnosticValueProjector(maximumBytes, ::reportOmission)).element(normalized)
        }
        val safe = measure(DiagnosticCaptureTimings.Phase.PROTECTED_REDACTION) { redactChatDebugData(projected) }
        beforeRead()
        if (!measureSuspending(DiagnosticCaptureTimings.Phase.PROTECTED_AUTHORIZATION, authorized)) return missing("PROTECTED_SOURCE_CHANGED")
        return retain(WorkspaceDiagnosticPayload(true, safe, decodedBytes = used, criteria = criteria))
    } finally {
        output.fill(0)
    }
}
