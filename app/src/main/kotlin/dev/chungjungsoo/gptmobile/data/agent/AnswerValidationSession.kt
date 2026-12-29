package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.context.RequestCapacityException
import dev.chungjungsoo.gptmobile.data.model.TimelinePanels
import dev.chungjungsoo.gptmobile.data.model.UiDemoIntent
import dev.chungjungsoo.gptmobile.data.model.UiDemoProjection
import dev.chungjungsoo.gptmobile.data.network.NetworkFailureKind
import dev.chungjungsoo.gptmobile.data.network.networkFailureKind
import dev.chungjungsoo.gptmobile.data.network.providerExceptionDetails
import dev.chungjungsoo.gptmobile.data.network.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Completion is gated; an optional fenced replacement preserves streaming drafts and revisions. */
internal class AnswerValidationSession(
    private val initial: AgentProviderSession,
    private val request: String,
    private val maximumCharacters: Int = 1_048_576,
    private val save: suspend (String, Boolean) -> Unit = { _, _ -> },
    private val replaceDraft: (suspend (String, String) -> Boolean)? = null,
    private val finalOutputContract: RequestedFinalOutput = RequestedFinalOutput.fromRequest(request),
    private val bufferInitialDraft: Boolean = false,
    private val instantBudget: InstantAnswerBudget? = null,
    private val activeControlOwner: Boolean = true,
    private val validationPrefix: String = "",
    private val observeStructured: suspend (JsonObject) -> Unit = {},
    private val reviewedRevision: ReviewedAnswerRevision? = null,
    private val previewRequested: Boolean = UiDemoIntent.requested(request),
    private val richPreviewRequested: Boolean = false,
    private val chartRanking: ChartIntelligence.Ranking? = null,
    private val chartEvidence: () -> Sequence<String> = { emptySequence() },
    private val rewrite: suspend (String, List<String>, List<AgentToolExchange>) -> AgentProviderSession
) : AgentProviderSession by initial {
    private var visibleDraft = ""
    private val structuredMapping = StructuredTaskVerification.hasAcceptedMapping(request, finalOutputContract.schema)
    override val handlesToolsInternally: Boolean get() = initial.handlesToolsInternally
    override val supportsIntelligenceRunControl: Boolean get() = chartRanking == null && replaceDraft != null && initial.supportsIntelligenceRunControl && unrestrictedIntelligenceProse(request, finalOutputContract)
    override val supportsAnswerOnlySynthesis: Boolean get() = chartRanking == null && initial.supportsAnswerOnlySynthesis && unrestrictedIntelligenceProse(request, finalOutputContract)

    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
        if (kotlinx.coroutines.currentCoroutineContext()[AnswerOnlySynthesisScope] != null) {
            check(supportsAnswerOnlySynthesis && tools.isEmpty()) { "ANSWER_ONLY_SYNTHESIS_NOT_SUPPORTED" }
            emitAll(initial.streamRound(emptyList(), exchanges))
            return@flow
        }
        val control = kotlinx.coroutines.currentCoroutineContext()[IntelligenceRunRequestScope]
        if (activeControlOwner && control != null) {
            check(supportsIntelligenceRunControl && tools.isEmpty()) { "Active review is unavailable for this answer contract." }
            val prefix = visibleDraft + control.separator
            val remaining = characterLimit - prefix.length
            if (remaining <= 0) {
                emit(ProviderEvent.Failed("The retained answer already occupies the accepted validation buffer.", errorCode = "INTELLIGENCE_REVIEW_CAPACITY"))
                return@flow
            }
            emitAll(activeReview(prefix, remaining, control.action == IntelligenceRunAction.FINISH_NOW).streamRound(emptyList(), exchanges))
            return@flow
        }
        // Initial buffering and ownership of later fenced revisions are independent.
        // A structured local correction is published with application lineage;
        // buffering avoids assigning a provider's lineage to a fenced replacement.
        val streamInitialDraft = replaceDraft != null && !bufferInitialDraft && !structuredMapping && chartRanking == null
        var publishedDraft = if (replaceDraft == null) "" else visibleDraft
        var blockRepair: AnswerBlockRepair? = null
        suspend fun publish(text: String, lineage: dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage) {
            val answer = if (replaceDraft == null) text else PublicProgressParser.answerBody(text)
            if (answer.isBlank()) return
            if (publishedDraft.isEmpty()) {
                emit(ProviderEvent.TextDelta(text, lineage))
            } else if (publishedDraft != answer) {
                val replace = replaceDraft ?: throw AnswerRevisionOwnerChanged()
                val expected = dev.chungjungsoo.gptmobile.data.research.researchHash(publishedDraft)
                if (!replace(expected, answer)) {
                    // The handoff rechecks dispatch authority, drains checkpoints, then reads the
                    // current run, fence and digest in one transaction. Never adopt a new digest.
                    if (blockRepair?.permitsRetry(publishedDraft, answer) != true || !replace(expected, answer)) {
                        throw AnswerRevisionOwnerChanged()
                    }
                }
            }
            publishedDraft = answer
            if (replaceDraft != null) visibleDraft = answer
        }
        suspend fun publishOrReport(text: String, lineage: dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage): Boolean = try {
            publish(text, lineage)
            true
        } catch (_: AnswerRevisionOwnerChanged) {
            settle(
                publishedDraft,
                false,
                ProviderEvent.Notice("The answer revision owner changed. The existing draft is preserved; the prepared correction was not published.", true),
                validationFailure("ANSWER_REVISION_OWNER_CHANGED", "The existing draft was preserved because its revision owner changed.", invocationId = lineage.invocationId)
            )
            false
        }
        val nativeChartReads = mutableListOf<AgentToolExchange>()
        var active = initial
        var retained = ""
        var retainedDefects = emptyList<String>()
        var retainedLineage = dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage()
        for (attempt in 0..1) {
            val text = StringBuilder()
            var completed = false
            var failure: ProviderEvent.Failed? = null
            var toolRound = false
            var finish: String? = null
            var candidateLineage: dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage? = null
            var mixedLineage = false
            try {
                flow { emitAll(active.streamRound(if (attempt == 0) tools else emptyList(), if (attempt == 0) exchanges else emptyList())) }.catch { error ->
                    if (error is CancellationException || error is VirtualMachineError || error is ThreadDeath) throw error
                    // The primary runner owns the bounded correction for a rejected
                    // tool batch. A private rewrite or an interrupted draft never
                    // acquires a new tool round through this path.
                    if (failure == null &&
                        !completed &&
                        !toolRound &&
                        text.isEmpty() &&
                        attempt == 0 &&
                        control == null &&
                        tools.isNotEmpty() &&
                        !active.handlesToolsInternally &&
                        (error is ToolBatchOversizeException || error is ToolDefinitionsRejectedException)
                    ) {
                        throw error
                    }
                    emit(
                        failure ?: AgentFailureEvidence.exception(error, text.isNotEmpty()) ?: streamFailure(
                            error,
                            candidateLineage?.takeUnless { mixedLineage }?.invocationId,
                            partial = attempt == 0 && text.isNotEmpty(),
                            localAdmission = attempt == 0 && control == null && !completed && !toolRound && text.isEmpty()
                        )
                    )
                }.collect { event ->
                    when (event) {
                        is ProviderEvent.TextDelta -> {
                            if (text.length.toLong() + event.text.length > characterLimit) throw AnswerValidationCapacityExceeded()
                            text.append(event.text)
                            if (candidateLineage == null) {
                                candidateLineage = event.lineage
                            } else if (candidateLineage != event.lineage) {
                                mixedLineage = true
                            }
                            if (attempt == 0 && streamInitialDraft) emit(event)
                        }
                        ProviderEvent.Completed -> completed = true
                        is ProviderEvent.Failed -> failure = event
                        is ProviderEvent.ToolCall, is ProviderEvent.ToolResult -> {
                            toolRound = true
                            if (attempt == 0) {
                                if (chartRanking != null && event is ProviderEvent.ToolResult && nativeChartReads.size < 16) {
                                    nativeChartReads.add(AgentToolExchange(listOf(event.call), listOf(event.result)))
                                }
                                if ((structuredMapping || chartRanking != null) && active.handlesToolsInternally) {
                                    // Native tools and the final answer share one stream. Text
                                    // before its last tool boundary is an intermediate draft.
                                    text.clear()
                                    candidateLineage = null
                                    mixedLineage = false
                                    finish = null
                                    completed = false
                                }
                                emit(event)
                            } else {
                                failure = validationFailure("ANSWER_REWRITE_REQUESTED_TOOLS", "The answer rewrite requested tools despite its text-only contract. No tool action was repeated.", invocationId = candidateLineage?.takeUnless { mixedLineage }?.invocationId)
                            }
                        }
                        is ProviderEvent.Usage -> {
                            if (event.advisoryRole == null) finish = event.finishReason ?: finish
                            emit(event)
                        }
                        else -> emit(event)
                    }
                }
            } catch (cancelled: CancellationException) {
                keep(if (attempt == 0 && chartRanking == null) text.toString().ifBlank { retained } else retained)
                throw cancelled
            } catch (_: AnswerValidationCapacityExceeded) {
                failure = validationFailure("ANSWER_VALIDATION_CAPACITY", "The answer exceeded its bounded validation buffer. The existing draft is retained without claiming completion.", invocationId = candidateLineage?.takeUnless { mixedLineage }?.invocationId)
            }
            // The public stream strips progress tags before checkpointing. Build the same
            // body once per round, never by concatenating the entire draft on every token.
            if (attempt == 0 && streamInitialDraft) {
                publishedDraft += PublicProgressParser.answerBody(text.toString())
                visibleDraft = publishedDraft
            }
            val internalStructuredToolRound = toolRound && attempt == 0 && (structuredMapping || chartRanking != null) && active.handlesToolsInternally
            if (toolRound && attempt == 0 && !internalStructuredToolRound) {
                if (!streamInitialDraft && !structuredMapping && chartRanking == null && text.isNotEmpty()) {
                    emit(ProviderEvent.TextDelta(text.toString(), candidateLineage?.takeUnless { mixedLineage } ?: dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage()))
                    if (replaceDraft != null) {
                        publishedDraft += PublicProgressParser.answerBody(text.toString())
                        visibleDraft = publishedDraft
                    }
                }
                (failure ?: ProviderEvent.Completed.takeIf { completed })?.let { emit(it) }
                return@flow
            }
            var candidate = text.toString()
            var visualOmitted = false
            blockRepair?.let { repair ->
                val drawn = redrawnChart(repair, candidate.takeIf { failure == null && completed })
                visualOmitted = drawn == null
                val answer = drawn ?: repair.withoutVisual()
                if (answer == null) {
                    visualOmitted = false
                    failure = failure ?: validationFailure("VISUAL_REPAIR_REJECTED", "The replacement visual was not valid. The original draft is retained.", partial = true, invocationId = candidateLineage?.invocationId)
                } else {
                    candidate = answer
                }
                if (visualOmitted) {
                    // The first round already completed this prose. A chart that cannot be
                    // redrawn, or a correction that never arrived, is not a failed answer.
                    failure = null
                    completed = true
                    finish = null
                }
            }
            var lineage = if (visualOmitted) retainedLineage else candidateLineage?.takeUnless { mixedLineage } ?: dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage()
            val reviewed = if (attempt == 0 && failure == null && completed) reviewedRevision?.take() else null
            if (reviewed != null) {
                val replaceable = streamInitialDraft &&
                    publishedDraft.isNotBlank() &&
                    publishedDraft == PublicProgressParser.answerBody(candidate) &&
                    reviewed.draftDigest == IntelligenceExecutionPolicy.digest(candidate) &&
                    reviewed.text.length <= characterLimit
                if (replaceable) {
                    // The draft is already visible. Replace it behind the same durable
                    // ownership fence as a rewrite, then run every remaining check on it.
                    if (!publishOrReport(reviewed.text, reviewed.lineage)) return@flow
                    candidate = reviewed.text
                    lineage = reviewed.lineage
                } else {
                    emit(ProviderEvent.Notice("The answer check prepared a correction that could not be applied. The original answer is shown.", true))
                }
            }
            // Never publish a replacement ranking before its original values and new source rows agree.
            // Transport failures keep their own identity. A shortfall never opens a speculative rewrite.
            if (chartRanking != null &&
                !structuredMapping &&
                candidate.isNotBlank() &&
                !limitedByProvider(finish)
            ) {
                val evidence = ChartTurn.evidence(exchanges + nativeChartReads) + chartEvidence()
                val partial = chartRanking.preserve(candidate, evidence, maximumCharacters)
                if (partial != null) {
                    val report = applicationReport()
                    if (!publishOrReport(partial, report)) return@flow
                    settle(partial, false, failure ?: validationFailure("RANKING_COVERAGE_INCOMPLETE", "The available evidence does not support the full ranking in the original scope.", invocationId = lineage.invocationId, partial = true))
                    return@flow
                }
            }
            var correctionNotice: ProviderEvent.Notice? = if (visualOmitted) ProviderEvent.Notice("One chart could not be drawn. The answer is shown without it.", false) else null
            val structured = if (validationPrefix.isEmpty()) StructuredTaskVerification.assess(request, candidate, finalOutputContract.schema) else null
            if (failure == null && structuredMapping && limitedByProvider(finish)) {
                failure = validationFailure("STRUCTURED_PROVIDER_LIMITED", "The provider limited this structured answer. The original draft is retained without local correction or a completed-answer claim.", invocationId = lineage.invocationId)
            }
            var nativeCorrection = structured?.correctedAnswer?.takeIf {
                failure == null &&
                    completed &&
                    control == null &&
                    !AnswerCompletionChecks.truncated(finish) &&
                    !limitedByProvider(finish) &&
                    it.length <= characterLimit
            }
            if (structured != null && structured.mappingStatus != StructuredTaskVerification.MappingStatus.NOT_APPLICABLE) {
                if (!recorded(structured, candidate, correctionPrepared = nativeCorrection != null, providerCompleted = completed && failure == null)) {
                    nativeCorrection = null
                    failure = failure ?: validationFailure("STRUCTURED_VERIFICATION_RECEIPT_UNAVAILABLE", "The local verification evidence could not be retained. The original answer remains unverified.", invocationId = lineage.invocationId)
                    emit(ProviderEvent.Notice("Local verification evidence could not be retained. The original answer is preserved as unverified.", true))
                }
            }
            if (nativeCorrection != null) {
                val verification = requireNotNull(structured)
                candidate = nativeCorrection
                lineage = applicationReport()
                correctionNotice = correctedFields(verification)
            } else if (failure == null && structured?.mappingStatus == StructuredTaskVerification.MappingStatus.ACCEPTED && !structured.allFieldsChecked) {
                emit(ProviderEvent.Notice("Local verification checked ${structured.checkedFields} of ${structured.fields.size} answer fields; the remaining fields are unverified.", true))
            }
            val panels = if (attempt == 0 &&
                nativeCorrection == null &&
                failure == null &&
                completed &&
                control == null &&
                validationPrefix.isEmpty() &&
                !structuredMapping &&
                !internalStructuredToolRound &&
                !AnswerCompletionChecks.truncated(finish) &&
                !limitedByProvider(finish) &&
                candidate.contains("gpt", true)
            ) {
                adjustedPanels(candidate, finish, mayOmit = streamInitialDraft && publishedDraft == PublicProgressParser.answerBody(candidate))
            } else {
                null
            }
            if (panels != null) {
                candidate = panels.text
                lineage = applicationReport()
                correctionNotice = ProviderEvent.Notice("Adjusted presentation locally. ${panels.detail}.", panels.omitted)
            }
            val structuredFailures = if (nativeCorrection == null) structured?.failures.orEmpty() else StructuredTaskVerification.assess(request, candidate, finalOutputContract.schema).failures
            val checkPreview = (previewRequested || richPreviewRequested) && finalOutputContract.kind == "FREE_FORM" && validationPrefix.isEmpty() && control == null
            val previewFailures = if (checkPreview && richPreviewRequested && !HtmlArtifactIntent.asksFirst(candidate)) HtmlArtifactIntent.previewProblems(candidate) else emptyList()
            val invalidDemo = checkPreview && !richPreviewRequested && UiDemoProjection.single(candidate)?.let { it.decode(candidate) == null } == true
            val defects = (
                AnswerCompletionChecks.failures(request, validationPrefix + candidate, finish, finalOutputContract) + structuredFailures + previewFailures +
                    if (invalidDemo) listOf(AnswerBlockRepair.INVALID_DEMO) else emptyList()
                ).distinct()
            // A replacement remains private until both its terminal receipt and
            // answer checks succeed. Any rejected rewrite preserves the original.
            if (candidate.isNotBlank() && (attempt == 0 || failure == null && completed && defects.isEmpty())) {
                retained = candidate
                retainedDefects = defects
                retainedLineage = lineage
            }
            if (failure == null && completed && defects.isEmpty()) {
                try {
                    if ((attempt > 0 || !streamInitialDraft || nativeCorrection != null || panels != null) && !publishOrReport(candidate, lineage)) return@flow
                } catch (cancelled: CancellationException) {
                    keep(publishedDraft.ifBlank { retained })
                    throw cancelled
                }
                settle(candidate, true, correctionNotice, ProviderEvent.Completed)
                return@flow
            }
            // Provider/access/queue failures are not writing defects and must not enqueue a replacement.
            // A native tool round may validate its final answer, but does not
            // acquire a replacement writer or turn malformed JSON into public text.
            // An oversized, truncated or blocked UI block cannot justify replaying
            // the entire answer. Keep its readable explanation and expose a fallback.
            val demoRepair = if (invalidDemo) AnswerBlockRepair.plan(candidate, defects) else null
            val skipDemoRetry = invalidDemo && (limitedByProvider(finish) || demoRepair == null)
            if (attempt == 1 || failure != null || !completed || candidate.isBlank() || control != null || internalStructuredToolRound || skipDemoRetry || instantBudget?.acquire() == false) {
                if ((attempt > 0 || !streamInitialDraft) && (!internalStructuredToolRound || finalOutputContract.failure(retained) == null) && !publishOrReport(retained, retainedLineage)) return@flow
                // A rejected private rewrite can have entirely different defects. Attribute
                // the visible draft to its own checks while retaining the failed invocation.
                val reasons = retainedDefects.ifEmpty { defects.ifEmpty { listOf("GENERATION_INCOMPLETE") } }
                settle(retained, false, failure ?: unsatisfied(reasons, lineage.invocationId, answerRetained = retained.isNotBlank(), rewriteAttempted = attempt == 1))
                return@flow
            }
            settle(candidate, false, ProviderEvent.Notice("Checking the draft against your request. Preparing one correction.", false))
            active = try {
                blockRepair = demoRepair ?: AnswerBlockRepair.plan(candidate, defects)
                rewrite(blockRepair?.block ?: candidate, defects, exchanges)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (!streamInitialDraft && !publishOrReport(candidate, lineage)) return@flow
                emit(
                    AgentFailureEvidence.exception(error, partialOutput = true) ?: validationFailure(
                        "ANSWER_REWRITE_UNAVAILABLE",
                        "The answer rewrite could not be prepared. The original draft is retained.",
                        invocationId = lineage.invocationId,
                        cause = error
                    )
                )
                return@flow
            }
        }
    }

    /** The draft is stored before anything reports how the round went. */
    private suspend fun FlowCollector<ProviderEvent>.settle(draft: String, satisfied: Boolean, vararg events: ProviderEvent?) {
        save(draft, satisfied)
        for (event in events) if (event != null) emit(event)
    }

    /** A canceled round still stores its draft. */
    private suspend fun keep(draft: String) = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { save(draft, false) }

    /** False when the evidence of the local verification could not be stored. */
    private suspend fun recorded(structured: StructuredTaskVerification.Assessment, candidate: String, correctionPrepared: Boolean, providerCompleted: Boolean): Boolean = try {
        observeStructured(JsonObject(structured.receipt() + mapOf("correctionPrepared" to JsonPrimitive(correctionPrepared), "providerCompleted" to JsonPrimitive(providerCompleted))))
        true
    } catch (cancelled: CancellationException) {
        keep(candidate)
        throw cancelled
    } catch (_: Exception) {
        false
    }

    private val characterLimit: Int get() = if (maximumCharacters > 0) maximumCharacters else 1_048_576

    private fun limitedByProvider(finish: String?): Boolean = finish?.lowercase() in setOf("content_filter", "refusal", "safety", "blocked")

    private fun applicationReport() = dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(origin = dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.APPLICATION_REPORT)

    /** A review of the visible draft checks only its own addition and never opens another writer. */
    private fun activeReview(prefix: String, remaining: Int, finishNow: Boolean) = AnswerValidationSession(
        initial,
        request,
        remaining,
        save = { draft, satisfied -> if (satisfied || finishNow) save(prefix + draft, satisfied && !finishNow) },
        finalOutputContract = finalOutputContract,
        activeControlOwner = false,
        validationPrefix = prefix,
        observeStructured = observeStructured
    ) { _, _, _ -> error("An active review cannot open a replacement writer.") }

    /** [correction] is null when the correction did not arrive completely. */
    private fun redrawnChart(repair: AnswerBlockRepair, correction: String?): String? = correction?.let(repair::apply)?.takeIf { it.length <= characterLimit }

    private fun adjustedPanels(candidate: String, finish: String?, mayOmit: Boolean) = if (!unrestrictedIntelligenceProse(request, finalOutputContract)) {
        null
    } else {
        TimelinePanels.repair(request, candidate)?.takeIf {
            (!it.omitted || mayOmit) &&
                it.text.length <= characterLimit &&
                AnswerCompletionChecks.failures(request, it.text, finish, finalOutputContract).isEmpty()
        }
    }

    private fun correctedFields(verification: StructuredTaskVerification.Assessment): ProviderEvent.Notice {
        val coverage = if (verification.allFieldsChecked) "All ${verification.fields.size} fields were checked against the accepted premises." else "${verification.checkedFields} of ${verification.fields.size} fields were checked; the remaining fields are unverified."
        return ProviderEvent.Notice("Corrected ${verification.changedFields} answer fields using bounded local verification. $coverage", !verification.allFieldsChecked)
    }

    private fun unsatisfied(reasons: List<String>, invocationId: String?, answerRetained: Boolean, rewriteAttempted: Boolean) = validationFailure(
        "ANSWER_REQUEST_UNSATISFIED",
        "The answer did not satisfy ${reasons.joinToString()}. " +
            when {
                !answerRetained -> "No answer was available to retain."
                rewriteAttempted -> "The correction was not verified. The original draft is retained."
                else -> "The draft is retained without a verified completion."
            },
        invocationId = invocationId,
        partial = answerRetained,
        reviewReasons = reasons,
        rewriteAttempted = rewriteAttempted
    )

    private fun streamFailure(error: Throwable, invocationId: String?, partial: Boolean, localAdmission: Boolean): ProviderEvent.Failed {
        if (localAdmission && error is RequestCapacityException) {
            providerExceptionDetails(error, partialOutput = false)?.let {
                return ProviderEvent.Failed(it.message, errorCode = it.code, failureDetails = it.failureDetails, invocationId = invocationId)
            }
        }
        // Only a typed transport exception can identify why a response ended.
        // Neither visible text nor an invocation ID authorizes replay.
        val kind = if (error is java.io.IOException) networkFailureKind(error) else NetworkFailureKind.UNKNOWN
        val interrupted = kind == NetworkFailureKind.ABORTED
        val code = when {
            interrupted -> "INCOMPLETE_PROVIDER_STREAM"
            kind == NetworkFailureKind.UNKNOWN -> "PROVIDER_INVOCATION_FAILED"
            else -> kind.code
        }
        val message = when {
            kind != NetworkFailureKind.UNKNOWN -> kind.userMessage(partial, failure = error)
            partial -> "The answer provider stopped before finishing. The partial draft is retained."
            else -> "The answer provider stopped before returning an answer. Saved work is retained."
        }
        return validationFailure(code, message, "response_stream", invocationId, error, partial)
    }

    private class AnswerValidationCapacityExceeded : IllegalStateException("ANSWER_VALIDATION_CAPACITY")

    private class AnswerRevisionOwnerChanged : IllegalStateException("ANSWER_REVISION_OWNER_CHANGED: The existing draft was preserved.")

    private fun validationFailure(code: String, message: String, stage: String = "answer_review", invocationId: String? = null, cause: Throwable? = null, partial: Boolean? = null, reviewReasons: List<String> = emptyList(), rewriteAttempted: Boolean = false) = ProviderEvent.Failed(
        message,
        errorCode = code,
        taskOutcome = "PARTIAL",
        invocationId = invocationId,
        failureDetails = buildJsonObject {
            put("failed_stage", stage)
            cause?.let { ToolExceptionEvidence.fields(it).forEach { (key, value) -> put(key, value) } }
            // A thrown session boundary exception does not prove an upstream
            // provider response or a dispatched request.
            put("failure_origin", if (stage == "answer_review") "APPLICATION" else "UNKNOWN")
            put("retryable", false)
            put("request_replay_allowed", false)
            put("logical_continuation_allowed", false)
            partial?.let { put("partial_output_preserved", it) }
            if (reviewReasons.isNotEmpty()) {
                put("answer_review_defect_count", reviewReasons.size)
                put("answer_rewrite_attempted", rewriteAttempted)
                reviewReasons.firstOrNull { it.matches(Regex("[A-Z][A-Z0-9_]{0,63}")) }?.let { put("reason_code", it) }
            }
        }
    )
}

