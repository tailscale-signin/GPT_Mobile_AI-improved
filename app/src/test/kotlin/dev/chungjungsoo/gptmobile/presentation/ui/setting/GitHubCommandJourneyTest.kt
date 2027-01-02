package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.delegation.DelegationActivity
import dev.chungjungsoo.gptmobile.data.delegation.DelegationEvent
import dev.chungjungsoo.gptmobile.data.delegation.DelegationEventKind
import dev.chungjungsoo.gptmobile.data.delegation.DelegationStepStatus
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringAcceptance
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
        val worker = job("""{"worker_id":"code","role":"editor","head_sha":"$sha","state":"COMPLETED","requirement_ids":["r"],"assignment_state":"CURRENT","task_assignment":{"package_id":"pkg","plan_revision":0,"head_sha":"$sha","requirement_ids":["r"]}}""").copy(
            workspaceTaskPlan = Json.parseToJsonElement("""{"head_sha":"$sha","plan_revision":0,"state":"CURRENT","completion_authority":false,"items":[{"id":"pkg","role":"editor","requirement_ids":["r"]}]}""").jsonObject
        )
        val rows = listOf(DashboardRequirement("r", listOf("check"), DashboardRequirementStatus.VERIFIED))
        assertEquals("Linked requirements verified", journeyWorkers(worker, sha, rows).single().status)
        assertEquals(1f, journeyWorkers(worker, sha, rows).single().progress)
        val unbound = job("""{"worker_id":"code","role":"editor","head_sha":"$sha","state":"COMPLETED","requirement_ids":["r"]}""")
        assertNull(journeyWorkers(unbound, sha, rows).single().progress)
        assertNull(journeyWorkers(worker, "b".repeat(40), rows).single().progress)
    }

    @Test fun staleWorkersNeverShowCurrentTasksChecksOrLiveActivityOnTheSameHead() {
        val rows = listOf(DashboardRequirement("r", listOf("check"), DashboardRequirementStatus.VERIFIED))
        fun member(schedule: String, assignment: String = "CURRENT", role: String = "editor"): JourneyWorker {
            val worker = job(
                """{"id":"code","role":"$role","head_sha":"$sha","state":"COMPLETED","requirement_ids":["r"],
                    "assignment_state":"$assignment","task_assignment":{"package_id":"pkg","plan_revision":0,"head_sha":"$sha","requirement_ids":["r"]},
                    "scheduling":{"state":"$schedule"},"agent_record":{"role":"builder","index":3,"observations":1,"failures":0}}"""
            ).copy(
                workspaceTaskPlan = Json.parseToJsonElement("""{"head_sha":"$sha","plan_revision":0,"state":"CURRENT","completion_authority":false,"items":[{"id":"pkg","role":"editor","requirement_ids":["r"]}]}""").jsonObject
            )
            return journeyWorkers(worker, sha, rows, live = true).single()
        }
        assertEquals(1f, member("COMPLETED").progress)
        assertTrue(member("COMPLETED").notebook != null)
        for (stale in listOf(member("STALE"), member("STALE_ASSIGNMENT"), member("COMPLETED", "STALE"), member("COMPLETED", role = "reviewer"))) {
            assertEquals("Revision not verified", stale.status)
            assertNull(stale.progress)
            assertNull(stale.notebook)
        }
    }

    @Test fun ultraHistoryUsesOriginalMessage() {
        val marker = AssistantTimelineItem(AssistantTimelineItemType.NOTICE, ultraPrompt = true)
        val state = GitHubProgrammerState(
            chatId = 1,
            messages = listOf(
                MessageV2(id = 2, chatId = 1, content = "Ultra", platformType = null, timeline = listOf(marker)),
                MessageV2(id = 3, chatId = 1, content = "Standard", platformType = null),
                MessageV2(id = 4, chatId = 2, content = "Other chat", platformType = null, timeline = listOf(marker))
            )
        )
        assertTrue(recordedUltra(state, 2))
        assertFalse(recordedUltra(state, 3))
        assertFalse(recordedUltra(state, 4))
    }

    @Test fun legacyWorkerIdentityNeverInventsRevisionCredit() {
        val worker = job("""{"id":"code","role":"editor","state":"CALL_PENDING","requirement_ids":["r"]}""")
        val rows = listOf(DashboardRequirement("r", listOf("check"), DashboardRequirementStatus.VERIFIED))
        assertEquals("Last observed", journeyWorkers(worker, sha, rows).single().status)
        assertEquals("Active", journeyWorkers(worker, sha, rows, live = true).single().status)
        assertNull(journeyWorkers(worker, sha, rows, live = true).single().progress)
    }

    @Test fun delegationActivityRequiresLiveParentAndNeverCreditsAdvisoryOutput() {
        val run = AgentRun("run", 1, 2, 3, "profile", "provider", "model")
        val state = GitHubProgrammerState(chatId = 1, runs = listOf(run))
        val projection = projectExecutionDashboard(state, null, sha)
        val started = DelegationActivity(runId = "run", chatId = 1, policyRevision = "policy", primaryUid = "profile")
            .append(DelegationEvent(DelegationEventKind.REQUEST_STARTED, stepId = "code"))
        assertEquals("Active", journeyDelegations(state, projection, mapOf("run" to started), setOf("run")).single().status)
        assertEquals("Last observed", journeyDelegations(state, projection, mapOf("run" to started)).single().status)
        assertTrue(journeyDelegations(state, projection, mapOf("run" to started.copy(chatId = 9)), setOf("run")).isEmpty())
        val finished = started.append(DelegationEvent(DelegationEventKind.STEP_FINISHED, stepId = "code", status = DelegationStepStatus.RETURNED_OUTPUT))
        val agent = journeyDelegations(state, projection, mapOf("run" to finished)).single()
        assertEquals("Work reported complete", agent.status)
        assertNull(agent.progress)
    }

    @Test fun mergeReceiptIsNotReleasePublication() {
        val merged = job("""{"id":"code","role":"editor","state":"COMPLETED"}""").copy(
            mergeSha = sha,
            postMerge = Json.parseToJsonElement("""{"merge_sha":"$sha","merged":true,"status":"PASSED","qualified_revision":"$sha","release_checks":{"status":"PASSED","artifact_verification":"PASSED","artifacts":[{"source_sha":"$sha","digest":"sha256:${"b".repeat(64)}"}]}}""").jsonObject
        )
        assertTrue(journeyPublication(merged).any { it.startsWith("Build artifacts verified") })
        assertTrue(journeyPublication(merged).any { it.contains("separate release readback") })
        assertFalse(journeyPublication(merged.copy(mergeSha = "c".repeat(40))).any { it.startsWith("Remote merge confirmed") })
    }

    @Test fun workPackagesNeverIncreaseUniqueRequirementCredit() {
        val row = DashboardRequirement("r", listOf("test"), DashboardRequirementStatus.VERIFIED)
        val plan = Json.parseToJsonElement("""{"head_sha":"$sha","state":"CURRENT","completion_authority":false,"items":[{"id":"one","role":"editor","requirement_ids":["r"]},{"id":"two","role":"test worker","requirement_ids":["r"],"depends_on":["one"]}]}""").jsonObject
        val job = job("""{"id":"worker"}""").copy(workspaceTaskPlan = plan)
        assertEquals(2, journeyPackages(job, sha, listOf(row)).size)
        assertTrue(journeyPackages(job, "b".repeat(40), listOf(row)).isEmpty())
        assertTrue(journeyPackages(job, sha, emptyList()).isEmpty())
    }

    @Test fun namedFailureMatchesOnlyExactRequirementAndRevision() {
        val job = job("""{"id":"worker"}""").copy(
            acceptance = listOf(GatewayEngineeringAcceptance("r", listOf("a.kt"), listOf("Test")), GatewayEngineeringAcceptance("s", listOf("b.kt"), listOf("Test other"))),
            tests = listOf(Json.parseToJsonElement("""{"name":"Test","status":"FAILURE"}""").jsonObject)
        )
        val rows = dashboardRequirements(job, sha)
        assertEquals(listOf("Test"), rows.first().failedChecks)
        assertTrue(rows.last().failedChecks.isEmpty())
        assertTrue(dashboardRequirements(job, "b".repeat(40)).all { it.failedChecks.isEmpty() })
    }

    @Test fun cyclicWorkPackagesAreRejectedEvenWithValidRequirementIds() {
        val row = DashboardRequirement("r", emptyList(), DashboardRequirementStatus.VERIFIED)
        val plan = Json.parseToJsonElement("""{"head_sha":"$sha","state":"CURRENT","completion_authority":false,"items":[{"id":"one","requirement_ids":["r"],"depends_on":["two"]},{"id":"two","requirement_ids":["r"],"depends_on":["one"]}]}""").jsonObject
        assertTrue(journeyPackages(job("""{"id":"worker"}""").copy(workspaceTaskPlan = plan), sha, listOf(row)).isEmpty())
    }

    @Test fun publicationReadbackRequiresExactMergedSource() {
        val source = sha
        val receipt = """{"merge_sha":"$source","merged":true,"status":"PASSED","qualified_revision":"$source","publication_readback":{"state":"READBACK_MATCHED","repository":"owner/repo","source_sha":"$source","completion_authority":false,"release_id":1,"workflow_run":2,"workflow_attempt":1,"receipt_artifact_id":3,"receipt_digest":"sha256:${"a".repeat(64)}","asset_count":2}}"""
        val merged = job("""{"id":"worker"}""").copy(mergeSha = source, postMerge = Json.parseToJsonElement(receipt).jsonObject)
        assertTrue(journeyPublication(merged).any { it.startsWith("Release publication readback matched") })
        val stale = merged.copy(postMerge = Json.parseToJsonElement(receipt.replace(""""source_sha":"$source"""", """"source_sha":"${"b".repeat(40)}"""")).jsonObject)
        assertFalse(journeyPublication(stale).any { it.startsWith("Release publication readback matched") })
    }

    @Test fun incompleteOrCancelledNamedChecksOverrideAnEarlierVerifiedClaim() {
        val job = job("""{"id":"worker"}""").copy(
            acceptance = listOf(GatewayEngineeringAcceptance("r", listOf("a.kt"), listOf("Target check"))),
            completionVerification = Json.parseToJsonElement("""{"head_sha":"$sha","requirements":[{"id":"r","status":"BEHAVIOR_VERIFIED"}]}""").jsonObject
        )
        for (status in listOf("SKIPPED", "NEUTRAL", "cancelled", "IN_PROGRESS", "UNKNOWN")) {
            val check = Json.parseToJsonElement("""{"name":"Target check","status":"$status"}""").jsonObject
            val row = dashboardRequirements(job.copy(tests = listOf(check)), sha).single()
            assertEquals(status, DashboardRequirementStatus.NOT_VERIFIED, row.status)
            assertEquals(listOf("Target check"), row.pendingChecks + row.failedChecks)
        }
    }

    @Test fun fullInventoryFindsFailedAcceptedChecksOutsidePreview() {
        val observation = """{"revision":"$sha","pr":7,"inventory":{"repository":"owner/repo","head_sha":"$sha","pr":7,"status":"COMPLETE","contexts_sha256":"${"a".repeat(64)}","expected_count":200,"observed_count":200},"failed_requirement_checks":["Target check","Other"]}"""
        val bound = job("""{"id":"worker"}""").copy(
            pr = 7,
            acceptance = listOf(GatewayEngineeringAcceptance("r", listOf("a.kt"), listOf("Target check"))),
            ciObservation = Json.parseToJsonElement(observation).jsonObject
        )
        assertEquals(setOf("Target check"), dashboardInventoryFailures(bound, sha))
        assertEquals(listOf("Target check"), dashboardRequirements(bound, sha).single().failedChecks)
        assertTrue(dashboardInventoryFailures(bound.copy(pr = 8), sha).isEmpty())
        assertTrue(dashboardInventoryFailures(bound, "b".repeat(40)).isEmpty())
        val incomplete = bound.copy(ciObservation = Json.parseToJsonElement(observation.replace("200}", "199}")).jsonObject)
        assertTrue(dashboardInventoryFailures(incomplete, sha).isEmpty())
        val pending = bound.copy(
            ciObservation = Json.parseToJsonElement(observation.replace("failed_requirement_checks", "pending_requirement_checks")).jsonObject,
            completionVerification = Json.parseToJsonElement("""{"head_sha":"$sha","requirements":[{"id":"r","status":"BEHAVIOR_VERIFIED"}]}""").jsonObject
        )
        val row = dashboardRequirements(pending, sha).single()
        assertEquals(listOf("Target check"), row.pendingChecks)
        assertEquals(DashboardRequirementStatus.NOT_VERIFIED, row.status)
        assertTrue(dashboardRequirements(pending.copy(pr = 8), sha).single().pendingChecks.isEmpty())
    }

    @Test fun linkedPendingChecksDoNotReceiveVerificationCredit() {
        val bound = job("""{"id":"worker"}""").copy(
            acceptance = listOf(GatewayEngineeringAcceptance("r", listOf("a.kt"), listOf("Target check"))),
            completionVerification = Json.parseToJsonElement("""{"head_sha":"$sha","requirements":[{"id":"r","status":"BEHAVIOR_VERIFIED"}]}""").jsonObject,
            tests = listOf(Json.parseToJsonElement("""{"name":"Target check","status":"IN_PROGRESS"}""").jsonObject)
        )
        val row = dashboardRequirements(bound, sha).single()
        assertEquals(DashboardRequirementStatus.NOT_VERIFIED, row.status)
        assertEquals(listOf("Target check"), row.pendingChecks)
    }

    @Test fun completedPhaseDoesNotImplyPublication() {
        assertEquals("Testing", journeyPhase("CI"))
        assertNull(journeyPhase("COMPLETED"))
    }
}
