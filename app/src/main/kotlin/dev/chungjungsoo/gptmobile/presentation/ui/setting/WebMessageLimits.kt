package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch
import dev.chungjungsoo.gptmobile.data.crawl.GatewayCrawlPlan
import dev.chungjungsoo.gptmobile.data.model.WebSearchOptions
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayExclusiveLevel
import dev.chungjungsoo.gptmobile.data.repository.WebTurnBindings
import java.time.Instant
import java.time.ZoneId

/** Local upper bounds only. Resolving the draft does not acquire an engine or connect to a host. */
internal data class WebMessageLimits(
    val searches: Int,
    val results: Int,
    val pages: Int,
    val parallelReads: Int,
    val gatewayPages: Int,
    val gatewayDepth: Int,
    val providedLinks: Int?
)

internal fun WebSearchOptions.messageLimits(
    draft: String,
    level: IntelligenceEffort,
    mergedResults: Int,
    conserving: Boolean
): WebMessageLimits {
    val turn = WebTurnBindings.resolve(this, draft, conserving)
    val effort = requireNotNull(AdaptiveWebSearch.forEffort(level, turn.search, pagesAllowed = turn.read, rules = turn.rules))
    val links = turn.rules.allowedLinks?.count { turn.rules.acceptsLink(it) }
    val pages = if (turn.read) minOf(effort.pages, links ?: Int.MAX_VALUE) else 0
    val gateway = GatewayCrawlPlan.forLevel(level.gatewayExclusiveLevel())
    val gatewayPages = if (turn.read) minOf(gateway.pages, links ?: Int.MAX_VALUE, if (conserving) 4 else Int.MAX_VALUE) else 0
    return WebMessageLimits(
        searches = if (turn.search) effort.dispatches else 0,
        results = if (turn.search) minOf(effort.sources, mergedResults.coerceIn(1, 100)) else 0,
        pages = pages,
        parallelReads = minOf(pages, effort.pageParallelism),
        gatewayPages = gatewayPages,
        gatewayDepth = if (gatewayPages == 0 || links != null) 0 else gateway.depth,
        providedLinks = links
    )
}

/** The date is frozen when the user taps the shortcut, including on subsequent queue delivery. */
internal fun WebSearchOptions.recentDates(days: Int, now: Instant): WebSearchOptions? {
    if (days == 0) return copy(startDate = "", endDate = "", includeUndated = true)
    if (days !in 1..365) return null
    val zone = runCatching { ZoneId.of(zoneId.trim()) }.getOrNull() ?: return null
    val today = now.atZone(zone).toLocalDate()
    return copy(startDate = today.minusDays(days - 1L).toString(), endDate = today.toString(), includeUndated = false)
}