/** Append-only review is deliberately unavailable for constrained output contracts. */
internal fun unrestrictedIntelligenceProse(request: String, contract: RequestedFinalOutput = RequestedFinalOutput.fromRequest(request)): Boolean {
    if (contract.kind != "FREE_FORM" || Regex("(?i)\\b(?:only|exactly|json|csv|tsv|yaml|xml)\\b").containsMatchIn(request)) return false
    val policy = CombinedAnswerPolicy.from(request)
    return policy.requiredFormat == null &&
        policy.maximumWords == null &&
        policy.minimumWords == null &&
        policy.targetWords == null &&
        policy.requestedItems == null &&
        !policy.singleExample &&
        RequestedNumericAnswer.failure(request, "A prose explanation.") == null &&
        RequestedFiniteAnswer.failure(request, "A prose explanation.") == null
}

/** Conservative observable defects, not a universal coherence or factual-accuracy classifier. */
internal object AnswerCompletionChecks {
    private val recommendation = Regex("""(?i)^(I|we) (recommend against|recommend avoiding|advise against|do not recommend|recommend) ([\p{L}\p{N}][\p{L}\p{N} /-]{1,120})[.!]?$""")
    private val qualified = Regex("""(?i)\b(?:if|when|unless|except|before|after|instead|but|avoid|avoiding|against|not|never|might|could)\b""")

