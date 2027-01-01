package dev.chungjungsoo.gptmobile.data.backup

import dev.chungjungsoo.gptmobile.data.agent.AcceptedIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ResponseDetail
import dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPreference
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.context.ReasoningPreferenceOrigin
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.ConversationCombinedLifecycle
import dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IntelligenceAnswerPreferenceTest {
    @Test fun automaticLengthFollowsAllSevenLevelsAndTheirActualGenerationBudgets() {
        val expected = linkedMapOf(
            IntelligenceEffort.INSTANT to (ResponseDetail.CONCISE to 512),
            IntelligenceEffort.FAST to (ResponseDetail.CONCISE to 1024),
            IntelligenceEffort.MEDIUM to (ResponseDetail.NORMAL to 3072),
            IntelligenceEffort.BALANCED to (ResponseDetail.NORMAL to 4096),
            IntelligenceEffort.DEEP to (ResponseDetail.DETAILED to 16_384),
            IntelligenceEffort.PRO to (ResponseDetail.DETAILED to 32_768),
            IntelligenceEffort.ULTRA to (ResponseDetail.DETAILED to 32_768)
        )
        assertEquals(expected.keys.toList(), IntelligenceEffort.orderedLevels)
        for ((effort, value) in expected) {
            val (detail, output) = value
            assertEquals(detail, ResponseDetail.forEffort(effort))
            assertEquals(detail, ResponseDetail.forRequest("Explain how a compiler works.", effort, null))
            val budget = effort.budget.generation(131_072, 65_536, 512, concise = detail == ResponseDetail.CONCISE, detailed = detail == ResponseDetail.DETAILED)
            assertEquals(effort.title, 131_072 to output, budget)
        }
        assertEquals(null, ResponseDetail.forEffort(null))
        assertEquals(ResponseDetail.NORMAL, ResponseDetail.forRequest("Explain this compiler.", null, null))
    }

    @Test fun currentDetailAndRequiredLengthWinOverAutomaticComposerDefaults() {
        assertEquals(ResponseDetail.DETAILED, ResponseDetail.forRequest("Give a detailed explanation.", IntelligenceEffort.INSTANT, ResponseDetail.CONCISE))
        assertEquals(ResponseDetail.CONCISE, ResponseDetail.forRequest("Keep it short.", IntelligenceEffort.PRO, ResponseDetail.DETAILED))
        val short = IntelligenceEffort.INSTANT.budget.generation(32_768, 16_384, 512, concise = true)
        val required = IntelligenceEffort.INSTANT.budget.generation(32_768, 16_384, 512, requiredWords = 2_000, concise = true)
        assertTrue(required.second >= 4_000)
        assertTrue(required.second > short.second)
        val bounded = IntelligenceEffort.PRO.budget.generation(8_192, 512, 512, detailed = true)
        assertTrue(bounded.first <= 8_192)
        assertTrue(bounded.second <= 512)
    }

    @Test fun freshAutomaticLengthIsFrozenBeforeAQueuedTurnOrRetryChangesMode() {
        for (effort in IntelligenceEffort.entries) {
            val accepted = AcceptedIntelligenceSettings.capture(ChatMcpToolConfig(intelligenceEffort = effort))
            val restored = requireNotNull(AcceptedIntelligenceSettings.decode(accepted.json())).applyTo(
                ChatMcpToolConfig(intelligenceEffort = IntelligenceEffort.INSTANT, answerDetail = ResponseDetail.CONCISE, allToolsDisabled = true)
            )
            assertEquals(effort, restored.intelligenceEffort)
            assertEquals(ResponseDetail.forEffort(effort), restored.answerDetail)
            assertTrue(restored.allToolsDisabled)
        }
    }

    @Test fun photoRetryRestoresReviewedKeywordsWithoutGrantingAccessOrStartingResearch() {
        val options = dev.chungjungsoo.gptmobile.data.model.WebSearchOptions(
            query = "Paris",
            excludeDomains = listOf("example.org"),
            photoMode = dev.chungjungsoo.gptmobile.data.model.WebPhotoMode.PHOTOS
        )
        val request = ChatMcpToolConfig(galleryOnly = true, webSearch = options)
        val settings = AcceptedIntelligenceSettings.capture(request)
        val live = ChatMcpToolConfig(
            allToolsDisabled = true,
            disabledToolIds = setOf("web_search"),
            research = dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection(researchToggle = true)
        )
        val restored = requireNotNull(AcceptedIntelligenceSettings.decode(settings.json())).applyTo(live)
        assertTrue(restored.galleryOnly)
        assertEquals(options, restored.webSearch)
        assertEquals(null, restored.research)
        assertFalse(restored.isToolEnabled("web_search"))
        val ordinary = AcceptedIntelligenceSettings.capture(request.copy(galleryOnly = false))
        assertFalse(ordinary.json().toString().contains("Paris"))
        assertFalse(ordinary.json().containsKey("galleryOnly"))
        assertEquals(live.research, ordinary.applyTo(live).research)
    }

    @Test fun legacyAcceptedLengthCannotAcquireTodaysAutomaticProPreference() {
        val legacy = requireNotNull(AcceptedIntelligenceSettings.decode(AcceptedIntelligenceSettings(effort = IntelligenceEffort.PRO).json()))
        val restored = legacy.applyTo(ChatMcpToolConfig(intelligenceEffort = IntelligenceEffort.INSTANT, answerDetail = ResponseDetail.DETAILED))
        assertEquals(IntelligenceEffort.PRO, restored.intelligenceEffort)
        assertEquals(ResponseDetail.NORMAL, restored.answerDetail)
        assertEquals(ResponseDetail.NORMAL, ResponseDetail.forRequest("Explain this compiler.", restored.intelligenceEffort, restored.answerDetail))
        assertEquals("", restored.answerDetail?.preferenceInstruction("Explain this compiler."))
    }

    @Test fun recoveryChecksTheSameFrozenReasoningModeThatRetryRestores() {
        for (mode in ReasoningMode.entries) {
            for (conversation in listOf(null, true, false)) {
                val accepted = AcceptedIntelligenceSettings.capture(
                    ChatMcpToolConfig(reasoning = conversation, profileReasoningPreferences = mapOf("original" to ProfileReasoningPreference(mode, ReasoningPreferenceOrigin.USER)))
                )
                val current = ChatMcpToolConfig(reasoning = conversation != true, profileReasoningPreferences = mapOf("original" to ProfileReasoningPreference(ReasoningMode.ON)))
                val retried = accepted.applyTo(current)
                val actual = dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPolicy.forRequest(false, retried.profileReasoningPreferences?.get("original"), conversationOverride = retried.reasoning)
                assertEquals(actual, accepted.reasoningModeFor("original"))
                assertEquals(null, accepted.reasoningModeFor("different-profile"))
            }
        }
        assertEquals(null, AcceptedIntelligenceSettings(conversationReasoning = true).reasoningModeFor("original"))
    }

    @Test fun retryRestoresEveryAcceptedLevelWithoutRestoringOldToolGrants() {
        for (effort in IntelligenceEffort.entries) {
            val permissions = mutableMapOf("profile" to ProfileReasoningPreference(ReasoningMode.OFF, ReasoningPreferenceOrigin.USER))
            val accepted = AcceptedIntelligenceSettings.capture(ChatMcpToolConfig(intelligenceEffort = effort, answerDetail = ResponseDetail.CONCISE, profileReasoningPreferences = permissions))
            permissions["profile"] = ProfileReasoningPreference(ReasoningMode.ON, ReasoningPreferenceOrigin.USER)
            val restored = requireNotNull(AcceptedIntelligenceSettings.decode(accepted.json())).applyTo(ChatMcpToolConfig(intelligenceEffort = IntelligenceEffort.INSTANT, answerDetail = ResponseDetail.DETAILED, allToolsDisabled = true, maxToolCalls = 2))
            assertEquals(effort, restored.intelligenceEffort)
            assertEquals(ResponseDetail.CONCISE, restored.answerDetail)
            assertEquals(ReasoningMode.OFF, restored.profileReasoningPreferences?.get("profile")?.mode)
            assertTrue(restored.allToolsDisabled)
            assertEquals(2, restored.maxToolCalls)
        }
    }

    @Test fun unrelatedOrFutureSnapshotsCannotBecomeAcceptedControls() {
        assertEquals(null, AcceptedIntelligenceSettings.decode(null))
        assertTrue(runCatching { AcceptedIntelligenceSettings.decode(JsonObject(emptyMap())) }.isFailure)
        assertTrue(runCatching { AcceptedIntelligenceSettings.decode(AcceptedIntelligenceSettings(schemaVersion = 2).json()) }.isFailure)
    }

    @Test fun savedLengthCannotOverrideTheCurrentAnswerRequest() {
        assertEquals("", ResponseDetail.DETAILED.preferenceInstruction("Be concise."))
        assertEquals("", ResponseDetail.CONCISE.preferenceInstruction("Give a detailed explanation."))
        assertTrue(ResponseDetail.CONCISE.preferenceInstruction("Check the attached contract.").contains("Do not reduce the depth of checking"))
        assertEquals("", ResponseDetail.NORMAL.preferenceInstruction("Check it."))
    }

    @Test fun lengthAndEffortRemainIndependentThroughCopyAdoptionAndDeletion() {
        val initial = AppFeatureSettings(conversationIdentities = mapOf(4 to "source"), conversationIntelligenceEffort = mapOf(4 to IntelligenceEffort.PRO))
        val saved = ConversationCombinedLifecycle.saveAnswerDetail(initial, 4, "source", ResponseDetail.CONCISE)
        assertEquals(IntelligenceEffort.PRO, saved.conversationIntelligenceEffort[4])
        val copied = ConversationCombinedLifecycle.copy(saved, 4, 5)
        assertEquals(ResponseDetail.CONCISE, copied.conversationAnswerDetail[5])
        assertNotEquals(copied.conversationIdentities[4], copied.conversationIdentities[5])
        val changed = copied.copy(conversationAnswerDetail = copied.conversationAnswerDetail + (5 to ResponseDetail.DETAILED))
        assertEquals(ResponseDetail.DETAILED, ConversationCombinedLifecycle.copy(changed, 4, 5).conversationAnswerDetail[5])
        val adopted = ConversationCombinedLifecycle.adopt(saved, 4, 9, "source")
        assertEquals(ResponseDetail.CONCISE, adopted.conversationAnswerDetail[9])
        assertFalse(4 in adopted.conversationAnswerDetail)
        assertTrue(ConversationCombinedLifecycle.delete(adopted, 9).conversationAnswerDetail.isEmpty())
    }

    @Test fun staleCallbacksAndTemporaryRoomsCannotRestoreAnotherRoomsLength() {
        val initial = AppFeatureSettings(conversationIdentities = mapOf(4 to "source"), conversationAnswerDetail = mapOf(4 to ResponseDetail.DETAILED))
        assertTrue(runCatching { ConversationCombinedLifecycle.saveAnswerDetail(initial, 4, "other", ResponseDetail.CONCISE) }.isFailure)
        val pending = ConversationCombinedLifecycle.prepareDeletion(initial, 4)
        assertTrue(runCatching { ConversationCombinedLifecycle.saveAnswerDetail(pending, 4, "source", ResponseDetail.CONCISE) }.isFailure)
        assertEquals(null, ConversationCombinedLifecycle.restoreAnswerDetail(initial, 4, true, "DETAILED"))
        assertEquals(ResponseDetail.DETAILED, ConversationCombinedLifecycle.restoreAnswerDetail(initial, 0, false, "DETAILED"))
        assertEquals(null, ConversationCombinedLifecycle.restoreAnswerDetail(initial, 0, false, "future-value"))
    }

    @Test fun automaticLengthIsCapturedOnceAndCannotChangeWhenQueuedWorkOrARetryResumes() {
        val defaults = mapOf(
            IntelligenceEffort.INSTANT to ResponseDetail.CONCISE,
            IntelligenceEffort.FAST to ResponseDetail.CONCISE,
            IntelligenceEffort.BALANCED to ResponseDetail.NORMAL,
            IntelligenceEffort.DEEP to ResponseDetail.DETAILED,
            IntelligenceEffort.PRO to ResponseDetail.DETAILED
        )
        for ((effort, expected) in defaults) {
            val configured = ChatMcpToolConfig(intelligenceEffort = effort)
            val fresh = configured.copy(answerDetail = ResponseDetail.forNewMessage(effort, configured.answerDetail))
            val accepted = AcceptedIntelligenceSettings.capture(fresh)
            val restored = requireNotNull(AcceptedIntelligenceSettings.decode(accepted.json())).applyTo(
                ChatMcpToolConfig(intelligenceEffort = IntelligenceEffort.PRO, answerDetail = ResponseDetail.CONCISE, allToolsDisabled = true)
            )
            assertEquals(expected, fresh.answerDetail)
            assertEquals(expected, restored.answerDetail)
            assertEquals(effort, restored.intelligenceEffort)
            assertTrue(restored.allToolsDisabled)
            assertEquals(null, configured.answerDetail)
            for (explicit in ResponseDetail.entries) {
                assertEquals(explicit, ResponseDetail.forNewMessage(effort, explicit))
            }
        }
        assertEquals(null, ResponseDetail.forNewMessage(null, null))
        assertEquals(null, ResponseDetail.forNewMessage(IntelligenceEffort.PRO, null, voiceResponse = true))
        assertEquals(ResponseDetail.CONCISE, ResponseDetail.forNewMessage(IntelligenceEffort.PRO, ResponseDetail.CONCISE, voiceResponse = true))
        // An older accepted turn with no length does not borrow the new default.
        assertEquals(ResponseDetail.NORMAL, AcceptedIntelligenceSettings(effort = IntelligenceEffort.PRO).applyTo(ChatMcpToolConfig(answerDetail = ResponseDetail.DETAILED)).answerDetail)
    }

    @Test fun voiceTurnsKeepTheirOwnPresentationBeforeAndAfterAcceptedRestore() {
        for (voice in listOf(VoiceResponsePolicy.RESPONSIVE, VoiceResponsePolicy.CONVERSATIONAL, VoiceResponsePolicy.TRANSLATE_SPANISH)) {
            for (effort in IntelligenceEffort.entries) {
                val configured = ChatMcpToolConfig(intelligenceEffort = effort, voiceResponsePolicy = voice)
                val accepted = AcceptedIntelligenceSettings.capture(configured)
                assertEquals(null, accepted.answerDetail)
                assertEquals(ResponseDetail.NORMAL, ResponseDetail.forRequest("Explain this compiler.", effort, null, voiceResponse = true))
                val retried = requireNotNull(AcceptedIntelligenceSettings.decode(accepted.json())).applyTo(
                    configured.copy(intelligenceEffort = IntelligenceEffort.PRO, answerDetail = ResponseDetail.DETAILED, allToolsDisabled = true)
                )
                assertEquals(voice, retried.voiceResponsePolicy)
                assertEquals(effort, retried.intelligenceEffort)
                assertEquals(ResponseDetail.NORMAL, ResponseDetail.forRequest("Explain this compiler.", retried.intelligenceEffort, retried.answerDetail, voiceResponse = true))
                assertTrue(retried.allToolsDisabled)
                val explicit = AcceptedIntelligenceSettings.capture(configured.copy(answerDetail = ResponseDetail.DETAILED))
                assertEquals(ResponseDetail.DETAILED, explicit.answerDetail)
                assertEquals(ResponseDetail.CONCISE, ResponseDetail.forRequest("Keep it brief.", effort, explicit.answerDetail, voiceResponse = true))
            }
        }
    }

    @Test fun automaticResetRemovesOnlyTheCurrentRoomsOverrideAndSurvivesReload() {
        val initial = AppFeatureSettings(
            conversationIdentities = mapOf(4 to "source", 5 to "other"),
            conversationAnswerDetail = mapOf(4 to ResponseDetail.CONCISE, 5 to ResponseDetail.DETAILED),
            deferredConversationAnswerDetail = mapOf("source" to "DETAILED", "other" to "CONCISE")
        )
        val reset = ConversationCombinedLifecycle.saveComposerSettings(initial, 4, "source", IntelligenceEffort.PRO, null)
        assertEquals(IntelligenceEffort.PRO, reset.conversationIntelligenceEffort[4])
        assertEquals(mapOf(5 to ResponseDetail.DETAILED), reset.conversationAnswerDetail)
        assertEquals(mapOf("other" to "CONCISE"), reset.deferredConversationAnswerDetail)
        assertEquals(null, ConversationCombinedLifecycle.restoreAnswerDetail(reset, 4, false, "CONCISE"))
        assertEquals(
            ResponseDetail.DETAILED,
            ResponseDetail.forNewMessage(reset.conversationIntelligenceEffort[4], ConversationCombinedLifecycle.restoreAnswerDetail(reset, 4, false, null))
        )
        assertEquals(ResponseDetail.DETAILED, ConversationCombinedLifecycle.restoreAnswerDetail(reset, 5, false, null))
        assertEquals(null, ConversationCombinedLifecycle.restoreAnswerDetail(reset, 0, false, null))
        assertTrue(runCatching { ConversationCombinedLifecycle.saveComposerSettings(initial, 4, "stale", IntelligenceEffort.PRO, null) }.isFailure)
        assertTrue(runCatching { ConversationCombinedLifecycle.saveAnswerDetail(ConversationCombinedLifecycle.prepareDeletion(initial, 4), 4, "source", null) }.isFailure)
    }

    @Test fun backupRestoresLengthByStableIdentityAndRemapsImportedChatIds() {
        val incoming = """{"conversationIdentities":{"4":"source"},"conversationAnswerDetail":{"4":"CONCISE"},"conversationIntelligenceEffort":{"4":"PRO"}}"""
        val snapshot = ConversationCombinedPortable.capture(incoming, setOf(4))
        assertEquals(ResponseDetail.CONCISE, snapshot.conversations.single().answerDetail)
        val current = """{"conversationIdentities":{"4":"unrelated","9":"source"},"conversationAnswerDetail":{"4":"DETAILED"}}"""
        val restored = Json.parseToJsonElement(ConversationCombinedPortable.restore(current, incoming, snapshot, null, setOf(4, 9), true)) as JsonObject
        assertEquals("\"DETAILED\"", (restored["conversationAnswerDetail"] as JsonObject)["4"].toString())
        assertEquals("\"CONCISE\"", (restored["conversationAnswerDetail"] as JsonObject)["9"].toString())
        val imported = Json.parseToJsonElement(ConversationCombinedPortable.restore(current, incoming, snapshot, mapOf(4 to 12), setOf(12), true)) as JsonObject
        assertEquals(setOf("12"), (imported["conversationAnswerDetail"] as JsonObject).keys)
        assertEquals("\"CONCISE\"", (imported["conversationAnswerDetail"] as JsonObject)["12"].toString())
    }

    @Test fun aSettingsOnlyImportWithoutMatchingIdentityCannotApplyLength() {
        val restored = Json.parseToJsonElement(
            ConversationCombinedPortable.restore(
                """{"conversationIdentities":{"4":"current"},"conversationAnswerDetail":{"4":"DETAILED"}}""",
                """{"conversationAnswerDetail":{"4":"CONCISE"}}""",
                null,
                null,
                setOf(4),
                true
            )
        ) as JsonObject
        assertEquals("\"DETAILED\"", (restored["conversationAnswerDetail"] as JsonObject)["4"].toString())
    }

    @Test fun detailOnlySettingsImportUsesMatchingIdentityAndRetainsDestinationEffort() {
        val restored = Json.parseToJsonElement(
            ConversationCombinedPortable.restore(
                """{"conversationIdentities":{"4":"unrelated","9":"source"},"conversationAnswerDetail":{"4":"DETAILED","9":"NORMAL"},"conversationIntelligenceEffort":{"9":"DEEP"}}""",
                """{"conversationIdentities":{"4":"source"},"conversationAnswerDetail":{"4":"CONCISE"}}""",
                null,
                null,
                setOf(4, 9),
                true
            )
        ) as JsonObject
        assertEquals("\"DETAILED\"", (restored["conversationAnswerDetail"] as JsonObject)["4"].toString())
        assertEquals("\"CONCISE\"", (restored["conversationAnswerDetail"] as JsonObject)["9"].toString())
        assertEquals("\"DEEP\"", (restored["conversationIntelligenceEffort"] as JsonObject)["9"].toString())
    }
}
