package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chungjungsoo.gptmobile.data.context.GatewayModelPreparationRepository
import dev.chungjungsoo.gptmobile.data.context.ReasoningPolicy
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionType
import dev.chungjungsoo.gptmobile.data.github.GatewayAdmissionSetting
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringClient
import dev.chungjungsoo.gptmobile.data.github.GitHubApiOrigins
import dev.chungjungsoo.gptmobile.data.github.GitHubAutonomousEngineeringPolicy
import dev.chungjungsoo.gptmobile.data.github.forgetVerifiedGateway
import dev.chungjungsoo.gptmobile.data.github.rememberVerifiedGateway
import dev.chungjungsoo.gptmobile.data.github.selectVerifiedEngineeringGateway
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAddressAccountKey
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayConnectionSettingsChanged
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlPhase
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlRepository
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlSnapshot
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlState
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayDirectConnectionException
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPairingCodeRejected
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPairingLink
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPairingRequestRejected
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPluginRequest
import dev.chungjungsoo.gptmobile.data.network.gateway.NearbyGateway
import dev.chungjungsoo.gptmobile.data.network.gateway.PairedMarketplaceSync
import dev.chungjungsoo.gptmobile.data.network.gateway.canRememberGatewayOwner
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayAddressEndpoint
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayCodeOffer
import dev.chungjungsoo.gptmobile.data.network.gateway.privateGatewayAddress
import dev.chungjungsoo.gptmobile.data.network.gateway.probeGatewayDirect
import dev.chungjungsoo.gptmobile.data.repository.ProfileModelCatalog
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The offer is fixed before typing starts. Never rediscover or switch hosts on submit. */
internal class GatewayCodePrompt(val profile: PlatformV2, val previous: PlatformV2?, val offer: GatewayPairingLink)

