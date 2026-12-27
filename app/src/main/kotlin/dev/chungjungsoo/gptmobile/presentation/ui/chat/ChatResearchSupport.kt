package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.accounting.InvocationLedger
import dev.chungjungsoo.gptmobile.data.accounting.ModelInvocation
import dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileMode
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileSelection
import dev.chungjungsoo.gptmobile.data.model.isPrivateDestination
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.research.ResearchExecutionRecord
import dev.chungjungsoo.gptmobile.data.research.ResearchProfileStatistics
import dev.chungjungsoo.gptmobile.data.research.ResearchRuntimeFactory
import dev.chungjungsoo.gptmobile.data.research.ResearchSession
import dev.chungjungsoo.gptmobile.data.research.ResearchSessionStore
import dev.chungjungsoo.gptmobile.data.research.feature.ExaminationCheckpoint
import dev.chungjungsoo.gptmobile.data.research.feature.ResearchDatabase
import dev.chungjungsoo.gptmobile.data.research.researchProfileStatistics
import dev.chungjungsoo.gptmobile.data.retrieval.RetrievalProfileResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

/** Correlate a single room's research records off the UI thread. The view model owns collection. */
internal fun observeChatResearchStatistics(
    researchSessions: Flow<Map<String, ResearchSession>>,
    researchExecutionState: Flow<Map<String, ResearchExecutionRecord>>,
    conversationUsage: Flow<List<ModelInvocation>>,
    researchDatabase: ResearchDatabase?,
    chatId: Flow<Int>,
    invocationLedger: InvocationLedger?,
    researchSessionStore: ResearchSessionStore?
): Flow<Map<String, List<ResearchProfileStatistics>>> = combine(
    researchSessions,
    researchExecutionState,
    conversationUsage,
    researchDatabase?.research()?.jobs()?.distinctUntilChanged() ?: flowOf(emptyList()),
    chatId
) { sessions, executions, requests, jobs, currentChatId ->
    val selectedJobs = jobs.filter { it.chatId == currentChatId }
    val byRoot = sessions.values.filter { it.chatId == currentChatId }.groupBy { it.turnId }
    val linkedIds = byRoot.values.flatten().flatMap { row -> row.snapshot.modelEvents.flatMap { event -> listOfNotNull(event.invocationId) + event.metrics?.invocationIds.orEmpty() } }.toSet() +
        selectedJobs.flatMap { job -> runCatching { Json.decodeFromString<ExaminationCheckpoint>(job.checkpointJson).invocationIds }.getOrDefault(emptyList()) }
    val correlatedRequests = requests + invocationLedger?.linkedStatistics(linkedIds - requests.map { it.id }.toSet()).orEmpty()
    val acceptedRoots = executions.values.filter { it.accepted.chatId == currentChatId }.associateBy { it.accepted.rootWorkId }
    (byRoot.keys + acceptedRoots.keys).associateWith { root ->
        val rows = byRoot[root].orEmpty()
        val accepted = acceptedRoots[root]?.accepted ?: researchSessionStore?.acceptedTask(root)
        val participants = accepted?.participantUids?.toSet() ?: requests.filter { it.turnKey == root }.mapNotNull { it.profileUid }.toSet()
        researchProfileStatistics(root, participants, rows, correlatedRequests, selectedJobs)
    }
}.flowOn(Dispatchers.Default).distinctUntilChanged()

/** A capability probe cannot change the destination or authorize the subsequent request. */
internal suspend fun verifyChatResearchGateway(
    route: RetrievalProfileSelection,
    active: String,
    settingRepository: SettingRepository,
    factory: ResearchRuntimeFactory,
    current: () -> Boolean
): Boolean {
    return try {
        val verified = withTimeoutOrNull(6_000L) {
            val profiles = settingRepository.fetchPlatformV2s()
            val gateways = linkedSetOf<String>()
            val candidates = profiles.filter { profile ->
                profile.enabled &&
                    profile.compatibleType == ClientType.LLAMA &&
                    profile.isPrivateDestination() &&
                    GatewayChatProfilePolicy.configured(profile) &&
                    when (route.mode) {
                        RetrievalProfileMode.GATEWAY -> true
                        RetrievalProfileMode.SAVED_PROFILE -> profile.uid == route.profileUid
                        RetrievalProfileMode.ACTIVE_CHAT -> profile.uid == active
                        RetrievalProfileMode.DEVICE_LOCAL -> false
                    }
            }.sortedByDescending { it.uid == active }
            for (candidate in candidates) {
                if (!current()) return@withTimeoutOrNull false
                if (factory.verifyGateway(candidate)) {
                    gateways += candidate.uid
                    if (candidate.uid == active || gateways.size > 1) break
                }
            }
            val resolved = RetrievalProfileResolver.resolve(route, active, profiles, gateways)
            resolved.profile?.uid?.let { it in gateways } == true
        }
        verified == true && current()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }
}
