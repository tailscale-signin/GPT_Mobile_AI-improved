package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.context.CapturedProviderAuthority
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistPublicBriefingTest {
    private val profile = PlatformV2(uid = "selected", name = "Writing", model = "small", apiUrl = "https://example.org/v1")
    private val item = AssistHighlight(
        "id", "topic", "Blender 5 released", "The project released version 5 on Monday.", "public",
        "https://example.com/private-query", 1L, 10L, "private reason", "private interest", replyProfile = "private profile"
    )

    @Test fun routingAndConsentCannotBeInferredFromTheEffortOrProfileName() {
        val selected = AssistProfileResolver.select(AssistPreferences(), profile)
        for (level in IntelligenceEffort.entries) {
            val off = selected.copy(intelligence = level)
            assertFalse(AssistPublicBriefing.enabled(profile, off))
            val on = off.copy(
                aiBriefingProfile = profile.uid,
                aiBriefingModel = profile.model,
                aiBriefingRoute = CapturedProviderAuthority.routeRevision(profile)
            )
            assertTrue(AssistPublicBriefing.enabled(profile, on))
            assertFalse(AssistPublicBriefing.enabled(profile.copy(uid = "other"), on))
            assertFalse(AssistPublicBriefing.enabled(profile.copy(model = "large"), on))
            assertFalse(AssistPublicBriefing.enabled(profile.copy(apiUrl = "https://different.example"), on))
            assertFalse(AssistPublicBriefing.enabled(profile.copy(compatibleType = ClientType.FREE), on))
            assertFalse(AssistPublicBriefing.enabled(profile, on.copy(publicChecks = false)))
            assertFalse(AssistPublicBriefing.enabled(profile, on.copy(profileRevision = "changed")))
            assertFalse(AssistPublicBriefing.enabled(profile.copy(disableAllTools = true), on))
            assertFalse(AssistPublicBriefing.enabled(profile.copy(disableRemoteTools = true), on))
            val changed = AssistFeedState(preferences = on).withPreferences(on.copy(profile = "different"))
            assertTrue(changed.preferences.aiBriefingRoute.isEmpty())
        }
    }

    @Test fun theRequestOnlyContainsPublicTextAndRejectsLinksAndInventedNumbers() {
        val prompt = AssistPublicBriefing.prompt(item)
        assertEquals(setOf("headline", "excerpt"), Json.parseToJsonElement(prompt).jsonObject.keys)
        assertFalse(prompt.contains("private"))
        val result = "Blender 5 was released on Monday."
        assertEquals(result, AssistPublicBriefing.checked(result, item))
        assertNull(AssistPublicBriefing.checked("Blender 8 was released on Monday.", item))
        assertNull(AssistPublicBriefing.checked("Visit https://example.com for the download.", item))
        assertNull(AssistPublicBriefing.checked("**Blender 5 was released on Monday.**", item))
        assertNull(AssistPublicBriefing.checked("Blender 5 was...", item))
    }

    @Test fun inventedNamesReversedResultsAndStrongerClaimsKeepTheOriginalExcerpt() {
        assertNull(AssistPublicBriefing.checked("Unity 5 was released on Monday.", item))
        assertNull(AssistPublicBriefing.checked("Blender was released on Tuesday.", item))
        assertNull(AssistPublicBriefing.checked("Blender was released. The project released version 5.", item))
        val uncertain = item.copy(title = "Blender may add an exporter", detail = "The release date is not confirmed.")
        assertNull(AssistPublicBriefing.checked("Blender may add an exporter and the release date is confirmed.", uncertain))
        assertNull(AssistPublicBriefing.checked("Blender has an exporter.", uncertain))
        val cautious = "Blender may add an exporter and the date is not confirmed."
        assertEquals(cautious, AssistPublicBriefing.checked(cautious, uncertain))
        val result = item.copy(title = "Toronto beat Chicago", detail = "The score was 103 to 97.")
        assertNull(AssistPublicBriefing.checked("Chicago beat Toronto 103 to 97.", result))
        assertNull(AssistPublicBriefing.checked("Toronto beat Chicago 97 to 103.", result))
        assertEquals("Toronto beat Chicago 103 to 97.", AssistPublicBriefing.checked("Toronto beat Chicago 103 to 97.", result))
    }

    @Test fun quantitiesStayAttachedToTheirCurrencyOrPercentageAndOnlySentEvidenceCanBeUsed() {
        val update = item.copy(title = "Transit fares drop 5%", detail = "The new fare is $3.20.")
        assertNull(AssistPublicBriefing.checked("Transit fares drop 5.", update))
        assertNull(AssistPublicBriefing.checked("Transit fares drop $5.", update))
        assertNull(AssistPublicBriefing.checked("Transit fares drop 5% to €3.20.", update))
        val matching = "Transit fares drop 5% to $3.20."
        assertEquals(matching, AssistPublicBriefing.checked(matching, update))
        assertNull(AssistPublicBriefing.checked("Blender 5 was released in Oslo.", item.copy(detail = "word ".repeat(80) + "released in Oslo")))
    }

    @Test fun normalRewordingKeepsRolesAndUncertaintyWithoutRequiringUnrelatedDetails() {
        val update = item.copy(detail = "The project released version 5 on Monday. More tutorials may follow.")
        for (summary in listOf("Blender 5 launched.", "On Monday, Blender 5 was launched.")) {
            assertEquals(summary, AssistPublicBriefing.checked(summary, update))
        }
        val plans = item.copy(title = "Toronto may add a bus route", detail = "The project could add a route.")
        assertEquals("Toronto might add a bus route.", AssistPublicBriefing.checked("Toronto might add a bus route.", plans))
        assertNull(AssistPublicBriefing.checked("Toronto added a bus route.", plans))
        assertNull(AssistPublicBriefing.checked("Toronto may not add a bus route.", plans))
        val score = item.copy(title = "Toronto beat Chicago", detail = "The score was 103 to 97 on Monday.")
        assertNull(AssistPublicBriefing.checked("Monday, Chicago defeated Toronto 103 to 97.", score))
        assertNull(AssistPublicBriefing.checked("Monday, Toronto defeated Chicago 97 to 103.", score))
    }

    @Test fun repeatedRejectedOutputsPauseTheRouteButNeverBlockAnotherModel() {
        val meter = BriefingAcceptance()
        repeat(6) { meter.record("a", it == 2, 10L) }
        assertFalse(meter.allowed("a", 20L))
        assertTrue(meter.allowed("b", 20L))
        assertTrue(meter.allowed("a", 3_600_000_000_010L))
        repeat(6) { meter.record("a", true, 3_600_000_000_011L) }
        assertTrue(meter.allowed("a", 3_600_000_000_012L))
    }

    @Test fun invalidCachedSummaryFallsBackWithoutLosingItsDeliveryOrProfile() {
        val saved = item.copy(briefing = "Unity 5 was released on Monday.", aiWritten = true, deliveryId = "card-4", replyRevision = "original")
        assertEquals(saved.copy(briefing = item.detail, aiWritten = false), AssistPublicBriefing.restore(saved))
        val supported = saved.copy(briefing = "Blender 5 was released on Monday.")
        assertEquals(supported, AssistPublicBriefing.restore(supported))
    }
}
