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
import java.net.URI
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
        if (!search && !read) return GatewayWebFilters(allowSearch = false, allowRead = false)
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
        fun capture(context: Context, features: AppFeatureSettings, uid: String, tools: ChatMcpToolConfig?, text: String, currentMessage: String = text): WebTurnBindings {
            val options = (tools?.webSearch ?: features.profileBehavior[uid]?.webSearch ?: WebSearchOptions()).normalized()
            return resolve(options, text, options.deviceLimited(context), currentMessage)
        }

        private val markdownLabel = Regex("""\[[^\]\r\n]{0,512}\]\((?=(?i:https?)://)""")
        private val linkPattern = Regex("""(?i)https?://[^\s<>"'\x60]+""")

        /** Keep matching parentheses in paths, while stripping markup and surrounding prose. */
        fun messageLinks(text: String): Set<String> = linkPattern.findAll(markdownLabel.replace(text, "(")).mapNotNull { match ->
            val raw = match.value
            if (raw.length > 8192) return@mapNotNull null
            var link = raw.trimEnd('.', ',', ';', '!', '?')
            for ((opening, closing) in listOf('(' to ')', '[' to ']')) {
                val unmatched = link.count { it == closing } - link.count { it == opening }
                if (unmatched > 0) link = link.dropLast(minOf(unmatched, link.takeLastWhile { it == closing }.length))
            }
            val uri = runCatching { URI(link) }.getOrNull() ?: return@mapNotNull null
            link.takeIf { !uri.host.isNullOrBlank() && uri.rawUserInfo == null }
        }.distinct().take(100).toSet()

        fun resolve(options: WebSearchOptions, text: String, limited: Boolean, currentMessage: String = text): WebTurnBindings {
            options.validationError()?.let { throw IllegalArgumentException(it) }
            val scope = WebAcquisitionScope.from(text)
            val enabled = options.mode != WebSearchMode.OFF
            // A follow-up can inherit a subject, but never a list of authorized URLs.
            val links = when {
                !enabled -> null
                options.mode == WebSearchMode.LINKS_ONLY -> messageLinks(currentMessage)
                !scope.searchAllowed && scope.pagesAllowed -> messageLinks(currentMessage).takeIf { it.isNotEmpty() }
                else -> null
            }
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
