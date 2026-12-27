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
}
