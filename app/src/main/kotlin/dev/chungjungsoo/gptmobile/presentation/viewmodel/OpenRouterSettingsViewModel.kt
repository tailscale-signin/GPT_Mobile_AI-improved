package dev.chungjungsoo.gptmobile.presentation.viewmodel

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ProviderConnection
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.network.ApiCredentialRotator
import dev.chungjungsoo.gptmobile.data.openrouter.BatchAcquisition
import dev.chungjungsoo.gptmobile.data.openrouter.BatchAutoRunner
import dev.chungjungsoo.gptmobile.data.openrouter.BatchCheckpoint
import dev.chungjungsoo.gptmobile.data.openrouter.BatchDraftConflict
import dev.chungjungsoo.gptmobile.data.openrouter.BatchDraftInfo
import dev.chungjungsoo.gptmobile.data.openrouter.BatchExecution
import dev.chungjungsoo.gptmobile.data.openrouter.BatchFollowUp
import dev.chungjungsoo.gptmobile.data.openrouter.BatchHistory
import dev.chungjungsoo.gptmobile.data.openrouter.BatchMeta
import dev.chungjungsoo.gptmobile.data.openrouter.BatchModeReview
import dev.chungjungsoo.gptmobile.data.openrouter.BatchPart
import dev.chungjungsoo.gptmobile.data.openrouter.BatchPreparationIssue
import dev.chungjungsoo.gptmobile.data.openrouter.BatchResearchPlan
import dev.chungjungsoo.gptmobile.data.openrouter.BatchRunPlan
import dev.chungjungsoo.gptmobile.data.openrouter.BatchWorkspace
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterBatchClient
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterModelItem
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterModelsResponse
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterPolicy
import dev.chungjungsoo.gptmobile.data.openrouter.PreviousBatchAccess
import dev.chungjungsoo.gptmobile.data.openrouter.PrivateBatchQueue
import dev.chungjungsoo.gptmobile.data.openrouter.PrivateJob
import dev.chungjungsoo.gptmobile.data.openrouter.account.AccountFailure
import dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterAccess
import dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterAccountClient
import dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterAccountException
import dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterIdentity
import dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterKeySnapshot
import dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterTab
import dev.chungjungsoo.gptmobile.data.openrouter.account.money
import dev.chungjungsoo.gptmobile.data.openrouter.account.text
import dev.chungjungsoo.gptmobile.data.openrouter.batchOriginals
import dev.chungjungsoo.gptmobile.data.openrouter.batchPriceLifetimeMs
import dev.chungjungsoo.gptmobile.data.openrouter.batchSubmissionFailure
import dev.chungjungsoo.gptmobile.data.openrouter.dispatchBatchPlan
import dev.chungjungsoo.gptmobile.data.openrouter.editedBatchSources
import dev.chungjungsoo.gptmobile.data.openrouter.finished
import dev.chungjungsoo.gptmobile.data.openrouter.forBatch
import dev.chungjungsoo.gptmobile.data.openrouter.mergeBatchJobs
import dev.chungjungsoo.gptmobile.data.openrouter.missingBatchVariants
import dev.chungjungsoo.gptmobile.data.openrouter.reconcileBatchDraft
import dev.chungjungsoo.gptmobile.data.openrouter.referencesForRows
import dev.chungjungsoo.gptmobile.data.openrouter.remainingBatchSources
import dev.chungjungsoo.gptmobile.data.openrouter.submitReviewedBatch
import dev.chungjungsoo.gptmobile.data.openrouter.supplementalBatchOffers
import dev.chungjungsoo.gptmobile.data.repository.OpenRouterSettingsRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.domain.model.OpenRouterSettings
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** No credential or validation grant is stored in SavedStateHandle, preferences or portable UI settings. */
@HiltViewModel
class OpenRouterSettingsViewModel @Inject constructor(
    private val repository: OpenRouterSettingsRepository,
    private val connections: SettingRepository,
    private val account: OpenRouterAccountClient,
    private val catalog: dev.chungjungsoo.gptmobile.data.repository.OpenRouterModelRepository,
    private val receipts: dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterReceiptStore,
    savedStateHandle: SavedStateHandle,
    private val queueCache: dev.chungjungsoo.gptmobile.data.database.dao.OpenRouterBatchCacheDao? = null,
    private val management: dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterManagementAccessRepository? = null,
    private val walletRefresh: dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterWalletRefreshCoordinator? = null,
    private val followUp: BatchFollowUp? = null,
    private val privateQueue: PrivateBatchQueue? = null,
    private val batchRunner: BatchAutoRunner? = null
) : ViewModel() {
    private val _state = MutableStateFlow(OpenRouterWorkspaceState())
    val state = _state.asStateFlow()
    private val _draftKey = MutableStateFlow("")
    val draftKey = _draftKey.asStateFlow()
    private val _batchText = MutableStateFlow("")
    internal val batchText = _batchText.asStateFlow()
    private var activeKey = ""
    private var committedCredentials = ""
    private var attempt = 0L
    private var job: Job? = null
    private var catalogJob: Job? = null
    private var receiptJob: Job? = null
    private var accountReadJob: Job? = null
    private var managementJob: Job? = null
    private var readSession = 0L
    private var nextRefreshAt = Long.MIN_VALUE
    private val json = Json { ignoreUnknownKeys = true }

    private val workspace by lazy { privateQueue?.let { BatchWorkspace(it.vault) } }
    private val _batchDraft = MutableStateFlow(BatchDraftInfo())
    internal val batchDraft = _batchDraft.asStateFlow()
    private val _batchParts = MutableStateFlow<Map<String, BatchPart>>(emptyMap())
    internal val batchParts = _batchParts.asStateFlow()
    private val _batchSources = MutableStateFlow(emptyMap<String, String>())
    internal val batchSources = _batchSources.asStateFlow()
    private var acquisition: BatchAcquisition? = null
    private var preparation: Job? = null
    private val _researchDraft = MutableStateFlow<BatchResearchPlan?>(null)
    internal val researchDraft = _researchDraft.asStateFlow()
    private val _preparingSources = MutableStateFlow<String?>(null)
    internal val preparingSources = _preparingSources.asStateFlow()
    private val _readyForReview = MutableStateFlow<String?>(null)
    internal val readyForReview = _readyForReview.asStateFlow()
    private var draftOwner: String? = null
    private var draftWrite: Job? = null
    private var uncertainPlan = false
    private var draftLoadFailed = false
    private val _batchDirty = MutableStateFlow(false)
    internal val batchDirty = _batchDirty.asStateFlow()
    internal val pendingPlanner: Boolean get() = uncertainPlan

    init {
        loadConnections(savedStateHandle.get<String>("connectionUid"))
    }

    private fun loadConnections(preferred: String? = null) {
        viewModelScope.launch {
            try {
                val eligible = connections.fetchProviderConnections().filter { it.compatibleType == ClientType.OPENROUTER }
                _state.update { it.copy(connections = eligible, loading = false) }
                val selected = eligible.find { it.uid == preferred } ?: eligible.singleOrNull()
                selected?.let { selectConnection(it.uid) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                fail(AccountFailure.NETWORK)
            }
        }
    }
    fun createConnection() {
        if (_state.value.loading) return
        _state.update { it.copy(loading = true) }
        viewModelScope.launch {
            try {
                val created = connections.addProviderConnection(ProviderConnection(name = "OpenRouter", compatibleType = ClientType.OPENROUTER, apiUrl = OpenRouterIdentity.endpoints.first()))
                loadConnections(created.uid)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                fail(AccountFailure.NETWORK)
            }
        }
    }
    fun selectConnection(uid: String) {
        clearAccountReadSession()
        cancelValidation()
        catalogJob?.cancel()
        activeKey = ""
        committedCredentials = ""
        _draftKey.value = ""
        nextRefreshAt = Long.MIN_VALUE
        val selected = _state.value.connections.find { it.uid == uid } ?: return
        resetBatchSession()
        _state.value = OpenRouterWorkspaceState(connections = _state.value.connections, connection = selected, loading = true, endpointDraft = selected.apiUrl, nameDraft = selected.name)
        receiptJob?.cancel()
        receiptJob = viewModelScope.launch { receipts.observe(uid).collect { records -> if (_state.value.connection?.uid == uid) _state.update { it.copy(receipts = records) } } }
        managementJob?.cancel()
        managementJob = viewModelScope.launch {
            management?.state?.collect { local ->
                if (_state.value.connection?.uid == uid) {
                    val binding = local.bindings[uid]
                    val observation = local.observations[uid]?.takeIf { binding?.associated == true && it.bindingRevision == binding.revision }
                    _state.update {
                        it.copy(
                            managementSaved = binding != null,
                            managementAssociated = binding?.associated == true,
                            savedWallet = observation?.snapshot,
                            accountReadError = observation?.failure != null
                        )
                    }
                }
            }
        }
        val ticket = attempt
        job = viewModelScope.launch {
            try {
                val settings = repository.loadSettings(uid)
                val legacyDefaults = repository.hasLegacyDefaults(uid)
                val profiles = connections.fetchPlatformV2s().filter { it.providerConnectionUid == uid }.map { it.copy(token = null, secretRef = null) }
                ensureActive()
                if (ticket != attempt) return@launch
                committedCredentials = settings.apiKey
                val keys = ApiCredentialRotator.parseKeys(settings.apiKey)
                activeKey = keys.firstOrNull().orEmpty()
                val revision = activeKey.takeIf { it.isNotBlank() }?.let { OpenRouterIdentity.revision(uid, settings.baseUrl, it) }
                _state.update { it.copy(settings = settings.copy(apiKey = ""), draft = settings.copy(apiKey = ""), profiles = profiles, revision = revision, keyCount = keys.size, loading = false, legacyDefaults = legacyDefaults) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                fail(AccountFailure.NETWORK)
            }
        }
    }
    fun editKey(value: String) {
        if (value != _draftKey.value) nextRefreshAt = Long.MIN_VALUE
        cancelValidation()
        _draftKey.value = value
        _state.update { it.copy(failure = null) }
    }
    fun editEndpoint(value: String) {
        if (value != _state.value.endpointDraft) nextRefreshAt = Long.MIN_VALUE
        cancelValidation()
        _state.update { it.copy(endpointDraft = value, failure = null) }
    }
    fun editName(value: String) {
        _state.update { it.copy(nameDraft = value.take(100)) }
    }
    fun discard() {
        _draftKey.value = ""
        _state.update { it.copy(draft = it.settings, endpointDraft = it.connection?.apiUrl.orEmpty(), nameDraft = it.connection?.name.orEmpty(), failure = null) }
    }
    fun cancelValidation() {
        attempt++
        job?.cancel()
        _state.update { it.copy(validating = false, loading = false) }
    }

    fun validate(connect: Boolean = true) {
        val before = _state.value
        val connection = before.connection ?: return
        if (before.validating || before.loading || System.nanoTime() < nextRefreshAt) return
        val replacement = connect && _draftKey.value.isNotBlank()
        val credential = if (replacement) _draftKey.value else activeKey
        val endpoint = if (connect) before.endpointDraft else connection.apiUrl
        val normalizedKey: String
        val normalizedEndpoint: String
        try {
            normalizedKey = OpenRouterIdentity.credential(credential)
            normalizedEndpoint = OpenRouterIdentity.endpoint(endpoint)
        } catch (e: OpenRouterAccountException) {
            fail(e.category)
            return
        } catch (_: IllegalArgumentException) {
            fail(AccountFailure.INVALID)
            return
        }
        cancelValidation()
        val ticket = attempt
        val oldCredentials = committedCredentials
        _state.update { it.copy(validating = true, failure = null) }
        job = viewModelScope.launch {
            try {
                val snapshot = account.key(normalizedEndpoint, normalizedKey)
                if (snapshot.isManagement) throw OpenRouterAccountException(AccountFailure.ROLE)
                if (snapshot.expired) throw OpenRouterAccountException(AccountFailure.EXPIRED)
                ensureActive()
                if (ticket != attempt) return@launch
                // Reject stale completions if another editor rotated/deleted the selected connection.
                val current = connections.getProviderConnection(connection.uid)
                if (current?.apiUrl != connection.apiUrl || connections.getProviderCredentials(connection.uid).orEmpty() != oldCredentials) {
                    selectConnection(connection.uid)
                    return@launch
                }
                val updated = if (connect && (replacement || normalizedEndpoint != connection.apiUrl)) {
                    connections.replaceProviderCredential(connection.uid, connection.apiUrl, oldCredentials, normalizedEndpoint, if (replacement) normalizedKey else null)
                } else {
                    connection
                }
                ensureActive()
                if (ticket != attempt) return@launch
                activeKey = normalizedKey
                if (replacement) committedCredentials = normalizedKey
                if (connect) _draftKey.value = ""
                val revision = OpenRouterIdentity.revision(updated.uid, normalizedEndpoint, normalizedKey)
                val changedIdentity = revision != _state.value.revision
                if (changedIdentity) {
                    resetBatchSession()
                    catalogJob?.cancel()
                    clearAccountReadSession()
                }
                _state.update {
                    it.copy(
                        connection = updated, connections = it.connections.map { old -> if (old.uid == updated.uid) updated else old },
                        revision = revision, access = OpenRouterAccess(revision), snapshot = snapshot, validating = false, stale = false, failure = null,
                        keyCount = ApiCredentialRotator.parseKeys(committedCredentials).size,
                        endpointDraft = if (connect) normalizedEndpoint else it.endpointDraft, settings = it.settings.copy(baseUrl = normalizedEndpoint), draft = it.draft.copy(baseUrl = normalizedEndpoint),
                        batchOffers = if (changedIdentity) null else it.batchOffers,
                        batchOfferError = !changedIdentity && it.batchOfferError,
                        catalog = if (changedIdentity) emptyList() else it.catalog, catalogAt = if (changedIdentity) null else it.catalogAt,
                        catalogLoading = if (changedIdentity) false else it.catalogLoading, catalogError = if (changedIdentity) false else it.catalogError,
                        endpoints = if (changedIdentity) null else it.endpoints, endpointLoading = if (changedIdentity) false else it.endpointLoading,
                        endpointModel = if (changedIdentity) null else it.endpointModel, endpointAt = if (changedIdentity) null else it.endpointAt,
                        providers = if (changedIdentity) emptyList() else it.providers, providersLoading = if (changedIdentity) false else it.providersLoading,
                        batchExecution = if (changedIdentity) BatchExecution.PRIVATE else it.batchExecution,
                        batchNotice = if (changedIdentity) null else it.batchNotice,
                        unconfirmedRequests = if (changedIdentity) 0 else it.unconfirmedRequests,
                        pendingListings = if (changedIdentity) emptyMap() else it.pendingListings,
                        batches = if (changedIdentity) emptyList() else it.batches, batchLoading = if (changedIdentity) false else it.batchLoading,
                        batchError = if (changedIdentity) false else it.batchError, batchUpdatedAt = if (changedIdentity) null else it.batchUpdatedAt,
                        reconciling = if (changedIdentity) false else it.reconciling
                    )
                }
                nextRefreshAt = System.nanoTime() + 10_000_000_000L
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (ticket == attempt) {
                    val failure = (e as? OpenRouterAccountException)?.category ?: AccountFailure.NETWORK
                    val invalidate = !replacement && endpoint == connection.apiUrl && failure in setOf(AccountFailure.INVALID, AccountFailure.EXPIRED, AccountFailure.ROLE)
                    _state.update {
                        it.copy(
                            validating = false,
                            failure = failure,
                            stale = it.snapshot != null,
                            access = if (invalidate) OpenRouterAccess() else it.access,
                            tab = if (invalidate) OpenRouterTab.SETUP else it.tab,
                            snapshot = if (invalidate) null else it.snapshot
                        )
                    }
                    nextRefreshAt = System.nanoTime() + ((e as? OpenRouterAccountException)?.retryAfterSeconds ?: 10) * 1_000_000_000L
                }
            }
        }
    }
    fun selectTab(tab: OpenRouterTab) {
        _state.update { it.copy(tab = it.access.select(tab, it.revision)) }
        if (_state.value.tab == OpenRouterTab.ACCOUNT && System.currentTimeMillis() - (_state.value.snapshot?.fetchedAt ?: 0) !in 0..60_000) validate(false)
        if (_state.value.tab == OpenRouterTab.ROUTING && System.currentTimeMillis() - (_state.value.catalogAt ?: 0) !in 0..900_000) refreshCatalog()
    }
    fun disconnect() {
        clearAccountReadSession()
        val connection = _state.value.connection ?: return
        cancelValidation()
        catalogJob?.cancel()
        _draftKey.value = ""
        activeKey = ""
        resetBatchSession()
        _state.update { it.copy(access = OpenRouterAccess(), snapshot = null, revision = null, tab = OpenRouterTab.SETUP, catalog = emptyList(), batchOffers = null, batchOfferError = false, endpoints = null, loading = true) }
        job = viewModelScope.launch {
            try {
                connections.updateProviderConnection(connection, "")
                selectConnection(connection.uid)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                fail(AccountFailure.NETWORK)
            }
        }
    }
    fun updateDraft(change: (OpenRouterSettings) -> OpenRouterSettings) {
        _state.update { it.copy(draft = change(it.draft).copy(apiKey = ""), saveError = false, saved = false) }
    }
    fun apply() {
        val before = _state.value
        val connection = before.connection ?: return
        if (before.saving || before.loading) return
        try {
            OpenRouterPolicy.validate(before.draft.routing ?: dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterProviderRouting())
        } catch (_: Exception) {
            _state.update { it.copy(saveError = true) }
            return
        }
        _state.update { it.copy(saving = true, saveError = false) }
        viewModelScope.launch {
            try {
                val saved = repository.updateSettings(connection.uid, before.settings.revision) { before.draft }
                if (before.nameDraft.isNotBlank() && before.nameDraft != connection.name) {
                    connections.getProviderConnection(connection.uid)?.let { connections.updateProviderConnection(it.copy(name = before.nameDraft.trim())) }
                }
                if (_state.value.connection?.uid == connection.uid) {
                    _state.update {
                        it.copy(
                            settings = saved.copy(apiKey = ""),
                            draft = if (it.draft == before.draft) saved.copy(apiKey = "") else it.draft.copy(revision = saved.revision),
                            saving = false,
                            saved = true,
                            connection = it.connection?.copy(name = before.nameDraft.trim().ifBlank { connection.name })
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update { it.copy(saving = false, saveError = true) }
            }
        }
    }
    fun refreshCatalog() {
        val before = _state.value
        if (!before.unlocked || before.catalogLoading || (before.catalogAt != null && System.currentTimeMillis() - before.catalogAt in 0..9_999)) return
        val key = activeKey
        val endpoint = before.connection?.apiUrl ?: return
        _state.update { it.copy(catalogLoading = true, catalogError = false) }
        catalogJob = viewModelScope.launch {
            try {
                val result = catalog.fetchUserModels(before.connection.uid, endpoint, key, true).getOrThrow()
                ensureActive()
                if (_state.value.revision == before.revision) _state.update { it.copy(catalog = result.first, catalogAt = result.second, catalogLoading = false, batchOffers = null, batchOfferError = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (error: Exception) {
                if (_state.value.revision == before.revision) {
                    val revoked = (error as? OpenRouterAccountException)?.category == AccountFailure.INVALID
                    _state.update {
                        it.copy(
                            catalogLoading = false,
                            catalogError = true,
                            access = if (revoked) OpenRouterAccess() else it.access,
                            snapshot = if (revoked) null else it.snapshot,
                            tab = if (revoked) OpenRouterTab.SETUP else it.tab
                        )
                    }
                }
            }
        }
    }

    /** A metadata-only request on the verified global connection. Never mix these with standard chat offers. */
    internal fun discoverBatchOffers(retry: Boolean = false) {
        val before = state.value
        val endpoint = before.connection?.apiUrl ?: return
        val alreadyChecked = before.batchOffers != null && !retry
        if (before.batchExecution != BatchExecution.DISCOUNTED ||
            !before.unlocked ||
            before.stale ||
            before.catalogLoading ||
            before.catalogError ||
            before.batchLoading ||
            alreadyChecked ||
            missingBatchVariants(before.catalog).isEmpty() ||
            batchPriceLifetimeMs(before.catalogAt) == 0L ||
            endpoint.trimEnd('/') != "https://openrouter.ai/api/v1"
        ) {
            return
        }
        val key = activeKey
        fun matches(live: OpenRouterWorkspaceState) =
            live.revision == before.revision &&
                live.connection?.uid == before.connection.uid &&
                live.catalogAt == before.catalogAt
        _state.update { it.copy(catalogLoading = true, batchOfferError = false) }
        catalogJob = viewModelScope.launch {
            try {
                val body = account.get(endpoint, key, "models")
                val offers = withContext(Dispatchers.Default) {
                    val published = json.decodeFromString<OpenRouterModelsResponse>(body)
                    check(published.data.isNotEmpty())
                    supplementalBatchOffers(before.catalog, published.data)
                }
                ensureActive()
                _state.update { live ->
                    if (!matches(live)) live else live.copy(catalogLoading = false, batchOffers = offers.takeIf { live.unlocked && !live.stale })
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                val revoked = (failure as? OpenRouterAccountException)?.category == AccountFailure.INVALID
                _state.update {
                    if (!matches(it)) {
                        it
                    } else {
                        it.copy(
                            catalogLoading = false,
                            batchOffers = emptyList(),
                            batchOfferError = true,
                            access = if (revoked) OpenRouterAccess() else it.access,
                            snapshot = if (revoked) null else it.snapshot,
                            tab = if (revoked) OpenRouterTab.SETUP else it.tab
                        )
                    }
                }
            }
        }
    }

    /** Query the same account-specific ZDR catalog used by generation, without issuing a model request. */
    suspend fun privacyCompatibility(model: String, policy: dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterProviderRouting): Boolean? {
        val before = _state.value
        val connection = before.connection ?: return null
        val key = activeKey
        if (!before.unlocked || key.isBlank() || policy.zdr != true || !model.matches(Regex("[A-Za-z0-9_.:-]+/[A-Za-z0-9_.:-]+"))) return null
        return try {
            val response = account.objectResource(connection.apiUrl, key, "endpoints/zdr")
            val current = _state.value
            if (current.connection?.uid != connection.uid || current.revision != before.revision || !current.unlocked) return null
            val rows = response["data"] as? kotlinx.serialization.json.JsonArray ?: return null
            dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterPrivacyPreflight.compatible(rows, model, policy)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }
    fun compareProviders(model: String) {
        val before = _state.value
        if (!before.unlocked || before.endpointLoading) return
        if (before.endpointModel == model && before.endpoints != null && System.currentTimeMillis() - (before.endpointAt ?: 0) in 0..300_000) return
        val parts = model.split('/')
        if (parts.size != 2 || parts.any { !it.matches(Regex("[A-Za-z0-9_.:-]+")) }) return
        val key = activeKey
        _state.update { it.copy(endpointLoading = true, endpoints = if (it.endpointModel == model) it.endpoints else null) }
        viewModelScope.launch {
            try {
                val response = account.objectResource(before.connection!!.apiUrl, key, "models/${parts[0]}/${parts[1]}/endpoints")
                if (_state.value.revision == before.revision) _state.update { it.copy(endpointLoading = false, endpoints = response, endpointAt = System.currentTimeMillis(), endpointModel = model) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (_state.value.revision == before.revision) _state.update { it.copy(endpointLoading = false, catalogError = true) }
            }
        }
    }
    fun reconcileReceipts() {
        val before = _state.value
        val uid = before.connection?.uid ?: return
        val revision = before.revision ?: return
        if (!before.unlocked || before.reconciling) return
        val key = activeKey
        _state.update { it.copy(reconciling = true) }
        viewModelScope.launch {
            try {
                for (receipt in receipts.pending(uid, revision)) {
                    if (_state.value.revision != revision) break
                    val id = receipt.generationId?.takeIf { it.matches(Regex("[A-Za-z0-9_.:-]+")) } ?: continue
                    val data = account.objectResource(before.connection.apiUrl, key, "generation?id=$id")["data"] as? JsonObject ?: continue
                    receipts.record(receipt.copy(costUsd = data.money("total_cost")))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) { } finally {
                if (_state.value.connection?.uid == uid) _state.update { it.copy(reconciling = false) }
            }
        }
    }
    fun refreshQueueCache(clear: Boolean = false) {
        val uid = _state.value.connection?.uid ?: return
        val cache = queueCache ?: return
        viewModelScope.launch {
            try {
                val prefix = OpenRouterIdentity.digest(uid) + "_"
                if (clear) cache.clearForConnection(prefix)
                val count = cache.countForConnection(prefix)
                if (_state.value.connection?.uid == uid) _state.update { it.copy(queueCacheCount = count) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update { it.copy(queueCacheCount = null) }
            }
        }
    }
    fun inheritLegacyDefaults() {
        val uid = _state.value.connection?.uid ?: return
        viewModelScope.launch {
            try {
                repository.migrateLegacyDefaults(uid)
                selectConnection(uid)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update { it.copy(saveError = true) }
            }
        }
    }
    fun freshNextRequest() {
        _state.value.connection?.uid?.let { dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterFreshRequests.request(it) }
    }
    fun safeDiagnostics(): String = buildString {
        val current = _state.value
        appendLine("OpenRouter connection diagnostics")
        appendLine("Endpoint: " + runCatching { java.net.URI(current.connection?.apiUrl.orEmpty()).host }.getOrNull().orEmpty())
        appendLine("Authentication: " + if (current.unlocked) "verified this session" else "unvalidated")
        appendLine("Last result: " + (current.failure?.name ?: "none"))
        appendLine("Verified at: " + (current.snapshot?.fetchedAt ?: "never"))
    }
    fun loadProviders() {
        val before = _state.value
        if (!before.unlocked || before.providersLoading) return
        val key = activeKey
        _state.update { it.copy(providersLoading = true) }
        viewModelScope.launch {
            try {
                val entries = (account.objectResource(before.connection!!.apiUrl, key, "providers")["data"] as? kotlinx.serialization.json.JsonArray).orEmpty()
                    .mapNotNull { it as? JsonObject }.filter { !it.text("slug").isNullOrBlank() }.take(300)
                if (_state.value.revision == before.revision) _state.update { it.copy(providers = entries, providersLoading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (_state.value.revision == before.revision) _state.update { it.copy(providersLoading = false, catalogError = true) }
            }
        }
    }
    fun connectAccountReadAccess(credential: String) = saveManagementAccess(credential)

    fun saveManagementAccess(replacement: String? = null) {
        val uid = _state.value.connection?.uid ?: return
        if (_state.value.accountReadLoading) return
        val session = ++readSession
        _state.update { it.copy(accountReadLoading = true, accountReadError = false) }
        accountReadJob = viewModelScope.launch {
            try {
                checkNotNull(management).save(uid, replacement)
                if (session == readSession) _state.update { it.copy(accountReadLoading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (session == readSession) _state.update { it.copy(accountReadLoading = false, accountReadError = true) }
            }
        }
    }

    fun removeManagementAccess() {
        val uid = _state.value.connection?.uid ?: return
        clearAccountReadSession()
        accountReadJob = viewModelScope.launch {
            try {
                management?.remove(uid)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update { it.copy(accountReadError = true) }
            }
        }
    }

    fun readSavedAccount() {
        val uid = _state.value.connection?.uid ?: return
        if (_state.value.accountReadLoading || !_state.value.managementAssociated) return
        val session = ++readSession
        _state.update { it.copy(accountReadLoading = true, accountReadError = false) }
        accountReadJob = viewModelScope.launch {
            try {
                val snapshot = walletRefresh?.readExplicit(uid)
                val activity = management?.readActivity(uid)
                if (session == readSession) {
                    _state.update {
                        it.copy(
                            savedWallet = snapshot ?: it.savedWallet,
                            accountActivity = activity,
                            accountReadAt = System.currentTimeMillis(),
                            accountReadLoading = false,
                            accountReadError = snapshot == null
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (session == readSession) _state.update { it.copy(accountReadLoading = false, accountReadError = true) }
            }
        }
    }
    fun clearAccountReadSession() {
        readSession++
        accountReadJob?.cancel()
        _state.update { it.copy(wallet = null, accountActivity = null, accountReadAt = null, accountReadLoading = false, accountReadError = false) }
    }

    // Only the Batch screen collects this flow. Do not load feature settings on account setup.
    internal val batchFeatures by lazy { connections.observeFeatureSettings() }

    internal fun stageResearch(plan: BatchResearchPlan, expected: String, revision: String): Boolean {
        val current = _state.value
        if (draftLoadFailed || !current.unlocked || draftOwner != revision || current.revision != revision || current.batchLoading || current.batchUnconfirmed) return false
        val rows = runCatching { plan.prompts() }.getOrNull() ?: return false
        if (!_batchText.compareAndSet(expected, rows)) return false
        clearAcquisition()
        _batchSources.value = emptyMap()
        acquisition = BatchAcquisition(plan.level, plan.saved())
        _researchDraft.value = plan
        _batchDraft.value = _batchDraft.value.copy(name = "Research · " + plan.objective.take(60), level = plan.level)
        _state.update { it.copy(batchExecution = BatchExecution.PRIVATE, batchNotice = "Review your research tasks before searching.") }
        autoSaveDraft()
        return true
    }

    private fun clearAcquisition() {
        preparation?.cancel()
        preparation = null
        acquisition = null
        _researchDraft.value = null
        _preparingSources.value = null
        _readyForReview.value = null
        _state.update { it.copy(batchSearchIssue = null) }
    }

    internal fun resetBatchSearch(revision: String) {
        val state = _state.value
        if (state.revision != revision || !state.unlocked || state.batchLoading || state.batchUnconfirmed || state.batchSearchIssue == null) return
        acquisition = _researchDraft.value?.let { BatchAcquisition(it.level, it.saved()) }
        _state.update { it.copy(batchNotice = "Ready to search again.", batchSearchIssue = null) }
        autoSaveDraft()
    }

    internal fun cancelAcquisition() {
        preparation?.cancel()
    }

    internal fun consumeAutoReview() {
        _readyForReview.value = null
    }

    internal fun prepareBatchEvidence(text: String, level: Int, revision: String) {
        val before = _state.value
        val connection = before.connection ?: return
        val runner = batchRunner ?: return
        if (draftOwner != revision || before.revision != revision || !before.canSubmitBatch) return
        if (_batchText.value != text || preparation?.isActive == true || level !in 0..5) return
        val plan = _researchDraft.value
        if (plan != null && (plan.level != level || plan.prompts() != text)) return
        val work = try {
            acquisition?.resumeAt(level) ?: BatchAcquisition(level, plan?.saved())
        } catch (problem: BatchPreparationIssue) {
            _state.update { it.copy(batchNotice = null, batchSearchIssue = problem.notice) }
            return
        }
        val owner = attempt
        fun live() = owner == attempt &&
            _state.value.revision == revision &&
            _state.value.unlocked &&
            _state.value.connection?.uid == connection.uid &&
            draftOwner == revision &&
            _batchText.value == text
        draftWrite?.cancel()
        _preparingSources.value = "Preparing sources…"
        _state.update { it.copy(batchLoading = true, batchError = false, batchNotice = null, batchSearchIssue = null) }
        preparation = viewModelScope.launch {
            var notice = "Research stopped. Review your draft to resume."
            var searchIssue = true
            try {
                val storage = checkNotNull(workspace)
                acquisition = work
                storage.save(revision, checkpoint())
                check(live())
                val prepared = runner.prepare(text, work, connection.uid) { snapshot, status ->
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    check(live())
                    _preparingSources.value = status
                    val previous = acquisition
                    acquisition = snapshot
                    if (previous != snapshot) storage.save(revision, checkpoint())
                }
                ensureActive()
                check(live() && _state.value.batchExecution == before.batchExecution)
                val enriched = prepared.referencesForRows(_batchSources.value)
                val updated = checkpoint(prepared.text).copy(rowSources = enriched, acquisition = null)
                storage.save(revision, updated)
                ensureActive()
                check(live())
                acquisition = null
                _researchDraft.value = null
                _batchSources.value = enriched
                _batchText.value = prepared.text
                _batchDirty.value = false
                notice = prepared.summary
                searchIssue = false
                _readyForReview.value = prepared.text
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (problem: BatchPreparationIssue) {
                notice = problem.notice
            } catch (conflict: BatchDraftConflict) {
                searchIssue = false
                notice = conflict.message.orEmpty()
            } catch (_: Exception) {
                notice = "Couldn’t prepare sources. Check your AI profile, tool permissions and connection. Nothing was submitted."
            } finally {
                if (owner == attempt && _state.value.revision == revision) {
                    _preparingSources.value = null
                    _state.update {
                        it.copy(
                            batchLoading = false,
                            batchSearchIssue = notice.takeIf { searchIssue },
                            batchNotice = notice.takeUnless { searchIssue }
                        )
                    }
                }
            }
        }
    }

    private fun resetBatchSession() {
        clearAcquisition()
        draftWrite?.cancel()
        draftOwner = null
        _batchDirty.value = false
        _batchDraft.value = BatchDraftInfo()
        _batchParts.value = emptyMap()
        _batchSources.value = emptyMap()
        uncertainPlan = false
        draftLoadFailed = false
        _batchText.value = ""
    }

    internal suspend fun restoreBatchDraft(revision: String): Boolean {
        if (draftOwner == revision && !draftLoadFailed) return true
        val before = _batchText.value
        val storage = workspace ?: return false
        try {
            val saved = storage.restore(revision)
            val parts = storage.parts(revision)
            val state = _state.value
            if (state.revision != revision || !state.unlocked || state.batchLoading) return false
            _batchParts.value = parts
            draftOwner = revision
            draftLoadFailed = false
            if (saved != null && before.isEmpty() && _batchText.value.isEmpty()) {
                val recovered = saved.acquisition?.research?.restore()
                check(recovered == null || recovered.prompts() == saved.text)
                acquisition = saved.acquisition
                _researchDraft.value = recovered
                _batchDraft.value = saved.info
                _batchText.value = saved.text
                _batchSources.value = saved.references()
                uncertainPlan = saved.planner
                _state.update {
                    it.copy(
                        batchExecution = BatchExecution.PRIVATE,
                        unconfirmedRequests = saved.pending,
                        batchNotice = if (saved.pending > 0) "Check the last submission in Jobs." else "Draft recovered on this device."
                    )
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            if (_state.value.revision == revision) {
                draftOwner = null
                draftLoadFailed = true
            }
        }
        return draftOwner == revision && !draftLoadFailed
    }

    internal fun updateBatchDraft(name: String, modelId: String?, level: Int, outputTokens: Int) {
        if (!_state.value.unlocked || _state.value.batchLoading || _state.value.batchUnconfirmed) return
        val info = BatchDraftInfo(name.take(80), modelId, level.coerceIn(0, 5), outputTokens.coerceIn(1, 1_000_000))
        if (_batchDraft.value == info) return
        _batchDraft.value = info
        autoSaveDraft()
    }

    private fun checkpoint(text: String = _batchText.value, pending: Int = 0, planner: Boolean = false) =
        BatchCheckpoint(text, _batchDraft.value, pending = pending, planner = planner, acquisition = acquisition, rowSources = _batchSources.value)

    private fun autoSaveDraft() {
        val revision = _state.value.revision ?: return
        if (draftOwner != revision || !_state.value.unlocked || _state.value.batchLoading || _state.value.batchUnconfirmed) return
        _batchDirty.value = true
        draftWrite?.cancel()
        draftWrite = viewModelScope.launch {
            if (_batchText.value.isNotBlank()) kotlinx.coroutines.delay(180)
            saveBatchDraft()
        }
    }

    internal fun flushBatchDraft() {
        if (_state.value.batchLoading || draftOwner == null || !_state.value.unlocked) return
        draftWrite?.cancel()
        draftWrite = viewModelScope.launch { saveBatchDraft() }
    }

    internal suspend fun saveBatchDraft(): Boolean {
        val current = _state.value
        val revision = current.revision ?: return false
        if (draftOwner != revision || !current.unlocked || current.batchLoading) return false
        if (!_batchDirty.value) return true
        return try {
            val snapshot = checkpoint(pending = current.unconfirmedRequests, planner = uncertainPlan)
            checkNotNull(workspace).save(revision, snapshot)
            val saved = _state.value.revision == revision &&
                snapshot.text == _batchText.value &&
                snapshot.info == _batchDraft.value &&
                snapshot.rowSources == _batchSources.value &&
                snapshot.pending == _state.value.unconfirmedRequests
            if (saved) _batchDirty.value = false
            saved
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (conflict: BatchDraftConflict) {
            if (_state.value.revision == revision) _state.update { it.copy(batchNotice = conflict.message, batchSearchIssue = null) }
            false
        } catch (_: Exception) {
            if (_state.value.revision == revision) _state.update { it.copy(batchNotice = "Couldn’t save the draft. Keep Batch open and try again.") }
            false
        }
    }

    private fun canResumeQueue(state: OpenRouterWorkspaceState): Boolean =
        state.unlocked &&
            state.settings.batchingEnabled &&
            !state.stale &&
            !state.batchUnconfirmed &&
            !state.loading &&
            !state.saving &&
            !state.validating &&
            state.snapshot?.expired == false &&
            !state.hasConnectionDraft(_draftKey.value)

    internal fun controlPrivateBatch(ids: Set<String>, resume: Boolean) {
        val state = _state.value
        val revision = state.revision ?: return
        val uid = state.connection?.uid ?: return
        val queue = privateQueue ?: return
        if (!state.unlocked || state.batchLoading || ids.isEmpty() || (resume && !canResumeQueue(state))) return
        val jobs = state.batches.filter { it.privateBatch && !it.finished && it.id in ids }
        viewModelScope.launch {
            try {
                for (job in jobs) {
                    if (_state.value.revision != revision || !_state.value.unlocked) break
                    if (resume && job.status == "paused") {
                        val features = connections.getFeatureSettings()
                        val live = _state.value
                        if (live.revision != revision || live.connection?.uid != uid || live.batchLoading || !canResumeQueue(live)) break
                        if (!features.openRouterBatchProcessing || features.spendBudget.enforced) break
                        queue.resumeJob(uid, revision, job.id)
                    }
                    if (!resume && job.status in setOf("waiting", "in_progress")) queue.pause(revision, job.id)
                }
                refreshPrivateJobs()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                if (_state.value.revision == revision) _state.update { it.copy(batchNotice = "Couldn’t update the private queue. Refresh this run.") }
            }
        }
    }

    internal suspend fun batchCleanup(id: String): Boolean? {
        val state = _state.value
        val revision = state.revision ?: return null
        if (!state.unlocked || id !in _batchParts.value) return null
        return followUp?.remoteDeleted(revision, id)
    }

    internal fun editBatchText(
        value: String,
        expected: String = _batchText.value,
        revision: String? = _state.value.revision,
        references: Map<String, String>? = null
    ): Boolean {
        val current = _state.value
        if (current.revision != revision || current.batchLoading || current.batchUnconfirmed) return false
        if (value.length > dev.chungjungsoo.gptmobile.data.openrouter.BATCH_MODE_MAX_CHARS) return false
        if (!_batchText.compareAndSet(expected, value)) return false
        val previous = _batchSources.value
        val sources = references ?: editedBatchSources(expected, value, previous)
        val rows = batchOriginals(value)
        val next = sources.filterKeys { it in rows }.mapValues { it.value.take(512) }
        // Saving an unchanged list must not silently reset an interrupted search or its usage.
        if (value == expected && next == previous) return true
        _batchSources.value = next
        if (value != expected || _researchDraft.value != null) clearAcquisition()
        autoSaveDraft()
        return true
    }

    // A retry or a result used as a prompt starts a new submission. Never inherit a price override.
    internal fun stageBatchResults(text: String, expected: String, revision: String, references: Map<String, String> = emptyMap()): Boolean {
        if (!_state.value.unlocked || !editBatchText(text, expected, revision, references)) return false
        selectBatchExecution(BatchExecution.PRIVATE)
        return true
    }

    internal fun resolveBatchSubmission(revision: String, alreadySubmitted: Boolean) {
        val current = _state.value
        if (current.revision != revision || current.batchLoading || !current.unlocked || !current.batchUnconfirmed) return
        if (!uncertainPlan) {
            val text = _batchText.value
            val next = reconcileBatchDraft(text, current.unconfirmedRequests, alreadySubmitted)
            _batchSources.value = remainingBatchSources(text, next, _batchSources.value)
            _batchText.value = next
        }
        uncertainPlan = false
        _state.update {
            it.copy(
                unconfirmedRequests = 0,
                batchNotice = if (alreadySubmitted) "Skipped the unconfirmed job. Review the remaining prompts." else "Prompts kept for review. Nothing was sent."
            )
        }
        autoSaveDraft()
    }

    internal fun selectBatchExecution(execution: BatchExecution) {
        _state.update {
            if (it.batchLoading || it.batchUnconfirmed || !it.unlocked) it else it.copy(batchExecution = execution)
        }
    }

    internal fun submitBatch(review: BatchModeReview, text: String) {
        if (review.planner) {
            if (review.jobs != 1 || text.isBlank() || text.lines().size != 1) return
        } else if (text != _batchText.value || _researchDraft.value != null) {
            return
        }
        if (draftLoadFailed || (privateQueue != null && draftOwner != review.revision)) {
            _state.update { it.copy(batchNotice = "Wait for the saved draft to load, then review again.") }
            return
        }
        val before = _state.value
        val connection = before.connection ?: return
        if (before.batchLoading || before.revision != review.revision || before.batchExecution != review.execution) return
        if (!before.canSubmitBatch || _draftKey.value.isNotBlank()) {
            _state.update { it.finishBatchSubmission("Refresh your model prices and review the batch again.") }
            return
        }
        val key = activeKey
        val credentials = committedCredentials
        val ticket = attempt
        val snapshot = checkpoint()
        val plan = BatchRunPlan(review, text, rowSources = if (review.planner) emptyMap() else snapshot.rowSources)
        draftWrite?.cancel()
        _state.update { it.copy(batchLoading = true, batchNotice = null, batchError = false) }
        viewModelScope.launch {
            var dispatched = 0
            var localIssue = false
            var dispatch: BatchWorkspace.Dispatch? = null
            fun current() = _state.value.revision == review.revision && _state.value.connection?.uid == connection.uid
            try {
                val discounted = review.execution == BatchExecution.DISCOUNTED
                if (!discounted) {
                    withContext(Dispatchers.IO) { checkNotNull(privateQueue).store.requireSpace(review.revision, review.jobs, connection.uid) }
                }
                if (discounted && followUp?.canTrackDiscounted(review.revision, review.jobs) != true) {
                    if (current()) _state.update { it.finishBatchSubmission("No room for these results. Delete old discounted jobs or use Private Batch.") }
                    return@launch
                }
                val storage = checkNotNull(workspace)
                check(current() && ticket == attempt && _state.value.unlocked)
                // Commit edits or a just-resolved pending checkpoint before claiming this generation.
                if (_batchDirty.value) storage.save(review.revision, snapshot)
                val owner = storage.beginDispatch(review.revision)
                dispatch = owner
                var completed = 0
                val partLimit = if (discounted) before.settings.batchSize else minOf(before.settings.batchSize, 100)
                dispatchBatchPlan(review, text, partLimit, send = { part ->
                    dispatched = 0
                    val saved = repository.loadSettings(connection.uid)
                    val features = connections.getFeatureSettings()
                    ensureActive()
                    val live = _state.value
                    check(current() && ticket == attempt && live.unlocked && !live.dirty && !live.stale)
                    check(!live.hasConnectionDraft(_draftKey.value) && !live.validating && live.snapshot?.expired == false)
                    check(saved.apiKey == credentials && saved.baseUrl == connection.apiUrl && saved.copy(apiKey = "") == before.settings)
                    check(live.catalogAt == before.catalogAt && !live.catalogError && !live.catalogLoading)
                    check(batchPriceLifetimeMs(live.catalogAt) > 0)
                    check(review.level != 5 || features.ultraIntelligenceEnabled)
                    check(live.batchExecution == review.execution && !localIssue)
                    dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.requireUnprotectedTransport()
                    val effective = saved.forBatch(review.execution)
                    submitReviewedBatch(
                        review,
                        part,
                        effective,
                        live.revision,
                        if (discounted) live.discountedCatalog else live.catalog,
                        features.openRouterBatchProcessing,
                        features.spendBudget.enforced
                    ) { model, rows ->
                        // An interrupted submission is held for reconciliation before any replay.
                        storage.save(
                            review.revision,
                            snapshot.copy(text = _batchText.value, pending = rows.size, planner = review.planner, rowSources = _batchSources.value),
                            owner
                        )
                        ensureActive()
                        check(current() && ticket == attempt && _state.value.unlocked)
                        when (review.execution) {
                            BatchExecution.PRIVATE -> checkNotNull(privateQueue).enqueue(connection.uid, review, part)
                            BatchExecution.DISCOUNTED -> {
                                val client = OpenRouterBatchClient(
                                    key,
                                    baseUrl = effective.baseUrl,
                                    policy = requireNotNull(effective.routing),
                                    noRemoteStorage = effective.noRemoteResponseStorage
                                )
                                client.submit(model = model, requests = rows, onDispatch = { dispatched = rows.size })
                            }
                        }
                    }
                }, accepted = { receipt, part, remaining ->
                    dispatched = 0
                    if (discounted) {
                        try {
                            // Finish tracking an acknowledged charge even if the user leaves this connection.
                            withContext(NonCancellable) {
                                checkNotNull(followUp).record(connection.uid, review.revision, receipt.id, part, review.alerts, review, discounted = true, acknowledgement = receipt)
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            localIssue = true
                        }
                    }
                    val next = if (review.planner) snapshot.text else remaining
                    val nextSources = remainingBatchSources(snapshot.text, next, snapshot.rowSources)
                    completed++
                    try {
                        withContext(NonCancellable) {
                            val record = plan.receipt(receipt.id, completed, part)
                            storage.record(review.revision, record)
                            storage.save(review.revision, snapshot.copy(text = next, rowSources = nextSources), owner)
                            if (current()) _batchParts.update { it + (receipt.id to record) }
                        }
                    } catch (_: Exception) {
                        localIssue = true
                    }
                    check(current())
                    _batchSources.value = nextSources
                    _batchText.value = next
                    _batchDirty.value = localIssue
                    _state.update {
                        it.copy(
                            batches = (listOf(receipt) + it.batches.filterNot { row -> row.id == receipt.id }).take(300),
                            pendingListings = if (!discounted) it.pendingListings else (it.pendingListings + (receipt.id to android.os.SystemClock.elapsedRealtime())).entries.toList().takeLast(100).associate { entry -> entry.toPair() },
                            batchNotice = "$completed of ${review.jobs} jobs accepted."
                        )
                    }
                })
                if (current()) {
                    _state.update {
                        it.finishBatchSubmission(
                            "$completed of ${review.jobs} jobs " + if (discounted) "submitted." else "queued on this device.",
                            localIssue = localIssue
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (conflict: BatchDraftConflict) {
                if (current()) _state.update { it.finishBatchSubmission(conflict.message.orEmpty()).copy(batchSearchIssue = null) }
            } catch (error: Exception) {
                if (current()) {
                    val failure = batchSubmissionFailure(error, dispatched)
                    uncertainPlan = review.planner && failure.unconfirmedRequests > 0
                    try {
                        dispatch?.let { owner ->
                            workspace?.save(review.revision, checkpoint(pending = failure.unconfirmedRequests, planner = uncertainPlan), owner)
                        }
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        // A pending marker may still be on disk. Retry this exact resolution on flush
                        // or before the next dispatch, without resending the original request.
                        if (current()) _batchDirty.value = true
                        localIssue = true
                    }
                    if (!current()) return@launch
                    _state.update { it.finishBatchSubmission(failure.notice, failure.unconfirmedRequests, localIssue) }
                }
            } finally {
                dispatch?.let { workspace?.endDispatch(it) }
            }
        }
    }

    private fun checkArchive(access: PreviousBatchAccess): PrivateBatchQueue {
        val state = _state.value
        check(access.valid && state.unlocked && access.uid == state.connection?.uid && access.revision == state.revision)
        return checkNotNull(privateQueue)
    }

    internal suspend fun previousPrivateJobs(access: PreviousBatchAccess): List<PrivateJob> = withContext(Dispatchers.IO) {
        checkArchive(access).store.previousJobs(access.uid, access.revision).also { checkArchive(access) }
    }

    internal suspend fun previousPrivateResults(access: PreviousBatchAccess, job: PrivateJob): Pair<String, BatchHistory> = withContext(Dispatchers.IO) {
        val store = checkArchive(access).store
        check(job.done && job in store.previousJobs(access.uid, access.revision))
        val json = checkNotNull(store.export(job.revision, job.id))
        val history = store.history(job.revision, job.id)
        val restored = workspace?.recoverPrivateRows(job.revision, job.id, json, history) ?: (json to history)
        checkArchive(access)
        restored
    }

    internal suspend fun removePreviousPrivateJob(access: PreviousBatchAccess, job: PrivateJob) = withContext(Dispatchers.IO) {
        val queue = checkArchive(access)
        check(job in queue.store.previousJobs(access.uid, access.revision))
        checkArchive(access)
        if (job.done) {
            workspace?.forget(job.revision, job.id)
            queue.store.forget(job.revision, job.id)
        } else {
            // Preserve completed answers and ambiguous charges for review before any deletion.
            queue.cancel(job.revision, job.id)
        }
    }

    internal suspend fun batchHistory(id: String): BatchHistory {
        val before = _state.value
        val revision = before.revision ?: return BatchHistory()
        if (!before.unlocked || before.batches.none { it.id == id }) return BatchHistory()
        return try {
            val history = if (before.batches.any { it.id == id && it.privateBatch }) {
                privateQueue?.store?.history(revision, id)
            } else {
                followUp?.history(revision, id)
            }
            history?.takeIf { _state.value.revision == revision && _state.value.unlocked } ?: BatchHistory()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            BatchHistory()
        }
    }

    internal suspend fun refreshPrivateJobs() {
        val before = _state.value
        val revision = before.revision ?: return
        if (!before.unlocked || before.batchLoading) return
        try {
            val local = withContext(Dispatchers.IO) { privateQueue?.store?.jobs(revision).orEmpty() }
            _state.update {
                if (!it.unlocked || it.revision != revision || it.batchLoading || it.batches != before.batches) {
                    it
                } else {
                    it.copy(batches = mergeBatchJobs(local, it.batches.filterNot { row -> row.privateBatch }))
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            _state.update { if (it.revision == revision) it.copy(batchError = true) else it }
        }
    }

    fun refreshBatches() {
        val before = _state.value
        val revision = before.revision ?: return
        if (!before.unlocked || before.batchLoading || before.stale || before.snapshot?.expired != false) return
        val key = activeKey
        _state.update { it.copy(batchLoading = true) }
        viewModelScope.launch {
            try {
                val connection = requireNotNull(before.connection)
                val features = connections.getFeatureSettings()
                val live = _state.value
                if (live.revision != revision || !live.unlocked || live.stale || live.snapshot?.expired != false || !features.openRouterBatchProcessing) {
                    _state.update { if (it.revision == revision) it.copy(batchLoading = false) else it }
                    return@launch
                }
                if (before.batchUpdatedAt == null && !features.spendBudget.enforced && canResumeQueue(live)) {
                    privateQueue?.resume(connection.uid, revision)
                    followUp?.resumeDiscounted(connection.uid, revision)
                }
                val client = OpenRouterBatchClient(key, baseUrl = connection.apiUrl)
                val remote = try {
                    client.list(100)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                val local = withContext(Dispatchers.IO) { privateQueue?.store?.jobs(revision).orEmpty() }
                val archived = followUp?.archived(revision).orEmpty()
                val listed = archived + remote.orEmpty()
                val missing = if (remote == null) {
                    before.pendingListings
                } else {
                    dev.chungjungsoo.gptmobile.data.openrouter.pendingBatchListings(
                        before.pendingListings,
                        listed,
                        android.os.SystemClock.elapsedRealtime()
                    )
                }
                val pending = before.batches.filter { !it.privateBatch && (remote == null || it.id in missing) }
                _state.update {
                    if (it.revision != revision || !it.unlocked) {
                        it
                    } else {
                        it.copy(
                            batches = mergeBatchJobs(local, listed + pending),
                            pendingListings = missing,
                            batchLoading = false,
                            batchError = remote == null,
                            batchUpdatedAt = System.currentTimeMillis()
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (_state.value.revision == revision) _state.update { it.copy(batchLoading = false, batchError = true) }
            }
        }
    }
    fun cancelBatch(id: String, delete: Boolean = false) {
        val before = _state.value
        val revision = before.revision ?: return
        val job = before.batches.singleOrNull { it.id == id } ?: return
        if (!before.unlocked || before.batchLoading) return
        if (!delete && !job.canRequestCancellation) return
        if (delete && !job.finished) return
        val key = activeKey
        _state.update { it.copy(batchLoading = true) }
        viewModelScope.launch {
            try {
                val client = dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterBatchClient(key, baseUrl = before.connection!!.apiUrl)
                if (job.privateBatch) {
                    val queue = checkNotNull(privateQueue)
                    if (delete) queue.store.forget(revision, id) else queue.cancel(revision, id)
                } else if (delete) {
                    if (followUp?.remoteDeleted(revision, id) != true) {
                        try {
                            client.delete(id)
                        } catch (failure: dev.chungjungsoo.gptmobile.data.openrouter.BatchHttpException) {
                            if (failure.status !in setOf(404, 410) || followUp?.savedExport(revision, id) == null) throw failure
                            _state.update {
                                if (it.revision == revision) it.copy(batchNotice = "Remote copy unavailable. Removed the saved results from this device.") else it
                            }
                        }
                    }
                    try {
                        followUp?.forget(revision, id)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        _state.update { if (it.revision == before.revision) it.copy(batchNotice = "Job deleted. Local cleanup failed.") else it }
                    }
                } else {
                    val notice = try {
                        client.cancel(id)
                        "Cancellation requested. Check Jobs for the final status. Finished requests may still be billed."
                    } catch (failure: dev.chungjungsoo.gptmobile.data.openrouter.BatchHttpException) {
                        when (failure.status) {
                            403 -> "OpenRouter did not allow cancellation for this account or key. The job may still run."
                            409 -> "The provider cannot cancel this job or it has already finished. Check its updated status."
                            else -> throw failure
                        }
                    }
                    _state.update { if (it.revision == revision) it.copy(batchNotice = notice) else it }
                }
                if (delete) {
                    try {
                        workspace?.forget(revision, id)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        _state.update { if (it.revision == revision) it.copy(batchNotice = "Job deleted. Couldn’t remove its local run details.") else it }
                    }
                }
                if (_state.value.revision == before.revision) {
                    if (delete) _batchParts.update { it - id }
                    _state.update {
                        it.copy(
                            batchLoading = false,
                            batches = if (delete) it.batches.filterNot { row -> row.id == id } else it.batches,
                            pendingListings = it.pendingListings - id
                        )
                    }
                    if (job.privateBatch) refreshPrivateJobs() else refreshBatches()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (_state.value.revision == before.revision) _state.update { it.copy(batchLoading = false, batchError = true) }
            }
        }
    }
    suspend fun exportBatch(id: String): String? {
        val before = _state.value
        if (!before.unlocked) return null
        val connection = before.connection ?: return null
        val job = before.batches.singleOrNull { it.id == id } ?: return null
        val revision = before.revision ?: return null
        if (!job.hasResults && !job.mayHavePartialResults) return null
        val ticket = attempt
        fun current(state: OpenRouterWorkspaceState) = ticket == attempt &&
            state.unlocked &&
            state.revision == before.revision &&
            state.connection?.uid == connection.uid &&
            job in state.batches
        return try {
            if (job.privateBatch) {
                val output = withContext(Dispatchers.IO) { privateQueue?.store?.export(revision, id) }
                return output?.takeIf { current(_state.value) }
            }
            val client = OpenRouterBatchClient(activeKey, baseUrl = connection.apiUrl)
            followUp?.savedExport(revision, id)?.let { return it.takeIf { current(_state.value) } }
            val features = connections.getFeatureSettings()
            val live = _state.value
            if (!current(live) || live.stale || live.snapshot?.expired != false || !features.openRouterBatchProcessing) return null
            val result = try {
                client.download(job)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // The completion worker may have saved and removed the remote copy while we were reading.
                val saved = followUp?.savedExport(revision, id) ?: throw failure
                return saved.takeIf { current(_state.value) }
            }
            if (!current(_state.value)) return null
            if (job.mayHavePartialResults) {
                val partial = withContext(Dispatchers.Default) { result.partialJson(job) }
                return partial?.takeIf { current(_state.value) }
            }
            val output = withContext(Dispatchers.Default) { result.exportJson(job) } ?: return null
            if (current(_state.value) && followUp?.archiveDiscounted(revision, result, client) == false) {
                _state.update { if (current(it)) it.copy(batchNotice = "Results downloaded. Remote cleanup is pending.") else it }
            }
            output.takeIf { current(_state.value) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: dev.chungjungsoo.gptmobile.data.openrouter.BatchDownloadLimit) {
            _state.update {
                if (current(it)) it.copy(batchNotice = "Results exceed the device download limit. Open the batch in OpenRouter to retrieve them.") else it
            }
            null
        } catch (_: Exception) {
            _state.update { if (current(it)) it.copy(batchError = true) else it }
            null
        }
    }
    fun hideAmounts() {
        _state.update { it.copy(hideAmounts = !it.hideAmounts) }
    }
    private fun fail(failure: AccountFailure) {
        _state.update { it.copy(failure = failure, validating = false, loading = false) }
    }
    override fun onCleared() {
        clearAccountReadSession()
        activeKey = ""
        committedCredentials = ""
        _draftKey.value = ""
        clearAcquisition()
        _batchText.value = ""
        super.onCleared()
    }
}

data class OpenRouterWorkspaceState(
    val connections: List<ProviderConnection> = emptyList(),
    val connection: ProviderConnection? = null,
    val profiles: List<PlatformV2> = emptyList(),
    val tab: OpenRouterTab = OpenRouterTab.SETUP,
    val access: OpenRouterAccess = OpenRouterAccess(),
    val revision: String? = null,
    val settings: OpenRouterSettings = OpenRouterSettings(apiKey = ""),
    val draft: OpenRouterSettings = settings,
    val endpointDraft: String = OpenRouterIdentity.endpoints.first(),
    val nameDraft: String = "",
    val loading: Boolean = true,
    val validating: Boolean = false,
    val failure: AccountFailure? = null,
    val snapshot: OpenRouterKeySnapshot? = null,
    val stale: Boolean = false,
    val keyCount: Int = 0,
    val saving: Boolean = false,
    val saveError: Boolean = false,
    val saved: Boolean = false,
    val hideAmounts: Boolean = false,
    val catalog: List<OpenRouterModelItem> = emptyList(),
    val catalogAt: Long? = null,
    val catalogLoading: Boolean = false,
    val catalogError: Boolean = false,
    val endpoints: JsonObject? = null,
    val endpointLoading: Boolean = false,
    val endpointModel: String? = null,
    val endpointAt: Long? = null,
    val receipts: List<dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterReceipt> = emptyList(),
    val reconciling: Boolean = false,
    val providers: List<JsonObject> = emptyList(),
    val providersLoading: Boolean = false,
    val wallet: JsonObject? = null,
    val savedWallet: dev.chungjungsoo.gptmobile.data.openrouter.account.SettingsHomeWalletSnapshot? = null,
    val managementSaved: Boolean = false,
    val managementAssociated: Boolean = false,
    val accountActivity: kotlinx.serialization.json.JsonArray? = null,
    val accountReadLoading: Boolean = false,
    val accountReadError: Boolean = false,
    val accountReadAt: Long? = null,
    val batches: List<dev.chungjungsoo.gptmobile.data.openrouter.BatchMeta> = emptyList(),
    val batchExecution: BatchExecution = BatchExecution.PRIVATE,
    val batchLoading: Boolean = false,
    val batchNotice: String? = null,
    val batchSearchIssue: String? = null,
    val unconfirmedRequests: Int = 0,
    val pendingListings: Map<String, Long> = emptyMap(),
    val batchError: Boolean = false,
    val batchUpdatedAt: Long? = null,
    val legacyDefaults: Boolean = false,
    val queueCacheCount: Int? = null,
    val batchOffers: List<OpenRouterModelItem>? = null,
    val batchOfferError: Boolean = false
) {
    internal val discountedCatalog: List<OpenRouterModelItem> get() = if (batchOffers.isNullOrEmpty()) catalog else catalog + batchOffers
    val batchUnconfirmed: Boolean get() = unconfirmedRequests > 0
    val unlocked: Boolean get() = access.unlocked(revision)
    internal fun hasConnectionDraft(key: String): Boolean =
        dirty || key.isNotBlank() || (connection != null && endpointDraft != connection.apiUrl)

    internal fun finishBatchSubmission(notice: String, unconfirmed: Int = unconfirmedRequests, localIssue: Boolean = false) = copy(
        batchLoading = false,
        batchExecution = BatchExecution.PRIVATE,
        batchNotice = notice + if (localIssue) " Check Jobs. Local history or automatic deletion may be unavailable." else "",
        unconfirmedRequests = unconfirmed
    )

    internal val canSubmitBatch: Boolean
        get() = unlocked &&
            !dirty &&
            !stale &&
            !loading &&
            !validating &&
            !saving &&
            !batchLoading &&
            !batchUnconfirmed &&
            !catalogLoading &&
            !catalogError &&
            catalogAt != null &&
            endpointDraft == connection?.apiUrl &&
            snapshot?.expired == false &&
            batchPriceLifetimeMs(catalogAt) > 0
    val dirty: Boolean get() = settings != draft || nameDraft != connection?.name.orEmpty()
}
