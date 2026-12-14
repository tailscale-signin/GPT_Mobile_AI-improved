package dev.chungjungsoo.gptmobile.data.crawl

import android.content.Context
import dev.chungjungsoo.gptmobile.data.agent.tool.ReadUrlTool
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import dev.chungjungsoo.gptmobile.data.agent.tool.crawlerArguments
import dev.chungjungsoo.gptmobile.data.agent.tool.selectionId
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId

internal object CrawlerIntegration {
    fun attach(context: Context, scope: CrawlScope, features: AppFeatureSettings, tools: List<ResolvedAgentTool>, allowed: suspend () -> Boolean): List<ResolvedAgentTool> {
        if (!features.isToolPluginEnabledForProfile(scope.profileUid, ToolPluginId.CRAWLERS)) return tools
        val config = (features.pluginExecution[ToolPluginId.CRAWLERS] ?: dev.chungjungsoo.gptmobile.data.model.PluginExecutionSettings()).normalized()
        val intelligence = config.retrievalIntelligence.normalized()
        val nativeCaching = intelligence.caching && (features.pluginExecution[ToolPluginId.READ_URL]?.retrievalIntelligence?.caching != false)
        val store = CrawlStore.forDirectory(context.filesDir)
        val native = ReadUrlTool(documentContext = context)
        val cached = CachedPageReader(store, scope, native, caching = nativeCaching, allowed = allowed)
        val selected = features.profileBehavior[scope.profileUid]?.crawlerToolIds.orEmpty()
        val engines = buildList {
            if (config.crawlerNative && ":read_url" in selected) add(CrawlEngine("native", "Native HTML / PDF / Office", cached, allowed, nativeCaching))
            if (config.crawlerJina && ":jina_crawler_fetch" in selected) add(CrawlEngine("jina", "Jina Reader", JinaCrawlerReader(), allowed))
            tools.filter { it.selectionId() in selected && it.shareableReadOnly && it.canReuseResult != null && crawlerArguments(it.tool.definition, "https://example.org/") != null }.forEach { resolved ->
                add(CrawlEngine(resolved.selectionId(), resolved.connectionName ?: resolved.realToolName, resolved.tool, allowed = { allowed() && resolved.canReuseResult?.invoke() == true }))
            }
        }.distinctBy { it.id }.take(8)
        val controller = MultiCrawlerTool(
            store, scope, engines, ReadUrlTool(documentContext = context, preserveLineBreaks = true),
            minOf(config.crawlerMaxPages, intelligence.maxPages), config.crawlerMaxDepth, allowed,
            acquisitionWorkers = if (intelligence.enabled) intelligence.acquisitionWorkers else 2,
            caching = intelligence.caching
        )
        return tools.map { if (it.connectionUid == null && it.realToolName == "read_url") it.copy(tool = cached) else it } +
            ResolvedAgentTool(controller, null, "Crawlers", "crawler", "crawler", canReuseResult = allowed) +
            if (config.crawlerJina && ":jina_crawler_fetch" in selected) listOf(ResolvedAgentTool(JinaCrawlerReader(), null, "Jina Reader · optional URL sharing", "jina_crawler_fetch", "jina_crawler_fetch", canReuseResult = allowed)) else emptyList()
    }
}
