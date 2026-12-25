package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAPI
import dev.chungjungsoo.gptmobile.data.pricing.ProviderPricingRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

internal data class CrawlerConnectionObservation(val profile: PlatformV2, val checking: Boolean = false, val observedAt: Long = 0, val message: String = "Connection not checked", val capabilitiesKnown: Boolean = false, val cloudProfiles: Set<String> = emptySet())

@HiltViewModel
class CrawlerIntelligenceSettingsViewModel @Inject constructor(
    private val repository: SettingRepository,
    private val gateway: GatewayAPI,
    internal val pricing: ProviderPricingRepository
) : ViewModel() {
    val profiles = repository.observePlatformV2s().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    private val mutableConnections = MutableStateFlow<Map<String, CrawlerConnectionObservation>>(emptyMap())
    internal val connections = mutableConnections.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) { pricing.hydrate() }
    }

    /** An explicit capability read; opening settings does not contact a model or start a job. */
    fun checkConnection(profile: PlatformV2) {
        if (mutableConnections.value[profile.uid]?.checking == true) return
        mutableConnections.update { it + (profile.uid to CrawlerConnectionObservation(profile, checking = true, message = "Checking Gateway…")) }
        viewModelScope.launch(Dispatchers.IO) {
            var message = "Connection check stopped"
            var observedAt = 0L
            var capabilitiesKnown = false
            var cloudProfiles = emptySet<String>()
            try {
                check(repository.fetchPlatformV2s().singleOrNull { it.uid == profile.uid } == profile) { "The profile changed. Select it again before checking." }
                check(!repository.providerActivationRequired(profile)) { "Confirm this connection in Profiles before checking it." }
                val token = profile.token?.takeIf(String::isNotBlank) ?: profile.providerConnectionUid?.let { repository.getProviderCredentials(it) }
                val config = ProviderRequestConfig(profile.apiUrl, token, profileUid = profile.uid, requestRole = "crawler", allowToolRequests = false, allowReasoning = false)
                val capabilities = withTimeout(8000) { gateway.getCrawlerCapabilities(config, forceRefresh = true) }
                check(repository.fetchPlatformV2s().singleOrNull { it.uid == profile.uid } == profile) { "The profile changed during the check. Check the selected connection again." }
                message = if (capabilities?.supported == true) {
                    capabilitiesKnown = true
                    cloudProfiles = capabilities.cloudProfiles.toSet()
                    "Gateway connected · crawler service available. Generation remains unverified until a job runs."
                } else {
                    "Crawler service unavailable. Update or reconnect this Gateway."
                }
                observedAt = System.currentTimeMillis()
            } catch (_: TimeoutCancellationException) {
                message = "Gateway did not respond. Check its connection and try again."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "Gateway check unavailable. Check the saved connection and its access permissions."
            } finally {
                mutableConnections.update { it + (profile.uid to CrawlerConnectionObservation(profile, observedAt = observedAt, message = message, capabilitiesKnown = capabilitiesKnown, cloudProfiles = cloudProfiles)) }
            }
        }
    }
}
