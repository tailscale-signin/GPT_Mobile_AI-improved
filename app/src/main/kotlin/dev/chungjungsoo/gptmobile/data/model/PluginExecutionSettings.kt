package dev.chungjungsoo.gptmobile.data.model

import kotlinx.serialization.Serializable

@Serializable
data class PluginExecutionSettings(
    val timeoutSeconds: Int = 45,
    val maxOutputCharacters: Int = 32000,
    val searchResults: Int = 10,
    val searchSafeSearch: SearchSafeSearch = SearchSafeSearch.MODERATE,
    @kotlinx.serialization.EncodeDefault
    val searchDefaultsVersion: Int = 1,
    val decimalPlaces: Int = 8,
    val timeZone: String = "",
    val nearbyPlaces: Boolean = true,
    val nearbyRadiusMeters: Int = 1500,
    val includePageLinks: Boolean = true,
    val fileExcerptLines: Int = 200,
    val githubCacheSeconds: Int = 15,
    /** Copilot availability is independent of the selected model and never dispatches work by itself. */
    val githubCopilotEnabled: Boolean = true,
    val githubCopilotFixCi: Boolean = true,
    val githubCopilotResolveConflicts: Boolean = true,
    val amazonMarketplace: String = "amazon.ca",
    val amazonIncludeSponsored: Boolean = false,
    val amazonFreshPrices: Boolean = false,
    val newsCountry: String = "CA",
    val newsLanguage: String = "en",
    val crawlerNative: Boolean = true,
    val crawlerJina: Boolean = false,
    val crawlerMaxPages: Int = 100,
    val crawlerMaxDepth: Int = 2,
    @kotlinx.serialization.EncodeDefault
    val crawlerIntelligence: CrawlerIntelligenceSettings = CrawlerIntelligenceSettings(),
    val amazonDailyRequests: Int = 100,
    val retrievalIntelligence: RetrievalIntelligenceSettings = RetrievalIntelligenceSettings(),
    val searchTotalResults: Int = 100,
    val searchResultOrder: SearchResultOrder = SearchResultOrder.BALANCED,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val freePhotoSearch: Boolean = true
) {
    /** Explicit preset action only; loading settings never resets saved routes or permissions. */
    fun withEverydaySourceDefaults(): PluginExecutionSettings = copy(
        searchResults = minOf(searchResults, 5),
        searchSafeSearch = if (searchSafeSearch == SearchSafeSearch.STRICT) SearchSafeSearch.STRICT else SearchSafeSearch.MODERATE,
        searchDefaultsVersion = 1,
        retrievalIntelligence = retrievalIntelligence.copy(
            defaultProfile = RetrievalProfileSelection(),
            fallbackProfile = null,
            strategy = RetrievalStrategy.ADAPTIVE,
            acquisitionWorkers = minOf(retrievalIntelligence.acquisitionWorkers, 8),
            inferenceSlots = minOf(retrievalIntelligence.inferenceSlots, 2),
            maxPages = minOf(retrievalIntelligence.maxPages, 100),
            cloudBudgetMicros = minOf(retrievalIntelligence.cloudBudgetMicros, 500_000L),
            caching = true,
            verification = true
        ),
        crawlerIntelligence = crawlerIntelligence.copy(
            defaultProfileUid = null,
            fallbackProfileUid = null,
            strategy = CrawlerProcessingStrategy.ADAPTIVE,
            acquisitionWorkers = minOf(crawlerIntelligence.acquisitionWorkers, 8),
            inferenceSlots = minOf(crawlerIntelligence.inferenceSlots, 2),
            maxPages = minOf(crawlerIntelligence.maxPages, 100),
            cloudBudgetMicros = minOf(crawlerIntelligence.cloudBudgetMicros, 500_000L),
            caching = true,
            verification = true
        )
    ).normalized()

    fun crawlerRetrievalIntelligence(): RetrievalIntelligenceSettings =
        retrievalIntelligence.copy(maxPages = minOf(crawlerMaxPages, retrievalIntelligence.maxPages))

    /** Editing unrelated preferences must not raise an existing saved acquisition limit. */
    fun withCrawlerRetrievalIntelligence(value: RetrievalIntelligenceSettings): PluginExecutionSettings {
        val pagesChanged = value.maxPages != crawlerRetrievalIntelligence().maxPages
        return copy(
            crawlerMaxPages = if (pagesChanged) value.maxPages.coerceIn(1, 100) else crawlerMaxPages,
            retrievalIntelligence = value.copy(maxPages = if (pagesChanged) value.maxPages.coerceIn(1, 100) else retrievalIntelligence.maxPages)
        )
    }

    fun normalized() = copy(
        retrievalIntelligence = retrievalIntelligence.normalized(),
        crawlerMaxPages = crawlerMaxPages.coerceIn(1, 100),
        crawlerMaxDepth = crawlerMaxDepth.coerceIn(0, 5),
        crawlerIntelligence = crawlerIntelligence.normalized(),
        nearbyRadiusMeters = nearbyRadiusMeters.coerceIn(100, 5000),
        fileExcerptLines = fileExcerptLines.coerceIn(10, 2000),
        timeoutSeconds = timeoutSeconds.coerceIn(5, 120),
        maxOutputCharacters = maxOutputCharacters.coerceIn(1000, 128000),
        searchResults = searchResults.coerceIn(1, 10),
        searchTotalResults = searchTotalResults.coerceIn(1, 100),
        decimalPlaces = decimalPlaces.coerceIn(0, 15),
        githubCacheSeconds = githubCacheSeconds.coerceIn(0, 120),
        amazonDailyRequests = amazonDailyRequests.coerceIn(1, 100),
        newsCountry = newsCountry.uppercase(java.util.Locale.ROOT).takeIf { it.matches(Regex("[A-Z]{2}")) } ?: "CA",
        newsLanguage = newsLanguage.takeIf { it.matches(Regex("[a-z]{2}(-[A-Z]{2})?")) } ?: "en",
        amazonMarketplace = dev.chungjungsoo.gptmobile.data.amazon.AmazonProducts.marketplace(amazonMarketplace) ?: "amazon.ca"
    )
}
