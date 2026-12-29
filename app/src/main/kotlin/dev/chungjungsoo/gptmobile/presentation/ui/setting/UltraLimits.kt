package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings

internal enum class LimitUnit(val field: String) {
    COUNT("Value"),
    SECONDS("Seconds"),
    PERCENT("Percent");

    fun display(value: Int): String = when (this) {
        COUNT -> value.toString()
        PERCENT -> "$value%"
        SECONDS -> when {
            value < 60 -> "$value s"
            value % 60 == 0 -> "${value / 60} min"
            else -> "${value / 60} min ${value % 60} s"
        }
    }
}

/** The editor, change summary and reset all use these same fields. */
internal class UltraLimit(
    val label: String,
    val read: (ModelDelegationSettings) -> Int,
    val range: IntRange,
    val step: Int = 1,
    val unit: LimitUnit = LimitUnit.COUNT,
    val hintId: Int? = null,
    val hint: String? = null,
    val ceiling: (ModelDelegationSettings) -> Int = { range.last },
    val impact: ModelDelegationSettings.(Int) -> String? = { null },
    val write: ModelDelegationSettings.(Int) -> ModelDelegationSettings
) {
    val defaultValue = read(defaults)

    fun changed(config: ModelDelegationSettings) = read(config) != defaultValue

    private companion object {
        val defaults = ModelDelegationSettings()
    }
}

