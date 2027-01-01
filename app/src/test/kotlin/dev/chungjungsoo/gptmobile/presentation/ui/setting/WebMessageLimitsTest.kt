package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.model.WebSearchMode
import dev.chungjungsoo.gptmobile.data.model.WebSearchOptions
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class WebMessageLimitsTest {
    private val options = WebSearchOptions(zoneId = "America/Toronto")

    @Test fun allSevenPreviewsRespectDeviceAndUserLimits() {
        val rows = listOf(
            WebMessageLimits(4, 8, 2, 2, 4, 0, null),
            WebMessageLimits(4, 12, 4, 2, 6, 0, null),
            WebMessageLimits(5, 16, 4, 2, 10, 1, null),
            WebMessageLimits(6, 20, 5, 3, 20, 1, null),
            WebMessageLimits(12, 40, 12, 4, 50, 2, null),
            WebMessageLimits(32, 100, 100, 6, 100, 3, null),
            WebMessageLimits(32, 100, 100, 12, 100, 4, null)
        )
        for (level in IntelligenceEffort.entries) {
            val expected = rows[level.sliderIndex]
            assertEquals(expected, options.messageLimits("Search for film news", level, 100, false))
            assertEquals(
                WebMessageLimits(4, 5, minOf(expected.pages, 4), if (level == IntelligenceEffort.INSTANT) 1 else 2, 4, expected.gatewayDepth, null),
                options.messageLimits("Search for film news", level, 5, true)
            )
        }
    }

    @Test fun onlyEligibleDistinctLinksCountAndCannotExpand() {
        val only = options.copy(mode = WebSearchMode.LINKS_ONLY, includeDomains = listOf("example.org"))
        val draft = "Read [one](https://example.org/a), https://example.org/a and https://example.net/b"
        for (level in IntelligenceEffort.entries) {
            assertEquals(WebMessageLimits(0, 0, 1, 1, 1, 0, 1), only.messageLimits(draft, level, 100, false))
            assertEquals(WebMessageLimits(0, 0, 0, 0, 0, 0, 0), only.messageLimits("https://example.net", level, 100, false))
        }
    }

    @Test fun disabledAndSearchOnlyRequestsNeverSuggestPageReads() {
        val off = WebMessageLimits(0, 0, 0, 0, 0, 0, null)
        val level = IntelligenceEffort.ULTRA
        assertEquals(off, options.messageLimits("Offline only. Latest news?", level, 100, false))
        assertEquals(off, options.copy(mode = WebSearchMode.OFF).messageLimits("Search for film news", level, 100, false))
        assertEquals(WebMessageLimits(32, 100, 0, 0, 0, 0, null), options.messageLimits("Search for film news without crawling.", level, 100, false))
    }

    @Test fun inclusiveDatesUseLocalCalendarAcrossMidnightLeapDayAndDaylightSaving() {
        val instant = Instant.parse("2024-03-01T04:50:00Z")
        for ((days, start) in listOf(1 to "2024-02-29", 7 to "2024-02-23", 30 to "2024-01-31", 90 to "2023-12-02")) {
            val range = requireNotNull(options.recentDates(days, instant))
            assertEquals(start, range.startDate)
            assertEquals("2024-02-29", range.endDate)
            assertFalse(range.includeUndated)
            assertEquals(options, range.recentDates(0, instant))
        }
        val spring = requireNotNull(options.recentDates(7, Instant.parse("2024-03-11T04:05:00Z")))
        assertEquals("2024-03-05", spring.startDate)
        assertEquals("2024-03-11", spring.endDate)
        assertNull(options.copy(zoneId = "Invalid/Zone").recentDates(7, instant))
        assertNull(options.recentDates(-1, instant))
    }
}
