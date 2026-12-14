package dev.chungjungsoo.gptmobile.data.model

import dev.chungjungsoo.gptmobile.data.research.feature.ResearchFeatureSettings
import dev.chungjungsoo.gptmobile.data.research.feature.ResearchIntelligenceResolver
import dev.chungjungsoo.gptmobile.data.research.feature.ResearchSettingsOrigin
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchIntelligenceSettingsMigrationTest {
    @Test fun newInstallAndStoredLegacyHaveDifferentRoutingProvenance() {
        assertEquals(ResearchPolicyProvenance.VERSIONED_DEFAULT, AppFeatureSettings().researchFeature.intelligence?.provenance)
        assertNull(FeatureSettingsJson.decode("{}").researchFeature.intelligence)
        val legacy = FeatureSettingsJson.decode("""{"researchFeature":{"crawlerProfileUid":"old-worker","reviewerProfileUid":"old-reviewer"}}""")
        assertNull(legacy.researchFeature.intelligence)
        assertEquals("old-worker", legacy.researchFeature.crawlerProfileUid)
        assertEquals("old-reviewer", legacy.researchFeature.reviewerProfileUid)
    }

    @Test fun explicitSelectionAndMoneySurviveUnrelatedMutation() {
        val settings = ResearchIntelligenceSettings(defaultProfile = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, "chosen"), cloudBudgetMicros = 123456).explicit()
        val raw = FeatureSettingsJson.merge(null, AppFeatureSettings(), AppFeatureSettings(researchFeature = ResearchFeatureSettings(intelligence = settings)))
        val previous = FeatureSettingsJson.decode(raw)
        val saved = FeatureSettingsJson.decode(FeatureSettingsJson.merge(raw, previous, previous.copy(edgeFades = !previous.edgeFades)))
        assertEquals(settings, saved.researchFeature.intelligence)
    }

    @Test fun futureIncompatibleSettingsAreOpaqueInactiveAndSurviveUnrelatedEdit() {
        val raw = """{"researchFeature":{"intelligence":{"schemaVersion":9,"enabled":true,"defaultProfile":{"mode":"FUTURE"},"cloudBudgetMicros":{"currency":"other"},"opaque":[7,8]}}}"""
        val current = FeatureSettingsJson.decode(raw)
        assertFalse(requireNotNull(current.researchFeature.intelligence).supported)
        assertFalse(requireNotNull(current.researchFeature.intelligence).enabled)
        val saved = Json.parseToJsonElement(FeatureSettingsJson.merge(raw, current, current.copy(edgeFades = !current.edgeFades))).jsonObject
        assertEquals(Json.parseToJsonElement(raw).jsonObject["researchFeature"], saved["researchFeature"])
    }

    @Test fun unknownStrategyInCurrentSchemaDoesNotBecomeAdaptiveByAccident() {
        val raw = """{"schemaVersion":1,"strategy":"UNRECOGNIZED","defaultProfile":{"mode":"ACTIVE_CHAT"}}"""
        val value = Json.decodeFromString<ResearchIntelligenceSettings>(raw)
        assertFalse(value.supported)
        assertEquals(Json.parseToJsonElement(raw), Json.parseToJsonElement(Json.encodeToString(value)))
    }

    @Test fun resolutionUsesTaskConversationPluginThenDefaultsAndKeepsExplicitLegacyRole() {
        fun route(uid: String) = ResearchIntelligenceSettings(defaultProfile = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, uid)).explicit()
        val defaults = route("default")
        val plugin = route("plugin")
        val conversation = route("conversation")
        val features = AppFeatureSettings(researchFeature = ResearchFeatureSettings(crawlerProfileUid = "examiner", intelligence = defaults), conversationResearch = mapOf(4 to MultiSearchResearchSelection(intelligence = conversation)))
        val tools = ChatMcpToolConfig(research = MultiSearchResearchSelection(intelligence = plugin))
        val task = ResearchIntelligenceResolver.resolve(features, 4, tools, route("task"))
        assertEquals(ResearchSettingsOrigin.TASK_OVERRIDE, task.origin)
        assertEquals("task", task.settings?.defaultProfile?.profileUid)
        assertEquals("examiner", task.settings?.examinerProfile?.profileUid)
        assertEquals("conversation", ResearchIntelligenceResolver.resolve(features, 4, tools).settings?.defaultProfile?.profileUid)
        assertEquals("plugin", ResearchIntelligenceResolver.resolve(features, 7, tools).settings?.defaultProfile?.profileUid)
        assertEquals("default", ResearchIntelligenceResolver.resolve(features, 7, ChatMcpToolConfig()).settings?.defaultProfile?.profileUid)
    }

    @Test fun explicitNullIsStillLegacyAfterRepeatedNormalization() {
        val first = FeatureSettingsJson.normalize("""{"researchFeature":{"intelligence":null}}""")
        assertEquals(first, FeatureSettingsJson.normalize(first))
        assertNull(FeatureSettingsJson.decode(first).researchFeature.intelligence)
    }

    @Test fun malformedRequiredRouteOrOverflowingLimitCannotInstallDefaults() {
        for (raw in listOf("""{"defaultProfile":null}""", """{"pageAttemptLimit":9223372036854775807}""", """{"pageAttemptLimit":201}""", """{"defaultProfile":{"mode":"GATEWAY","futureSlot":{"grant":true}}}""")) {
            val value = Json.decodeFromString<ResearchIntelligenceSettings>(raw)
            assertFalse(value.supported)
            assertFalse(value.enabled)
            assertEquals(Json.parseToJsonElement(raw), Json.parseToJsonElement(Json.encodeToString(value)))
        }
    }

    @Test fun settingsRoundTripKeepsUnknownSupportedFieldsAndExactDecimalMoney() {
        val raw = """{"schemaVersion":1,"cloudBudgetMicros":500001,"futureDisplay":"retain"}"""
        val selected = Json.decodeFromString<ResearchIntelligenceSettings>(raw)
        assertTrue(selected.supported)
        assertEquals("0.500001", selected.cloudBudgetUsd())
        val saved = Json.parseToJsonElement(Json.encodeToString(selected.copy(caching = false))).jsonObject
        assertEquals("\"retain\"", saved["futureDisplay"].toString())
        assertEquals("500001", saved["cloudBudgetMicros"].toString())
    }
}
