package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.catalog.GitHubMarketplaceCatalog
import dev.chungjungsoo.gptmobile.data.catalog.GitHubMarketplacePackage
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.ToolServiceCatalog

/** A suggestion never grants access. The user must choose the action in chat. */
internal data class ChatPluginSuggestion(
    val id: String,
    val name: String,
    val terms: List<String>,
    val toolIds: List<String> = emptyList(),
    val marketplace: GitHubMarketplacePackage? = null
)

internal object ChatPluginSuggestions {
    private val builtIns = listOf(
        ChatPluginSuggestion(ToolPluginId.DEVICE_LOCATION, "Device Location", listOf("my current location", "my location", "where am i", "my gps coordinates", "my coordinates", "device location", "near me"), listOf("device_location")),
        ChatPluginSuggestion(ToolPluginId.WEB_SEARCH, "Web Search", listOf("search the web", "search online", "web search"), listOf("web_search")),
        ChatPluginSuggestion(ToolPluginId.NEWS, "News", listOf("latest news", "news headlines", "current headlines"), listOf("news")),
        ChatPluginSuggestion(ToolPluginId.GITHUB, "GitHub", listOf("github repository", "github pull request", "github issues")),
        ChatPluginSuggestion(ToolPluginId.AMAZON_FREE, "Public Amazon search", listOf("search amazon", "amazon products", "amazon prices")),
        ChatPluginSuggestion(ToolPluginId.HEALTH_CONNECT, "Health Connect", listOf("my step count", "my sleep history", "my heart rate", "my health summary")),
        ChatPluginSuggestion(ToolPluginId.AIRBNB, "Airbnb", listOf("airbnb", "vacation rental"), listOf("airbnb")),
        ChatPluginSuggestion(ToolPluginId.DEEP_RESEARCH, "Deep Research", listOf("search for papers", "review the literature", "academic papers"))
    )

    private val marketplaceTerms = mapOf(
        "ticketmaster" to listOf("concert tickets", "events near me"),
        "yelp" to listOf("restaurants on yelp"),
        "openrouteservice" to listOf("openrouteservice walking route"),
        "overpass" to listOf("overpass restrooms"),
        "nominatim" to listOf("nominatim geocode")
    )

    // Match explicit requests only. Quoted examples, explanations and negations should not
    // trigger permission requests or suggest installing a service.
    fun find(text: String): List<ChatPluginSuggestion> {
        val prompt = text.trim().lowercase(java.util.Locale.ROOT)
        if (prompt.length !in 1..500 ||
            prompt.contains('`') ||
            prompt.contains('"') ||
            Regex("\\b(?:without|do not|don't|never|explain|how do|how does)\\b").containsMatchIn(prompt) ||
            (prompt.startsWith("what is ") && !prompt.startsWith("what is my "))
        ) {
            return emptyList()
        }
        val namedServices = ToolServiceCatalog.integrated.filter { service -> builtIns.none { it.id == service.id } }.map { service ->
            ChatPluginSuggestion(service.id, service.name, listOf(service.name.lowercase(java.util.Locale.ROOT)))
        }
        val marketplace = GitHubMarketplaceCatalog.packages.filter { it.canConnect }.map { entry ->
            ChatPluginSuggestion(entry.id, entry.preset.name, listOf(entry.preset.name.lowercase(java.util.Locale.ROOT)) + marketplaceTerms[entry.provider].orEmpty(), marketplace = entry)
        }
        val candidates = builtIns + marketplace + namedServices
        return candidates.filter { candidate ->
            candidate.terms.any { term ->
                Regex("(?<![a-z0-9])${Regex.escape(term)}(?![a-z0-9])").containsMatchIn(prompt)
            }
        }.distinctBy { it.id }.take(3)
    }
}
