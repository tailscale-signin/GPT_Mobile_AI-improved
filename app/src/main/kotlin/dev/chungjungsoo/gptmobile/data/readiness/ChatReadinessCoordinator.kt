package dev.chungjungsoo.gptmobile.data.readiness

import android.content.Context
import android.net.ConnectivityManager
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.agent.tool.AgentToolResolver
import dev.chungjungsoo.gptmobile.data.agent.tool.McpClientManager
import dev.chungjungsoo.gptmobile.data.assist.AssistPreparation
import dev.chungjungsoo.gptmobile.data.assist.LocalAssistPreparation
import dev.chungjungsoo.gptmobile.data.assist.allowsProcessing
import dev.chungjungsoo.gptmobile.data.assist.resolveAssistPolicy
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.localruntime.InferenceAdmission
import dev.chungjungsoo.gptmobile.data.localruntime.LocalRuntime
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext
import dev.chungjungsoo.gptmobile.data.repository.OpenRouterModelRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.presentation.AppForegroundTracker
import dev.chungjungsoo.gptmobile.presentation.StartupRecoveryGate
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** Lifecycle owner calls leaves only; never constructs ChatRepository or AgentRunCoordinator. */
@Singleton
class ChatReadinessCoordinator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingRepository,
    private val tools: AgentToolResolver,
    private val mcp: McpClientManager,
    private val models: OpenRouterModelRepository,
    private val helper: LocalAssistPreparation,
    private val runtime: LocalRuntime,
    private val memory: MemoryPreviewCoordinator,
    private val scheduler: ReadinessScheduler,
    private val transport: ProviderTransportWarmer,
    @dev.chungjungsoo.gptmobile.di.ReadinessScope private val scope: CoroutineScope
) {
    private val hardwareAllowed = MutableStateFlow(false)
    private val started = AtomicBoolean()
    private val uiReady = ReadinessHints.uiReady
    private data class Selection(val profiles: List<String>, val networkEpoch: Long, val focused: Boolean, val chat: SelectedModels?)
    private val selected = combine(ReadinessHints.profiles, ReadinessHints.networkEpoch, ReadinessHints.composerEngaged, ReadinessHints.selectedModels) { profiles, epoch, focused, chat ->
        Selection(profiles, epoch, focused, chat)
    }
    fun usableUi() {
        ReadinessHints.usableUi()
    }
    fun hintProfiles(ids: List<String>) {
        ReadinessHints.selectProfiles(ids)
    }
    fun trim(trimSignal: Int? = null) {
        scheduler.cancelSpeculation()
        if (trimSignal == null || dev.chungjungsoo.gptmobile.data.memory.MemoryTrimPolicy.readinessEvictionReason(trimSignal) != null) {
            mcp.clearReadinessCache(cancelProducers = false, trimSignal = trimSignal)
        }
        memory.clear()
    }
    fun clear() {
        ReadinessInvalidation.advance()
        trim()
    }
    private fun idle(): Boolean = AppForegroundTracker.visibility.value && uiReady.value && ReadinessWorkloadSignals.active.value == 0 && !InferenceAdmission.isExclusiveBusy && runtime.getHardwareState().allowsOptionalWork
    internal fun networkAllowed(metered: Boolean): Boolean = metered || (context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.isActiveNetworkMetered == false

    /** Called from the visible voice room's coroutine; leaving or switching profile cancels this work. */
    internal suspend fun prepareVoiceProfile(
        profile: PlatformV2,
        readiness: ReadinessSettings,
        privacy: ConversationPrivacyContext
    ): Unit = withContext(Dispatchers.IO + privacy) {
        if (!readiness.enabled || !profile.enabled || privacy.chatId == null || ReadinessWorkloadSignals.active.value != 0 || InferenceAdmission.isExclusiveBusy) return@withContext
        try {
            val hardware = runtime.getHardwareState()
            if (!hardware.allowsOptionalWork) return@withContext
            when (profile.compatibleType) {
                ClientType.LITERT_LM -> if (readiness.prepareSelectedLocalModel) helper.preparePrimary(profile)
                // The room's GatewayModelSelectionController owns exact-model reconciliation for llama.cpp.
                ClientType.LLAMA -> Unit
                else -> if (!privacy.enabled && networkAllowed(readiness.warmMeteredNetworks)) {
                    transport.warm(profile.apiUrl, ReadinessHints.networkEpoch.value, ReadinessInvalidation.epoch)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Optional preparation cannot reject the user's actual turn.
        }
    }

    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launchReadinessObserver("hardware", onFailure = { hardwareAllowed.value = false }) {
            AppForegroundTracker.visibility.collectLatest { visible ->
                if (!visible) {
                    hardwareAllowed.value = false
                    return@collectLatest
                }
                while (kotlinx.coroutines.currentCoroutineContext().isActive) {
                    val hardware = runtime.getHardwareState()
                    hardwareAllowed.value = hardware.allowsOptionalWork
                    delay(1_000)
                }
            }
        }
        scope.launchReadinessObserver("profile-inventory") {
            StartupRecoveryGate.await()
            combine(settings.observeFeatureSettings(), settings.observePlatformV2s(), ReadinessInvalidation.changes, AppForegroundTracker.visibility) { features, _, _, visible ->
                visible && features.readiness.enabled
            }.collectLatest { enabled ->
                if (!enabled) return@collectLatest
                while (kotlinx.coroutines.currentCoroutineContext().isActive) {
                    val policy = settings.getFeatureSettings().readiness
                    val eligible = { idle() && networkAllowed(policy.warmMeteredNetworks) && !dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active() }
                    if (eligible()) {
                        tools.initializeGitHubInventories(eligible)
                        delay(15 * 60_000L)
                    } else {
                        delay(5_000L)
                    }
                }
            }
        }
        scope.launchReadinessObserver("configuration") {
            StartupRecoveryGate.await()
            combine(settings.observeFeatureSettings(), settings.observePlatformV2s(), selected) { features, profiles, hints -> Triple(features, profiles, hints) }
                .combine(combine(AppForegroundTracker.visibility, uiReady, ReadinessWorkloadSignals.active, InferenceAdmission.availability, ReadinessInvalidation.changes) { visible, ready, active, _, epoch -> Triple(visible && ready && active == 0, epoch, active) }.combine(hardwareAllowed) { available, hardware -> available.copy(first = available.first && hardware) }) { state, availability -> state to availability }
                .collectLatest { (state, availability) ->
                    scheduler.cancelSpeculation()
                    memory.clear()
                    val (features, profiles, selection) = state
                    val (hints, networkEpoch, composerEngaged, chat) = selection
                    if (!availability.first || chat?.byProfile?.isEmpty() == true) return@collectLatest
                    val stillSelected = {
                        idle() && ReadinessHints.selectedModels.value == chat && ReadinessInvalidation.epoch == availability.second
                    }
                    val networkEligible = {
                        stillSelected() &&
                            networkEpoch == ReadinessHints.networkEpoch.value &&
                            networkAllowed(features.readiness.warmMeteredNetworks) &&
                            !dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active()
                    }
                    val effective = features.resolveAssistPolicy()
                    val requested = features.localAssistPolicy
                    // Explicit preload is separate from per-task cold loading. Never auto-select/download weights.
                    val target = profiles.firstOrNull { it.uid == requested.profileUid && effective.effective.allowsProcessing(it) }
                    if (chat == null && !composerEngaged && effective.enabled && requested.preloadInForeground && requested.preparation == AssistPreparation.PREPARE_AUTOMATICALLY && target != null) {
                        scheduler.requestFor("helper:${target.uid}", ::idle, ReadinessResource.LOCAL) {
                            if (!helper.eligible(target, effective.effective.copy(preparation = requested.preparation))) {
                                helper.recoveryRetryAtMillis?.let { until ->
                                    delay((until - android.os.SystemClock.elapsedRealtime()).coerceIn(1, 30_000))
                                    if (idle()) helper.eligible(target, effective.effective.copy(preparation = requested.preparation))
                                }
                            }
                        }
                    }
                    if (!features.readiness.enabled) return@collectLatest
                    if (!composerEngaged) delay(if (chat == null) 500 else 180)
                    if (!stillSelected()) return@collectLatest
                    val count = when {
                        features.readiness.strategy == PreparationStrategy.MINIMAL_RESOURCES -> 1
                        composerEngaged -> 4
                        else -> 2
                    }
                    val ids = chat?.byProfile?.keys?.toList() ?: (hints + features.lastChatProfileUids).distinct()
                    val targets = ids.mapNotNull { uid ->
                        val profile = profiles.singleOrNull { it.uid == uid && it.enabled } ?: return@mapNotNull null
                        val selected = chat?.byProfile?.get(uid)?.let { profile.copy(model = it) } ?: profile
                        selected.takeUnless { dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy.explicitlyExclusive(it, features.gatewayExclusiveConnections) }
                    }.take(count)
                    val predict = chat != null && features.readiness.strategy == PreparationStrategy.BALANCED
                    if (chat != null && (composerEngaged || predict) && features.readiness.prepareSelectedLocalModel) {
                        targets.firstOrNull { it.compatibleType == ClientType.LITERT_LM }?.let { primary ->
                            scheduler.requestFor("primary:${primary.uid}", stillSelected, ReadinessResource.LOCAL) { helper.preparePrimary(primary) }
                        }
                    }
                    scheduler.requestFor("memory-metadata", stillSelected, ReadinessResource.LOCAL) { memory.warmMetadata() }
                    targets.forEach { profile ->
                        scheduler.requestFor("tool-index:${profile.uid}", stillSelected, ReadinessResource.LOCAL) { tools.warmLocalCatalogues(profile.uid) }
                    }
                    if (networkEligible()) {
                        // Only the selected service can warm an inference socket. Gateway lifecycle owns local servers.
                        if (chat != null && (composerEngaged || predict)) {
                            targets.filter { configuredInferenceRoute(it.compatibleType, it.apiUrl) == ConfiguredInferenceRoute.CLOUD }.forEach { profile ->
                                scheduler.request("provider:${profile.uid}", networkEligible) {
                                    transport.warm(profile.apiUrl, networkEpoch, availability.second)
                                }
                            }
                        }
                        targets.forEach { profile ->
                            if (features.remoteMcpConnections) scheduler.request("mcp:${profile.uid}", networkEligible) { tools.warmSelectedCatalogues(profile.uid, if (features.readiness.strategy == PreparationStrategy.MINIMAL_RESOURCES) 1 else 4) }
                            if (profile.compatibleType == ClientType.OPENROUTER && dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterCatalogLimits.officialEndpoint(profile.apiUrl)) {
                                scheduler.request("public-models:${profile.uid}", networkEligible) {
                                    models.prepareRequestLimits(profile.compatibleType.name, profile.apiUrl, profile.model, profile.openRouterRouting, allowRefresh = features.providerModelDiscovery)
                                }
                            }
                        }
                    }
                }
        }
        scope.launchReadinessObserver("invalidation") {
            ReadinessInvalidation.changes.collectLatest {
                memory.clear()
            }
        }
        scope.launchReadinessObserver("catalogue-invalidation") {
            ReadinessInvalidation.catalogueChanges.collectLatest {
                mcp.clearReadinessCache()
            }
        }
    }
}
