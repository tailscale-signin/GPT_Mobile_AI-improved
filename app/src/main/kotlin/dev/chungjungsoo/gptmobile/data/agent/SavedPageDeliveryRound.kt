package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositorySession
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Identify the specific missing receipt without including page contents, arguments or cursor text. */
internal fun JsonObjectBuilder.replaySource(exchanges: List<AgentToolExchange>, id: String?, expectedDigest: String? = null) {
    if (id == null) return
    val call = exchanges.asSequence().flatMap { it.calls.asSequence() }.firstOrNull { it.callId == id }
    val result = exchanges.asSequence().flatMap { it.results.asSequence() }.firstOrNull { it.callId == id }
    dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportContext.identifierHash("call", id)?.let { put("replay_call_hash", it) }
    val operation = call?.name?.let { dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(it) ?: it }
    operation?.takeIf { it in dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportContext.operations }?.let { put("operation", it) }
    val receipt = result?.executionReceipt
    val source = ((receipt?.get("saved_view_source_sha256") ?: receipt?.get("saved_view_source_hash")) as? kotlinx.serialization.json.JsonPrimitive)?.content
    source?.takeIf(ToolResultDeliveryProof::valid)?.let { put("replay_source_hash", it) }
    expectedDigest?.takeIf(ToolResultDeliveryProof::valid)?.let { put("replay_expected_body_hash", it) }
}

/** A bounded primary-model read; its provisional notes are checkpointed, never published as an answer. */
internal class SavedPageDeliveryRound private constructor(private val expectedProjection: String) : AbstractCoroutineContextElement(Key) {
    @Volatile private var freshRequestCompleted = false

