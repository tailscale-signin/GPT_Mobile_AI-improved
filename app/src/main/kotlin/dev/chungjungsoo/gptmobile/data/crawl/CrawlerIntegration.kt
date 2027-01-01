package dev.chungjungsoo.gptmobile.data.crawl

import android.content.Context
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.tool.ReadUrlTool
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import dev.chungjungsoo.gptmobile.data.agent.tool.crawlerArguments
import dev.chungjungsoo.gptmobile.data.agent.tool.selectionId
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.crawlerIntelligenceFor
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayWebClient
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayExclusiveLevel
import kotlin.math.roundToInt

internal object CrawlerIntegration {
    fun attach(context: Context, scope: CrawlScope, features: AppFeatureSettings, tools: List<ResolvedAgentTool>, profiles: List<dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2> = emptyList(), primary: dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2? = null, network: dev.chungjungsoo.gptmobile.data.network.NetworkClient? = null, gatewayWeb: GatewayWebClient? = null, chat: ChatMcpToolConfig? = null, messageText: String? = null, allowed: suspend () -> Boolean): List<ResolvedAgentTool> {
        if (!features.isToolPluginEnabledForProfile(scope.profileUid, ToolPluginId.CRAWLERS)) return tools
        val config = (features.pluginExecution[ToolPluginId.CRAWLERS] ?: dev.chungjungsoo.gptmobile.data.model.PluginExecutionSettings()).normalized()
        val retrievalSettings = config.retrievalIntelligence.normalized()
        val intelligenceSettings = features.crawlerIntelligenceFor(scope.profileUid)
        val caching = if (intelligenceSettings.enabled) intelligenceSettings.caching else retrievalSettings.caching
        val acquisitionWorkers = if (intelligenceSettings.enabled) {
            intelligenceSettings.acquisitionWorkers
        } else if (retrievalSettings.enabled) {
            retrievalSettings.acquisitionWorkers
        } else {
            2
        }
        val profilePages = (features.profileBehavior[scope.profileUid] ?: dev.chungjungsoo.gptmobile.data.model.ProfileBehaviorSettings()).normalized().maxCrawlPages
        val pageLimit = if (intelligenceSettings.enabled) intelligenceSettings.maxPages else minOf(config.crawlerMaxPages, profilePages, retrievalSettings.maxPages)
        val nativeCaching = caching && (features.pluginExecution[ToolPluginId.READ_URL]?.retrievalIntelligence?.caching != false)
        val store by lazy { CrawlStore.forDirectory(context.filesDir) }
        val acceptedScope = scope.copy(persistent = scope.persistent && intelligenceSettings.persistentJobs)
        val cached by lazy {
            CachedPageReader(store, acceptedScope, ReadUrlTool(documentContext = context), caching = nativeCaching, allowed = allowed)
        }
        val selected = features.profileBehavior[scope.profileUid]?.crawlerToolIds.orEmpty()
        val engines = buildList {
            if (config.crawlerNative && ":read_url" in selected) add(CrawlEngine("native", "Native HTML / PDF / Office", cached, allowed, nativeCaching))
            if (config.crawlerJina && ":jina_crawler_fetch" in selected) add(CrawlEngine("jina", "Jina Reader", JinaCrawlerReader(), allowed))
            tools.filter { it.selectionId() in selected && it.shareableReadOnly && it.canReuseResult != null && crawlerArguments(it.tool.definition, "https://example.org/") != null }.forEach { resolved ->
                // A remote tool without durable authority remains directly callable, but cannot
                // supply reusable managed evidence or resume a previous account's crawler job.
                val engineId = crawlerEngineIdentity(resolved.selectionId(), resolved.connectionUid, resolved.authorizationIdentity) ?: return@forEach
                add(CrawlEngine(engineId, resolved.connectionName ?: resolved.realToolName, resolved.tool, allowed = { allowed() && resolved.canReuseResult?.invoke() == true }))
            }
        }.distinctBy { it.id }.take(8)
        // An installed plugin is not proof of an executable reader. Do not
        // advertise managed research operations that would fail before dispatch.
        // Preserve independently authorized search and read_url tools without
        // silently selecting a reader or enabling an external service.
        if (engines.isEmpty()) return tools
        val intelligence = network?.takeIf { intelligenceSettings.enabled }?.let { CrawlerIntelligenceController.create(store, acceptedScope, intelligenceSettings, profiles, primary, it, allowed) }
        val preferred = CrawlerProfileResolver.resolve(intelligenceSettings, profiles, primary).gateway
        val managed = if (
            preferred != null &&
            gatewayWeb != null &&
            features.gatewayAutomatic &&
            intelligenceSettings.gatewayFirst &&
            acceptedScope.persistent &&
            nativeCaching &&
            chat?.combined == null &&
            engines.any { it.id == "native" } &&
            features.isToolPluginEnabledForProfile(scope.profileUid, ToolPluginId.READ_URL) &&
            chat?.isToolEnabled(listOf("read_url", ToolPluginId.READ_URL)) != false
        ) {
            val effort = chat?.research?.takeIf { it.researchToggle }?.let { selected ->
                selected.effortPreset ?: IntelligenceEffort.standardLevels.get((selected.depth.coerceIn(1, 100) / 25f).roundToInt())
            } ?: chat?.intelligenceEffort ?: features.conversationIntelligenceEffort[scope.chatId]
            val searchAllowed = features.isToolPluginEnabledForProfile(scope.profileUid, ToolPluginId.WEB_SEARCH) &&
                chat?.isToolEnabled(listOf("web_search", ToolPluginId.WEB_SEARCH)) != false &&
                tools.any { it.realToolName == "web_search" && it.connectionUid == null }
            val webTurn = dev.chungjungsoo.gptmobile.data.repository.WebTurnBindings.capture(context, features, scope.profileUid, chat, messageText ?: chat?.webLinks.orEmpty().joinToString(" "))
            GatewayCrawlController(
                store,
                acceptedScope,
                GatewayCrawlPlan.forLevel(effort.gatewayExclusiveLevel()).bounded(pageLimit.coerceIn(1, 100), config.crawlerMaxDepth.coerceIn(0, 5), acquisitionWorkers.coerceIn(1, 8)),
                searchAllowed && webTurn.search,
                allowed,
                webFilters = webTurn.gateway(features),
                onCheckpoint = { job ->
                    if (job.state == "RUNNING") {
                        GatewayCrawlSyncWorker.schedule(context, job)
                    } else if (features.responseNotifications && job.state in setOf("COMPLETED", "PARTIAL") && job.pageIds.isNotEmpty()) {
                        dev.chungjungsoo.gptmobile.util.NotificationManager(context.applicationContext).showAIResponseNotification(
                            conversationId = job.scope.chatId.toString(),
                            messageId = job.scope.turnId.split(':').getOrNull(1).orEmpty(),
                            title = if (job.state == "COMPLETED") "Gateway research complete" else "Gateway research finished with partial results",
                            content = "${job.gateway?.uniqueSources ?: 0} distinct sources. Open the conversation to review them."
                        )
                    }
                }
            ) { gatewayWeb.connect(preferred, features) }
        } else {
            null
        }
        val controller = MultiCrawlerTool(
            store, acceptedScope, engines, ReadUrlTool(documentContext = context, preserveLineBreaks = true),
            pageLimit, config.crawlerMaxDepth, allowed,
            acquisitionWorkers = acquisitionWorkers,
            caching = caching,
            intelligence = intelligence,
            gateway = managed
        )
        val reader = if (managed == null) cached else GatewayResearchReader(cached, managed)
        return tools.map { if (it.connectionUid == null && it.realToolName == "read_url") it.copy(tool = reader) else it } +
            ResolvedAgentTool(controller, null, "Crawlers", "crawler", "crawler", canReuseResult = allowed) +
            WebIntelligenceTool.operations.map { operation ->
                ResolvedAgentTool(WebIntelligenceTool(operation, controller), null, "Web Intelligence", operation, operation, canReuseResult = allowed)
            } +
            if (config.crawlerJina && ":jina_crawler_fetch" in selected) listOf(ResolvedAgentTool(JinaCrawlerReader(), null, "Jina Reader · optional URL sharing", "jina_crawler_fetch", "jina_crawler_fetch", canReuseResult = allowed)) else emptyList()
    }
}
