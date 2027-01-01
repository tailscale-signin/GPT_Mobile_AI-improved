package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.NewChatType
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.openrouter.batchModeRequests
import dev.chungjungsoo.gptmobile.data.research.ResearchClaim
import dev.chungjungsoo.gptmobile.data.research.ResearchQuestion
import dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot
import dev.chungjungsoo.gptmobile.data.research.SavedResearchReport
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryReceipt
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchReportValidity
import dev.chungjungsoo.gptmobile.data.research.researchHash
import dev.chungjungsoo.gptmobile.presentation.common.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34], application = android.app.Application::class)
class BatchResearchBridgeTest {
    private val question = "How does LOD affect cost?"
    private val body = "A saved answer."
    private val claim = ResearchClaim("A retained finding.", "S1", "quote")
    private val receipt = ResearchDeliveryReceipt(
        ResearchReportValidity.ACCEPTED,
        true,
        "packet",
        researchHash(body),
        sourceIds = listOf("S1"),
        claimIds = listOf(researchHash(claim.sourceId + claim.text + claim.quote))
    )
    private val snapshot = ResearchSnapshot(
        question,
        rootWorkId = "root",
        taskChatId = 5,
        questionPlan = listOf(ResearchQuestion("Q1", "What is the\nimpact?")),
        questions = listOf(question, "What is the impact?", "  "),
        queries = listOf("GPU\r\nframe cost"),
        claims = listOf(claim, claim.copy(text = "Unregistered claim"))
    )
    private val report = SavedResearchReport(question, "root", 5, "run", 1L, snapshot, body, receipt, 2L)

    @Test
    fun sixPresetsProjectTheReviewedRevisionIntoSingleLineRequests() {
        assertEquals(6, IntelligenceEffort.entries.take(6).size)
        IntelligenceEffort.entries.take(6).forEach { level ->
            val choices = report.copy(effortPreset = level).batchResearchRows()
            assertEquals(question, choices.first().prompt)
            assertEquals("What is the impact?", choices[1].prompt)
            assertEquals(1, choices.count { it.label == "Research question" })
            assertTrue(choices[2].prompt.endsWith("GPU frame cost"))
            assertTrue(choices.single { it.label.startsWith("Finding") }.prompt.contains(claim.text))
            assertFalse(choices.any { "Unregistered claim" in it.prompt })
            val text = choices.selectedPrompts(setOf(2, 0))
            assertEquals(listOf(question, choices[2].prompt), text.lines())
            assertEquals(2, batchModeRequests(text, 2).size)
            val ordered = choices.selectedRowSources(setOf(2, 0))
            assertEquals(mapOf("row-1" to choices[0].source.take(512), "row-2" to choices[2].source.take(512)), ordered)
            val references = choices.selectedSources(setOf(2, 0))
            assertEquals(text.lines(), references.keys.toList())
            assertTrue(references.values.all { it.contains("v1") })
            assertFalse(references.values.any { it.contains("Unregistered claim") })
            assertFalse(references.values.any { it.contains(body) })
            assertFalse(text.contains("v1"))
            assertFalse(text.contains(body))
            assertTrue(choices.selectedPrompts(emptySet()).isEmpty())
        }
    }

    @Test
    fun changedPublicationOrDifferentOwnerCannotProvidePrompts() {
        assertThrows(IllegalArgumentException::class.java) { report.copy(text = "different").batchResearchRows() }
        assertThrows(IllegalArgumentException::class.java) { report.copy(chatId = 8).batchResearchRows() }
        assertThrows(IllegalArgumentException::class.java) { report.copy(rootWorkId = "other").batchResearchRows() }
    }

    @Test
    fun effortTransfersOnlyToFreshActiveResearchAndKeepsItsRouting() {
        val choice = MultiSearchResearchSelection(researchToggle = true, depth = 50, crawlerProfileUid = "chosen", gatewayConnectionUid = "gateway", enabledProviders = setOf("provider"))
        for (level in IntelligenceEffort.entries.take(6)) {
            val draft = BatchChatDraft(body, research = true, effortPreset = level)
            assertEquals(choice.withEffortPreset(level), draft.researchSelection(choice, true))
            assertEquals(choice.withEffortPreset(level.availableWhen(false)), draft.researchSelection(choice, false))
            assertEquals(null, draft.researchSelection(choice.copy(researchToggle = false), true))
            assertEquals(null, BatchChatDraft(body, 42, effortPreset = level).researchSelection(choice, true))
        }
        assertEquals(null, BatchChatDraft(body, research = true).researchSelection(choice, true))
    }

    @Test
    fun resultBodyNeverEntersNavigationArguments() {
        val body = "Answer\n?startupPrivate=true&enabled=other#secret"
        val research = BatchChatDraft(body, research = true)
        val image = BatchChatDraft(body, image = true)
        assertEquals(NewChatType.SINGLE, image.mode)
        assertEquals("/image $body", image.prompt())
        assertFalse(image.route.contains("secret"))
        assertThrows(IllegalArgumentException::class.java) { BatchChatDraft(body, 46, image = true) }
        assertThrows(IllegalArgumentException::class.java) { BatchChatDraft(body, research = true, image = true) }
        assertThrows(IllegalArgumentException::class.java) { BatchChatDraft("x".repeat(4001), image = true) }
        assertEquals(NewChatType.RESEARCH, research.mode)
        assertEquals(Route.STARTUP_CHAT + "&startupChatMode=RESEARCH", research.route)
        assertTrue(research.prompt().endsWith(body))
        assertFalse(research.route.contains("secret"))
        assertEquals(Route.STARTUP_CHAT + "&startupChatMode=SINGLE", BatchChatDraft(body).route)
        assertEquals("chat_room/46", BatchChatDraft(body, 46).route)
        assertThrows(IllegalArgumentException::class.java) { BatchChatDraft(body, 46, research = true) }
        assertThrows(IllegalArgumentException::class.java) { BatchChatDraft(" ") }
    }

    @Test
    fun respectBothPluginsAndKeepProtectedConversationsOutOfPicker() {
        val enabled = AppFeatureSettings(openRouterBatchProcessing = true).withToolPluginEnabled(ToolPluginId.DEEP_RESEARCH, true)
        assertTrue(enabled.batchResearchEnabled())
        assertFalse(enabled.copy(openRouterBatchProcessing = false).batchResearchEnabled())
        assertFalse(enabled.withToolPluginEnabled(ToolPluginId.DEEP_RESEARCH, false).batchResearchEnabled())
        assertFalse(enabled.copy(researchFeature = enabled.researchFeature.copy(enabled = false)).batchResearchEnabled())
        val plain = ChatRoomV2(id = 34, title = "Studio")
        assertTrue(plain.acceptsBatchDraft())
        assertTrue(plain.copy(conversationMode = ConversationMode.COMBINED).acceptsBatchDraft())
        assertFalse(plain.copy(privacyModeLocked = true).acceptsBatchDraft())
        assertFalse(plain.copy(privacyModeEnabled = true).acceptsBatchDraft())
        assertFalse(plain.copy(isTemporary = true).acceptsBatchDraft())
        assertFalse(plain.copy(isArchived = true).acceptsBatchDraft())
        assertFalse(plain.copy(conversationMode = ConversationMode.GATEWAY).acceptsBatchDraft())
    }
}
