package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.queue.GatewayQueuedSelection
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Application-owned warmup for saved Gateway chats. The chat can close while a
 * load is in flight. The preparation repository retains the operation identity
 * and serializes loads for the same profile.
 */
@Singleton
class GatewayModelLifecycle internal constructor(
    private val settings: SettingRepository,
    private val preparation: GatewayModelPreparationRepository,
    private val scope: CoroutineScope
) {
    @Inject constructor(settings: SettingRepository, preparation: GatewayModelPreparationRepository) :
        this(settings, preparation, CoroutineScope(SupervisorJob() + Dispatchers.IO))
    private val jobs = mutableMapOf<Int, Pair<GatewayQueuedSelection, Job>>()

    fun warm(chatId: Int, selection: GatewayQueuedSelection) {
        if (chatId <= 0 || selection.providerType != ClientType.LLAMA.name) return
        synchronized(jobs) {
            val previous = jobs[chatId]
            if (previous?.first == selection && previous.second.isActive) return
            previous?.second?.cancel()
            val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                var backoff = 2_000L
                try {
                    while (true) {
                        try {
                            val features = settings.getFeatureSettings()
                            if (features.conversationGateway[chatId] != selection) return@launch
                            val profile = settings.fetchPlatformV2s().singleOrNull { it.uid == selection.profileUid } ?: return@launch
                            if (selection.validate(profile) != null) return@launch
                            val selected = profile.copy(model = selection.model)
                            val mode = ProfileReasoningPolicy.forRequest(
                                selected.reasoning,
                                features.profileReasoningPreferences[selected.uid],
                                features.llamaReasoningModes[selected.uid],
                                features.conversationReasoning[chatId]
                            )
                            suspend fun validate() {
                                check(settings.getFeatureSettings().conversationGateway[chatId] == selection)
                                val current = settings.fetchPlatformV2s().singleOrNull { it.uid == selection.profileUid }
                                check(current != null && selection.validate(current) == null)
                            }
                            val result = preparation.prepareSelectedWhile(selected, mode, forceRefresh = false, validateSelection = ::validate)
                            if (result?.phase == GatewayModelPreparationPhase.READY ||
                                result?.retryRequiresUserAction == true ||
                                result?.failureCode in PERMANENT_FAILURES ||
                                result?.observation?.safeReasonCode in PERMANENT_FAILURES
                            ) {
                                return@launch
                            }
                        } catch (_: java.io.IOException) {
                            // A transient settings read may recover without reopening the chat.
                        }
                        delay(backoff)
                        backoff = (backoff * 2).coerceAtMost(60_000L)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // A changed selection or unavailable local store cannot authorize a load.
                } finally {
                    val self = kotlin.coroutines.coroutineContext[Job]
                    synchronized(jobs) { if (jobs[chatId]?.second === self) jobs.remove(chatId) }
                }
            }
            jobs[chatId] = selection to job
            job.start()
        }
    }

    private companion object {
        val PERMANENT_FAILURES = setOf(
            "SELECTED_MODEL_NOT_AVAILABLE",
            "BACKEND_METADATA_DENIED",
            "BACKEND_CONFIGURATION_INVALID",
            "GATEWAY_REMOTE_SURFACE_NOT_ADMITTED",
            "EXECUTION_MODEL_IDENTITY_INVALID",
            "MODEL_PREPARATION_REJECTED"
        )
    }
}
