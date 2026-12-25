package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.localruntime.DeviceHardwareState
import dev.chungjungsoo.gptmobile.data.localruntime.DeviceThermalState
import dev.chungjungsoo.gptmobile.util.LOW_POWER_STREAM_PUBLISH_INTERVAL_MILLIS
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentRunCoordinatorTest {
    @Test fun responseDeliveryCannotHideMissingOrIncompleteTaskAcceptance() {
        assertEquals(AgentRunStatus.EVIDENCE_MISSING, acceptanceFailureStatus("GITHUB_EVIDENCE_RETENTION_INCOMPLETE: Missing receipt"))
        assertEquals(AgentRunStatus.PARTIAL, acceptanceFailureStatus("GITHUB_TASK_INCOMPLETE: Required tests not run"))
        assertEquals(AgentRunStatus.FAILED, acceptanceFailureStatus("HTTP 500 provider failed"))
        assertEquals(AgentRunStatus.BLOCKED, acceptanceFailureStatus("GITHUB_REPOSITORY_TARGET_REQUIRED: Select a target"))
        assertEquals(AgentRunStatus.BLOCKED, acceptanceFailureStatus("GITHUB_REPOSITORY_TARGET_AMBIGUOUS: Select a target"))
    }

    @Test fun savedGatewayCompletionDoesNotCertifyTaskAcceptanceAndPartialNeverBecomesSuccess() {
        val complete = dev.chungjungsoo.gptmobile.data.network.gateway.GatewayResultDisposition.COMPLETE
        val partial = dev.chungjungsoo.gptmobile.data.network.gateway.GatewayResultDisposition.PARTIAL
        assertEquals(AgentRunStatus.COMPLETED, recoveredGatewayRunStatus(complete, false))
        assertEquals(AgentRunStatus.EVIDENCE_MISSING, recoveredGatewayRunStatus(complete, true))
        assertEquals(AgentRunStatus.PARTIAL, recoveredGatewayRunStatus(partial, false))
        assertEquals(AgentRunStatus.EVIDENCE_MISSING, recoveredGatewayRunStatus(partial, true))
        val failed = dev.chungjungsoo.gptmobile.data.network.gateway.GatewayResultDisposition.FAILED
        assertEquals(AgentRunStatus.FAILED, recoveredGatewayRunStatus(failed, false))
        assertEquals(AgentRunStatus.FAILED, recoveredGatewayRunStatus(failed, true))
    }

    @Test fun reviewInputBlockKeepsItsOwnTerminalStateAndStage() {
        for (code in listOf("REVIEW_INPUT_REQUIRED", "GITHUB_REVIEW_BLOCKED")) {
            val outcome = dev.chungjungsoo.gptmobile.util.ApiStateFlowOutcome.Failed(code, errorCode = code).toTerminalUpdate()
            assertEquals(AgentRunStatus.BLOCKED, outcome.status)
            assertEquals("answer_review", ProfileFailureRecord.classify(code).phase)
            assertFalse(ProfileFailureRecord.classify(code).retryAllowed)
        }
        assertEquals(AgentRunStatus.BLOCKED, dev.chungjungsoo.gptmobile.util.ApiStateFlowOutcome.Failed("Missing review input", errorCode = "GITHUB_EVIDENCE_REQUIRED", taskOutcome = "BLOCKED").toTerminalUpdate().status)
    }

    @Test fun partialDeliveryKeepsTaskResumableAndOriginalError() {
        val result = dev.chungjungsoo.gptmobile.util.ApiStateFlowOutcome.Failed("Continuation rejected", errorCode = "client_tool_results_required", taskOutcome = "PARTIAL").toTerminalUpdate()
        assertEquals(AgentRunStatus.PARTIAL, result.status)
        assertEquals("Continuation rejected", result.error)
    }

    @Test fun missingEvidenceAndBlockedWorkAreDistinctFromInterruptedGeneration() {
        val evidence = dev.chungjungsoo.gptmobile.util.ApiStateFlowOutcome.Failed("Missing receipt", errorCode = "GITHUB_EVIDENCE_REQUIRED", taskOutcome = "PARTIAL").toTerminalUpdate()
        assertEquals(AgentRunStatus.EVIDENCE_MISSING, evidence.status)
        val blocked = dev.chungjungsoo.gptmobile.util.ApiStateFlowOutcome.Failed("Access revoked", taskOutcome = "BLOCKED").toTerminalUpdate()
        assertEquals(AgentRunStatus.BLOCKED, blocked.status)
    }

    @Test fun pendingRemoteJobRemainsWaitingInsteadOfBecomingAFailedSegment() {
        val result = dev.chungjungsoo.gptmobile.util.ApiStateFlowOutcome.Failed("Still pending", errorCode = "QUEUE_JOB_PENDING").toTerminalUpdate()
        assertEquals(AgentRunStatus.WAITING_REMOTE_JOB, result.status)
        assertEquals("Still pending", result.error)
    }

    @Test fun nativeGitHubApprovalUsesItsOwnPausedTerminalState() {
        val result = dev.chungjungsoo.gptmobile.util.ApiStateFlowOutcome.Failed(
            "Approval card is waiting",
            errorCode = "WAITING_FOR_APPROVAL",
            taskOutcome = "WAITING_FOR_APPROVAL"
        ).toTerminalUpdate()
        assertEquals(AgentRunStatus.WAITING_FOR_APPROVAL, result.status)
        assertTrue(AgentRunStatus.terminal.contains(result.status))
    }

    @Test fun combinedTerminalErrorIsMetadataAndNeverEntersTheCommittedAnswer() {
        val partial = MessageV2(content = "Saved chapter", platformType = "primary", currentRunId = "combined-synthesis:run")
        val terminal = terminalAgentMessage(partial, "Provider disconnected", 42)
        assertEquals("Saved chapter", terminal.content)
        assertEquals(AssistantTimelineItemType.NOTICE, terminal.timeline.last().type)
        assertEquals("Provider disconnected", terminal.timeline.last().runError)
    }

    @Test
    fun `gateway recovery expires stale jobs using started time before created time`() {
        val run = AgentRun(
            runId = "run-stale",
            chatId = 1,
            userMessageId = 1,
            assistantMessageId = 2,
            profileUid = "profile",
            providerSnapshot = "CUSTOM",
            modelSnapshot = "test-model",
            status = AgentRunStatus.INTERRUPTED,
            createdAt = 100,
            startedAt = 200,
            gatewayJobId = "gwjob",
            gatewayBaseUrl = "http://127.0.0.1:8090"
        )

        assertEquals(599L, gatewayRecoveryAgeSeconds(run, 799))
        assertFalse(gatewayRecoveryExpired(run, 799))
        assertTrue(gatewayRecoveryExpired(run, 800))
    }

    @Test
    fun `lazy run cleanup fires when job is canceled before start`() = runTest {
        val events = mutableListOf<String>()
        val job = launch(start = CoroutineStart.LAZY) { events += "execute" }

        job.invokeOnCompletionCleanup { events += "cleanup" }
        job.cancel()

        assertEquals(listOf("cleanup"), events)
    }

    @Test
    fun `cancellation joins the run before applying the terminal fallback`() = runTest {
        val events = mutableListOf<String>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) { events += "persist partial message" }
            }
        }

        cancelAndJoinAgentRun(job) { events += "terminal fallback" }

        assertEquals(listOf("persist partial message", "terminal fallback"), events)
    }

    @Test
    fun `terminal message is persisted only after the running transition wins`() = runTest {
        val rejectedEvents = mutableListOf<String>()
        val rejected = commitTerminalAgentRun(
            finishRun = {
                rejectedEvents += "finish"
                false
            },
            persistMessage = { rejectedEvents += "message" }
        )

        val acceptedEvents = mutableListOf<String>()
        val accepted = commitTerminalAgentRun(
            finishRun = {
                acceptedEvents += "finish"
                true
            },
            persistMessage = { acceptedEvents += "message" }
        )

        assertFalse(rejected)
        assertEquals(listOf("finish"), rejectedEvents)
        assertTrue(accepted)
        assertEquals(listOf("finish", "message"), acceptedEvents)
    }

    @Test
    fun `coordinator terminal failure appends error after the authoritative timeline`() {
        val partial = MessageV2(
            content = "Partial",
            timeline = listOf(
                AssistantTimelineItem(AssistantTimelineItemType.TEXT, content = "Partial"),
                AssistantTimelineItem(AssistantTimelineItemType.TOOL, toolSequence = 0)
            ),
            platformType = "profile"
        )

        val terminal = terminalAgentMessage(partial, "Provider failed.", completedAt = 42L)

        assertEquals("Partial", terminal.content)
        assertEquals(
            AssistantTimelineItem(AssistantTimelineItemType.NOTICE, runError = "Provider failed."),
            terminal.timeline.last()
        )
        assertEquals(42L, terminal.createdAt)
    }

    @Test
    fun `coordinator terminal failure keeps error separate from a trailing text item`() {
        val partial = MessageV2(
            content = "Partial",
            timeline = listOf(AssistantTimelineItem(AssistantTimelineItemType.TEXT, content = "Partial")),
            platformType = "profile"
        )

        val terminal = terminalAgentMessage(partial, "Provider failed.", completedAt = 42L)

        assertEquals("Partial", terminal.content)
        assertEquals(2, terminal.timeline.size)
        assertEquals(
            AssistantTimelineItem(AssistantTimelineItemType.NOTICE, runError = "Provider failed."),
            terminal.timeline.last()
        )
        assertEquals(42L, terminal.createdAt)
    }

    @Test
    fun `coordinator terminal failure keeps the whole error text for whitespace only partials`() {
        val whitespace = " ".repeat(64)
        val partial = MessageV2(
            content = whitespace,
            timeline = listOf(AssistantTimelineItem(AssistantTimelineItemType.TEXT, content = whitespace)),
            platformType = "profile"
        )

        val terminal = terminalAgentMessage(partial, "Provider failed.", completedAt = 42L)

        assertEquals(whitespace, terminal.content)
        assertEquals("Provider failed.", terminal.timeline.last().runError)
    }

    @Test
    fun `coordinator failure before streaming creates an authoritative error timeline`() {
        val terminal = terminalAgentMessage(
            MessageV2(content = "", platformType = "profile"),
            "Service start failed.",
            completedAt = 42L
        )

        assertEquals("", terminal.content)
        assertEquals(
            listOf(AssistantTimelineItem(AssistantTimelineItemType.NOTICE, runError = "Service start failed.")),
            terminal.timeline
        )
    }

    @Test
    fun `hardware inspection failure retains the agent floor and low memory fallback`() {
        assertEquals(33L, resolvePublishInterval(null, isHighMemoryDevice = true))
        assertEquals(LOW_POWER_STREAM_PUBLISH_INTERVAL_MILLIS, resolvePublishInterval(null, isHighMemoryDevice = false))
    }

    @Test
    fun `resolvePublishInterval adapts dynamically to thermal and battery throttling`() {
        // Chat publishing keeps the 33ms floor even on high-memory devices.
        val normalHighMem = DeviceHardwareState(
            thermalState = DeviceThermalState.NORMAL,
            batteryPct = 80,
            isCharging = true,
            isPowerSaveMode = false
        )
        assertEquals(33L, resolvePublishInterval(normalHighMem, isHighMemoryDevice = true))

        // Normal standard memory device gets 33ms standard interval
        assertEquals(33L, resolvePublishInterval(normalHighMem, isHighMemoryDevice = false))

        // Moderate thermal pressure downshifts high-memory device to 33ms
        val moderateThermal = DeviceHardwareState(
            thermalState = DeviceThermalState.MODERATE,
            batteryPct = 80,
            isCharging = false
        )
        assertEquals(33L, resolvePublishInterval(moderateThermal, isHighMemoryDevice = true))

        // Severe thermal pressure downshifts even high-memory device to 250ms low-power mode
        val severeThermal = DeviceHardwareState(
            thermalState = DeviceThermalState.SEVERE,
            batteryPct = 80,
            isCharging = true
        )
        assertEquals(LOW_POWER_STREAM_PUBLISH_INTERVAL_MILLIS, resolvePublishInterval(severeThermal, isHighMemoryDevice = true))

        // Critically low battery (<= 15% discharging) downshifts to 250ms low-power mode
        val lowBattery = DeviceHardwareState(
            thermalState = DeviceThermalState.NORMAL,
            batteryPct = 12,
            isCharging = false
        )
        assertEquals(LOW_POWER_STREAM_PUBLISH_INTERVAL_MILLIS, resolvePublishInterval(lowBattery, isHighMemoryDevice = true))

        // Missing telemetry cannot enable the faster high-memory native cadence.
        for (highMemory in listOf(true, false)) {
            assertEquals(33L, resolvePublishInterval(DeviceHardwareState(), highMemory))
            assertEquals(33L, resolvePublishInterval(normalHighMem.copy(isPowerSaveMode = null), highMemory))
            assertEquals(250L, resolvePublishInterval(normalHighMem.copy(isPowerSaveMode = true), highMemory))
            assertEquals(250L, resolvePublishInterval(normalHighMem.copy(thermalHeadroom = 1f), highMemory))
            assertEquals(33L, resolvePublishInterval(normalHighMem, highMemory))
        }
    }
}