    /** Opposed direct recommendations from the same speaker in one paragraph.
     * Do not infer agreement or conflict across conditions, quotations or sections. */
    fun conflictingRecommendations(answer: String): Boolean {
        if (answer.length > 100_000 || !answer.contains("recommend", ignoreCase = true)) return false
        for (line in answer.lineSequence()) {
            if (line.length > 4096 || !line.trimStart().startsWith("I ", true) && !line.trimStart().startsWith("we ", true)) continue
            val seen = mutableMapOf<String, Boolean>()
            for (sentence in line.trim().split(Regex("""(?<=[.!])\s+"""))) {
                val match = recommendation.matchEntire(sentence.trim()) ?: continue
                val (speaker, verb, target) = match.destructured
                if (qualified.containsMatchIn(target)) continue
                val positive = verb.equals("recommend", ignoreCase = true)
                val key = (speaker + " " + target).lowercase(java.util.Locale.ROOT)
                if (seen.put(key, positive)?.let { it != positive } == true) return true
            }
        }
        return false
    }

    fun truncated(reason: String?): Boolean = reason?.trim()?.lowercase() in setOf("length", "max_tokens", "max_output_tokens", "output_limit")

    fun failures(request: String, answer: String, finishReason: String? = null, finalOutputContract: RequestedFinalOutput = RequestedFinalOutput.fromRequest(request)): List<String> = buildList {
        if (answer.isBlank()) {
            add("EMPTY_ANSWER")
            return@buildList
        }
        RequestedNumericAnswer.failure(request, answer)?.let(::add)
        RequestedFiniteAnswer.failure(request, answer)?.let(::add)
        finalOutputContract.failure(answer)?.let(::add)
        if (finalOutputContract.kind == "FREE_FORM") {
            addAll(dev.chungjungsoo.gptmobile.data.model.AnswerVisualCompletion.failures(request, answer))
            dev.chungjungsoo.gptmobile.data.model.NumericalClaimCheck.failure(answer)?.let { add(it) }
            if (conflictingRecommendations(answer)) add("CONFLICTING_RECOMMENDATIONS")
        }
        val policy = CombinedAnswerPolicy.from(request)
        addAll(policy.violations(answer))
        if (truncated(finishReason)) add("OUTPUT_TRUNCATED")
        val sentences = CombinedContentCoverage.sentences(answer).map { it.lowercase().replace(Regex("\\s+"), " ").trim() }.filter { it.length >= 25 }
        if (sentences.size >= 4 && sentences.distinct().size * 2 <= sentences.size) add("SUBSTANTIAL_REPETITION")
        val words = Regex("[\\p{L}\\p{N}]+").findAll(answer.lowercase()).map { it.value }.toList()
        if (words.size >= 60 && words.distinct().size * 5 < words.size) add("SUBSTANTIAL_REPETITION")
        val proseTask = policy.task?.action == "HISTORY" || Regex("(?i)\\b(?:essay|prose|paragraph)\\b").containsMatchIn(request)
        val last = answer.trimEnd().trimEnd('"', '”', '\'').trimEnd()
        if (proseTask && words.size >= 40 && !last.endsWith(".") && !last.endsWith("!") && !last.endsWith("?") && !last.endsWith("]") && !last.endsWith("```")) add("UNFINISHED_PROSE")
        if (answer.count { it == '\uFFFD' || it.isISOControl() && !it.isWhitespace() } * 20 > answer.length) add("CORRUPT_TEXT")
    }.distinct()
}
