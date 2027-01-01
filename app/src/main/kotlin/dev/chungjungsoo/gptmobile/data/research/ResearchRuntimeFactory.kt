package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.accounting.ModelPrice
import dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptRejected
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy
import dev.chungjungsoo.gptmobile.data.github.GatewayKnownProfileStore
import dev.chungjungsoo.gptmobile.data.github.engineeringConfig
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.ResearchReviewRequirement
import dev.chungjungsoo.gptmobile.data.model.delegationFor
import dev.chungjungsoo.gptmobile.data.model.isPrivateDestination
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAPI
import dev.chungjungsoo.gptmobile.data.pricing.ProviderPricingRepository
import dev.chungjungsoo.gptmobile.data.pricing.resolveProfilePrice
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import java.math.BigDecimal
import java.math.RoundingMode
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Resolves accepted Research routes at the same authority and pricing boundaries as retrieval. */
@Singleton
class ResearchRuntimeFactory @Inject constructor(
    private val settings: SettingRepository,
    private val knownGateways: GatewayKnownProfileStore,
    private val gateway: GatewayAPI,
    private val prices: ProviderPricingRepository,
    private val sessions: ResearchSessionStore
) {
    private val pricingGate = kotlinx.coroutines.sync.Mutex()
    private var lastPriceRefreshMillis = 0L
    private val acceptanceGate = kotlinx.coroutines.sync.Mutex()
    private val acceptanceCapabilities = linkedMapOf<String, Pair<Long, String>>()

    private suspend fun acceptanceCapability(profile: PlatformV2): String? = acceptanceGate.withLock {
        val key = dev.chungjungsoo.gptmobile.data.context.ConfiguredDispatchAuthority.profileRevision(profile)
        val now = System.currentTimeMillis()
        acceptanceCapabilities[key]?.takeIf { now - it.first in 0..30_000L }?.let { return@withLock it.second }
        val verified = gatewayCapability(profile) ?: return@withLock null
        acceptanceCapabilities.entries.removeAll { now - it.value.first !in 0..30_000L }
        if (acceptanceCapabilities.size >= 128) acceptanceCapabilities.remove(acceptanceCapabilities.keys.first())
        acceptanceCapabilities[key] = now to verified
        verified
    }
    internal suspend fun freeze(active: PlatformV2, features: AppFeatureSettings, profiles: List<PlatformV2>, chatId: Int, tools: ChatMcpToolConfig, sourceGoal: Int, permissionRevision: String, acceptedAtMillis: Long = System.currentTimeMillis()): ResearchIntelligencePolicy {
        val resolved = dev.chungjungsoo.gptmobile.data.research.feature.ResearchIntelligenceResolver.resolve(
            features,
            chatId,
            tools,
            combinedWriterUid = tools.combined?.requested?.preferredOwnerUid
        )
        val selected = resolved.settings
        val verified = linkedMapOf<String, String>()
        if (selected?.enabled == true) {
            for (profile in profiles) {
                if (!profile.enabled || profile.compatibleType != ClientType.LLAMA || !selected.needsGatewayProbe(profile.uid, active.uid)) continue
                if (!GatewayChatProfilePolicy.configured(profile) || !knownGateways.remembered(profile)) continue
                acceptanceCapability(profile)?.let { verified[profile.uid] = it }
            }
        }
        val researchDefaults = features.delegationFor(active.uid)
        val researchSettings = (tools.research?.applyTo(researchDefaults) ?: researchDefaults).deepResearch
        val automaticEffort = (tools.intelligenceEffort ?: dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.BALANCED).takeIf {
            selected?.enabled == true &&
                researchSettings.customSourceTarget == null &&
                tools.research?.researchToggle == true &&
                tools.combined?.requested?.acceptedResearch == null
        }
        return ResearchIntelligencePolicy.freeze(
            selected, active, profiles, verified.keys, acceptedAtMillis, permissionRevision, sourceGoal,
            privateSourcesOnly = dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active(), gatewayCapabilityRevisions = verified,
            cloudProcessingAllowed = researchDefaults.remoteWorkersAllowed(), settingsOrigin = resolved.origin.name
        ).copy(automaticEffort = automaticEffort)
    }

    internal suspend fun verifyGateway(profile: PlatformV2, expectedCapabilityRevision: String? = null): Boolean = gatewayCapability(profile)?.let { expectedCapabilityRevision == null || it == expectedCapabilityRevision } == true

    private suspend fun gatewayCapability(profile: PlatformV2): String? {
        if (profile.compatibleType != ClientType.LLAMA || !profile.isPrivateDestination() || !GatewayChatProfilePolicy.configured(profile) || !knownGateways.remembered(profile)) return null
        return try {
            val capability = gateway.getCapabilities(profile.engineeringConfig(), forceRefresh = true) ?: return null
            if (capability.features["retrieval_local_only"] != JsonPrimitive(true)) {
                null
            } else {
                researchHash(listOf(profile.model, capability.instanceId.orEmpty(), capability.identityScope.orEmpty(), capability.contractVersion?.toString().orEmpty(), capability.gatewayVersion.orEmpty(), JsonObject(capability.features.toSortedMap()).toString()).joinToString("\n"))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    internal suspend fun context(root: String, persistent: Boolean, parentRunId: String? = null): ResearchRootContext? {
        val runtime = sessions.rootRuntime(root, persistent) ?: return null
        val accepted = requireNotNull(sessions.acceptedTask(root, persistent))
        val owner = sessions.execution(root, persistent) ?: throw PhysicalAttemptRejected("RESEARCH_ACCEPTANCE_UNAVAILABLE")
        if (parentRunId != null && !owner.ownsLiveRun(parentRunId)) throw PhysicalAttemptRejected("RESEARCH_ATTEMPT_SUPERSEDED")
        val expectedAttempt = owner.attempt
        return ResearchRootContext(runtime) { profileUid, kind, receipt ->
            val execution = sessions.execution(root, persistent)
            if (execution == null || execution.attempt.state.terminal || execution.attempt.attemptId != expectedAttempt.attemptId || execution.attempt.generation != expectedAttempt.generation) throw PhysicalAttemptRejected("RESEARCH_ATTEMPT_SUPERSEDED")
            val live = settings.getFeatureSettings()
            if (!live.researchFeature.enabled || !live.isToolPluginEnabled(dev.chungjungsoo.gptmobile.data.model.ToolPluginId.DEEP_RESEARCH)) throw PhysicalAttemptRejected("RESEARCH_AUTHORIZATION_REVOKED")
            val policy = runtime.policy
            val role = if (kind == "research-extract" && profileUid == policy.examiner.profileUid && profileUid != policy.worker.profileUid) {
                ResearchModelRole.EXAMINER
            } else {
                role(kind)
            }
            val expected = policy.routeForRole(role) ?: if (role == ResearchModelRole.REVIEWER && policy.reviewRequirement != ResearchReviewRequirement.REQUIRED_INDEPENDENT) policy.worker else null
            val routes = listOfNotNull(expected, policy.fallback.takeIf { role == ResearchModelRole.WORKER })
            val profiles = settings.fetchPlatformV2s()
            val bound = routes.singleOrNull { it.profileUid == profileUid && it.available } ?: throw PhysicalAttemptRejected("RESEARCH_ROLE_ROUTE_UNAVAILABLE")
            val target = bound.currentProfile(profiles) ?: throw PhysicalAttemptRejected("RESEARCH_ACCEPTED_PROFILE_CHANGED")
            if (target.model !in setOf(receipt.runtime.requestedModel, receipt.runtime.resolvedModel)) throw PhysicalAttemptRejected("RESEARCH_REQUEST_MODEL_CHANGED")
            val capability = if (bound.localOnlyRequired) gatewayCapability(target) ?: throw PhysicalAttemptRejected("RESEARCH_GATEWAY_LOCAL_GUARD_UNAVAILABLE") else null
            if (bound.capabilityRevision != null && capability != bound.capabilityRevision) throw PhysicalAttemptRejected("RESEARCH_GATEWAY_CAPABILITY_CHANGED")
            val local = target.compatibleType == ClientType.LITERT_LM || capability != null
            if (policy.privateSourcesOnly && !local) throw PhysicalAttemptRejected("RESEARCH_PRIVATE_SOURCE_DESTINATION_DENIED")
            val owner = accepted.primaryUid ?: accepted.participantUids.first()
            val primary = accepted.primaryUid?.takeIf { it in accepted.participantUids }
            if (!local && !policy.permitsCloudRoute(bound, primary, live.delegationFor(owner).remoteWorkersAllowed())) throw PhysicalAttemptRejected("RESEARCH_CLOUD_NOT_AUTHORIZED")
            val limit = kotlinx.coroutines.currentCoroutineContext()[ResearchOpenRouterLimit]
            val price = if (limit != null) {
                if (!limit.matches(target, System.currentTimeMillis()) || (receipt.outputTokens ?: 0L) <= 0) throw PhysicalAttemptRejected("RESEARCH_CLOUD_PRICE_UNKNOWN")
                limit.price
            } else {
                quote(target, local, receipt.outputTokens)
            }
            if (!local && price == null) throw PhysicalAttemptRejected("RESEARCH_CLOUD_PRICE_UNKNOWN")
            // The live profile is re-read by the second call at physical admission;
            // source-specific destination grants remain enforced by the provider guard.
            ResearchPhysicalRoute(local, price)
        }
    }

    /** Only an explicit new writing attempt can replace an unavailable-writer receipt. */
    internal suspend fun recheckWriter(runtime: ResearchRootRuntime, attempt: ResearchAttempt, task: String) {
        val previous = runtime.snapshot().completionFeasibility ?: return
        if (!ResearchCompletionPlanner.allowsSourceCollection(previous.blocker) || previous.attemptGeneration >= attempt.generation) return
        val window = kotlinx.coroutines.currentCoroutineContext()[ResearchWritingWindow] ?: return
        if (window.owner !== runtime || attempt.state.terminal) return
        val accepted = runtime.policy
        val profiles = settings.fetchPlatformV2s()
        val features = settings.getFeatureSettings()
        suspend fun route(bound: ResearchAcceptedRoute?): ResearchCompletionRoute? {
            val profile = bound?.currentProfile(profiles) ?: return null
            val verified = bound.localOnlyRequired && verifyGateway(profile, bound.capabilityRevision)
            if (bound.localOnlyRequired && !verified) return null
            val local = verified || profile.compatibleType == ClientType.LITERT_LM
            if (!local && accepted.privateSourcesOnly) return null
            return ResearchCompletionRoute(profile, local, completionQuote(profile, local, 2048))
        }
        val writer = route(accepted.writer) ?: return
        val worker = ResearchCompletionPlanner.selectWorker(route(accepted.worker), fallback = { route(accepted.fallback) })
        val reviewer = if (accepted.reviewRequirement == ResearchReviewRequirement.REQUIRED_INDEPENDENT) route(accepted.reviewer) else null
        val check = ResearchCompletionPlanner.assess(
            accepted,
            task,
            worker?.profile,
            writer,
            reviewer,
            features.tokenBudget,
            2048,
            runtime.budget.snapshot().remainingCloudMicros,
            System.currentTimeMillis(),
            writingRetryAtMillis = window.authorizedAtMillis
        )
        if (check.blocker == null && worker?.priced(System.currentTimeMillis()) == true) {
            runtime.protectCompletion(check.copy(attemptId = attempt.attemptId, attemptGeneration = attempt.generation))
        }
    }

    internal suspend fun completionQuote(target: PlatformV2, local: Boolean, outputTokens: Int): ModelPrice? {
        if (outputTokens <= 0) return null
        val direct = quote(target, local, outputTokens.toLong())
        return direct ?: routerLimit(target, refresh = true)?.price
    }

    internal suspend fun stageContext(root: String, persistent: Boolean, target: PlatformV2, outputTokens: Int): kotlin.coroutines.CoroutineContext? {
        val context = context(root, persistent) ?: return null
        return stageContext(context, target, outputTokens)
    }

    /** Retain the original attempt fence even when the examiner or reviewer needs a separate price ceiling. */
    internal suspend fun stageContext(context: ResearchRootContext, target: PlatformV2, outputTokens: Int): kotlin.coroutines.CoroutineContext {
        if (target.compatibleType != ClientType.OPENROUTER || quote(target, false, outputTokens.toLong()) != null) return context
        val limit = routerLimit(target, refresh = false) ?: throw PhysicalAttemptRejected("RESEARCH_CLOUD_PRICE_UNKNOWN")
        return context + limit
    }

    private suspend fun routerLimit(target: PlatformV2, refresh: Boolean): ResearchOpenRouterLimit? {
        if (dev.chungjungsoo.gptmobile.data.pricing.billingProvider(target) != "OPENROUTER") return null
        val features = settings.getFeatureSettings()
        fun reference(now: Long) = resolveProfilePrice(target, features.manualPrices, prices.state.value.entries, now)
        fun usable(now: Long): ResearchOpenRouterLimit? = reference(now)
            ?.let { ResearchOpenRouterLimit.from(target, it, now) }
            ?.takeIf { it.matches(target, now) }
        usable(System.currentTimeMillis())?.let { return it }
        if (!refresh || !features.providerModelDiscovery || target.batchMode) return null
        // A single model catalogue is shared by the worker, fallback and writer.
        // Do not repeatedly fetch it when the requested tariff is unsupported.
        return pricingGate.withLock {
            val now = System.currentTimeMillis()
            usable(now)?.let { return@withLock it }
            if (now - lastPriceRefreshMillis in 0L..30_000L || !settings.getFeatureSettings().providerModelDiscovery) return@withLock null
            lastPriceRefreshMillis = now
            kotlinx.coroutines.withTimeoutOrNull(8_000L) { prices.refresh(listOf(target), force = true) }
            usable(System.currentTimeMillis())
        }
    }

    private suspend fun quote(target: PlatformV2, local: Boolean, outputTokens: Long?): ModelPrice? {
        val now = System.currentTimeMillis()
        if (local) return ModelPrice(target.model, 0, 0, "Verified local Research route", now)
        if (outputTokens == null || outputTokens <= 0) return null
        val features = settings.getFeatureSettings()
        prices.hydrate()
        val quote = resolveProfilePrice(target, features.manualPrices, prices.state.value.entries, now)
        if (quote != null && quote.currency == "USD" && !quote.conditionalPricing && !quote.routingReference && quote.extras.isEmpty()) {
            fun micros(value: String) = BigDecimal(value).multiply(BigDecimal(1_000_000)).setScale(0, RoundingMode.CEILING).longValueExact()
            return runCatching { ModelPrice(target.model, micros(quote.inputPerMillion), micros(quote.outputPerMillion), quote.sourceUrl, now) }.getOrNull()
        }
        return features.spendBudget.prices[target.uid]?.takeIf {
            features.spendBudget.currency == "USD" && it.model == target.model && it.source.isNotBlank() && now - it.checkedAt in 0..30L * 86_400_000L
        }
    }

    private fun role(kind: String): ResearchModelRole = when {
        kind.startsWith("research-report") || kind == "research-contributor-brief" -> ResearchModelRole.WRITER
        kind.startsWith("research-study-review") || kind.contains("examin", true) || kind.contains("appraisal", true) -> ResearchModelRole.EXAMINER
        kind.contains("review", true) || kind.contains("verifier", true) -> ResearchModelRole.REVIEWER
        kind.startsWith("research-") && !kind.contains("report") || kind == "assist" -> ResearchModelRole.WORKER
        else -> ResearchModelRole.WRITER
    }
}
