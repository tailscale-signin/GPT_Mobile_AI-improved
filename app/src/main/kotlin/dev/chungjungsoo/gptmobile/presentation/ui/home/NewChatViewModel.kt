package dev.chungjungsoo.gptmobile.presentation.ui.home

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chungjungsoo.gptmobile.data.context.GatewayModelPreparationRepository
import dev.chungjungsoo.gptmobile.data.context.GatewayModelSelectionController
import dev.chungjungsoo.gptmobile.data.context.ReasoningPolicy
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.NewChatType
import dev.chungjungsoo.gptmobile.data.model.ResearchContentScope
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.researchReadinessReason
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailabilityRepository
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayAvailabilityTargets
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeState
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyProfileEligibility
import dev.chungjungsoo.gptmobile.data.privacy.PrivacySettingsSaveState
import dev.chungjungsoo.gptmobile.data.privacy.PrivateWorkflowPolicy
import dev.chungjungsoo.gptmobile.data.repository.ChatRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Shared by both full-screen creation destinations; selecting models never generates text. */
@HiltViewModel
@OptIn(ExperimentalCoroutinesApi::class)
class NewChatViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
    private val settings: SettingRepository,
    private val chats: ChatRepository,
    private val availability: GatewayAvailabilityRepository,
    gatewayPreparation: GatewayModelPreparationRepository? = null,
    private val privacyMode: PrivacyModeStore? = null
) : ViewModel() {
    private val gatewayModelSelection = GatewayModelSelectionController(gatewayPreparation, viewModelScope)
    val gatewayModelPreparation = gatewayModelSelection.states
    val profiles = settings.observePlatformV2s()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val features = settings.observeFeatureSettings()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppFeatureSettings())
    val privacyState: StateFlow<PrivacyModeState> = privacyMode?.state ?: MutableStateFlow(PrivacyModeState())
    val privacyUpdates: StateFlow<PrivacySettingsSaveState> = privacyMode?.updates ?: MutableStateFlow(PrivacySettingsSaveState())

    // SavedStateHandle retains an explicit off choice even if the device default is on.
    val privacySelected = savedStateHandle.getStateFlow("new_chat_privacy_selected", privacyState.value.enabled)
    private val privacySelectionRevision = AtomicLong()
    val typeName = savedStateHandle.getStateFlow("new_chat_type", "")
    internal val gatewayAvailability = combine(profiles, features, typeName) { savedProfiles, settings, type ->
        gatewayAvailabilityTargets(savedProfiles, settings, type == NewChatType.GITHUB.name)
    }.distinctUntilChanged().flatMapLatest(availability::observe)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(stopTimeoutMillis = 0, replayExpirationMillis = 0), emptyMap())
    val selectedUids = savedStateHandle.getStateFlow("new_chat_uids", emptyList<String>())
    val primaryUid = savedStateHandle.getStateFlow("new_chat_primary", "")
    val firstMessage = savedStateHandle.getStateFlow("new_chat_first_message", "")
    fun editFirstMessage(value: String) {
        if (!_creating.value && value.length <= 8192) savedStateHandle["new_chat_first_message"] = value
    }

    private val _researchOptions = MutableStateFlow(
        savedStateHandle.get<String>("new_chat_research_options")?.let { saved ->
            runCatching { kotlinx.serialization.json.Json.decodeFromString<MultiSearchResearchSelection>(saved) }.getOrNull()
        } ?: MultiSearchResearchSelection(scope = ResearchContentScope.WEB_ONLY).withEffortPreset(
            dev.chungjungsoo.gptmobile.presentation.ui.chat.researchPresetForDepth(savedStateHandle.get<Int>("new_chat_research_depth") ?: 50)
        )
    )
    val researchOptions = _researchOptions.asStateFlow()
    private val _creating = MutableStateFlow(false)
    val creating = _creating.asStateFlow()
    private val _approvingResearch = MutableStateFlow(false)
    val approvingResearch = _approvingResearch.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    val type: NewChatType?
        get() = NewChatType.entries.firstOrNull { it.name == typeName.value }

    init {
        if (gatewayPreparation != null) {
            combine(settings.observePlatformV2s(), settings.observeFeatureSettings(), selectedUids) { available, features, selected ->
                val profiles = available.filter { it.uid in selected }
                profiles to profiles.associate { it.uid to ReasoningPolicy.preference(it.reasoning, features.llamaReasoningModes[it.uid]) }
            }.distinctUntilChanged().onEach { (profiles, modes) ->
                gatewayModelSelection.update(profiles, modes)
            }.launchIn(viewModelScope)
        }
    }

    fun recheckGatewayModel(uid: String) = gatewayModelSelection.recheck(uid)

    private val checked = MutableStateFlow<Map<PlatformV2, PrivacyProfileEligibility.Decision>>(emptyMap())
    val checkedProfiles = checked.asStateFlow()
    private val privacyCheckGeneration = AtomicLong()
    private val _privacyChecking = MutableStateFlow(false)
    val privacyChecking = _privacyChecking.asStateFlow()

    fun privacyDecision(profile: PlatformV2): PrivacyProfileEligibility.Decision =
        if (privacySelected.value) checked.value[profile] ?: PrivacyProfileEligibility.evaluate(profile, true) else PrivacyProfileEligibility.evaluate(profile, false)

    suspend fun checkPrivacyProfiles(items: List<PlatformV2>) {
        val store = privacyMode ?: return
        val generation = privacyCheckGeneration.incrementAndGet()
        val state = store.snapshot()
        if (!privacySelected.value) {
            checked.value = emptyMap()
            _privacyChecking.value = false
            return
        }
        val enabled = items.filter { it.enabled }
        val slots = Semaphore(4)
        checked.value = enabled.associateWith { profile ->
            val local = PrivacyProfileEligibility.evaluate(profile, true)
            if (local.eligible) {
                local
            } else {
                PrivacyProfileEligibility.Decision(
                    false,
                    "Checking this model’s route without sending conversation text.",
                    local.policyUrl,
                    PrivacyProfileEligibility.Status.CHECKING
                )
            }
        }
        _privacyChecking.value = enabled.isNotEmpty()
        try {
            coroutineScope {
                enabled.forEach { profile ->
                    launch {
                        val decision = try {
                            slots.withPermit { store.verifier.verify(profile).decision }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            PrivacyProfileEligibility.Decision(false, "Retention is unverified. Masking remains on.")
                        }
                        if (privacyCheckGeneration.get() != generation || store.snapshot() != state) return@launch
                        checked.update { it + (profile to decision) }
                    }
                }
            }
        } finally {
            if (privacyCheckGeneration.get() == generation) {
                checked.update { observations ->
                    observations.mapValues { (profile, decision) ->
                        if (decision.status == PrivacyProfileEligibility.Status.CHECKING) PrivacyProfileEligibility.evaluate(profile, true) else decision
                    }
                }
                _privacyChecking.value = false
            }
        }
    }

    fun setPrivacyMode(enabled: Boolean) {
        if (privacySelected.value == enabled) return
        privacySelectionRevision.incrementAndGet()
        privacyCheckGeneration.incrementAndGet()
        checked.value = emptyMap()
        _privacyChecking.value = false
        savedStateHandle["new_chat_privacy_selected"] = enabled
        clearError()
    }

    fun retryPrivacySave() = privacyMode?.retrySaving()

    fun chooseType(choice: NewChatType): Boolean {
        if (choice.requiredPluginId?.let { !features.value.isToolPluginEnabled(it) } == true) {
            _error.value = "Enable this mode's plugin before creating a chat."
            return false
        }
        if (privacySelected.value && !PrivateWorkflowPolicy.available(choice)) {
            _error.value = PrivateWorkflowPolicy.UNAVAILABLE + " Turn it off to continue."
            return false
        }
        savedStateHandle["new_chat_type"] = choice.name
        val enabled = profiles.value.filter {
            it.enabled
        }.map { it.uid }.toSet()
        val kept = selectedUids.value.filter { it in enabled }.let {
            if (choice in setOf(NewChatType.SINGLE, NewChatType.GITHUB)) it.take(1) else it
        }
        savedStateHandle["new_chat_uids"] = kept
        if (primaryUid.value !in kept) savedStateHandle["new_chat_primary"] = kept.firstOrNull().orEmpty()
        clearError()
        return true
    }

    fun toggleProfile(uid: String) {
        val profile = profiles.value.firstOrNull { it.uid == uid && it.enabled } ?: return
        val current = selectedUids.value
        if (uid !in current) {
            dev.chungjungsoo.gptmobile.data.network.FreeProviderPreflight.check(profile)?.let {
                _error.value = it.message
                return
            }
        }
        val next = if (type in setOf(NewChatType.SINGLE, NewChatType.GITHUB)) {
            if (current.singleOrNull() == uid) emptyList() else listOf(uid)
        } else if (uid in current) {
            current - uid
        } else {
            current + profile.uid
        }
        savedStateHandle["new_chat_uids"] = next
        if (primaryUid.value !in next) savedStateHandle["new_chat_primary"] = next.firstOrNull().orEmpty()
        clearError()
    }

    internal fun chooseSuggestedProfile(uid: String, research: Boolean, expectedProfile: PlatformV2? = null) {
        if (_creating.value) return
        val destination = if (research) NewChatType.RESEARCH else NewChatType.SINGLE
        val profile = profiles.value.firstOrNull { it.uid == uid && it.enabled } ?: return
        if (expectedProfile != null && profile != expectedProfile) {
            _error.value = "This profile changed. Review its current settings before choosing it."
            return
        }
        if (privacySelected.value && research) {
            _error.value = "Research uses external services. Choose a text profile for this private chat."
            return
        }
        gatewayAvailability.value[uid]?.let { route ->
            if (!route.isOnline && route.status != dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailabilityStatus.NOT_GATEWAY) {
                _error.value = "This suggested route is currently unavailable."
                return
            }
        }
        if (research) {
            researchReadinessReason(researchSelection(), features.value, uid, !profile.disableAllTools && !profile.disableRemoteTools)?.let {
                _error.value = it
                return
            }
        }
        dev.chungjungsoo.gptmobile.data.network.FreeProviderPreflight.check(profile)?.let {
            _error.value = it.message
            return
        }
        if (chooseType(destination)) {
            savedStateHandle["new_chat_uids"] = listOf(uid)
            savedStateHandle["new_chat_primary"] = uid
        }
    }

    fun setPrimary(uid: String) {
        if (uid in selectedUids.value) savedStateHandle["new_chat_primary"] = uid
    }

    fun updateResearchOptions(value: MultiSearchResearchSelection) {
        if (_creating.value || type != NewChatType.RESEARCH) return
        val clean = value.normalized().copy(continuation = null)
        _researchOptions.value = clean
        savedStateHandle["new_chat_research_options"] = kotlinx.serialization.json.Json.encodeToString(clean)
    }

    fun toggleFavorite(uid: String) {
        val profile = profiles.value.firstOrNull { it.uid == uid } ?: return
        viewModelScope.launch {
            try {
                settings.updatePlatformV2(profile.copy(isFavorite = !profile.isFavorite))
            } catch (_: Exception) {
                _error.value = "Could not update this profile's favorite status."
            }
        }
    }

    fun clearError() {
        _error.value = null
    }

    /** Report independent Research tool gates without silently granting permissions. */
    fun researchBlockers(): List<String> {
        if (type != NewChatType.RESEARCH) return emptyList()
        val selected = selectedUids.value.toSet()
        val selection = researchSelection()
        val current = features.value
        return profiles.value.filter { it.uid in selected }.mapNotNull { profile ->
            researchReadinessReason(
                selection,
                current,
                profile.uid,
                networkAllowed = !profile.disableAllTools && !profile.disableRemoteTools
            )?.let { profile.name + ": " + it }
        }
    }

    /** Explicit opt-in, not a permission elevation triggered by entering the picker. */
    fun grantResearchAccess(uid: String, papers: Boolean) {
        if (_approvingResearch.value || type != NewChatType.RESEARCH || uid !in selectedUids.value) return
        if (papers != (researchSelection().scope != ResearchContentScope.WEB_ONLY)) return
        _approvingResearch.value = true
        viewModelScope.launch {
            try {
                settings.mutateFeatureSettings { before ->
                    val updated = before.withToolPluginEnabled(ToolPluginId.DEEP_RESEARCH, true)
                        .withProfileToolPluginEnabled(uid, ToolPluginId.DEEP_RESEARCH, true)
                    val behavior = updated.profileBehavior[uid] ?: dev.chungjungsoo.gptmobile.data.model.ProfileBehaviorSettings()
                    val granted = behavior.copy(researchEnabledOverride = true, academicSourcesAllowed = if (papers) true else behavior.academicSourcesAllowed)
                    updated.copy(profileBehavior = updated.profileBehavior + (uid to granted))
                }
                clearError()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _error.value = "Could not save Deep Research permissions. Check Plugins & Tools."
            } finally {
                _approvingResearch.value = false
            }
        }
    }

    private fun researchSelection(): MultiSearchResearchSelection = researchOptions.value

    fun start(onCreated: (String) -> Unit) {
        if (_creating.value) return
        val finished = savedStateHandle.get<String>("new_chat_finished_route")
        if (!finished.isNullOrBlank()) {
            onCreated(finished)
            return
        }
        val choice = type ?: run {
            _error.value = "Choose a chat type."
            return
        }
        val selected = selectedUids.value.distinct()
        if (!choice.isCountValid(selected.size)) {
            _error.value = when (choice) {
                NewChatType.SINGLE, NewChatType.GITHUB -> "Select exactly one AI profile."
                NewChatType.RESEARCH -> "Select at least one AI profile."
                else -> "Select at least two AI profiles."
            }
            return
        }
        if (privacySelected.value && !PrivateWorkflowPolicy.available(choice)) {
            _error.value = PrivateWorkflowPolicy.UNAVAILABLE + " Turn it off to continue."
            return
        }
        _creating.value = true
        _error.value = null
        viewModelScope.launch {
            val created = mutableListOf<ChatRoomV2>()
            try {
                val creationPrivacy = privacyMode?.snapshot()
                val privacyLocked = privacySelected.value
                val selectionRevision = privacySelectionRevision.get()
                require(!privacyLocked || creationPrivacy != null) {
                    "Privacy protection is unavailable. This draft remains private."
                }
                // Opening a workspace or saving a draft does not dispatch provider or tool work.
                // Outbound operations retain their own live privacy and permission checks.
                val available = settings.fetchPlatformV2s().filter { it.enabled }
                require(selected.all { uid -> available.any { it.uid == uid } }) {
                    "A selected AI profile was disabled or deleted. Check your selection."
                }
                selected.forEach { uid ->
                    val profile = available.first { it.uid == uid }
                    val block = dev.chungjungsoo.gptmobile.data.network.FreeProviderPreflight.check(profile)
                    require(block == null) { block?.message.orEmpty() }
                    require(!settings.providerActivationRequired(profile)) { "Review ${profile.name}'s data policy in AI profile settings before starting." }
                }
                if (choice == NewChatType.RESEARCH) {
                    val liveSettings = settings.getFeatureSettings()
                    val selection = researchSelection()
                    selected.forEach { uid ->
                        val profile = available.first { it.uid == uid }
                        val reason = researchReadinessReason(
                            selection,
                            liveSettings,
                            uid,
                            !profile.disableAllTools && !profile.disableRemoteTools
                        )
                        require(reason == null) { profile.name + ": " + reason }
                    }
                }
                require(choice.requiredPluginId?.let { settings.getFeatureSettings().isToolPluginEnabled(it) } != false) {
                    "This chat mode's plugin was disabled. Enable it before continuing."
                }
                require(privacyMode?.snapshot() == creationPrivacy && privacySelectionRevision.get() == selectionRevision) {
                    "Privacy settings changed while checking. Recheck your profiles before starting."
                }
                val currentProfiles = settings.fetchPlatformV2s()
                require(selected.all { uid -> currentProfiles.firstOrNull { it.uid == uid && it.enabled } == available.first { it.uid == uid } }) {
                    "A selected AI profile changed while checking. Recheck your selection before starting."
                }
                require(privacyMode?.snapshot() == creationPrivacy && privacySelectionRevision.get() == selectionRevision) {
                    "Privacy settings changed while checking. Recheck your profiles before starting."
                }
                if (choice == NewChatType.GITHUB) {
                    val nextRoute = "github_chat/${android.net.Uri.encode(selected.single())}?privacyLocked=$privacyLocked"
                    savedStateHandle["new_chat_finished_route"] = nextRoute
                    onCreated(nextRoute)
                    return@launch
                }
                val mode = choice.executionMode(selected.size)
                val nextRoute = run {
                    val primary = primaryUid.value.takeIf { it in selected } ?: selected.first()
                    val title = when (choice) {
                        NewChatType.RESEARCH -> "Research Chat"
                        NewChatType.COMBINED -> "Combined Chat"
                        NewChatType.MULTI_CHAT -> "Multi-chat"
                        else -> "New Chat"
                    }
                    created += chats.createDraftChat(
                        selected,
                        mode,
                        title,
                        primary,
                        firstMessage.value.takeIf { it.isNotBlank() && choice in setOf(NewChatType.SINGLE, NewChatType.RESEARCH) },
                        privacyModeLocked = privacyLocked
                    )
                    require(!privacyLocked || created.single().privacyModeLocked) {
                        "The private lock could not be saved. Try again."
                    }
                    val chatId = created.single().id
                    settings.mutateFeatureSettings {
                        if (choice == NewChatType.RESEARCH) {
                            it.copy(
                                conversationResearch = it.conversationResearch + (chatId to researchSelection()),
                                researchChatIds = it.researchChatIds + chatId,
                                lastChatMode = mode,
                                lastChatProfileUids = selected
                            )
                        } else {
                            it.copy(lastChatMode = mode, lastChatProfileUids = selected)
                        }
                    }
                    "chat_room/$chatId?enabled=" + selected.joinToString(",") + "&mode=$mode"
                }
                savedStateHandle["new_chat_finished_route"] = nextRoute
                onCreated(nextRoute)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (created.isNotEmpty()) {
                    val ids = created.mapTo(mutableSetOf()) { it.id }
                    try {
                        settings.mutateFeatureSettings { current ->
                            current.copy(
                                multiChatWorkspaces = current.multiChatWorkspaces.filterKeys { it !in ids },
                                researchChatIds = current.researchChatIds - ids,
                                conversationResearch = current.conversationResearch.filterKeys { it !in ids }
                            )
                        }
                    } catch (_: Exception) {
                        // A failed settings rollback must not overwrite the creation error.
                    }
                    try {
                        chats.deleteChatsV2(created)
                    } catch (_: Exception) {
                        // Keep the original error visible. No model request has started.
                    }
                }
                _error.value = failure.message ?: "Could not create the conversation. Retry."
            } finally {
                _creating.value = false
            }
        }
    }
}