internal object UltraLimits {
    val parallel = UltraLimit("Parallel specialists", ModelDelegationSettings::maxConcurrentDelegates, 1..4) { copy(maxConcurrentDelegates = it) }
    val preparation = UltraLimit("Preparation time", ModelDelegationSettings::preparationTimeoutSeconds, 30..3600, 30, LimitUnit.SECONDS, hintId = R.string.v0950_text_9ca1ae9b7d) { copy(preparationTimeoutSeconds = it) }
    val groups = linkedMapOf(
        "Search and pages" to listOf(
            UltraLimit("Search queries", ModelDelegationSettings::maxSearchQueries, 1..20) { copy(maxSearchQueries = it) },
            UltraLimit("Results per search engine", ModelDelegationSettings::searchResultsPerEngine, 1..10) { copy(searchResultsPerEngine = it) },
            UltraLimit("Pages to read", ModelDelegationSettings::maxPages, 0..32) { copy(maxPages = it) },
            UltraLimit("Crawl depth", ModelDelegationSettings::crawlDepth, 0..8) { copy(crawlDepth = it) },
            UltraLimit("Parallel page requests", ModelDelegationSettings::pageFetchConcurrency, 1..16) { copy(pageFetchConcurrency = it) },
            UltraLimit("Characters per page", ModelDelegationSettings::maxPageCharacters, 1000..96000, 1000) { copy(maxPageCharacters = it) }
        ),
        "Calls and tokens" to listOf(
            UltraLimit("Specialist calls per turn", ModelDelegationSettings::maxLocalModelCalls, 1..48, hintId = R.string.v0950_text_da8ff75cb9) { copy(maxLocalModelCalls = it) },
            UltraLimit("Research requests per turn", ModelDelegationSettings::maxCallsPerTurn, 1..16) { copy(maxCallsPerTurn = it) },
            UltraLimit("Output tokens per call", ModelDelegationSettings::maxOutputTokens, 64..4096, 64, hintId = R.string.v0950_text_bf4ee490da) { copy(maxOutputTokens = it) },
            UltraLimit("Brief tokens", ModelDelegationSettings::handoffTokens, 128..8192, 128, hintId = R.string.v0950_text_be21cb5e04) { copy(handoffTokens = it) },
            UltraLimit("Input characters per step", ModelDelegationSettings::maxInputCharacters, 1000..64000, 500, hint = "Limits delegated tasks and research excerpts. The token limit also applies to specialist prompts.") { copy(maxInputCharacters = it) },
            UltraLimit(
                "Input tokens per specialist",
                ModelDelegationSettings::maxInputTokensPerDelegate,
                1000..12000,
                500,
                hint = "Includes the prompt and tool definitions.",
                impact = { next ->
                    when {
                        next < retryChunkSizeTokens -> "Chunk and retry sizes will also drop to $next tokens."
                        next < chunkSizeTokens -> "Chunk size will also drop to $next tokens."
                        else -> null
                    }
                }
            ) { copy(maxInputTokensPerDelegate = it) },
            UltraLimit(
                "Tokens per chunk",
                ModelDelegationSettings::chunkSizeTokens,
                1000..12000,
                500,
                hint = "Limited by input tokens per specialist.",
                ceiling = { it.maxInputTokensPerDelegate },
                impact = { next -> if (next < retryChunkSizeTokens) "Retry size will also drop to $next tokens." else null }
            ) { copy(chunkSizeTokens = it) },
            UltraLimit(
                "Tokens per retry chunk",
                ModelDelegationSettings::retryChunkSizeTokens,
                500..12000,
                250,
                hint = "A retry can use at most the current chunk size.",
                ceiling = { minOf(it.chunkSizeTokens.coerceAtLeast(1000), it.maxInputTokensPerDelegate.coerceAtLeast(1000)) }
            ) { copy(retryChunkSizeTokens = it) },
            UltraLimit("Tool result threshold in characters", ModelDelegationSettings::compactionThresholdCharacters, 256..48000, 256, hint = "When tool result compression is on, smaller results pass through unchanged. Profile teams skip this compression.") { copy(compactionThresholdCharacters = it) }
        ),
        "Timeouts" to listOf(
            UltraLimit("Research timeout", ModelDelegationSettings::timeoutSeconds, 5..300, 5, LimitUnit.SECONDS, hint = "Limits individual research steps. Preparation time covers the whole turn, including review.") { copy(timeoutSeconds = it) },
            UltraLimit("First response", ModelDelegationSettings::timeToFirstTokenTimeoutSeconds, 5..90, 5, LimitUnit.SECONDS, hintId = R.string.v0950_text_b57abf784e) { copy(timeToFirstTokenTimeoutSeconds = it) },
            UltraLimit("Idle time", ModelDelegationSettings::idleTokenTimeoutSeconds, 5..90, 5, LimitUnit.SECONDS, hintId = R.string.v0950_text_f47f1e86b9) { copy(idleTokenTimeoutSeconds = it) },
            UltraLimit("Runtime per specialist", ModelDelegationSettings::maxDelegateRuntimeSeconds, 30..120, 5, LimitUnit.SECONDS, hintId = R.string.v0950_text_94f050b3fc) { copy(maxDelegateRuntimeSeconds = it) }
        ),
        "Retries and battery" to listOf(
            UltraLimit("Retries per specialist", ModelDelegationSettings::localRetryLimit, 0..10, hint = "Retries share the preparation deadline. Profile teams skip retries, and some failures stop immediately.") { copy(localRetryLimit = it) },
            UltraLimit("Discarded local tokens per turn", ModelDelegationSettings::maxWastedLocalTokensPerTurn, 1000..64000, 1000, hintId = R.string.v0950_text_6f05522f67) { copy(maxWastedLocalTokensPerTurn = it) },
            UltraLimit("Low battery threshold", ModelDelegationSettings::lowBatteryThresholdPercent, 0..50, 1, LimitUnit.PERCENT, hint = "Pause intensive local research at or below this level.") { copy(lowBatteryThresholdPercent = it) }
        )
    )
    val all = listOf(parallel, preparation) + groups.values.flatten()
}

internal fun ModelDelegationSettings.resetUltraLimits(): ModelDelegationSettings =
    UltraLimits.all.fold(this) { settings, limit ->
        if (limit.changed(settings)) limit.write(settings, limit.defaultValue) else settings
    }
