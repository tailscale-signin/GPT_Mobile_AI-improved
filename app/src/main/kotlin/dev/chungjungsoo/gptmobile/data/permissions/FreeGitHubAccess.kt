package dev.chungjungsoo.gptmobile.data.permissions

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.research.researchHash

/** Only the native, broker-backed read tools can carry this scope. No token is a tool argument. */
internal object FreeGitHubAccess {
    private val privateGrant = Regex("""[^:]+:github_private_[0-9a-f]{64}""")

    fun grantId(workspace: GitHubConversationContext): String =
        workspace.connectionUid + ":github_private_" + researchHash(workspace.repository.fullName.lowercase())

    fun isGrant(toolId: String) = privateGrant.matches(toolId)

    fun applies(profile: PlatformV2): Boolean =
        profile.compatibleType == ClientType.FREE ||
            ProviderPrivacyPolicy.forProfile(profile) != null ||
            profile.model.endsWith(":free", true) ||
            profile.model.lowercase() in setOf("openrouter/free", "kilo-auto/free")
}
