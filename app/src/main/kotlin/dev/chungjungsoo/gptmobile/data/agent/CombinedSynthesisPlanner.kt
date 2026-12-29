package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.context.canonicalCombinedAssistant
import dev.chungjungsoo.gptmobile.data.context.hasCombinedHistory
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunDraft
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedModelResponse
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentRetryRequest
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveRunId
import dev.chungjungsoo.gptmobile.data.repository.ChatRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.research.ResearchSessionStore
import dev.chungjungsoo.gptmobile.presentation.ui.chat.CombinedOwnerResolver
import dev.chungjungsoo.gptmobile.presentation.ui.chat.combinedSourcesWithEvidence
import dev.chungjungsoo.gptmobile.presentation.ui.chat.combinedSynthesisInputs
import dev.chungjungsoo.gptmobile.presentation.ui.chat.combinedSynthesisPrompt
import dev.chungjungsoo.gptmobile.util.LenientJson
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Application-owned handoff. The caller holds its chat gate through persistence and dispatch. */
class CombinedSynthesisPlanner @Inject constructor(
    private val chatRepository: ChatRepository,
    private val settingRepository: SettingRepository,
    private val researchSessionStore: ResearchSessionStore,
    private val collectionDecisions: CombinedCollectionDecisionStore? = null
) {
    suspend fun prepare(chatId: Int, userId: Int, rootBudgetId: String, trigger: String = "COLLECTION_HANDOFF"): AgentRunRequest? {
        val messages = chatRepository.fetchMessagesV2(chatId)
        val userMessage = messages.singleOrNull { it.id == userId && it.platformType == null } ?: return null
        val runs = chatRepository.observeAgentRuns(chatId).first().associateBy { it.runId }
        val allResponses = messages.filter { it.linkedMessageId == userId && it.platformType != null && (it.currentRunId != null || it.content.isNotBlank()) }
        if (allResponses.any { it.currentRunId?.startsWith(COMBINED_RUN_PREFIX) == true }) return null
        val acceptedRecords = allResponses.mapNotNull { runs[it.currentRunId] }.mapNotNull { CombinedAcceptedTurn.decode(it.synthesisSnapshot) }
        val accepted = acceptedRecords.firstOrNull { it.context.rootBudgetId == rootBudgetId } ?: return null
        if (acceptedRecords.any { it.context.rootBudgetId != rootBudgetId || it.context.requested.requestedPolicyDigest != accepted.context.requested.requestedPolicyDigest }) return null
        if (chatRepository.isCombinedTurnCancelled(rootBudgetId)) return null
        val members = if (accepted.context.requested.singlePass) chatRepository.combinedActiveMembers(chatId) ?: accepted.context.requested.participantUids.toSet() else accepted.context.requested.participantUids.toSet()
        val excludedUids = if (accepted.context.requested.singlePass) collectionDecisions?.excludedProfiles(rootBudgetId).orEmpty() else emptySet()
        val activeUids = accepted.context.requested.participantUids.filter { it in members && it !in excludedUids }
        if (activeUids.isEmpty()) return null
        // A failed profile must not block synthesis from the profiles that did
        // produce a response. Some provider failures never persist a linked message
        // row at all (for example, early dispatch failures or rate-limit rejection).
        // Keep only unambiguous rows for active participants and let the per-profile
        // failure policy below classify missing/failed contributors independently.
        val availableResponses = activeUids.mapNotNull { uid ->
            allResponses.filter { it.platformType == uid }.singleOrNull()
        }
        val missingResponseUids = activeUids.filterNot { uid -> availableResponses.any { it.platformType == uid } }
        if (missingResponseUids.isNotEmpty()) {
            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record(
                "CombinedSynthesis",
                "COLLECTION_RESPONSES_MISSING · count=${missingResponseUids.size} · profileUids=${missingResponseUids.joinToString(",")}"
            )
        }
        if (availableResponses.isEmpty()) {
            chatRepository.markCombinedMergeUnavailable(
                chatId,
                userId,
                rootBudgetId,
                "No unambiguous contributor responses were saved. Retry the unavailable profiles."
            )
            return null
        }
        val responses = availableResponses.filter { runs[it.currentRunId]?.status in dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus.terminal }
        val pendingResponses = availableResponses - responses.toSet()
        if (responses.isEmpty() || pendingResponses.isNotEmpty() && !accepted.context.requested.singlePass) return null
        val profiles = settingRepository.fetchPlatformV2s()
        val preparedSources = withContext(Dispatchers.Default) {
            combinedSynthesisInputs(responses, runs, profiles.associate { it.uid to it.name }, accepted.context.requested.requestedModels, userMessage.content, requireComplete = false, recordScreening = pendingResponses.isEmpty())
                .orEmpty().map { it.copy(claimExtractionVersion = CombinedClaimSemantics.CURRENT_EXTRACTION) }
        }
        if (pendingResponses.isNotEmpty()) {
            // Preparation is local and bounded. It never drafts a user-visible answer,
            // borrows a running contributor's text, or launches another model request.
            withContext(Dispatchers.Default) { warmCollectionOutline(userMessage.content, preparedSources) }
        }
        val quorum = if (pendingResponses.isNotEmpty()) {
            // A separately excluded contributor has its own explicit decision flow.
            // Do not combine that flow with a majority receipt for another subset.
            if (excludedUids.isNotEmpty()) return null
            if (responses.any { runs[it.currentRunId]?.status != "COMPLETED" } || preparedSources.size != responses.size || preparedSources.any { it.disposition == dev.chungjungsoo.gptmobile.data.database.entity.ContributionDisposition.USABLE_PARTIAL }) return null
            if (pendingResponses.any { !CombinedCollectionQuorum.isPending(runs[it.currentRunId]?.status) }) return null
            CombinedCollectionQuorum.capture(
                accepted.context.requested,
                accepted.tools.allToolsDisabled,
                activeUids.toSet(),
                preparedSources.mapTo(linkedSetOf()) { it.platformUid },
                pendingResponses.associate { requireNotNull(it.platformType) to requireNotNull(it.currentRunId) }
            ) ?: return null
        } else {
            null
        }
        if (accepted.context.requested.singlePass && collectionDecisions != null) {
            val failures = dev.chungjungsoo.gptmobile.presentation.ui.chat.combinedProfileFailures(
                userId,
                userMessage.content,
                responses,
                runs,
                profiles.associate { it.uid to it.name },
                accepted.context.requested.requestedModels
            )
            val unfinished = setOf(dev.chungjungsoo.gptmobile.data.database.entity.ContributionDisposition.USABLE_PARTIAL, dev.chungjungsoo.gptmobile.data.database.entity.ContributionDisposition.NO_USABLE_EVIDENCE)
            val complete = preparedSources.count { it.disposition !in unfinished && it.content.isNotBlank() }
            val settled = CombinedCollectionPolicy.withoutUserDecision(failures.map { CombinedCollectionPolicy.Failure(it.attemptId, it.category, it.retrying || it.applicationFailure) }, complete, accepted.context.requested.userPrompt)
            if (settled.isNotEmpty() && collectionDecisions.pending(rootBudgetId, settled).isNotEmpty()) {
                collectionDecisions.acknowledge(rootBudgetId, settled, accepted.context.persistBudget)
                dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("CombinedSynthesis", "COLLECTION_CONTINUED_WITHOUT_UNAVAILABLE_MODELS · root=$rootBudgetId · completeReplies=$complete · leftOut=${settled.size}")
            }
            if (collectionDecisions.pending(rootBudgetId, failures.mapNotNull { it.attemptId }.toSet()).isNotEmpty()) return null
        }
        val turnRuns = runs.values.filter { it.chatId == userMessage.chatId && it.userMessageId == userMessage.id && !it.runId.startsWith(COMBINED_RUN_PREFIX) }
        val turnRunIds = turnRuns.mapTo(hashSetOf()) { it.runId }
        val turnEvents = chatRepository.observeToolEvents(userMessage.chatId).first().filter { it.runId in turnRunIds }
        // Consent to one recipient is not consent to a later writer. Private tool
        // results stay local unless a separate transfer authority is introduced.
        val privateRuns = turnEvents.filter { event ->
            event.status == "COMPLETED" &&
                !event.isError &&
                !event.result.isNullOrBlank() &&
                (event.connectionUidSnapshot != null || event.toolName.startsWith("health_") || event.toolName in setOf("memory", "device_location", "query_health_data", "query_memory", "search_memory", "read_memory", "read_file", "read_file_slice", "health_query", "health_read_records"))
        }.mapTo(hashSetOf()) { it.runId }
        val privateProfiles = turnRuns.filter { it.runId in privateRuns }.mapTo(hashSetOf()) { it.profileUid }
        val sources = preparedSources.map { source -> source.copy(localOnly = source.localOnly || source.platformUid in privateProfiles) }
        val retainedPublicEvidence = if (sources.isEmpty() && accepted.context.requested.acceptedResearch != null) {
            researchSessionStore.exportTurn(chatId, setOf("$chatId:$userId")).any { session ->
                session.turnId == "$chatId:$userId" && dev.chungjungsoo.gptmobile.data.research.researchHash(session.snapshot.task.trim()) == dev.chungjungsoo.gptmobile.data.research.researchHash(userMessage.content.trim()) && session.snapshot.sources.any { it.readable && it.publicCapture && it.retrievalReceipt.isNotBlank() }
            }
        } else {
            false
        }
        if (sources.isEmpty() && !retainedPublicEvidence) {
            chatRepository.markCombinedMergeUnavailable(chatId, userId, rootBudgetId)
            return null
        }
        val taskRef = accepted.acceptedTask ?: accepted.context.acceptedTask ?: AcceptedTaskRef.from(userMessage)
        taskRef.validate(userMessage)
        val combined = accepted.context.copy(chatId = userMessage.chatId, acceptedTask = taskRef)
        val chosenWriter = collectionDecisions?.chosenWriter(rootBudgetId)?.takeIf { it in activeUids }
        if (chosenWriter == null && combined.requested.preferredOwnerUid in excludedUids) {
            chatRepository.markCombinedMergeUnavailable(chatId, userId, rootBudgetId, "The selected primary was excluded from this turn. Choose a remaining primary to combine the saved replies.")
            return null
        }
        val pinnedPrimary = chosenWriter ?: combined.requested.preferredOwnerUid?.takeIf { it in activeUids } ?: activeUids.first()
        val acceptedUids = activeUids
        val enabledUids = profiles.filter { it.enabled }.mapTo(hashSetOf()) { it.uid }
        val writerOrder = CombinedOwnerResolver.synthesisDispatchOrder(
            sources,
            acceptedUids,
            pinnedPrimary,
            enabledUids,
            singlePass = combined.requested.singlePass
        ).ifEmpty {
            if (retainedPublicEvidence) {
                acceptedUids.sortedWith(compareBy<String> { it != pinnedPrimary }.thenBy { it })
            } else {
                emptyList()
            }
        }
        val candidates = writerOrder.mapNotNull { uid ->
            profiles.firstOrNull { it.uid == uid && it.enabled }?.let { profile ->
                val capturedModel = sources.firstOrNull { it.platformUid == uid }?.modelName?.takeIf(String::isNotBlank)
                profile.copy(model = combined.requested.requestedModels[profile.uid] ?: profile.model).let {
                    it.copy(
                        model = capturedModel ?: it.model,
                        temperature = combined.requested.temperatureFor(it.uid, it.temperature)
                    )
                }
            }
        }
        val authorizedCandidates = candidates.filter { sources.none { it.localOnly } || it.compatibleType == dev.chungjungsoo.gptmobile.data.model.ClientType.LITERT_LM }
        // Collection can prove the preferred route unavailable after its initial
        // preflight. Reuse the durable, credential-bound provider observations before
        // electing another accepted writer; never probe a known billing denial again.
        val unavailableWriters = chatRepository.unavailableCombinedWriters(authorizedCandidates)
        val writerFeatures = if (combined.requested.singlePass) settingRepository.getFeatureSettings() else null
        val rankedWriters = CombinedWriterElection.order(authorizedCandidates, combined.requested, pinnedPrimary, unavailableWriters)
            .filter { writerFeatures == null || CombinedWriterElection.isReady(it, combined.requested, writerFeatures.tokenBudget.normalized()) }
        val writerCandidates = if (combined.requested.singlePass) {
            val estimatedCostInput = (dev.chungjungsoo.gptmobile.data.context.ContextBudgetService.estimate(userMessage.content).toLong() + sources.sumOf { dev.chungjungsoo.gptmobile.data.context.ContextBudgetService.estimate(it.content).toLong() }).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            CombinedWriterEconomy.order(rankedWriters, combined.requested.copy(preferredOwnerUid = pinnedPrimary), requireNotNull(writerFeatures).spendBudget, estimatedCostInput)
        } else {
            rankedWriters
        }
        val authorizedLead = writerCandidates.firstOrNull()
        val localAssemblyReason: String? = when {
            authorizedLead != null -> null
            sources.any { it.localOnly } -> "PRIVATE_SOURCES_LOCAL_ASSEMBLY"
            sources.isNotEmpty() && authorizedCandidates.isNotEmpty() && authorizedCandidates.all { it.uid in unavailableWriters } -> "PROVIDER_WRITERS_UNAVAILABLE_LOCAL_ASSEMBLY"
            sources.isNotEmpty() && combined.requested.singlePass && candidates.isNotEmpty() -> "NO_ELIGIBLE_WRITER_LOCAL_ASSEMBLY"
            else -> null
        }
        if (combined.requested.singlePass && authorizedLead == null && localAssemblyReason == null) {
            chatRepository.markCombinedMergeUnavailable(chatId, userId, rootBudgetId, "The selected primary is unavailable for final writing. Review the primary selection; saved contributions remain available.")
            return null
        }
        val leadPlatform = (authorizedLead ?: profiles.firstOrNull { it.uid in acceptedUids && it.uid == pinnedPrimary } ?: profiles.firstOrNull { it.uid in acceptedUids })
            ?.withCombinedVisualPresentation(userMessage.content, accepted.tools.voiceResponsePolicy, effort = accepted.tools.intelligenceEffort)
            ?.withCombinedCollectionScope(quorum)
        if (leadPlatform == null) {
            chatRepository.markCombinedMergeUnavailable(userMessage.chatId, userMessage.id, combined.rootBudgetId)
            return null
        }
        val leadUid = leadPlatform.uid
        dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record(
            "CombinedSynthesis",
            "OWNER_SELECTED · preferred=$pinnedPrimary · selected=$leadUid · reason=${if (leadUid == pinnedPrimary) "PREFERRED_PRIMARY" else "SELECTED_FALLBACK"} · primaryCollection=${if (responses.any { it.platformType == pinnedPrimary }) "SAVED" else "MISSING"} · usable=${sources.size}"
        )
        return freezeAndPersist(
            SynthesisHandoff(messages, userMessage, accepted, combined, acceptedUids, profiles, responses, sources, turnEvents, turnRuns, leadPlatform, authorizedLead != null, localAssemblyReason, taskRef, trigger, quorum, writerCandidates)
        )
    }

    private fun warmCollectionOutline(request: String, sources: List<CombinedModelResponse>) {
        if (sources.isEmpty() || sources.sumOf { it.content.length.toLong() } > 262_144L) return
        val index = CombinedContentIndexes.get(sources)
        val policy = CombinedAnswerPolicy.from(request)
        val candidates = if (CombinedRequestScope.isStraightforward(request)) CombinedEditorialInventory.select(index.records, request, policy, 0) else index.records
        val outline = index.outline(policy, candidates)
        dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("CombinedSynthesis", "COLLECTION_OUTLINE_PREPARED · completedSources=${sources.size} · claims=${index.records.size} · sections=${outline.size}")
    }

    /** Immutable handoff between contributor admission and final answer persistence. */
    private data class SynthesisHandoff(
        val messages: List<MessageV2>,
        val userMessage: MessageV2,
        val accepted: CombinedAcceptedTurn,
        val combined: CombinedExecutionContext,
        val acceptedUids: List<String>,
        val profiles: List<PlatformV2>,
        val responses: List<MessageV2>,
        val sources: List<CombinedModelResponse>,
        val turnEvents: List<ToolEvent>,
        val turnRuns: List<AgentRun>,
        val leadPlatform: PlatformV2,
        val writerAvailable: Boolean,
        val localAssemblyReason: String?,
        val taskRef: AcceptedTaskRef,
        val trigger: String,
        val quorum: CombinedCollectionQuorum?,
        val writerCandidates: List<PlatformV2>
    )

    private data class WriterInputContext(
        val handoff: SynthesisHandoff,
        val history: List<MessageV2>,
        val replies: List<List<MessageV2>>,
        val sources: List<CombinedModelResponse>,
        val sharedEvidence: dev.chungjungsoo.gptmobile.data.research.ResearchCorpus?,
        val evidence: CombinedEvidenceLedger,
        val turnContext: CombinedTurnContext,
        val contract: CombinedAnswerPolicy,
        val protocol: String,
        val revisionId: String,
        val limits: dev.chungjungsoo.gptmobile.data.context.TokenBudgetSettings?
    )

    private data class PreparedWriterInput(
        val profile: PlatformV2,
        val execution: CombinedExecutionContext,
        val context: CombinedWriterContext?,
        val prompt: String,
        val plan: CombinedWriterRequestPlan?,
        val localAssemblyReason: String?
    )

    private suspend fun prepareWriterInput(input: WriterInputContext, profile: PlatformV2, localReason: String? = input.handoff.localAssemblyReason): PreparedWriterInput {
        val turn = input.handoff
        val previousDesign = UiDemoGeneration.combinedRevision(turn.userMessage.content, input.history, input.replies, profile.uid)
        val writer = profile.withCombinedVisualPresentation(turn.userMessage.content, turn.accepted.tools.voiceResponsePolicy, previousDesign, turn.accepted.tools.intelligenceEffort).withCombinedCollectionScope(turn.quorum)
        val execution = turn.combined.forRole(CombinedRunRole.SYNTHESIS, writer.uid)
        val context = if (execution.requested.singlePass) {
            if (turn.accepted.tools.photoTextOnly) {
                require(turn.userMessage.attachments.isEmpty()) { "Review the text-only draft before sending." }
                val history = input.history.map { it.copy(attachments = emptyList()) }
                val replies = input.replies.map { group -> group.map { it.copy(attachments = emptyList()) } }
                CombinedWriterContext.capture(history, replies, turn.userMessage, writer)
            } else if ((input.history + input.replies.flatten() + turn.userMessage).any { it.attachments.isNotEmpty() }) {
                chatRepository.prepareCombinedWriterContext(input.history, input.replies, turn.userMessage, writer)
            } else {
                CombinedWriterContext.capture(input.history, input.replies, turn.userMessage, writer)
            }
        } else {
            null
        }
        return withContext(Dispatchers.Default) {
            val basePrompt = combinedSynthesisPrompt(turn.userMessage.content, input.sources, input.sharedEvidence, input.evidence, input.turnContext, combined = execution, answerContract = input.contract, deliveryProtocol = input.protocol, targetRevisionId = input.revisionId)
            val prompt = context?.bindPrompt(basePrompt, turn.userMessage) ?: basePrompt
            val plan = if (execution.requested.singlePass && localReason == null) {
                CombinedWriterRequestPlan.freeze(
                    writer, turn.userMessage.content, prompt,
                    combinedWriterSystemPrompt(writer.systemPrompt, input.protocol, turn.userMessage.content, execution.requested.appendContinuations, turn.accepted.tools.voiceResponsePolicy, turn.accepted.tools.reviewedResearchPlan?.format),
                    context?.historyText() ?: combinedWriterHistory(input.history, input.replies, writer.uid),
                    input.protocol, execution.plan?.finalOutputTokens ?: 0, input.limits?.outputTokens,
                    listOfNotNull(input.limits?.contextTokens, input.limits?.profileContextCeilings?.get(writer.uid)).minOrNull(),
                    context, appendContinuations = execution.requested.appendContinuations, incrementalSynthesis = execution.requested.incrementalSynthesis
                )
            } else {
                null
            }
            PreparedWriterInput(writer, execution, context, prompt, plan, localReason)
        }
    }

    /** Compare complete envelopes locally before choosing a larger accepted route. */
    private suspend fun selectWriterInput(input: WriterInputContext, transferable: Boolean, permitsLocalAssembly: Boolean): PreparedWriterInput {
        val handoff = input.handoff
        val candidates = if (handoff.writerAvailable && handoff.combined.requested.singlePass && transferable && handoff.localAssemblyReason == null) {
            (listOf(handoff.leadPlatform) + handoff.writerCandidates).distinctBy { it.uid }
        } else {
            listOf(handoff.leadPlatform)
        }
        var retained: PreparedWriterInput? = null
        var capacityFailure: CombinedInputCapacityException? = null
        for (candidate in candidates) {
            if (input.limits != null && handoff.localAssemblyReason == null && !CombinedWriterElection.isReady(candidate, handoff.combined.requested, input.limits)) continue
            val prepared = try {
                prepareWriterInput(input, candidate)
            } catch (failure: CombinedInputCapacityException) {
                capacityFailure = failure
                continue
            }
            if (retained == null) retained = prepared
            val state = prepared.plan?.capacityState
            if (state == null || state == "ESTIMATED_FIT_REQUIRES_WIRE_ADMISSION" || candidate.uid == handoff.leadPlatform.uid && state == "CAPACITY_UNVERIFIED") {
                return prepared
            }
        }
        // Keep the original incremental inspection plan when no accepted route has
        // a demonstrated larger envelope. Unknown capacity never implies a fit.
        retained?.let { return it }
        if (permitsLocalAssembly && capacityFailure != null) return prepareWriterInput(input, handoff.leadPlatform, "WRITER_CONTEXT_CAPACITY_LOCAL_ASSEMBLY")
        throw requireNotNull(capacityFailure) { "No accepted writer input could be prepared." }
    }

    // Separate suspend state machines keep the preparation path small enough for ART
    // compilation while preserving the caller's chat gate and all authority fences.
    private suspend fun freezeAndPersist(handoff: SynthesisHandoff): AgentRunRequest? {
        val messages = handoff.messages
        val userMessage = handoff.userMessage
        val combined = handoff.combined
        val responses = handoff.responses
        val sources = handoff.sources
        val initialLead = handoff.leadPlatform
        val localAssemblyReason = handoff.localAssemblyReason
        val trigger = handoff.trigger
        val chatId = userMessage.chatId
        val userId = userMessage.id
        val rootBudgetId = combined.rootBudgetId
        val leadUid = initialLead.uid
        val leadMessage = responses.singleOrNull { it.platformType == leadUid }
        val evidenceAnchor = leadMessage ?: responses.firstOrNull() ?: return null
        if (evidenceAnchor.id <= 0) return null

        val synthesisRunId = COMBINED_RUN_PREFIX + UUID.randomUUID().toString()

        val frozenEvidence = freezeAndPersistEvidence(handoff, leadMessage, evidenceAnchor)
        val turnSessions = frozenEvidence.sessions
        val sharedEvidence = frozenEvidence.corpus
        val evidenceLedger = frozenEvidence.ledger
        val turnContext = frozenEvidence.turnContext
        val attributedSources = frozenEvidence.sources
        val fullHistory = messages
        require(fullHistory.any { it.id == userMessage.id && it.platformType == null }) { "The Combined user turn is no longer available." }
        val priorUsers = fullHistory.filter { it.platformType == null }.takeWhile { it.id != userMessage.id }
        val historicalUsers = CombinedTaskContract.relevantHistoryIndices(userMessage.content, priorUsers.map { it.content }).map { priorUsers[it] }.ifEmpty {
            // An edit such as "Add a slider" has no pronoun. Include only the last selected design, never unrelated older turns.
            val previous = priorUsers.lastOrNull()
            if (previous != null && dev.chungjungsoo.gptmobile.data.model.UiDemoIntent.revision(userMessage.content)) {
                val replies = fullHistory.filter { it.linkedMessageId == previous.id && it.platformType != null }
                listOf(previous).filter { UiDemoGeneration.combinedRevision(userMessage.content, listOf(previous), listOf(replies), leadUid) }
            } else {
                emptyList()
            }
        }
        val historicalReplies = historicalUsers.map { prior -> fullHistory.filter { it.linkedMessageId == prior.id && it.platformType != null } }
        val answerContract = dev.chungjungsoo.gptmobile.data.agent.CombinedAnswerPolicy.from(userMessage.content, historicalUsers.takeIf { it.isNotEmpty() }?.joinToString("\n") { it.content })
        val permitsLocalAssembly = sources.isNotEmpty() && answerContract.maximumWords == null && answerContract.minimumWords == null && answerContract.targetWords == null && !answerContract.singleExample && answerContract.requiredFormat == null && answerContract.requestedItems == null
        if (localAssemblyReason != null && !permitsLocalAssembly) {
            val limitation = if (localAssemblyReason == "PRIVATE_SOURCES_LOCAL_ASSEMBLY") "Saved personal sources remain on this device." else "No accepted writer is currently available. Saved contributions remain available."
            chatRepository.markCombinedMergeUnavailable(chatId, userId, rootBudgetId, "$limitation A local source assembly cannot satisfy the requested output constraints.")
            return null
        }
        val targetRevisionId = UUID.randomUUID().toString()
        val deliveryProtocol = "PASSAGES_V3"
        val outputSettings = if (combined.requested.singlePass) settingRepository.getFeatureSettings().tokenBudget.normalized() else null
        val acknowledgedFailures = collectionDecisions?.decisions?.value?.get(rootBudgetId)?.acknowledgedAttempts.orEmpty()
        val transferableEvidenceIds = evidenceLedger.records.filter { record -> turnSessions.any { session -> session.snapshot.sources.any { it.url == record.url && it.publicCapture && it.retrievalReceipt.isNotBlank() } } }.map { it.id }
        val contributionsTransferable = attributedSources.none { it.localOnly } && turnSessions.all { session -> session.snapshot.sources.all { it.publicCapture && it.retrievalReceipt.isNotBlank() } }
        val assembled = try {
            val input = WriterInputContext(handoff, historicalUsers, historicalReplies, attributedSources, sharedEvidence, evidenceLedger, turnContext, answerContract, deliveryProtocol, targetRevisionId, outputSettings)
            val prepared = selectWriterInput(
                input,
                contributionsTransferable && evidenceLedger.records.all { it.id in transferableEvidenceIds },
                permitsLocalAssembly
            )
            val leadPlatform = prepared.profile
            if (leadPlatform.uid != initialLead.uid) {
                dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("CombinedSynthesis", "WRITER_CONTEXT_HANDOFF · previous=${initialLead.uid} · selected=${leadPlatform.uid} · capacity=${prepared.plan?.capacityState} · sourceCount=${attributedSources.size}")
            }
            prepared to freezeAndPersistSnapshot(input, prepared, transferableEvidenceIds, contributionsTransferable, acknowledgedFailures)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: IllegalArgumentException) {
            chatRepository.markCombinedMergeUnavailable(chatId, userId, rootBudgetId, failure.message)
            return null
        } catch (failure: IllegalStateException) {
            chatRepository.markCombinedMergeUnavailable(chatId, userId, rootBudgetId, failure.message)
            return null
        }
        val (prepared, synthesisSnapshot) = assembled
        dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record(
            "CombinedSynthesis",
            "SYNTHESIS_INPUT_FROZEN · trigger=${trigger.take(64)} · runId=$synthesisRunId · sourceCount=${attributedSources.size} · profileUids=${attributedSources.map { it.platformUid }.distinct().joinToString(",")} · candidateUnits=${CombinedClaimSemantics.records(attributedSources).size} · promptChars=${prepared.prompt.length} · protocol=$deliveryProtocol"
        )
        return persistFrozenHandoff(handoff.copy(leadPlatform = prepared.profile, localAssemblyReason = prepared.localAssemblyReason), synthesisRunId, synthesisSnapshot, attributedSources, historicalUsers, historicalReplies, prepared.execution, deliveryProtocol)
    }

    private data class FrozenSynthesisEvidence(
        val sessions: List<dev.chungjungsoo.gptmobile.data.research.ResearchSession>,
        val corpus: dev.chungjungsoo.gptmobile.data.research.ResearchCorpus?,
        val ledger: CombinedEvidenceLedger,
        val turnContext: CombinedTurnContext,
        val sources: List<CombinedModelResponse>
    )

    private suspend fun freezeAndPersistEvidence(
        handoff: SynthesisHandoff,
        leadMessage: MessageV2?,
        evidenceAnchor: MessageV2
    ): FrozenSynthesisEvidence {
        val userMessage = handoff.userMessage
        val chatId = userMessage.chatId
        val turnEvents = handoff.turnEvents
        val turnRuns = handoff.turnRuns
        val sources = handoff.sources
        val normalizedResearchTask = dev.chungjungsoo.gptmobile.data.research.researchHash(userMessage.content.trim())
        val researchTurnId = "${evidenceAnchor.chatId}:${userMessage.id}"
        val turnSessions = researchSessionStore.recoveryTurn(evidenceAnchor.chatId, setOf(researchTurnId)).filter { session ->
            session.turnId == researchTurnId &&
                dev.chungjungsoo.gptmobile.data.research.researchHash(session.snapshot.task.trim()) == normalizedResearchTask
        }
        // Never widen a source partition just because a contributor finished later.
        // If the primary had no collection run, do not borrow another profile's authority.
        val leadAuthority = leadMessage?.let { primaryMessage ->
            turnSessions.lastOrNull { it.runId == primaryMessage.currentRunId }?.authority
        }
        val sharedEvidence = withContext(Dispatchers.Default) {
            dev.chungjungsoo.gptmobile.data.research.ResearchCorpus.freezeAll(
                dev.chungjungsoo.gptmobile.data.research.authorizedResearchTransfer(turnSessions, leadAuthority).map { researchSessionStore.deliveryProjection(chatId, researchTurnId, it) }
            )
        }
        val evidenceLedger = withContext(Dispatchers.Default) {
            dev.chungjungsoo.gptmobile.data.agent.CombinedEvidenceLedger.freeze(sharedEvidence, turnEvents, turnRuns.associate { it.runId to it.profileUid })
        }
        val turnContext = dev.chungjungsoo.gptmobile.data.agent.CombinedTurnContext.capture(userMessage.createdAt)
        val attributedSources = withContext(Dispatchers.Default) {
            combinedSourcesWithEvidence(sources, sharedEvidence).map { source ->
                val owned = evidenceLedger.records.filter { source.platformUid in it.profileUids || source.content.contains(it.url) }
                source.copy(sourceIds = (source.sourceIds + owned.map { it.id }).distinct(), evidenceRefs = (source.evidenceRefs + owned.map { it.url }).distinct())
            }
        }
        return FrozenSynthesisEvidence(turnSessions, sharedEvidence, evidenceLedger, turnContext, attributedSources)
    }

    private suspend fun freezeAndPersistSnapshot(
        input: WriterInputContext,
        prepared: PreparedWriterInput,
        transferableEvidenceIds: List<String>,
        contributionsTransferable: Boolean,
        acknowledgedFailures: Set<String>
    ): String = withContext(Dispatchers.Default) {
        val handoff = input.handoff
        val combined = handoff.combined
        val userMessage = handoff.userMessage
        val chatId = userMessage.chatId
        val userId = userMessage.id
        val rootBudgetId = combined.rootBudgetId
        val leadPlatform = prepared.profile
        val selectedUids = handoff.acceptedUids
        val acceptedUids = handoff.acceptedUids
        val profiles = handoff.profiles
        val attributedSources = input.sources
        val evidenceLedger = input.evidence
        val turnContext = input.turnContext
        val historicalUsers = input.history
        val historicalReplies = input.replies
        val editorialContext = prepared.execution
        val answerContract = input.contract
        val targetRevisionId = input.revisionId
        val deliveryProtocol = input.protocol
        val accepted = handoff.accepted
        val taskRef = handoff.taskRef
        val writerContext = prepared.context
        val prompt = prepared.prompt
        val lineage = dev.chungjungsoo.gptmobile.data.agent.ContributionLineage.freeze(selectedUids, attributedSources)
        val inventory = dev.chungjungsoo.gptmobile.data.agent.CombinedClaimInventory.freeze(attributedSources)
        dev.chungjungsoo.gptmobile.data.agent.CombinedInputSnapshot(
            version = 6,
            dispatchIdentity = if (combined.requested.singlePass) combinedDigest("$chatId:$userId:$rootBudgetId:${leadPlatform.uid}:${leadPlatform.model}:" + attributedSources.sortedBy { it.platformUid }.joinToString("|") { it.platformUid + ":" + combinedDigest(it.content) }) else "",
            deliveryProtocol = deliveryProtocol,
            evidence = evidenceLedger,
            turnContext = turnContext,
            userMessage = userMessage,
            history = historicalUsers,
            replies = historicalReplies,
            sources = attributedSources,
            prompt = prompt,
            profileUid = leadPlatform.uid,
            model = leadPlatform.model,
            temperature = leadPlatform.temperature,
            systemPrompt = leadPlatform.systemPrompt.orEmpty(),
            configKey = dev.chungjungsoo.gptmobile.data.benchmark.benchmarkConfigKey(leadPlatform),
            lineage = lineage,
            claimInventory = inventory,
            combined = editorialContext,
            answerContract = answerContract,
            revisionId = targetRevisionId,
            acceptedTools = accepted.tools,
            snapshotId = UUID.randomUUID().toString(),
            selectedHistoryRevisionIds = historicalReplies.flatten().mapNotNull { it.effectiveRunId() }.distinct(),
            acceptedTask = taskRef,
            undeliveredHistoryTurnIds = historicalUsers.zip(historicalReplies).filter { (_, replies) -> replies.hasCombinedHistory() && replies.canonicalCombinedAssistant() == null }.map { it.first.id },
            writerAuthorityRevisions = profiles.filter { it.uid in acceptedUids && it.enabled }.associate { it.uid to dev.chungjungsoo.gptmobile.data.context.ConfiguredDispatchAuthority.profileRevision(it) },
            transferableEvidenceIds = transferableEvidenceIds,
            contributionsTransferable = contributionsTransferable,
            writerRequestPlan = prepared.plan,
            acknowledgedFailureAttempts = acknowledgedFailures,
            writerContext = writerContext,
            localAssemblyReason = prepared.localAssemblyReason,
            collectionQuorum = handoff.quorum
        ).seal().encode()
    }

    private suspend fun persistFrozenHandoff(
        handoff: SynthesisHandoff,
        synthesisRunId: String,
        synthesisSnapshot: String,
        attributedSources: List<CombinedModelResponse>,
        historicalUsers: List<MessageV2>,
        historicalReplies: List<List<MessageV2>>,
        editorialContext: CombinedExecutionContext,
        deliveryProtocol: String
    ): AgentRunRequest? {
        val userMessage = handoff.userMessage
        val leadPlatform = handoff.leadPlatform
        val leadMessage = handoff.responses.singleOrNull { it.platformType == leadPlatform.uid }
        val evidenceAnchor = leadMessage ?: handoff.responses.firstOrNull() ?: return null
        val rootBudgetId = handoff.combined.rootBudgetId
        val run = AgentRunDraft(
            runId = synthesisRunId,
            profileUid = leadPlatform.uid,
            providerSnapshot = leadPlatform.compatibleType.name,
            modelSnapshot = leadPlatform.model,
            synthesisKey = dev.chungjungsoo.gptmobile.data.research.researchHash(synthesisSnapshot),
            synthesisSnapshot = synthesisSnapshot,
            createdAt = System.currentTimeMillis() / 1000
        )

        if (chatRepository.isCombinedTurnCancelled(rootBudgetId)) return null
        // The persistence DAO owns creation of the final-message slot. Always pass
        // an existing response row as the anchor; if the primary has no row, the DAO
        // creates a separate primary-owned slot without overwriting the anchor reply.
        val assistantSlot = (leadMessage ?: evidenceAnchor).copy(combinedSources = attributedSources)
        val persisted = chatRepository.persistAgentRetry(
            PersistAgentRetryRequest(
                userMessage = userMessage,
                assistantMessage = assistantSlot,
                run = run,
                freezeCombinedSources = attributedSources.isNotEmpty()
            )
        )
        val frozen = LenientJson.decodeFromString<CombinedInputSnapshot>(synthesisSnapshot)
        // The durable run now owns this answer slot. No automatic retry may
        // replace it, even if UI publication or provider dispatch subsequently fails.
        dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record(
            "CombinedSynthesis",
            "SYNTHESIS_RUN_PERSISTED · runId=$synthesisRunId · leadProfileUid=${leadPlatform.uid} · sourceCount=${attributedSources.size} · evidenceRecords=${frozen.evidence.records.size}"
        )

        if (!handoff.writerAvailable || frozen.localAssemblyReason != null) {
            chatRepository.publishCombinedEvidenceFallback(persisted.run.runId)
            return null
        }
        return dispatchFrozenHandoff(handoff, persisted, frozen, historicalUsers, historicalReplies, editorialContext, deliveryProtocol)
    }

    private fun dispatchFrozenHandoff(
        handoff: SynthesisHandoff,
        persisted: dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentRetryResult,
        frozen: CombinedInputSnapshot,
        historicalUsers: List<MessageV2>,
        historicalReplies: List<List<MessageV2>>,
        editorialContext: CombinedExecutionContext,
        deliveryProtocol: String
    ): AgentRunRequest {
        val leadPlatform = handoff.leadPlatform
        val userMessage = handoff.userMessage
        val combined = handoff.combined
        val accepted = handoff.accepted
        return AgentRunRequest(
            runId = persisted.run.runId,
            chatId = persisted.assistantMessage.chatId,
            assistantMessage = persisted.assistantMessage,
            platform = leadPlatform.copy(
                systemPrompt = combinedWriterSystemPrompt(leadPlatform.systemPrompt, deliveryProtocol, userMessage.content, combined.requested.appendContinuations, accepted.tools.voiceResponsePolicy, accepted.tools.reviewedResearchPlan?.format),
                disableAllTools = true,
                disableLocalTools = true
            ),
            userMessages = historicalUsers + userMessage,
            assistantMessages = historicalReplies + listOf(emptyList()),
            chatToolConfig = accepted.tools.copy(
                allToolsDisabled = true,
                delegation = dev.chungjungsoo.gptmobile.data.model.ConversationDelegationSettings(enabled = false),
                combined = editorialContext
            ),
            stage = frozen.bindAcceptedStage()
        )
    }

    /** Called only by the durable wait coordinator after claiming the known-rejected cursor. */
    suspend fun prepareAppendResume(chatId: Int, priorRunId: String, decision: dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision): AgentRunRequest? {
        if (!dev.chungjungsoo.gptmobile.BuildConfig.COMBINED_APPEND_CONTINUATIONS || !decision.knownNotAccepted || decision.retryAt > System.currentTimeMillis()) return null
        val prior = chatRepository.observeAgentRuns(chatId).first().singleOrNull { it.runId == priorRunId && it.status == "WAITING_PROVIDER_LIMIT" } ?: return null
        if (prior.profileUid != decision.profileUid || prior.modelSnapshot != decision.model) return null
        val profile = settingRepository.fetchPlatformV2s().singleOrNull { it.uid == prior.profileUid && it.enabled } ?: return null
        val resumed = chatRepository.prepareCombinedAppendResume(priorRunId, profile, decision) ?: return null
        val context = resumed.combined ?: return null
        if (!context.requested.appendContinuations || chatRepository.isCombinedTurnCancelled(context.rootBudgetId)) return null
        val messages = chatRepository.fetchMessagesV2(chatId)
        val owner = messages.singleOrNull { it.id == prior.assistantMessageId && it.currentRunId == priorRunId && it.ownershipFence == prior.ownershipFence } ?: return null
        val user = messages.singleOrNull { it.id == prior.userMessageId && it == resumed.userMessage } ?: return null
        val raw = resumed.encode()
        val persisted = chatRepository.persistAgentRetry(
            PersistAgentRetryRequest(
                user,
                owner,
                AgentRunDraft(COMBINED_RUN_PREFIX + UUID.randomUUID().toString(), profile.uid, prior.providerSnapshot, resumed.model, synthesisKey = dev.chungjungsoo.gptmobile.data.research.researchHash(raw), synthesisSnapshot = raw),
                resumeCombinedFrom = priorRunId,
                automaticAppendDecision = decision
            )
        )
        return AgentRunRequest(
            persisted.run.runId,
            chatId,
            persisted.assistantMessage,
            profile.copy(model = resumed.model, temperature = resumed.temperature, systemPrompt = combinedWriterSystemPrompt(resumed.systemPrompt, resumed.deliveryProtocol, resumed.userMessage.content, (resumed.writerRequestPlan?.version ?: 1) >= 2 && context.requested.appendContinuations, resumed.acceptedTools?.voiceResponsePolicy, resumed.acceptedTools?.reviewedResearchPlan?.format), disableAllTools = true, disableLocalTools = true),
            resumed.history + resumed.userMessage,
            resumed.replies + listOf(emptyList()),
            requireNotNull(resumed.acceptedTools).copy(allToolsDisabled = true, delegation = dev.chungjungsoo.gptmobile.data.model.ConversationDelegationSettings(enabled = false), combined = context),
            resumed.bindAcceptedStage()
        )
    }

    suspend fun prepareFallback(chatId: Int, failedRunId: String, userRequested: Boolean = false): AgentRunRequest? {
        val runs = chatRepository.observeAgentRuns(chatId).first()
        val prior = runs.singleOrNull { it.runId == failedRunId } ?: return null
        val raw = prior.synthesisSnapshot ?: return null
        if (dev.chungjungsoo.gptmobile.data.research.researchHash(raw) != prior.synthesisKey) return null
        val original = runCatching { LenientJson.decodeFromString<CombinedInputSnapshot>(raw) }.getOrNull() ?: return null
        val policy = original.combined ?: return null
        if (!userRequested && chatRepository.isCombinedTurnCancelled(policy.rootBudgetId)) return null
        if (prior.terminalError?.contains("QUEUE_JOB_PENDING") == true) return null
        // Permit bounded automatic writer rotation for a single-pass run only when the
        // persisted failure below explicitly authorizes it. Cancellation, ambiguous remote
        // jobs, and unclassified failures remain non-retryable; saved contributions stay frozen.
        if (!policy.requested.singlePass && !chatRepository.canRetryCombined(policy.rootBudgetId)) return null
        val messages = chatRepository.fetchMessagesV2(chatId)
        val owner = messages.singleOrNull { it.id == prior.assistantMessageId && it.currentRunId == prior.runId && it.ownershipFence == prior.ownershipFence } ?: return null
        val failure = owner.timeline.lastOrNull { it.combinedFailure != null }?.combinedFailure
        if (userRequested && policy.requested.singlePass) {
            if (prior.status !in dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus.terminal) return null
        } else if (
            prior.status !in setOf("FAILED", "INTERRUPTED") ||
            !(
                failure?.rotateWriter ?: (
                    CombinedRecoveryFailure.fromCode(prior.terminalError?.substringBefore(':')).rotateWriter ||
                        permitsCombinedWriterFallback(prior.status, prior.terminalError)
                    )
                )
        ) {
            return null
        }
        val user = messages.singleOrNull { it.id == prior.userMessageId && it.platformType == null } ?: return null
        if (user != original.userMessage) return null
        val attempted = runs.filter { it.userMessageId == prior.userMessageId && it.synthesisKey != null }.mapTo(hashSetOf()) { it.profileUid }
        val profiles = settingRepository.fetchPlatformV2s()
        val features = if (policy.requested.singlePass) settingRepository.getFeatureSettings() else null
        val outputSettings = features?.tokenBudget?.normalized()
        val candidates = profiles.filter { it.uid in policy.requested.participantUids && it.uid !in attempted && it.enabled }.map { it.copy(model = policy.requested.requestedModels[it.uid] ?: it.model) }
        val unavailableWriters = chatRepository.unavailableCombinedWriters(candidates)
        val next = CombinedWriterElection.order(candidates, policy.requested, policy.requested.preferredOwnerUid, unavailableWriters, dev.chungjungsoo.gptmobile.data.context.ContextBudgetService.estimate(original.prompt), features?.spendBudget)
            .filter { outputSettings == null || CombinedWriterElection.isReady(it, policy.requested, outputSettings) }.firstNotNullOfOrNull { ranked ->
                val writer = profiles.single { it.uid == ranked.uid }
                runCatching { writer to CombinedSuccessorSnapshot.prepare(original, failedRunId, writer, outputSettings?.outputTokens, listOfNotNull(outputSettings?.contextTokens, outputSettings?.profileContextCeilings?.get(writer.uid)).minOrNull()) }.getOrNull()
            } ?: return null
        val (writer, successor) = next
        val nextRaw = successor.encode()
        if (!policy.requested.singlePass && !chatRepository.canRetryCombined(policy.rootBudgetId)) return null
        if (!userRequested && chatRepository.isCombinedTurnCancelled(policy.rootBudgetId)) return null
        if (policy.requested.singlePass && policy.requested.acceptedResearch != null) {
            val root = original.acceptedTask?.rootWorkId ?: "${user.chatId}:${user.id}"
            researchSessionStore.execution(root, policy.persistBudget)?.takeIf { it.attempt.state.terminal }?.let {
                if (!userRequested && chatRepository.isCombinedTurnCancelled(policy.rootBudgetId)) return null
                researchSessionStore.resumeExecution(root, successor.snapshotId, policy.persistBudget)
            }
        }
        if (!userRequested && chatRepository.isCombinedTurnCancelled(policy.rootBudgetId)) return null
        val persisted = chatRepository.persistAgentRetry(
            PersistAgentRetryRequest(
                user,
                owner,
                AgentRunDraft(COMBINED_RUN_PREFIX + UUID.randomUUID().toString(), writer.uid, writer.compatibleType.name, successor.model, synthesisKey = dev.chungjungsoo.gptmobile.data.research.researchHash(nextRaw), synthesisSnapshot = nextRaw),
                successorOfRunId = failedRunId
            )
        )
        return AgentRunRequest(
            persisted.run.runId,
            chatId,
            persisted.assistantMessage,
            writer.copy(model = successor.model, temperature = successor.temperature, systemPrompt = combinedWriterSystemPrompt(successor.systemPrompt, successor.deliveryProtocol, successor.userMessage.content, (successor.writerRequestPlan?.version ?: 1) >= 2 && successor.combined?.requested?.appendContinuations == true, successor.acceptedTools?.voiceResponsePolicy, successor.acceptedTools?.reviewedResearchPlan?.format), disableAllTools = true, disableLocalTools = true),
            successor.history + successor.userMessage,
            successor.replies + listOf(emptyList()),
            requireNotNull(successor.acceptedTools).copy(allToolsDisabled = true, delegation = dev.chungjungsoo.gptmobile.data.model.ConversationDelegationSettings(enabled = false), combined = successor.combined),
            successor.bindAcceptedStage()
        )
    }

    private companion object {
        const val COMBINED_RUN_PREFIX = "combined-synthesis:"
    }
}
