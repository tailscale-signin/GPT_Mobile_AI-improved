package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringJob
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubCommandJourneyTest {
    private val sha = "a".repeat(40)

    private fun job(worker: String) = GatewayEngineeringJob(
        id = "job", repository = "owner/repo", branch = "branch", state = "IMPLEMENT",
        revision = 1, createdAt = 1.0, deadline = 10.0, message = "Implement",
        headSha = sha, workspaceWorkers = listOf(Json.parseToJsonElement(worker).jsonObject)
    )

    @Test fun completedWorkerWithoutAssignedRequirementsIsNotVerified() {
        val worker = job("""{"worker_id":"code","role":"editor","head_sha":"$sha","state":"COMPLETED"}""")
        val agent = journeyWorkers(worker, sha, emptyList()).single()
        assertEquals("Work reported complete", agent.status)
        assertNull(agent.progress)
    }

    @Test fun newRevisionInvalidatesAssignedVerification() {
        val worker = job("""{"worker_id":"code","role":"editor","head_sha":"$sha","state":"COMPLETED","requirement_ids":["r","r"]}""")
        val rows = listOf(DashboardRequirement("r", listOf("check"), DashboardRequirementStatus.VERIFIED))
        assertEquals("Verified", journeyWorkers(worker, sha, rows).single().status)
        assertNull(journeyWorkers(worker, "b".repeat(40), rows).single().progress)
    }

    @Test fun ultraHistoryUsesOriginalMessage() {
        val marker = AssistantTimelineItem(AssistantTimelineItemType.NOTICE, ultraPrompt = true)
        val state = GitHubProgrammerState(chatId = 1, messages = listOf(
            MessageV2(id = 2, chatId = 1, content = "Ultra", platformType = null, timeline = listOf(marker)),
            MessageV2(id = 3, chatId = 1, content = "Standard", platformType = null),
            MessageV2(id = 4, chatId = 2, content = "Other chat", platformType = null, timeline = listOf(marker))
        ))
        assertTrue(recordedUltra(state, 2))
        assertFalse(recordedUltra(state, 3))
        assertFalse(recordedUltra(state, 4))
    }

    @Test fun completedPhaseDoesNotImplyPublication() {
        assertEquals("Testing", journeyPhase("CI"))
        assertNull(journeyPhase("COMPLETED"))
    }
}
