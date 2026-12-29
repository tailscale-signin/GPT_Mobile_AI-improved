package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExecutionOwner
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.LocalToolTransport
import dev.chungjungsoo.gptmobile.data.agent.OwnedAgentTool
import dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect
import dev.chungjungsoo.gptmobile.data.agent.researchCaptureCachingAllowed
import dev.chungjungsoo.gptmobile.data.context.ConfiguredDispatchAuthority
import dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.isPrivateDestination
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayExclusiveTurn
import dev.chungjungsoo.gptmobile.data.permissions.PersonalDataContext
import dev.chungjungsoo.gptmobile.data.privacy.PrivateTurn
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Each profile admits its own tool. Equal scopes only identify interchangeable observations. */
internal class SharedTurnReads(
    private val broker: SharedToolCallBroker,
    private val scope: String,
    private val current: suspend () -> Boolean
) {
    /** Admission for the built-in public search only. Never share a credentialed engine or a crawl. */
    fun publicSearch(resolved: ResolvedAgentTool, identity: String): SharedTurnSearch? {
        val check = resolved.canReuseResult ?: return null
        if (resolved.realToolName != "web_search" ||
            resolved.connectionUid != null ||
            !resolved.shareableReadOnly ||
            resolved.requiresPrivateServiceConsent ||
            resolved.canExecuteArguments != null ||
            resolved.operationEffect != ToolOperationEffect.READ_ONLY
        ) {
            return null
        }
        val definition = resolved.tool.definition
        val key = digest(scope, identity, definition.name, definition.contractSchema.toString(), definition.searchSafeSearchPolicy)
        return SharedTurnSearch(broker, key) {
            val context = currentCoroutineContext()
            context[RequestAuthorizationGuard]?.validate?.invoke()
            context[PrivateTurn.Key] == null && context[GatewayExclusiveTurn] == null && current() && check()
        }
    }

    fun bind(resolved: ResolvedAgentTool, identity: String): AgentTool {
        val tool = resolved.tool
        val check = resolved.canReuseResult ?: return tool
        if (resolved.connectionUid != null && resolved.authorizationIdentity.isNullOrBlank()) return tool
        val definition = tool.definition
        val key = digest(
            scope, identity, resolved.connectionUid, resolved.authorizationIdentity, definition.name,
            definition.contractSchema.toString(), definition.githubSelectedRepository, definition.githubSelectedRef,
            resolved.gitHubPlanningContext?.webOrigin, resolved.nativeGitHubAuthenticated.toString()
        )
        val authorized: suspend () -> Boolean = {
            val context = currentCoroutineContext()
            context[RequestAuthorizationGuard]?.validate?.invoke()
            context[PrivateTurn.Key] == null && context[GatewayExclusiveTurn] == null && current() && check()
        }
        if (resolved.nativeGitHub) {
            val selected = resolved.gitHubPlanningContext ?: return tool
            val target = selected.repository?.fullName ?: return tool
            if (resolved.connectionUid.isNullOrBlank() ||
                resolved.connectionUid != selected.connectionUid ||
                selected.webOrigin.isNullOrBlank() ||
                !target.equals(definition.githubSelectedRepository, true) ||
                resolved.realToolName !in setOf("github_context", "github_pr", "github_read", "github_search") ||
                resolved.realToolName != GitHubOperationTool.operationName(definition.name) ||
                !resolved.shareableReadOnly &&
                resolved.realToolName !in setOf("github_context", "github_pr")
            ) {
                return tool
            }
            val read = SharedGitHubRead(broker, key, identity, definition.name, target, { args ->
                authorized() && resolved.canExecuteArguments?.invoke(args) != false
            })
            return object : OwnedAgentTool, AgentTool by tool {
                init {
                    LocalToolTransport.inherit(this, tool)
                }

                override val executionOwner = (tool as? OwnedAgentTool)?.executionOwner ?: AgentToolExecutionOwner.CLIENT

                override fun withChildBudget(bind: (AgentTool) -> AgentTool): AgentTool =
                    this@SharedTurnReads.bind(resolved.copy(tool = tool.withChildBudget(bind)), identity)

                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult =
                    withContext(read) { tool.execute(callId, arguments) }
            }
        }
        // Never cache a whole credentialed plugin, delegated, or personal result outside
        // its provenance wrapper. Only public, explicitly read-only sources use this path.
        if (!resolved.shareableReadOnly ||
            resolved.canExecuteArguments != null ||
            resolved.requiresPrivateServiceConsent ||
            resolved.operationEffect in setOf(ToolOperationEffect.MUTATION, ToolOperationEffect.VERIFIED_IDEMPOTENT_WRITE) ||
            resolved.connectionUid != null ||
            resolved.realToolName !in setOf("web_search", "read_url", "news", "calculate_expression", "current_date")
        ) {
            return tool
        }
        if (resolved.realToolName == "web_search" || resolved.realToolName == "read_url") {
            return broker.wrapScoped({ webReadScope(key) }, identity, tool, freshness = { arguments ->
                when {
                    resolved.realToolName == "web_search" -> sharedSearchFreshness(arguments)
                    researchCaptureCachingAllowed() -> Long.MAX_VALUE
                    else -> 0L
                }
            }, canReuseResult = authorized)
        }
        return broker.wrap(key, identity, true, tool, authorized)
    }

    companion object {
        private fun digest(vararg fields: String?) = researchHash(JsonArray(fields.map { JsonPrimitive(it) }).toString())

        suspend fun capture(
            broker: SharedToolCallBroker,
            scopeId: String?,
            settings: SettingRepository,
            profile: PlatformV2,
            message: MessageV2?,
            config: ChatMcpToolConfig?
        ): SharedTurnReads? {
            if (scopeId.isNullOrBlank() ||
                message == null ||
                message.chatId <= 0 ||
                message.id <= 0 ||
                scopeId != "chat:${message.chatId}:turn:${message.id}" ||
                config?.allToolsDisabled == true ||
                config?.voiceResponsePolicy != null ||
                config?.githubDraftRepair != null ||
                profile.disableAllTools
            ) {
                return null
            }
            val chatId = message.chatId
            fun revision(features: AppFeatureSettings, permission: String): String? {
                if (!features.sharedReadOnlyToolCalls || chatId in features.gatewayExclusiveChats || permission.isBlank() || permission == "legacy") return null
                return digest(
                    scopeId,
                    features.conversationIdentities[chatId],
                    permission,
                    ConfiguredDispatchAuthority.policyRevision(features, profile.uid, chatId),
                    features.conversationGitHub[chatId]?.toString(),
                    profile.isPrivateDestination().toString(),
                    config?.intelligenceEffort?.name,
                    config?.answerDetail?.name
                )
            }
            return try {
                val accepted = revision(settings.getFeatureSettings(), settings.providerPermissionRevision(profile)) ?: return null
                val scope = digest(accepted, researchHash(message.content))
                SharedTurnReads(broker, scope) {
                    val live = settings.getFeatureSettings()
                    currentCoroutineContext()[PersonalDataContext]?.validateModel(profile)
                    !settings.providerActivationRequired(profile) &&
                        revision(live, settings.providerPermissionRevision(profile)) == accepted
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A missing snapshot disables optional sharing, never the authorized executor.
                null
            }
        }
    }
}
