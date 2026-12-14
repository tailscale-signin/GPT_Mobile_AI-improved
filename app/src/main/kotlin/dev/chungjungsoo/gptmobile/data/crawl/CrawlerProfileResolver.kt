package dev.chungjungsoo.gptmobile.data.crawl

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.delegation.DelegationPolicyResolver
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.CrawlerIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings
import dev.chungjungsoo.gptmobile.data.model.isPrivateDestination
import java.net.URI

data class CrawlerProfileSelection(val worker: PlatformV2?, val gateway: PlatformV2?, val reason: String?, val deterministic: Boolean = false) {
    override fun toString(): String = "CrawlerProfileSelection(worker=${worker?.uid}, gateway=${gateway?.uid}, deterministic=$deterministic, available=${reason == null})"
}

/** Saved identities select candidates. Only capability negotiation establishes a crawler service. */
object CrawlerProfileResolver {
    fun eligible(profile: PlatformV2, settings: CrawlerIntelligenceSettings, primary: PlatformV2? = null): Boolean {
        val policy = ModelDelegationSettings(enabled = true).withRemoteWorkersAllowed(settings.allowCloudProcessing)
        return profile.model.isNotBlank() &&
            profile.model.length <= 256 &&
            !profile.batchMode &&
            profile.compatibleType != ClientType.LITERT_LM &&
            DelegationPolicyResolver.reasons(profile, policy).isEmpty() &&
            (primary == null || !primary.disableAllTools && !primary.disableRemoteTools)
    }

    fun isGatewayCandidate(profile: PlatformV2): Boolean = profile.enabled &&
        profile.compatibleType in setOf(ClientType.LLAMA, ClientType.OLLAMA) &&
        profile.isPrivateDestination() &&
        runCatching {
            URI(profile.apiUrl.trim()).let { it.scheme in setOf("http", "https") && !it.host.isNullOrBlank() && it.userInfo == null && it.query == null && it.fragment == null }
        }.getOrDefault(false)

    fun resolve(settings: CrawlerIntelligenceSettings, profiles: List<PlatformV2>, primary: PlatformV2? = null): CrawlerProfileSelection {
        val policy = settings.normalized()
        if (!policy.enabled || policy.deterministicOnly) return CrawlerProfileSelection(null, null, null, deterministic = true)
        val unique = profiles.filter { candidate -> profiles.count { it.uid == candidate.uid } == 1 }
        val candidates = unique.filter { eligible(it, policy, primary) }
        val gateways = candidates.filter(::isGatewayCandidate)
        val worker = if (!policy.defaultProfileUid.isNullOrBlank()) {
            candidates.singleOrNull { it.uid == policy.defaultProfileUid }
                ?: return CrawlerProfileSelection(null, null, "The selected crawler AI profile is missing, disabled or restricted.")
        } else {
            gateways.singleOrNull { it.uid == primary?.uid } ?: gateways.singleOrNull()
                ?: return CrawlerProfileSelection(null, null, if (gateways.isEmpty()) "Choose a saved private Gateway profile for crawler AI." else "Choose which saved Gateway profile should process crawler evidence.")
        }
        val gateway = worker.takeIf(::isGatewayCandidate) ?: gateways.singleOrNull { it.uid == primary?.uid } ?: gateways.singleOrNull()
        return CrawlerProfileSelection(worker, gateway, if (gateway == null) "Choose one private Gateway connection to host this crawler profile." else null)
    }
}
