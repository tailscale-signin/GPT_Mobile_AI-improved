package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.isPrivateDestination
import dev.chungjungsoo.gptmobile.data.network.gateway.validGatewayAvailabilityModel
import java.net.URI

internal object GatewayChatProfilePolicy {
    /** An explicitly selected Gateway route remains selected while its server is offline. */
    fun explicitlyExclusive(profile: PlatformV2, connections: Set<String>): Boolean =
        configured(profile) && dev.chungjungsoo.gptmobile.data.network.gateway.gatewayExclusiveConnectionKey(profile.uid, profile.apiUrl) in connections

    /** Discovery is not consent: only an explicit Gateway chat or saved opt-in owns a new turn. */
    fun requiresGatewayOwnership(profile: PlatformV2, connections: Set<String>, explicitGatewayChat: Boolean = false): Boolean =
        configured(profile) && (explicitGatewayChat || explicitlyExclusive(profile, connections))

    /** Gateway speaks the local OpenAI-compatible protocol through these profile types. */
    fun supportsConnection(profile: PlatformV2): Boolean = profile.enabled &&
        profile.uid.isNotBlank() &&
        profile.compatibleType in setOf(ClientType.LLAMA, ClientType.OLLAMA, ClientType.OPENAI, ClientType.CUSTOM) &&
        profile.isPrivateDestination() &&
        runCatching {
            val uri = URI(profile.apiUrl.trimEnd('/'))
            uri.scheme in setOf("http", "https") && !uri.host.isNullOrBlank() && uri.userInfo == null && uri.query == null && uri.fragment == null
        }.getOrDefault(false)

    fun configured(profile: PlatformV2): Boolean = supportsConnection(profile) && validGatewayAvailabilityModel(profile.model)

    fun eligible(profiles: List<PlatformV2>, knownGatewayProfileUids: Set<String>): List<PlatformV2> = profiles.filter { profile ->
        profile.uid in knownGatewayProfileUids && profiles.count { it.uid == profile.uid } == 1 && configured(profile)
    }
}
