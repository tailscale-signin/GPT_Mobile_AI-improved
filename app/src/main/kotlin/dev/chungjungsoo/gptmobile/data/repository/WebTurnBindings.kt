package dev.chungjungsoo.gptmobile.data.repository

import android.content.Context
import dev.chungjungsoo.gptmobile.data.agent.WebAcquisitionScope
import dev.chungjungsoo.gptmobile.data.agent.tool.WebTurnRules
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.WebSearchMode
import dev.chungjungsoo.gptmobile.data.model.WebSearchOptions
import dev.chungjungsoo.gptmobile.data.model.deviceLimited
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayWebFilters
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/** Bind accepted web controls independently for each participant in a turn. */
internal class WebTurnBindings private constructor(
    val rules: WebTurnRules,
    val search: Boolean,
    val read: Boolean,
    private val maxCostMicrousd: Long?
) {
    fun gateway(features: AppFeatureSettings): GatewayWebFilters? {
        val safe = features.pluginExecution[ToolPluginId.WEB_SEARCH]?.searchSafeSearch?.name ?: "MODERATE"
        if (safe == "MODERATE" && search && read && !rules.custom && maxCostMicrousd == null) return null
        return GatewayWebFilters(
            safeSearch = safe,
            includeDomains = rules.include,
            excludeDomains = rules.exclude,
            dateFrom = rules.firstDate?.toString(),
            dateTo = rules.lastDate?.toString(),
            timeZone = rules.zone.id,
            includeUndated = rules.includeUndated,
            language = rules.language.takeIf { it.isNotEmpty() },
            region = Locale.forLanguageTag(rules.language).country.takeIf { it.length == 2 },
            maxCostMicrousd = maxCostMicrousd,
            allowSearch = search,
            allowRead = read,
            queryOverride = rules.publicQuery,
            maxPages = if (rules.conserve) 4 else null,
            maxWorkers = if (rules.conserve) 2 else null,
            allowedLinks = rules.allowedLinks?.toList(),
            forceSearch = rules.forceSearch
        )
    }

    companion object {
        fun capture(context: Context, features: AppFeatureSettings, uid: String, tools: ChatMcpToolConfig?, text: String): WebTurnBindings {
            val options = (tools?.webSearch ?: features.profileBehavior[uid]?.webSearch ?: WebSearchOptions()).normalized()
            return resolve(options, text, options.deviceLimited(context))
        }

        fun messageLinks(text: String): Set<String> = Regex("""(?i)https?://[^\s<>"']+""").findAll(text).take(100)
            .map { it.value.trimEnd('.', ',', ';', '!', '?', ')', ']') }.toSet()

        fun resolve(options: WebSearchOptions, text: String, limited: Boolean): WebTurnBindings {
            options.validationError()?.let { throw IllegalArgumentException(it) }
            val scope = WebAcquisitionScope.from(text)
            val enabled = options.mode != WebSearchMode.OFF
            val links = if (options.mode == WebSearchMode.LINKS_ONLY) messageLinks(text) else null
            val approved = options.query.takeIf { it.isNotBlank() && enabled && links == null }
            val discover = enabled && links == null && scope.searchAllowed && (!scope.localLookup || approved != null)
            val read = enabled && scope.pagesAllowed && (links == null || links.isNotEmpty())
            val rules = WebTurnRules(
                forceSearch = discover && (options.mode == WebSearchMode.SEARCH || approved != null || !scope.pagesAllowed),
                publicQuery = approved.takeIf { discover },
                allowedLinks = links,
                include = options.includeDomains,
                exclude = options.excludeDomains,
                language = options.languageTag,
                firstDate = options.startDate.takeIf { it.isNotEmpty() }?.let(LocalDate::parse),
                lastDate = options.endDate.takeIf { it.isNotEmpty() }?.let(LocalDate::parse),
                zone = ZoneId.of(options.zoneId),
                includeUndated = options.includeUndated,
                avoid = options.avoidEngines,
                conserve = limited
            )
            return WebTurnBindings(rules, discover, read, options.maxCostMicrousd)
        }
    }
}
