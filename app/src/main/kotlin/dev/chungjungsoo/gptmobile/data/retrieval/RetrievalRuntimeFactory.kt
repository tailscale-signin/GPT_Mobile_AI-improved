package dev.chungjungsoo.gptmobile.data.retrieval

import dev.chungjungsoo.gptmobile.data.accounting.ModelPrice
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import dev.chungjungsoo.gptmobile.data.context.ConfiguredDispatchAuthority
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy
import dev.chungjungsoo.gptmobile.data.github.GatewayKnownProfileStore
import dev.chungjungsoo.gptmobile.data.github.engineeringConfig
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.PluginExecutionSettings
import dev.chungjungsoo.gptmobile.data.model.ProfileBehaviorSettings
import dev.chungjungsoo.gptmobile.data.model.RetrievalIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.crawlerIntelligenceFor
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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

internal data class RetrievalPolicySnapshot(
    val config: RetrievalIntelligenceSettings,
    val plugin: PluginExecutionSettings,
    val profile: ProfileBehaviorSettings,
    val globalToolGrants: Map<String, Boolean>,
    val remoteMcpConnections: Boolean,
    val remoteWorkersAllowed: Boolean
)

/** A failed authority read is blocking; comparison/benchmark metadata never grants execution. */
internal class RetrievalAuthorityUnavailable(val stage: String, cause: Exception) : IllegalStateException("RETRIEVAL_AUTHORITY_UNAVAILABLE: $stage", cause)