@HiltViewModel
internal class GatewayControlViewModel @Inject constructor(
    private val settings: SettingRepository,
    private val repository: GatewayControlRepository,
    private val engineering: GatewayEngineeringClient,
    private val preparation: GatewayModelPreparationRepository,
    private val connections: ToolConnectionRepository,
    private val vault: SecretVault,
    private val marketplace: PairedMarketplaceSync? = null
) : ViewModel() {
    val profiles = settings.observePlatformV2s().map { list -> list.filter { GitHubAutonomousEngineeringPolicy.supportsSavedJobs(it) && dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy.supportsConnection(it) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val exclusiveConnections = settings.observeFeatureSettings().map { it.gatewayExclusiveConnections }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    val automatic = settings.observeFeatureSettings().map { it.gatewayAutomatic }
        .stateIn<Boolean?>(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun setAutomatic(enabled: Boolean) = launchAction {
        settings.mutateFeatureSettings { it.copy(gatewayAutomatic = enabled) }
        marketplace?.requestSync()
    }

    fun setExclusive(profile: PlatformV2, enabled: Boolean) {
        viewModelScope.launch {
            val key = dev.chungjungsoo.gptmobile.data.network.gateway.gatewayExclusiveConnectionKey(profile.uid, profile.apiUrl)
            try {
                settings.mutateFeatureSettings { current ->
                    current.copy(gatewayExclusiveConnections = if (enabled) current.gatewayExclusiveConnections + key else current.gatewayExclusiveConnections - key)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableError.value = "Could not save the Gateway execution setting."
            }
        }
    }

    val states = repository.states
    private val mutableBusy = MutableStateFlow(false)
    val busy = mutableBusy.asStateFlow()
    private val mutableError = MutableStateFlow<String?>(null)
    val error = mutableError.asStateFlow()
    private val mutablePrompt = MutableStateFlow<GatewayCodePrompt?>(null)
    val codePrompt = mutablePrompt.asStateFlow()

    // Never create or enable a profile while Windows is still reviewing the request.
    // The signed ticket stays in the vault. Selecting the same PC can resume it after restart.
    private class Enrollment(val profile: PlatformV2, val previous: PlatformV2?)
    private var enrollment: Enrollment? = null
    private val mutablePending = MutableStateFlow<PlatformV2?>(null)
    val pendingPc = mutablePending.asStateFlow()
    private val mutableConnected = MutableStateFlow<String?>(null)
    val connectedUid = mutableConnected.asStateFlow()
    fun consumeConnection(uid: String) {
        mutableConnected.compareAndSet(uid, null)
    }

    private fun clearEnrollment() {
        enrollment = null
        mutablePending.value = null
    }

    private var action: Job? = null

    private val directStates = MutableStateFlow<Map<Pair<String, String>, GatewayAdmissionSetting>>(emptyMap())
    val direct = directStates.asStateFlow()
    private val networkSettings = MutableStateFlow<Map<Pair<String, String>, JsonObject>>(emptyMap())
    val networkOverview = networkSettings.asStateFlow()
    private var refreshJob: Job? = null
    private var refreshTarget: Pair<String, String>? = null
    private var lastUnavailable: Pair<Pair<String, String>, Long>? = null

    private val preparationStatus = MutableStateFlow<Map<String, String>>(emptyMap())
    val modelStatus = preparationStatus.asStateFlow()
    private val candidates = MutableStateFlow<Map<Pair<String, String>, List<String>>>(emptyMap())
    val modelChoices = candidates.asStateFlow()
    private var connectionPreparation: Job? = null

    private suspend fun profileUnchanged(profile: PlatformV2, previous: PlatformV2?): Boolean {
        val current = settings.fetchPlatformV2s()
        return if (previous == null) {
            current.none { it.uid == profile.uid || it.apiUrl.trimEnd('/') == profile.apiUrl.trimEnd('/') }
        } else {
            current.singleOrNull { it.uid == profile.uid } == previous
        }
    }

    private suspend fun pollEnrollment(request: Enrollment) {
        val profile = request.profile
        if (!profileUnchanged(profile, request.previous)) {
            clearEnrollment()
            mutableError.value = "The saved connection changed. Select the PC again."
            return
        }
        repository.refresh(profile)
        val state = repository.states.value[profile.uid] ?: return
        when {
            state.phase == GatewayControlPhase.PAIRING || state.awaitingFirstSettings -> mutableError.value = null
            state.phase == GatewayControlPhase.LIVE -> {
                mutableError.value = null
                completeConnection(profile, request.previous, null)
            }
            else -> {
                clearEnrollment()
                mutableError.value = state.message ?: "The request ended. Select your PC to try again."
            }
        }
    }

    fun refresh(profile: PlatformV2, forceNetwork: Boolean = false) {
        if (action?.isActive == true || mutablePrompt.value != null) return
        val target = profile.uid to profile.apiUrl
        if (enrollment?.profile?.let { it.uid != profile.uid || it.apiUrl != profile.apiUrl } == true) return
        if (refreshJob?.isActive == true) {
            if (refreshTarget == target) return
            // A stalled refresh for the previous PC must not block the newly selected one.
            refreshJob?.cancel()
        }
        refreshTarget = target
        refreshJob = viewModelScope.launch {
            try {
                enrollment?.let {
                    if (it.profile.uid == profile.uid && it.profile.apiUrl == profile.apiUrl) pollEnrollment(it)
                    return@launch
                }
                val current = settings.fetchPlatformV2s().singleOrNull { it.uid == profile.uid && it.enabled && it.apiUrl == profile.apiUrl }
                if (current != null) {
                    if (forceNetwork) {
                        dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.checkAgain(current.apiUrl)
                        lastUnavailable = null
                    }
                    repository.refresh(current)
                    if (repository.states.value[current.uid]?.phase == GatewayControlPhase.PAIRING) return@launch
                    if (repository.states.value[current.uid]?.phase == GatewayControlPhase.UNPAIRED) {
                        val config = ProviderRequestConfig(current.apiUrl, current.token, profileUid = current.uid)
                        val key = current.uid to current.apiUrl
                        if (!forceNetwork && lastUnavailable?.let { it.first == key && System.nanoTime() - it.second < 30_000_000_000L } == true) return@launch
                        val identity = engineering.connectionIdentity(config)
                        if (identity.principal == "network:shared") {
                            if (connectPrivateNetwork(current, identity)) {
                                selectConnectedGateway(current)
                            } else {
                                lastUnavailable = key to System.nanoTime()
                            }
                            directStates.value -= key
                        } else {
                            val admission = engineering.admissionSetting(config, null)
                            require(admission.principalId == identity.principal && admission.gatewayId == identity.gatewayId)
                            observeAccount(current, admission)
                        }
                    } else {
                        directStates.value -= (current.uid to current.apiUrl)
                        selectConnectedGateway(current)
                    }
                    if (current.model.isBlank() &&
                        repository.states.value[current.uid]?.phase == GatewayControlPhase.LIVE &&
                        (forceNetwork || (current.uid to current.apiUrl) !in candidates.value)
                    ) {
                        resolveProfileModel(current)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                val key = profile.uid to profile.apiUrl
                showNetworkOverview(key, null)
                lastUnavailable = key to System.nanoTime()
                directStates.value -= key
                if (enrollment?.profile?.uid == profile.uid) {
                    mutableError.value = "Waiting to reconnect to the PC. Keep Gateway open."
                } else if (repository.states.value[profile.uid]?.phase != GatewayControlPhase.UNPAIRED) {
                    mutableError.value = "Could not refresh Gateway settings."
                }
            }
        }
    }

    private fun showNetworkOverview(key: Pair<String, String>, overview: JsonObject?) {
        networkSettings.value = if (overview == null) networkSettings.value - key else networkSettings.value + (key to overview)
    }

    private suspend fun connectPrivateNetwork(profile: PlatformV2, identity: GatewayEngineeringClient.ConnectionIdentity, askOwner: Boolean = false): Boolean {
        val key = profile.uid to profile.apiUrl
        showNetworkOverview(key, identity.networkSettings)
        // Discovery may populate a read-only overview. Only an explicit tap may request access.
        if (identity.requiresPairingCode || identity.supportsPairingRequest) return false
        fun link(raw: String) = GatewayPairingLink.parse(raw, System.currentTimeMillis() / 1000).also {
            require(it.installationId == identity.gatewayId && it.profileEndpoint == profile.apiUrl.trimEnd('/'))
        }
        identity.accountConnection?.let { descriptor ->
            val offered = link(descriptor)
            for (connection in connections.listConnections()) {
                if (connection.type != ToolConnectionType.GITHUB ||
                    connection.secretRef == null ||
                    runCatching { GitHubApiOrigins.fromEndpoint(connection.endpointUrl) }.getOrNull() != GitHubApiOrigins.GITHUB_COM
                ) {
                    continue
                }
                val secret = try {
                    vault.read(requireNotNull(connection.secretRef))
                } catch (_: dev.chungjungsoo.gptmobile.data.security.SecretVaultException) {
                    null
                } ?: continue
                val account = try {
                    GatewayAddressAccountKey.from(secret)
                } finally {
                    secret.fill(0)
                }
                account?.use {
                    if (it.matches(offered)) {
                        repository.connectAccountAddress(profile, offered, it)
                        showNetworkOverview(key, null)
                        return true
                    }
                }
            }
        }
        identity.phoneConnection?.let {
            val offered = link(it)
            require(offered.code.startsWith("lan_"))
            repository.connectPrivate(profile, offered)
            showNetworkOverview(key, null)
            return true
        }
        // Handshake initiation requires a deliberate Connect action. A refresh never prompts the PC.
        if (askOwner && identity.approveConnection != null) {
            val offer = link(identity.approveConnection)
            require(offer.code.startsWith("ask_"))
            repository.pair(profile, identity.approveConnection)
            showNetworkOverview(key, null)
            return true
        }
        return false
    }

    private suspend fun observeAccount(profile: PlatformV2, admission: GatewayAdmissionSetting) {
        val key = profile.uid to profile.apiUrl
        if (admission.connectedSettings) {
            repository.connectAccount(profile, admission)
            directStates.value -= key
        } else {
            directStates.value = directStates.value + (key to admission)
        }
        if (admission.principalId.startsWith("tailnet:device-") && canRememberGatewayOwner(profile.apiUrl, admission.principalId)) {
            settings.rememberVerifiedGateway(profile, admission.gatewayId, admission.principalId)
        }
        if (admission.enabled) settings.selectVerifiedEngineeringGateway(profile)
    }

    fun connectNearby(pc: NearbyGateway, useCode: Boolean = false) = connectAddress(pc.address, discovery = pc, useCode = useCode)

    fun connectAddress(address: String, link: String? = null, discovery: NearbyGateway? = null, useCode: Boolean = false, savedUid: String? = null) = launchAction {
        refreshJob?.cancelAndJoin()
        check(enrollment == null && mutablePrompt.value == null)
        val input = address.trim()
        val privateAddress = if ('#' in input) privateGatewayAddress(input, System.currentTimeMillis() / 1000) else null
        val uri = gatewayAddressEndpoint(input)
        val endpoint = uri.toString()
        val profiles = settings.fetchPlatformV2s()
        val matching = profiles.filter { it.apiUrl.trimEnd('/') == endpoint && (savedUid == null || it.uid == savedUid) }
        if (matching.size > 1 || savedUid != null && matching.isEmpty()) {
            mutableError.value = "Choose a saved PC from the list to identify this connection."
            return@launchAction
        }
        if (discovery != null) {
            // Advertisements cannot solicit credentials or restore a disabled profile.
            require(discovery.address == input && link == null && matching.all { it.enabled && it.token.isNullOrBlank() })
        }
        val profile = matching.singleOrNull()?.copy(enabled = true) ?: PlatformV2(
            uid = UUID.nameUUIDFromBytes("gateway:$endpoint".toByteArray()).toString(),
            name = discovery?.label ?: "Gateway · ${uri.host}",
            compatibleType = ClientType.LLAMA,
            reasoning = true,
            maxToolCalls = Int.MAX_VALUE,
            apiUrl = endpoint
        )
        if (!dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy.supportsConnection(profile) ||
            !GitHubAutonomousEngineeringPolicy.supportsSavedJobs(profile)
        ) {
            mutableError.value = "Use a private Windows Gateway address with a local Llama or Ollama profile."
            return@launchAction
        }
        probeGatewayDirect(uri)?.let { throw GatewayDirectConnectionException(it) }
        val config = ProviderRequestConfig(endpoint, profile.token, profileUid = profile.uid)
        val admission = when {
            privateAddress != null -> {
                repository.connectPrivate(profile, privateAddress)
                null
            }
            link != null -> {
                require(GatewayPairingLink.parse(link, System.currentTimeMillis() / 1000).profileEndpoint == endpoint)
                repository.pair(profile, link)
                null
            }
            else -> {
                repository.refresh(profile)
                when (repository.states.value[profile.uid]?.phase) {
                    GatewayControlPhase.UNPAIRED, GatewayControlPhase.REVOKED -> {
                        val identity = engineering.connectionIdentity(config)
                        require(discovery == null || identity.principal == "network:shared")
                        if (identity.principal == "network:shared") {
                            if (identity.supportsPairingRequest || identity.requiresPairingCode) {
                                val offer = gatewayCodeOffer(requireNotNull(identity.approveConnection), identity.gatewayId, endpoint, System.currentTimeMillis() / 1000)
                                if (!identity.supportsPairingRequest || useCode) {
                                    check(identity.requiresPairingCode)
                                    mutablePrompt.value = GatewayCodePrompt(profile, matching.singleOrNull(), offer)
                                    return@launchAction
                                }
                                repository.requestPairing(profile, offer, Build.MODEL.orEmpty())
                                showNetworkOverview(profile.uid to profile.apiUrl, null)
                            } else if (!connectPrivateNetwork(profile, identity, askOwner = true)) {
                                mutableError.value = "This PC isn’t accepting requests. Open Windows Gateway, enable automatic connections and check Devices."
                                return@launchAction
                            }
                            null
                        } else {
                            engineering.admissionSetting(config, null).also {
                                require(it.principalId == identity.principal && it.gatewayId == identity.gatewayId)
                            }
                        }
                    }
                    GatewayControlPhase.LIVE, GatewayControlPhase.RECONCILING, GatewayControlPhase.CONFLICT, GatewayControlPhase.PAIRING -> null
                    GatewayControlPhase.STALE -> {
                        check(repository.states.value[profile.uid]?.awaitingFirstSettings == true)
                        null
                    }
                    else -> error("Saved Gateway unavailable")
                }
            }
        }

        completeConnection(profile, matching.singleOrNull(), admission)
    }

    fun dismissPairingCode() {
        if (mutableBusy.value) return
        mutablePrompt.value = null
        clearError()
    }

    fun submitPairingCode(prompt: GatewayCodePrompt, code: String) = launchAction {
        check(mutablePrompt.value === prompt)
        val profile = prompt.profile
        check(profileUnchanged(profile, prompt.previous))
        repository.pairWithCode(profile, prompt.offer, code)
        mutablePrompt.value = null
        showNetworkOverview(profile.uid to profile.apiUrl, null)
        completeConnection(profile, prompt.previous, null)
    }

    fun cancelPairing(profile: PlatformV2, fingerprint: String?) = launchAction {
        refreshJob?.cancelAndJoin()
        if (repository.states.value[profile.uid]?.phase != GatewayControlPhase.PAIRING) return@launchAction
        repository.cancelPairing(profile, fingerprint)
        if (enrollment?.profile?.uid == profile.uid) clearEnrollment()
        repository.states.value[profile.uid]?.message?.takeIf { it != "Pairing cancelled." }?.let { mutableError.value = it }
    }

    /** Leave the setup screen without withdrawing a grant already confirmed on Windows. */
    fun leaveApprovedPc(profile: PlatformV2) = launchAction {
        if (enrollment?.profile != profile || repository.states.value[profile.uid]?.awaitingFirstSettings != true) return@launchAction
        refreshJob?.cancelAndJoin()
        if (enrollment?.profile == profile && repository.states.value[profile.uid]?.awaitingFirstSettings == true) clearEnrollment()
    }

    private suspend fun completeConnection(profile: PlatformV2, previous: PlatformV2?, admission: GatewayAdmissionSetting?) {
        val state = repository.states.value[profile.uid]
        val phase = state?.phase
        if (phase == GatewayControlPhase.PAIRING || state?.awaitingFirstSettings == true) {
            enrollment = Enrollment(profile, previous)
            mutablePending.value = profile
            return
        }
        if (admission == null && phase !in setOf(GatewayControlPhase.LIVE, GatewayControlPhase.RECONCILING, GatewayControlPhase.CONFLICT)) {
            mutableError.value = "The PC hasn’t confirmed this connection. Check Devices in Windows Gateway."
            return
        }
        check(profileUnchanged(profile, previous))
        if (previous == null) {
            settings.addPlatformV2(profile)
        } else if (!previous.enabled) {
            val existing = settings.fetchPlatformV2s().single { it.uid == profile.uid && it.apiUrl == profile.apiUrl }
            if (!existing.enabled) settings.updatePlatformV2(existing.copy(enabled = true))
        }
        mutableConnected.value = profile.uid
        clearEnrollment()
        resolveProfileModel(profile)
        val saved = settings.fetchPlatformV2s().single { it.uid == profile.uid && it.enabled && it.apiUrl == profile.apiUrl }
        if (admission == null) {
            selectConnectedGateway(saved)
        } else {
            observeAccount(saved, admission)
        }
        val control = repository.states.value[saved.uid]
        if (saved.model.isNotBlank()) {
            val allowLoad = control?.writable == true &&
                control.engineeringBindingConfirmed &&
                control.snapshot?.desired?.get("backend") == control.snapshot?.effective?.get("backend") &&
                ((control.snapshot?.desired?.get("model") as? JsonPrimitive)?.content.orEmpty().ifBlank { saved.model } == saved.model)
            checkConnectedModel(saved, allowLoad)
        }
    }

    private fun checkConnectedModel(profile: PlatformV2, allowLoad: Boolean) {
        connectionPreparation?.cancel()
        connectionPreparation = viewModelScope.launch {
            try {
                val mode = ReasoningPolicy.preference(profile.reasoning, settings.getFeatureSettings().llamaReasoningModes[profile.uid])
                preparation.prepareSelectedWhile(profile, mode, forceRefresh = true, validateSelection = {
                    check(settings.fetchPlatformV2s().any { it.uid == profile.uid && it.enabled && it.apiUrl == profile.apiUrl && it.model == profile.model })
                }, allowLoad = allowLoad) { state ->
                    state?.let { preparationStatus.value += (profile.uid to it.message) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                preparationStatus.value += (profile.uid to "Could not confirm readiness for ${profile.model}. Refresh the connection to recheck.")
            }
        }
    }

    private suspend fun resolveProfileModel(profile: PlatformV2) {
        if (profile.model.isNotBlank()) return
        val key = profile.uid to profile.apiUrl
        val options = try {
            withTimeoutOrNull(4_000) { ProfileModelCatalog().load(profile) }.orEmpty()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
        val configured = (repository.states.value[profile.uid]?.snapshot?.effective?.get("model") as? JsonPrimitive)?.content.orEmpty()
        val selected = dev.chungjungsoo.gptmobile.data.repository.gatewayProfileModel(options, configured)
        candidates.value += (key to options.map { it.id })
        if (selected != null) saveModel(profile, selected)
    }

    private suspend fun saveModel(profile: PlatformV2, selected: String): PlatformV2 {
        require(selected in candidates.value[profile.uid to profile.apiUrl].orEmpty())
        val current = settings.fetchPlatformV2s().single { it.uid == profile.uid && it.enabled && it.apiUrl == profile.apiUrl }
        if (current.model.isNotBlank()) return current
        return current.copy(model = selected).also { settings.updatePlatformV2(it) }
    }

    fun chooseModel(profile: PlatformV2, selected: String) = run(profile) { current ->
        val saved = saveModel(current, selected)
        checkConnectedModel(saved, allowLoad = false)
    }

    fun prepareModel(profile: PlatformV2, model: String, onMessage: (String) -> Unit) = run(profile) { current ->
        val snapshot = requireNotNull(repository.states.value[current.uid]?.takeIf { it.writable }?.snapshot)
        check(snapshot.desired["backend"] == snapshot.effective["backend"])
        val selected = (snapshot.desired["model"] as? JsonPrimitive)?.content.orEmpty().ifBlank { current.model }
        require(model == selected && model.isNotBlank())
        val mode = ReasoningPolicy.preference(current.reasoning, settings.getFeatureSettings().llamaReasoningModes[current.uid])
        preparation.prepareSelected(current.copy(model = model), mode, forceRefresh = true) { state ->
            onMessage(state?.message ?: "The Gateway could not confirm preparation for this model.")
        }
    }

    suspend fun readConnectionSettings(profile: PlatformV2) = repository.connectionSettings(profile)

    fun saveConnectionSettings(profile: PlatformV2, command: JsonObject, confirmed: (JsonObject) -> Unit) = run(profile) {
        confirmed(repository.connectionSettings(it, command))
    }

    internal fun onGatewayPluginOffer() {
        // Re-evaluate saved owner and profile grants. The catalog itself never grants access.
        marketplace?.requestSync()
    }

    suspend fun plugins(profile: PlatformV2, expected: GatewayControlSnapshot, request: GatewayPluginRequest?) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val current = settings.fetchPlatformV2s().single { it.uid == profile.uid && it.enabled && it.apiUrl == profile.apiUrl }
        check(repository.states.value[current.uid]?.writable == true)
        repository.plugins(current, expected, request).also {
            if (request?.action == "install_enable") onGatewayPluginOffer()
        }
    }

    suspend fun marketplace(profile: PlatformV2, expected: GatewayControlSnapshot, packageId: String? = null, testOnly: Boolean = false) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val current = settings.fetchPlatformV2s().single { it.uid == profile.uid && it.enabled && it.apiUrl == profile.apiUrl }
        check(repository.states.value[current.uid]?.writable == true)
        repository.marketplace(current, packageId, expected, testOnly)
    }

    fun updateGateway(profile: PlatformV2, target: String? = null) = run(profile) { repository.updateGateway(it, target) }
    fun qualifyReadRoute(profile: PlatformV2, address: String) = run(profile) { repository.qualifyReadRoute(it, address) }
    fun removeReadRoute(profile: PlatformV2, routeId: String) = run(profile) { repository.removeReadRoute(it, routeId) }
    fun pair(profile: PlatformV2, link: String) = run(profile) {
        refreshJob?.cancelAndJoin()
        repository.pair(it, link)
        completeConnection(it, it, null)
    }

    private suspend fun selectConnectedGateway(profile: PlatformV2) {
        val state = repository.states.value[profile.uid] ?: return
        if (state.phase == GatewayControlPhase.REVOKED || state.revocationPending) {
            settings.forgetVerifiedGateway(profile)
            return
        }
        val snapshot = state.snapshot ?: return
        if (!state.writable || !state.engineeringBindingConfirmed) return
        if (canRememberGatewayOwner(profile.apiUrl, snapshot.principalId)) {
            settings.rememberVerifiedGateway(profile, snapshot.installationId, snapshot.principalId)
            marketplace?.requestSync()
        }
        if (snapshot.desired["engineering_enabled"] != JsonPrimitive(true)) return
        settings.selectVerifiedEngineeringGateway(profile)
    }

    fun apply(profile: PlatformV2, revision: Long, changes: JsonObject, confirmEngineering: Boolean = false) = run(profile) {
        repository.apply(it, revision, changes, confirmEngineering)
        selectConnectedGateway(it)
    }
    fun revoke(profile: PlatformV2) = run(profile) {
        settings.forgetVerifiedGateway(it)
        repository.revoke(it)
    }
    fun retryPending(profile: PlatformV2, reviewed: GatewayControlState) = run(profile) {
        repository.retryPending(it, requireNotNull(reviewed.pendingCommand), requireNotNull(reviewed.snapshot).principalId, requireNotNull(reviewed.targetEndpoint))
    }
    fun clearError() {
        mutableError.value = null
    }

    private fun run(expected: PlatformV2, operation: suspend (PlatformV2) -> Unit) = launchAction {
        val current = settings.fetchPlatformV2s().singleOrNull { it.uid == expected.uid && it.enabled && it.apiUrl == expected.apiUrl }
            ?: error("Selected Gateway connection changed.")
        operation(current)
    }

    private fun launchAction(operation: suspend () -> Unit) {
        if (action?.isActive == true) return
        action = viewModelScope.launch {
            mutableBusy.value = true
            mutableError.value = null
            try {
                operation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: GatewayDirectConnectionException) {
                mutableError.value = failure.failure.guidance
            } catch (failure: GatewayPairingRequestRejected) {
                mutablePrompt.value = null
                mutableError.value = when (failure.reason) {
                    GatewayPairingRequestRejected.Reason.UNAVAILABLE -> "Open Windows Gateway and try again, or use the code in Devices."
                    GatewayPairingRequestRejected.Reason.BUSY -> "Gateway is busy. Try pairing again in three minutes."
                    GatewayPairingRequestRejected.Reason.ALREADY_PENDING -> "A request is already waiting. Check Devices on the PC."
                    GatewayPairingRequestRejected.Reason.CHANGED -> "The PC’s identity changed. Verify its address before reconnecting."
                }
            } catch (failure: GatewayPairingCodeRejected) {
                if (failure.reason != GatewayPairingCodeRejected.Reason.INVALID) mutablePrompt.value = null
                mutableError.value = when (failure.reason) {
                    GatewayPairingCodeRejected.Reason.INVALID -> "That code was incorrect or expired. Check the current code on your PC."
                    GatewayPairingCodeRejected.Reason.LOCKED -> "Too many attempts. Get a new pairing code on the PC, then connect again."
                    GatewayPairingCodeRejected.Reason.REVOKED -> "This phone’s access was revoked. Review device access on the PC."
                    GatewayPairingCodeRejected.Reason.PENDING_LIMIT -> "Review requests in Devices on the PC, or try again in three minutes."
                }
            } catch (_: GatewayConnectionSettingsChanged) {
                mutableError.value = "Connection settings changed on the PC. Reload the connection settings and review your edits."
            } catch (_: Exception) {
                // Do not display remote response bodies, pairing codes, credentials or TLS details.
                mutableError.value = "Could not verify the PC. Check that Gateway is running, then connect again on private Wi-Fi or use the PC’s Tailscale address."
            } finally {
                mutableBusy.value = false
            }
        }
    }
}