    companion object Key : CoroutineContext.Key<SavedPageDeliveryRound> {
        private const val SHORTENED = "…"

        fun blocked(message: String, stage: String, measurements: JsonObjectBuilder.() -> Unit = {}): ProviderEvent.Failed = ProviderEvent.Failed(
            message,
            errorCode = "REPLAY_EVIDENCE_REQUIRED",
            taskOutcome = "BLOCKED",
            failureDetails = buildJsonObject {
                put("failed_stage", stage)
                put("failure_origin", "APPLICATION")
                put("logical_continuation_allowed", false)
                if (stage in setOf("planning", "provider_admission")) put("dispatched", false)
                measurements()
            }
        )

        /** Called only around actual provider adapters, never around cached/decorated sessions. */
        fun providerRound(exchanges: List<AgentToolExchange>, events: Flow<ProviderEvent>): Flow<ProviderEvent> = flow {
            val read = currentCoroutineContext()[Key]
            if (read != null || SavedPageReading.present(exchanges)) dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.requireUnprotectedTransport()
            var failed = false
            events.collect { event ->
                if (event is ProviderEvent.Failed) failed = true
                if (event == ProviderEvent.Completed && !failed && read != null && read.expectedProjection == SavedPageReading.projectionDigest(exchanges)) read.freshRequestCompleted = true
                emit(event)
            }
        }

        /** Only private model notes may be shortened. The source body, delivery proof and completion remain exact. */
        private fun boundedNote(sample: String, limit: Int): String {
            if (sample.toByteArray(Charsets.UTF_8).size <= limit) return sample
            val marker = "…"
            val prefix = GitHubRepositorySession.utf8Prefix(sample, limit - marker.toByteArray(Charsets.UTF_8).size)
            val boundary = prefix.indices.lastOrNull { index ->
                prefix[index] == '\n' || prefix[index] in "。！？" || prefix[index] in ".!?" && sample.getOrNull(index + 1)?.isWhitespace() == true
            }
            // A clipped identifier, digest or number cannot serve as a reading note.
            val excerpt = if (boundary != null) prefix.take(boundary + 1) else prefix.take(prefix.indexOfLast(Char::isWhitespace).coerceAtLeast(0))
            return excerpt.trimEnd().takeIf { it.isNotBlank() }?.plus(marker).orEmpty()
        }

        fun read(
            session: AgentProviderSession,
            exchanges: List<AgentToolExchange>,
            maxNoteBytes: Int = 1536,
            sourceCallIds: Set<String>? = null,
            retainRecovery: (JsonObject) -> Unit = {},
            retainNotes: (String) -> Unit = {}
        ): Flow<ProviderEvent> = flow {
            require(maxNoteBytes in 1..1536)
            val read = SavedPageDeliveryRound(SavedPageReading.projectionDigest(exchanges))
            val notes = StringBuilder()
            var failed = false
            var completed = false
            var reportedFailure = false
            var firstReason: String? = null
            fun reject(reason: String) {
                if (firstReason == null) firstReason = reason
                failed = true
            }
            PreparedTurn.freeze(emptyList(), exchanges).stream(session).flowOn(read).collect { event ->
                when (event) {
                    is ProviderEvent.TextDelta -> {
                        if (event.lineage.origin !in setOf(OutputOrigin.MODEL_TEXT, OutputOrigin.UNKNOWN)) {
                            reject("UNSUPPORTED_OUTPUT")
                        } else {
                            // One extra UTF-16 unit detects overflow even if the provider emits one very large delta.
                            val count = minOf(event.text.length, maxNoteBytes + 1 - notes.length)
                            if (!failed && count > 0) notes.append(event.text, 0, count)
                        }
                    }
                    is ProviderEvent.Failed -> {
                        failed = true
                        reportedFailure = true
                        val details = event.failureDetails.orEmpty()
                        emit(if ("saved_page_recovery" in details) event else event.copy(failureDetails = JsonObject(details + ("saved_page_recovery" to SavedPageDeterministicNotes.alternative(exchanges, sourceCallIds)))))
                    }
                    is ProviderEvent.ToolCall, is ProviderEvent.ToolResult, is ProviderEvent.CombinedAnswer -> reject("UNSUPPORTED_OUTPUT")
                    ProviderEvent.Completed -> completed = true
                    is ProviderEvent.Usage -> {
                        // The adapter can finish transport successfully with a truncated
                        // generation. Only the original delivered page can supply notes.
                        if (event.advisoryRole == null && event.finishReason.isGitHubOutputLimit()) reject("NOTE_LIMIT")
                        emit(event)
                    }
                    is ProviderEvent.RequestConfigured -> emit(event)
                    else -> Unit
                }
            }
            val note = boundedNote(notes.toString(), maxNoteBytes)
            val invalidReason = firstReason ?: if (notes.isNotBlank()) "NOTE_LIMIT" else "READING_NOTES"
            val extracted = if ((!failed && note.isBlank() || failed && !reportedFailure) && completed && read.freshRequestCompleted) {
                SavedPageDeterministicNotes.extract(exchanges, sourceCallIds, maxNoteBytes, invalidReason)
            } else {
                null
            }
            if (!failed && completed && read.freshRequestCompleted && note.isNotBlank()) {
                retainNotes(note)
                emit(ProviderEvent.Completed)
            } else if (extracted != null) {
                retainRecovery(extracted.recovery)
                retainNotes(extracted.text)
                emit(ProviderEvent.Completed)
            } else if (!failed && completed && read.freshRequestCompleted && maxNoteBytes in SHORTENED.toByteArray(Charsets.UTF_8).size until SavedPageReading.MIN_NEXT_NOTE_ALLOWANCE) {
                // The model received the page. Only the room for its note was too small, and that is no reason to
                // give up the notes of all earlier pages. The marker says that nothing of this page was kept.
                retainNotes(SHORTENED)
                emit(ProviderEvent.Completed)
            } else if (!reportedFailure) {
                val reason = when {
                    firstReason == "NOTE_LIMIT" -> "The saved-page reader reached its output limit before finishing its notes."
                    failed -> "The saved-page reader returned output other than reading notes."
                    !completed || !read.freshRequestCompleted -> "The saved-page request has no matching fresh completion."
                    else -> "The saved-page reader returned no usable notes within its allowance."
                }
                emit(
                    blocked("$reason Its pending pages remain checkpointed.", "response_stream") {
                        put(
                            "replay_missing_record",
                            firstReason ?: when {
                                !completed || !read.freshRequestCompleted -> "FRESH_PROVIDER_COMPLETION"
                                notes.isNotBlank() -> "NOTE_LIMIT"
                                else -> "READING_NOTES"
                            }
                        )
                        put("saved_page_recovery", SavedPageDeterministicNotes.alternative(exchanges, sourceCallIds))
                        val id = exchanges.firstOrNull()?.calls?.firstOrNull()?.callId
                        replaySource(exchanges, id)
                    }
                )
            }
        }
    }
}
