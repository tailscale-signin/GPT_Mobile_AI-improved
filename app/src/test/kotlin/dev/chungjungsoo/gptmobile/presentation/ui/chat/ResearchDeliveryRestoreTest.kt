package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.ResearchContentScope
import dev.chungjungsoo.gptmobile.data.model.ResearchContinuation
import dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.research.AcceptedResearchTask
import dev.chungjungsoo.gptmobile.data.research.ResearchOutputFormat
import dev.chungjungsoo.gptmobile.data.research.ResearchQuestion
import dev.chungjungsoo.gptmobile.data.research.ReviewedResearchPlan
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ResearchDeliveryRestoreTest {
    private val question = "Compare texture streaming settings"
    private val plan = ReviewedResearchPlan.approve(question, listOf(ResearchQuestion("Q3", "Which settings avoid stutters?")), ResearchOutputFormat.DECISION_BRIEF.label)
    private val selection = MultiSearchResearchSelection(
        scope = ResearchContentScope.WEB_ONLY,
        intelligence = ResearchIntelligenceSettings.forNewResearch().copy(wallDeadlineSeconds = 600),
        continuation = ResearchContinuation("report", 4, "4:1", researchHash(question))
    ).withEffortPreset(IntelligenceEffort.BALANCED)
    private val live = ChatMcpToolConfig(
        research = MultiSearchResearchSelection(scope = ResearchContentScope.PAPERS_ONLY).withEffortPreset(IntelligenceEffort.FAST),
        intelligenceEffort = IntelligenceEffort.FAST,
        allowAllByDefault = false,
        disabledToolIds = setOf("private-tool"),
        maxToolCalls = 5
    )

    private fun task(saved: MultiSearchResearchSelection = selection, reviewed: ReviewedResearchPlan? = plan): AcceptedResearchTask {
        val chat = ChatMcpToolConfig(research = saved, reviewedResearchPlan = reviewed, intelligenceEffort = saved.effortPreset)
        val envelope = buildJsonObject { put("chat", Json.encodeToJsonElement(ChatMcpToolConfig.serializer(), chat)) }
        return AcceptedResearchTask(
            taskId = researchHash("task:7:2"),
            rootWorkId = "7:2",
            chatId = 7,
            originatingUserMessageId = 2,
            taskText = question,
            intent = "REQUIRED",
            participantUids = listOf("writer"),
            primaryUid = "writer",
            settingsRevision = "settings",
            sourceAuthorityRevision = "authority",
            acceptedAt = 1L,
            acceptedPolicyJson = envelope.toString(),
            sourceScope = saved.scope.name,
            targetSources = saved.presetSourceTarget ?: 12,
            effortPreset = saved.effortPreset,
            reviewedPlan = reviewed
        )
    }

    @Test fun writerRestoresAcceptedBriefAndKeepsCurrentToolRestrictionsAcrossAllSixLevels() {
        IntelligenceEffort.entries.forEach { level ->
            ResearchContentScope.entries.forEach { scope ->
                val saved = selection.copy(scope = scope).withEffortPreset(level)
                val restored = task(saved).restoreDeliveryTools(live, "writer")
                assertEquals(live.copy(research = saved, reviewedResearchPlan = plan, intelligenceEffort = level), restored)
            }
        }
    }

    @Test fun disabledOrUnownedDeliveryCannotReenableResearch() {
        val task = task()
        assertNull(task.restoreDeliveryTools(live, "another-writer"))
        assertNull(task.restoreDeliveryTools(live.copy(research = null), "writer"))
        assertNull(task.restoreDeliveryTools(live.copy(research = selection.copy(researchToggle = false)), "writer"))
        assertNull(task.restoreDeliveryTools(live.copy(research = selection.copy(depth = 0)), "writer"))
        assertNull(task.restoreDeliveryTools(live.copy(allToolsDisabled = true), "writer"))
        assertNull(task.restoreDeliveryTools(live.copy(disabledToolIds = setOf("deep_research")), "writer"))
        assertNull(task(selection.copy(researchToggle = false)).restoreDeliveryTools(live, "writer"))
    }

    @Test fun incompatibleOrCorruptBriefCannotBecomeAnOrdinaryChatRetry() {
        val task = task()
        listOf(
            task.copy(acceptedPolicyJson = ""),
            task.copy(acceptedPolicyJson = "{"),
            task.copy(acceptedPolicyJson = "{}"),
            task.copy(schemaVersion = 2),
            task.copy(taskText = "An unrelated question"),
            task.copy(reviewedPlan = plan.copy(format = ResearchOutputFormat.FULL_REPORT)),
            task.copy(sourceScope = ResearchContentScope.PAPERS_ONLY.name),
            task.copy(targetSources = 100),
            task.copy(effortPreset = IntelligenceEffort.FAST),
            task(selection.copy(depth = 1)),
            task(selection.withEffortPreset(IntelligenceEffort.ULTRA)).copy(effortPreset = IntelligenceEffort.PRO)
        ).forEach { assertNull(it.restoreDeliveryTools(live, "writer")) }
    }

    @Test fun legacyDepthStaysExactWithoutInferringAPresetOrBorrowingTodaysPlan() {
        val old = MultiSearchResearchSelection(researchToggle = true, depth = 42, scope = ResearchContentScope.WEB_ONLY)
        val restored = task(old, null).copy(sourceScope = "").restoreDeliveryTools(live.copy(reviewedResearchPlan = plan), "writer")
        assertEquals(live.copy(research = old, intelligenceEffort = null), restored)
    }
}
