package dev.chungjungsoo.gptmobile.data.model

/** Explicit, reversible reset scopes. Accounts, credentials and workspace identity are never inputs. */
enum class PluginRecommendationGroup(val title: String) { BEHAVIOR("Behavior"), ADVANCED("Execution limits") }

object PluginRecommendations {
    fun groups(id: String): List<PluginRecommendationGroup> =
        if (id in setOf(ToolPluginId.GITHUB, ToolPluginId.AMAZON_SEARCH, ToolPluginId.AMAZON_FREE, ToolPluginId.WEB_SEARCH, ToolPluginId.CALCULATOR, ToolPluginId.DEVICE_LOCATION, ToolPluginId.READ_URL, ToolPluginId.READ_FILES)) {
            PluginRecommendationGroup.entries
        } else {
            listOf(PluginRecommendationGroup.ADVANCED)
        }

    fun apply(id: String, group: PluginRecommendationGroup, current: PluginExecutionSettings): PluginExecutionSettings =
        restore(
            id,
            group,
            current,
            PluginExecutionSettings(
                searchResults = minOf(current.searchResults, 5),
                searchTotalResults = current.searchTotalResults,
                searchSafeSearch = if (current.searchSafeSearch == SearchSafeSearch.STRICT) SearchSafeSearch.STRICT else SearchSafeSearch.MODERATE,
                amazonDailyRequests = minOf(current.amazonDailyRequests, 100)
            )
        )

    /** Undo restores only this group's fields, retaining later changes in another group. */
    fun restore(id: String, group: PluginRecommendationGroup, current: PluginExecutionSettings, before: PluginExecutionSettings): PluginExecutionSettings {
        if (group == PluginRecommendationGroup.ADVANCED) {
            return current.copy(
                timeoutSeconds = before.timeoutSeconds,
                maxOutputCharacters = before.maxOutputCharacters,
                githubCacheSeconds = if (id == ToolPluginId.GITHUB) before.githubCacheSeconds else current.githubCacheSeconds
            )
        }
        return when (id) {
            ToolPluginId.GITHUB -> current.copy(
                githubCopilotEnabled = before.githubCopilotEnabled,
                githubCopilotFixCi = before.githubCopilotFixCi,
                githubCopilotResolveConflicts = before.githubCopilotResolveConflicts
            )
            ToolPluginId.AMAZON_SEARCH, ToolPluginId.AMAZON_FREE -> current.copy(
                searchResults = before.searchResults,
                amazonIncludeSponsored = before.amazonIncludeSponsored,
                amazonFreshPrices = before.amazonFreshPrices,
                amazonDailyRequests = before.amazonDailyRequests
            )
            ToolPluginId.WEB_SEARCH -> current.copy(
                searchResults = before.searchResults,
                searchTotalResults = before.searchTotalResults,
                searchResultOrder = before.searchResultOrder,
                searchSafeSearch = before.searchSafeSearch
            )
            ToolPluginId.CALCULATOR -> current.copy(decimalPlaces = before.decimalPlaces)
            ToolPluginId.DEVICE_LOCATION -> current.copy(nearbyPlaces = before.nearbyPlaces, nearbyRadiusMeters = before.nearbyRadiusMeters)
            ToolPluginId.READ_URL -> current.copy(includePageLinks = before.includePageLinks)
            ToolPluginId.READ_FILES -> current.copy(fileExcerptLines = before.fileExcerptLines)
            // Region, time zone, custom readers and versioned processing policies are explicit choices.
            else -> current
        }
    }
}
