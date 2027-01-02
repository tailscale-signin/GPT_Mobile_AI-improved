package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchEvidenceContract
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.WebSearchOptions
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayExclusiveLevel
import dev.chungjungsoo.gptmobile.data.photos.FreePhotoPlan
import dev.chungjungsoo.gptmobile.data.photos.FreePhotoRoute
import dev.chungjungsoo.gptmobile.data.repository.SearchAnswerGuidance
import dev.chungjungsoo.gptmobile.data.repository.acceptsPhotoDelivery
import dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercise packaged serialization, restoration and writer policies without a provider credential. */
class IntelligenceRestoreInstrumentedTest {
    private val task = "Is Orion Example dead?"

    @Test fun automaticPhotosPreserveReviewedQueriesAndWorkflowOnAndroid() {
        val profiles = listOf("one", "two")
        for (effort in IntelligenceEffort.entries) {
            val task = "Fetch images from a URL in Python"
            assertTrue(FreePhotoPlan.topics(task, effort, reviewedQuery = "Kyoto").isEmpty())
            assertEquals("a python", FreePhotoPlan.topics("Show pictures of a python", effort).single().query)
            fun route(combined: Boolean, research: Boolean) = FreePhotoRoute.resolve(
                "Find pictures of Rome",
                effort,
                profiles,
                { WebSearchOptions() },
                enabled = true,
                combined = combined,
                research = research
            )
            assertEquals(profiles, requireNotNull(route(false, false)).recipients)
            assertTrue(route(true, false) == null)
            assertTrue(route(false, true) == null)
        }

        val reviewed = WebSearchOptions(query = "Kyoto")
        val auto = ChatMcpToolConfig(autoGallery = true, webSearch = reviewed)
        val accepted = requireNotNull(AcceptedIntelligenceSettings.decode(AcceptedIntelligenceSettings.capture(auto).json()))
        val changed = ChatMcpToolConfig(webSearch = WebSearchOptions(query = "Rome"))
        val fallback = accepted.applyTo(changed)
        assertEquals(reviewed, fallback.webSearch)
        assertFalse(acceptsPhotoDelivery(fallback))
        val gallery = accepted.applyTo(changed, galleryRetry = true)
        assertEquals(reviewed, gallery.webSearch)
        assertTrue(gallery.galleryOnly && acceptsPhotoDelivery(gallery))
    }

    @Test fun restoredTurnsKeepDepthAndRespectRevokedTools() {
        val github = GitHubConversationContext("fixture", "owner", "repo", "main", "a".repeat(40), "first")
        val participants = listOf("first", "second")
        val combined = CombinedExecutionContext(
            requested = CombinedRequestedPolicy(participantUids = participants),
            rootBudgetId = "combined",
            role = CombinedRunRole.SYNTHESIS
        )
        val routes = mapOf(
            "Single" to listOf(ChatMcpToolConfig()),
            "GitHub" to listOf(ChatMcpToolConfig(github = github)),
            "Embedded GitHub" to listOf(ChatMcpToolConfig(github = github.copy(prepareIndex = true))),
            "Private" to listOf(ChatMcpToolConfig(allToolsDisabled = true)),
            "Research" to listOf(ChatMcpToolConfig(research = MultiSearchResearchSelection())),
            "Gateway" to listOf(ChatMcpToolConfig(allToolsDisabled = true, maxToolCalls = 0)),
            "Voice" to listOf(ChatMcpToolConfig(voiceResponsePolicy = VoiceResponsePolicy.CONVERSATIONAL)),
            "Multi" to participants.map { ChatMcpToolConfig(enabledToolIds = setOf(it)) },
            "Combined" to listOf(ChatMcpToolConfig(combined = combined))
        )
        val gatewayLevels = mutableSetOf<String>()
        assertEquals(9, routes.size)
        for ((route, configs) in routes) {
            for (config in configs) {
                val prompts = mutableSetOf<String>()
                for (level in IntelligenceEffort.entries) {
                    val original = config.copy(intelligenceEffort = level, research = config.research?.withEffortPreset(level))
                    val saved = AcceptedIntelligenceSettings.capture(original)
                    val record = Json.parseToJsonElement(saved.json().toString()).jsonObject
                    val changed = original.copy(intelligenceEffort = IntelligenceEffort.FAST, answerDetail = ResponseDetail.CONCISE).withToolDisabled("web_search")
                    val restored = requireNotNull(AcceptedIntelligenceSettings.decode(record)).applyTo(changed)
                    assertEquals(level, restored.intelligenceEffort)
                    assertEquals(original.research, restored.research)
                    assertEquals(original.github, restored.github)
                    assertEquals(original.combined, restored.combined)
                    assertEquals(original.voiceResponsePolicy, restored.voiceResponsePolicy)
                    assertEquals(original.maxToolCalls, restored.maxToolCalls)
                    if (route == "Gateway") gatewayLevels += restored.intelligenceEffort.gatewayExclusiveLevel()
                    val voice = restored.voiceResponsePolicy != null
                    val prompt = SubjectContext.writer(task, restored.intelligenceEffort, restored.answerDetail, voice)
                    assertEquals(route, SubjectContext.writer(task, level, saved.answerDetail, voice), prompt)
                    prompts += prompt
                    val detail = ResponseDetail.forRequest(task, level, restored.answerDetail, voice)
                    val policy = requireNotNull(AdaptiveWebSearch.forEffort(level, restored.isToolEnabled("web_search"), detail))
                    assertFalse(policy.searchAllowed)
                    assertFalse(policy.pagesAllowed)
                    val contract = SearchEvidenceContract.resolve(task, policy, emptyList())
                    assertFalse(SearchAnswerGuidance.forTurn(contract, detail).isBlank())
                }
                assertEquals(route, IntelligenceEffort.orderedLevels.size, prompts.size)
            }
        }
        assertEquals(setOf("instant", "fast", "medium", "high", "extra_high", "pro", "ultra"), gatewayLevels)
    }

    @Test fun translationOnlyDoesNotInheritSearchOrReasoningDepth() {
        for (level in IntelligenceEffort.entries) {
            val translation = ChatMcpToolConfig(intelligenceEffort = level).withVoicePolicy(VoiceResponsePolicy.TRANSLATE_SPANISH)
            assertTrue(translation.allToolsDisabled)
            assertFalse(translation.isToolEnabled("web_search"))
            assertEquals(null, translation.intelligenceEffort)
        }
    }
}
