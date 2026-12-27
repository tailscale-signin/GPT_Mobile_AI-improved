package dev.chungjungsoo.gptmobile.data.model

import dev.chungjungsoo.gptmobile.presentation.ui.setting.SearchDiagnosticStatus
import dev.chungjungsoo.gptmobile.presentation.ui.setting.parseWebCost
import dev.chungjungsoo.gptmobile.presentation.ui.setting.publicQuerySuggestion
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class WebSearchOptionsTest {
    @Test fun legacyDefaultsAndRoundTrip() {
        assertEquals(WebSearchOptions(), Json.decodeFromString<WebSearchOptions>("{}"))
        val value = WebSearchOptions(WebSearchMode.LINKS_ONLY, languageTag = "pt-BR", narrowMetered = true)
        assertEquals(value, Json.decodeFromString<WebSearchOptions>(Json.encodeToString(value)))
    }

    @Test fun profileNeverRetainsTurnKeywordsOrRetryExclusions() {
        val value = WebSearchOptions(
            query = "private",
            languageTag = " fr-ca ",
            avoidEngines = listOf("external"),
            includeDomains = listOf(" CAFÉ.ca. ", "xn--caf-dma.ca")
        )
        val saved = value.forProfile()
        assertEquals(WebSearchOptions(languageTag = "fr-CA", includeDomains = listOf("xn--caf-dma.ca")), saved)
        assertNull(saved.validationError())
    }

    @Test fun presetReplacesFilterAndKeepsOtherOptions() {
        val value = WebSearchOptions(languageTag = "fr-CA", includeDomains = listOf("example.ca"))
        val preset = WebSourcePreset("Forum", listOf("example.org"), exclude = true)
        assertEquals(WebSearchOptions(languageTag = "fr-CA", excludeDomains = preset.domains), preset.applyTo(value))
        assertEquals(listOf("example.ca"), value.includeDomains)
        WebSourcePreset.examples.forEach { assertNull(it.applyTo(value).normalized().validationError()) }
    }

    @Test fun rejectsUnsafeOrAmbiguousSiteListsAndInvalidLanguages() {
        listOf("localhost", "*.ca", "foo.ca/path", "https://foo.ca", "foo.ca:8080", "127.0.0.1").forEach {
            assertNotNull(WebSearchOptions(includeDomains = listOf(it)).normalized().validationError())
        }
        assertNotNull(WebSearchOptions(includeDomains = listOf("a.ca"), excludeDomains = listOf("b.ca")).validationError())
        assertNotNull(WebSearchOptions(includeDomains = (1..21).map { "site$it.ca" }).validationError())
        assertNotNull(WebSearchOptions(languageTag = "fr_CA").normalized().validationError())
    }

    @Test fun exactDatesAndZoneAreValidatedTogether() {
        val valid = WebSearchOptions(startDate = "2024-02-29", endDate = "2024-02-29", zoneId = "America/Toronto", includeUndated = false)
        assertNull(valid.validationError())
        assertNotNull(valid.copy(startDate = "2023-02-29").validationError())
        assertNotNull(valid.copy(startDate = "2024-03-01").validationError())
        assertNotNull(valid.copy(zoneId = "invalid").validationError())
    }

    @Test fun limitsActivateOnlyOnSelectedConditions() {
        for (flags in 0..7) {
            for (state in 0..7) {
                val value = WebSearchOptions(narrowMobile = flags and 1 != 0, narrowMetered = flags and 2 != 0, narrowBattery = flags and 4 != 0)
                assertEquals(flags and state != 0, value.limitedBy(state and 1 != 0, state and 2 != 0, state and 4 != 0))
            }
        }
    }

    @Test fun localSuggestionDropsRecognizableSecretsAndPaths() {
        val draft = """compare user@example.com D:\private\file.txt /home/a/db https://host/q?key=x account:01234567 token=sekret 123456789012 pricing"""
        assertEquals("compare pricing", publicQuerySuggestion(draft))
    }

    @Test fun spendingLimitUsesExactMillionthsOfADollar() {
        assertEquals(1L, parseWebCost("0.000001"))
        assertEquals(0L, parseWebCost("0"))
        assertEquals(1_500_000L, parseWebCost("1.50"))
        listOf("", "-1", "0.0000001", "1e3", "9999999999999").forEach { assertNull(parseWebCost(it)) }
    }

    @Test fun diagnosticsKeepActionableCausesSeparate() {
        assertEquals(SearchDiagnosticStatus.AUTH, SearchDiagnosticStatus.classify("authentication_failed", 0, true))
        assertEquals(SearchDiagnosticStatus.SETUP, SearchDiagnosticStatus.classify("permission_denied", 0, true))
        assertEquals(SearchDiagnosticStatus.THROTTLED, SearchDiagnosticStatus.classify("429", 0, true))
        assertEquals(SearchDiagnosticStatus.UNAVAILABLE, SearchDiagnosticStatus.classify("challenge", 0, true))
        assertEquals(SearchDiagnosticStatus.TIMEOUT, SearchDiagnosticStatus.classify("timeout", 0, true))
        assertEquals(SearchDiagnosticStatus.SUCCESS, SearchDiagnosticStatus.classify(null, 1, false))
        assertEquals(SearchDiagnosticStatus.EMPTY, SearchDiagnosticStatus.classify(null, 0, false))
    }
}