@Singleton
class RetrievalRuntimeFactory @Inject internal constructor(
    private val settings: SettingRepository,
    private val knownGateways: GatewayKnownProfileStore,
    private val prices: ProviderPricingRepository,
    private val store: RetrievalRunStore,
    private val gateway: GatewayAPI
) {
    internal suspend fun attach(
        tools: List<ResolvedAgentTool>,
        active: PlatformV2,
        turnId: String,
        chatId: Int,
        persistent: Boolean,
        userQuery: String,
        effort: IntelligenceEffort?,
        webPageCeiling: Int?,
        readPages: (suspend (String, List<JsonObject>) -> JsonObject)?,
        generate: suspend (PlatformV2, RetrievalStage, String, Int) -> RetrievalModelOutput,
        progress: suspend (JsonObject) -> Unit,
        authorityTools: List<ResolvedAgentTool> = tools,
        chatToolPolicy: JsonObject? = null
    ): List<ResolvedAgentTool> {
        val captured = authority("FEATURE_POLICY") { settings.getFeatureSettings() }
        val policies = configuredPolicies(captured, active.uid, tools)
        if (policies.isEmpty()) return tools
        val profiles = authority("PROFILE_BINDINGS") { settings.fetchPlatformV2s() }
        val capturedActive = profiles.singleOrNull { it.uid == active.uid }
        val gateways = profiles.filter { it.enabled && it.compatibleType == ClientType.LLAMA && GatewayChatProfilePolicy.configured(it) && knownGateways.remembered(it) }.map { it.uid }.toSet()
        val runtimes = mutableMapOf<String, RetrievalRuntime>()
        // Only web search reserves queries. File and page plugins still share
        // the same durable cost and page limits, regardless of attachment order.
        val webQueries = policies[ToolPluginId.WEB_SEARCH]?.let { RetrievalLimits.forEffort(effort, it.config).queries }
        val sharedSlots = policies.values
            .map { policy -> RetrievalLimits.forEffort(effort, policy.config).slots }
            .minOrNull() ?: 1
        val sharedInference = kotlinx.coroutines.sync.Semaphore(sharedSlots)
        val gatewayReadiness = RetrievalGatewayReadiness()
        val privacyMode = dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active()
        val privateTurn = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.privacy.PrivateTurn.Key] != null
        val retain = persistent && !privacyMode && !privateTurn
        val providerPermission = authority("PROVIDER_PERMISSION") {
            settings.providerPermissionRevision(active).takeIf { it.isNotBlank() && it != "legacy" }
        }
        // Missing connection authority is explicitly incomparable. The callable
        // still retains its own live authorization; this snapshot grants nothing.
        val completeAuthority = providerPermission != null && chatToolPolicy != null && authorityTools.none { it.connectionUid != null && it.authorizationIdentity.isNullOrBlank() }
        for ((plugin, policy) in policies) {
            val pluginSettings = policy.plugin
            val config = policy.config
            val effortLimits = RetrievalLimits.forEffort(effort, config)
            val limits = if (plugin == ToolPluginId.WEB_SEARCH && webPageCeiling != null) effortLimits.copy(pages = minOf(effortLimits.pages, webPageCeiling)) else effortLimits
            val budget = store.open(chatId, turnId, retain, config.cloudBudgetMicros, limits.pages, webQueries ?: limits.queries)
            val routes = RetrievalProfileResolver.routes(config.defaultProfile, config.fallbackProfile, active.uid, profiles, gateways)
            val hasHelperRoutes = routes.any { it.available }
            var comparisonStatus = "SOURCE_GRANTS_CAPTURED"
            val comparisonAuthority = if (!completeAuthority) {
                comparisonStatus = "UNKNOWN_AUTHORITY_COMPARISON_UNAVAILABLE"
                null
            } else {
                try {
                    canonicalAuthority(
                        buildJsonObject {
                            put("sourceProfileUid", active.uid)
                            put("chatId", chatId)
                            put("providerPermissionRevision", providerPermission)
                            put("privacyMode", privacyMode)
                            put("privateTurn", privateTurn)
                            put("retained", retain)
                            put("plugin", plugin)
                            put("toolPluginStates", Json.encodeToJsonElement<Map<String, Boolean>>(captured.toolPluginStates.toSortedMap()))
                            put("profileGrants", Json.encodeToJsonElement(captured.profileBehavior[active.uid] ?: dev.chungjungsoo.gptmobile.data.model.ProfileBehaviorSettings()))
                            put("remoteMcpConnections", captured.remoteMcpConnections)
                            put("remoteWorkersAllowed", captured.delegationFor(active.uid).remoteWorkersAllowed())
                            put("disableAllTools", active.disableAllTools)
                            put("disableRemoteTools", active.disableRemoteTools)
                            put("disableLocalTools", active.disableLocalTools)
                            put("chatToolPolicy", requireNotNull(chatToolPolicy))
                            put("acquisitionPolicy", JsonObject((Json.encodeToJsonElement(pluginSettings) as JsonObject) - "retrievalIntelligence"))
                            put(
                                "resolvedAuthorities",
                                JsonArray(
                                    authorityTools.map { item ->
                                        buildJsonObject {
                                            put("connection", item.connectionUid)
                                            put("tool", item.realToolName)
                                            put("authorization", item.authorizationIdentity)
                                        }
                                    }.sortedBy { it.toString() }
                                )
                            )
                        }
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Optional comparison serialization is outside the authority boundary.
                    // The live guards below and the original source callable remain mandatory.
                    comparisonStatus = "COMPARISON_SNAPSHOT_UNAVAILABLE"
                    null
                }
            }
            val routeFailures = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
            val routeStates = java.util.concurrent.ConcurrentHashMap<String, String>()
            val modelInFlight = java.util.concurrent.atomic.AtomicInteger()
            val modelPeak = java.util.concurrent.atomic.AtomicInteger()
            // Reuse binds to captured permissions as well as model configuration. An
            // unavailable comparison snapshot gets no shared/persisted evidence identity.
            val cacheIdentity = comparisonAuthority?.let { snapshot ->
                dev.chungjungsoo.gptmobile.data.research.researchHash(
                    buildJsonObject {
                        put("turnId", turnId)
                        put("plugin", plugin)
                        put("config", Json.encodeToJsonElement(config))
                        put("routes", JsonArray(routes.mapNotNull { it.profile?.let(ConfiguredDispatchAuthority::profileRevision) }.map(::JsonPrimitive)))
                        put("active", ConfiguredDispatchAuthority.profileRevision(active))
                        put("authority", snapshot)
                    }.toString()
                )
            }
            suspend fun allowed(): Boolean = authority("LIVE_RETRIEVAL_POLICY") {
                if (!completeAuthority || providerPermission == null) return@authority false
                val live = settings.getFeatureSettings()
                val currentProfiles = settings.fetchPlatformV2s()
                effectivePolicy(live, active.uid, plugin) == policy &&
                    settings.providerPermissionRevision(active) == providerPermission &&
                    authorityTools.all { it.canReuseResult?.invoke() != false } &&
                    capturedActive != null &&
                    !capturedActive.disableAllTools &&
                    currentProfiles.singleOrNull { it.uid == active.uid && it.enabled }?.let { ConfiguredDispatchAuthority.profileRevision(it) == ConfiguredDispatchAuthority.profileRevision(capturedActive) } == true &&
                    routes.mapNotNull { it.profile }.all { selected ->
                        currentProfiles.singleOrNull { it.uid == selected.uid && it.enabled }?.let { ConfiguredDispatchAuthority.profileRevision(it) == ConfiguredDispatchAuthority.profileRevision(selected) } == true
                    }
            }
            val runtime = RetrievalRuntime(
                config, limits, ::allowed,
                hasHelperRoutes = hasHelperRoutes,
                turnSearch = if (plugin == ToolPluginId.WEB_SEARCH && !privacyMode && !privateTurn && config.caching) tools.singleOrNull { it.realToolName == "web_search" }?.turnSearch else null,
                generate = generation@{ stage, prompt, cap ->
                    if (!allowed()) return@generation null
                    for (resolution in routes) {
                        val target = resolution.profile ?: continue
                        val revision = ConfiguredDispatchAuthority.profileRevision(target)
                        val current = settings.fetchPlatformV2s().singleOrNull { it.uid == target.uid && it.enabled } ?: continue
                        if (ConfiguredDispatchAuthority.profileRevision(current) != revision) continue
                        val gatewayLocal = target.uid in gateways && target.isPrivateDestination()
                        if (gatewayLocal) {
                            val readiness = gatewayReadiness.observe(revision) {
                                val capabilities = gateway.getCapabilities(target.engineeringConfig(), forceRefresh = false)
                                    ?: error("Retrieval capability observation unavailable")
                                capabilities.features["retrieval_local_only"] == JsonPrimitive(true)
                            }
                            routeStates[revision] = readiness.name
                            if (readiness != RetrievalGatewayState.LOCAL_GUARD_CONFIRMED) {
                                routeFailures += "RETRIEVAL_GATEWAY_${readiness.name}"
                                continue
                            }
                        }
                        val local = target.compatibleType == ClientType.LITERT_LM || gatewayLocal
                        val cloudAllowed = captured.delegationFor(active.uid).remoteWorkersAllowed() && settings.getFeatureSettings().delegationFor(active.uid).remoteWorkersAllowed()
                        // File data remains on private destinations; cloud workers are an explicit public-retrieval opt-in.
                        if (!local && (!cloudAllowed || plugin == ToolPluginId.READ_FILES)) {
                            routeFailures += "RETRIEVAL_CLOUD_DISABLED"
                            continue
                        }
                        val price = price(target, local)
                        if (!local && price == null) {
                            routeFailures += "RETRIEVAL_CLOUD_PRICE_UNKNOWN"
                            continue
                        }
                        val scope = RetrievalDispatchScope(budget, price, local) {
                            allowed() &&
                                settings.fetchPlatformV2s().singleOrNull { it.uid == target.uid && it.enabled }?.let { ConfiguredDispatchAuthority.profileRevision(it) == revision } == true &&
                                (local || settings.getFeatureSettings().delegationFor(active.uid).remoteWorkersAllowed())
                        }
                        val trial = kotlinx.coroutines.currentCoroutineContext()[RetrievalTrialReceipt]
                        val trialRoute = if (gatewayLocal) {
                            "gateway_multiagent"
                        } else if (target.compatibleType == ClientType.LITERT_LM) {
                            "device_multiagent"
                        } else {
                            "cloud_multiagent"
                        }
                        var trialResult: RetrievalModelOutput? = null
                        var trialFailure: Throwable? = null
                        val inFlight = modelInFlight.incrementAndGet()
                        modelPeak.updateAndGet { maxOf(it, inFlight) }
                        try {
                            routeStates[revision] = "DISPATCHING"
                            val result = withContext(scope) { generate(target, stage, prompt, cap) }
                            trialResult = result
                            routeStates[revision] = "MODEL_RESPONSE_RECEIVED"
                            withContext(NonCancellable) { scope.finish(result.inputTokens, result.outputTokens, result.usageSource) }
                            return@generation result
                        } catch (cancelled: CancellationException) {
                            trialFailure = cancelled
                            routeStates[revision] = if (scope.observations().isEmpty()) "NOT_DISPATCHED" else "DISPATCH_OUTCOME_UNKNOWN"
                            withContext(NonCancellable) { scope.finish() }
                            throw cancelled
                        } catch (error: Exception) {
                            trialFailure = error
                            routeStates[revision] = if (scope.observations().isEmpty()) "NOT_DISPATCHED" else "MODEL_ATTEMPT_FAILED"
                            routeFailures += (error as? RetrievalBudgetRejected)?.code
                                ?: (error as? dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptRejected)?.reason?.takeIf { it.startsWith("RETRIEVAL_") }
                                ?: "RETRIEVAL_MODEL_UNAVAILABLE"
                            withContext(NonCancellable) { scope.finish() }
                            // Only a separately selected fallback is eligible; reservations remain charged on unknown failures.
                        } finally {
                            modelInFlight.decrementAndGet()
                            trial?.model(trialRoute, trialResult, scope.observations(), trialFailure, configuredModelIdentity = target.model)
                        }
                    }
                    null
                },
                cost = {
                    val snapshot = budget.snapshot()
                    buildJsonObject {
                        put("comparisonStatus", comparisonStatus)
                        put("comparisonAvailable", comparisonAuthority != null)
                        put("cacheReuseAvailable", cacheIdentity != null)
                        put("cloudReservedMicros", snapshot.reservedCloudMicros)
                        put("cloudCostMicros", snapshot.measuredCloudMicros?.let { kotlinx.serialization.json.JsonPrimitive(it) } ?: JsonNull)
                        put("cloudChargedOrReservedMicros", snapshot.chargedCloudMicros)
                        put("physicalAttempts", snapshot.physicalAttempts)
                        // Capability probes and slot waits are not model invocations.
                        put("observedPeakInference", modelPeak.get())
                        put("routeConfigurationStatus", routes.first().reason)
                        put(
                            "routeStatus",
                            if (!hasHelperRoutes) {
                                "OPTIONAL_ROUTE_UNAVAILABLE"
                            } else if (routeStates.isEmpty()) {
                                "CONFIGURED_NOT_PROBED"
                            } else if (routeStates.values.any { it == "MODEL_RESPONSE_RECEIVED" }) {
                                "MODEL_RESPONSE_RECEIVED"
                            } else {
                                "OPTIONAL_ROUTE_UNAVAILABLE"
                            }
                        )
                        put("routeObservations", JsonArray(routeStates.values.toSet().sorted().map(::JsonPrimitive)))
                        put("capabilityObservationScope", "FRESH_API_CACHE_OR_ONE_FAILED_PROBE_PER_TURN")
                        put("routeBlockReasons", kotlinx.serialization.json.JsonArray(routeFailures.sorted().take(16).map { kotlinx.serialization.json.JsonPrimitive(it) }))
                        put("fallbackConfigured", config.fallbackProfile != null)
                        put("effectiveInferenceRoutes", routes.count { it.available })
                        put("distinctFallbackAvailable", routes.drop(1).any { it.available })
                    }
                }, progress = progress, budget = budget, sharedInference = sharedInference,
                loadCached = { key -> cacheIdentity?.takeIf { allowed() }?.let { store.loadCached(chatId, it, key, retain) } },
                saveCached = { key, value ->
                    cacheIdentity?.takeIf { allowed() }?.let { store.saveCached(chatId, it, key, value, retain) }
                    Unit
                },
                trialAuthority = comparisonAuthority,
                trialConfiguration = buildJsonObject {
                    put("activeProfileRevision", ConfiguredDispatchAuthority.profileRevision(active))
                    put("selectedProfileRevisions", JsonArray(routes.map { it.profile?.let(ConfiguredDispatchAuthority::profileRevision)?.let(::JsonPrimitive) ?: JsonNull }))
                    put("authorityStatus", comparisonStatus)
                    put("comparisonAvailable", comparisonAuthority != null)
                    put("cacheReuseAvailable", cacheIdentity != null)
                }
            )
            runtimes[plugin] = runtime
        }
        return tools.map { tool ->
            val plugin = plugin(tool)
            val runtime = runtimes[plugin] ?: return@map tool
            tool.copy(tool = RetrievalIntelligenceTool(tool.tool, runtime, userQuery, plugin == ToolPluginId.WEB_SEARCH, readPages.takeIf { plugin == ToolPluginId.WEB_SEARCH }))
        }
    }

    private suspend fun <T> authority(stage: String, read: suspend () -> T): T = try {
        read()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: RetrievalAuthorityUnavailable) {
        throw error
    } catch (error: Exception) {
        throw RetrievalAuthorityUnavailable(stage, error)
    }

    companion object {
        internal fun canonicalAuthority(value: JsonObject): JsonObject {
            fun canonical(element: JsonElement): JsonElement = when (element) {
                is JsonObject -> JsonObject(element.toSortedMap().mapValues { canonical(it.value) })
                is JsonArray -> JsonArray(element.map(::canonical))
                else -> element
            }
            return canonical(value) as JsonObject
        }

        internal fun configuredPolicies(features: AppFeatureSettings, profileUid: String, tools: List<ResolvedAgentTool>): Map<String, RetrievalPolicySnapshot> =
            tools.mapNotNull(::plugin).distinct().mapNotNull { id -> effectivePolicy(features, profileUid, id)?.let { id to it } }.toMap()

        internal fun effectivePolicy(features: AppFeatureSettings, profileUid: String, plugin: String): RetrievalPolicySnapshot? {
            if (!features.isToolPluginEnabledForProfile(profileUid, plugin)) return null
            val settings = (features.pluginExecution[plugin] ?: PluginExecutionSettings()).normalized()
            val behavior = (features.profileBehavior[profileUid] ?: ProfileBehaviorSettings()).normalized()
            val config = if (plugin == ToolPluginId.CRAWLERS) {
                if (features.crawlerIntelligenceFor(profileUid).enabled || !behavior.crawlersEnabled || behavior.crawlerToolIds.isEmpty()) return null
                settings.crawlerRetrievalIntelligence().let { it.copy(maxPages = minOf(it.maxPages, behavior.maxCrawlPages)) }
            } else {
                settings.retrievalIntelligence
            }
            if (!config.enabled) return null
            return RetrievalPolicySnapshot(config, settings, behavior, features.toolPluginStates, features.remoteMcpConnections, features.delegationFor(profileUid).remoteWorkersAllowed())
        }

        private fun plugin(tool: ResolvedAgentTool): String? = when (tool.realToolName) {
            "web_search" -> ToolPluginId.WEB_SEARCH
            "crawler" -> ToolPluginId.CRAWLERS
            "read_url" -> ToolPluginId.READ_URL
            "read_file_slice" -> ToolPluginId.READ_FILES
            else -> null
        }
    }

    private suspend fun price(target: PlatformV2, local: Boolean): ModelPrice? {
        val now = System.currentTimeMillis()
        if (local) return ModelPrice(target.model, 0, 0, "Selected local inference route", now)
        val features = settings.getFeatureSettings()
        prices.hydrate()
        val quote = resolveProfilePrice(target, features.manualPrices, prices.state.value.entries, now)
        if (quote != null && quote.currency == "USD" && !quote.conditionalPricing && !quote.routingReference && quote.extras.isEmpty()) {
            fun micros(value: String) = BigDecimal(value).multiply(BigDecimal(1_000_000)).setScale(0, RoundingMode.CEILING).longValueExact()
            return runCatching { ModelPrice(target.model, micros(quote.inputPerMillion), micros(quote.outputPerMillion), quote.sourceUrl, now) }.getOrNull()
        }
        return features.spendBudget.prices[target.uid]?.takeIf {
            features.spendBudget.currency == "USD" && it.model == target.model && now - it.checkedAt in 0..30L * 86_400_000L
        }
    }
}
