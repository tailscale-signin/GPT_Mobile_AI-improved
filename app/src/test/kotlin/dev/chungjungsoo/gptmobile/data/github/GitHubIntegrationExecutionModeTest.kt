package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ClientType
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubIntegrationExecutionModeTest {
    private val completed = buildJsonObject {
        put("completion_verified", true)
        put("task_outcome", "COMPLETED")
    }
    private val analysis = buildJsonObject {
        put("status", "COMPLETE")
        put("invocation_id", "selected-invocation")
        put(
            "provider_execution",
            buildJsonObject {
                put("schema", "github.selected-ai-participation.v1")
                put("same_profile_verified", true)
                put("generation_completed", true)
                put("inference_observed", true)
                put("invocation_id", "selected-invocation")
            }
        )
    }

    @Test fun opaqueOnDeviceAnalysisIsUnavailableWithoutDisablingApplicationChecksOrGateway() {
        val unavailable = GitHubIntegrationExecutionMode.AI_ASSISTED.unavailableReason(ClientType.LITERT_LM)
        assertNotNull(unavailable)
        assertTrue(unavailable!!.contains("Application checks remain available"))
        assertNull(GitHubIntegrationExecutionMode.APPLICATION_CHECKS.unavailableReason(ClientType.LITERT_LM))
        assertNull(GitHubIntegrationExecutionMode.AI_ASSISTED.unavailableReason(ClientType.LLAMA))
    }

    @Test fun onlyAPinnedGatewayInferenceProfileDefaultsToAssistedChecks() {
        val selected = PlatformV2(name = "Local", uid = "local", compatibleType = ClientType.LLAMA, model = "qwen-48k", apiUrl = "http://10.0.0.2:8090/")
        val bound = AppFeatureSettings(githubProfileOverrides = mapOf(selected.uid to GitHubChatProfileOverride(engineeringGatewayProfileUid = selected.uid)))
        assertEquals(GitHubIntegrationExecutionMode.AI_ASSISTED, GitHubIntegrationExecutionMode.forNewWorkflow(selected, bound))
        assertEquals(GitHubIntegrationExecutionMode.APPLICATION_CHECKS, GitHubIntegrationExecutionMode.forNewWorkflow(selected, AppFeatureSettings()))
        for (other in listOf(null, selected.copy(uid = "other"), selected.copy(model = ""), selected.copy(enabled = false), selected.copy(compatibleType = ClientType.OPENROUTER))) {
            assertEquals(GitHubIntegrationExecutionMode.APPLICATION_CHECKS, GitHubIntegrationExecutionMode.forNewWorkflow(other, bound))
        }
    }

    @Test fun missingInvocationIdsCannotBeVerifiedAndReusedAnalysisDoesNotClaimFreshGeneration() {
        val execution = analysis.getValue("provider_execution") as JsonObject
        val missing = JsonObject(analysis - "invocation_id" + ("provider_execution" to JsonObject(execution - "invocation_id")))
        assertFalse(GitHubIntegrationParticipation.verified(missing))
        val reused = JsonObject(analysis + ("status" to JsonPrimitive("REUSED")))
        assertTrue(GitHubIntegrationParticipation.verified(reused))
        assertTrue(GitHubIntegrationParticipation.notice(GitHubIntegrationExecutionMode.AI_ASSISTED, reused).contains("reused"))
    }

    @Test fun unresolvedSelectionCannotAdvertiseAiAssistedAvailability() {
        assertNotNull(GitHubIntegrationExecutionMode.AI_ASSISTED.unavailableReason(null))
        assertNull(GitHubIntegrationExecutionMode.APPLICATION_CHECKS.unavailableReason(null))
    }

    @Test fun ordinaryAndQuotedTasksDoNotOptIntoRequiredInference() {
        val marker = GitHubIntegrationExecutionMode.AI_ASSISTED.marker
        for (task in listOf("Run integration checks", "> $marker", "```\n$marker\n```", "~~~\n$marker\n~~~", "  $marker")) {
            assertEquals(GitHubIntegrationExecutionMode.APPLICATION_CHECKS, GitHubIntegrationExecutionMode.from(task))
        }
        assertEquals(GitHubIntegrationExecutionMode.AI_ASSISTED, GitHubIntegrationExecutionMode.from(GitHubIntegrationExecutionMode.AI_ASSISTED.prompt("Run checks")))
        assertEquals(GitHubIntegrationExecutionMode.APPLICATION_CHECKS, GitHubIntegrationExecutionMode.from(GitHubIntegrationExecutionMode.APPLICATION_CHECKS.prompt(GitHubIntegrationExecutionMode.AI_ASSISTED.prompt("Run checks"))))
    }

    @Test fun appReportCanCompleteWithoutManufacturingModelParticipation() {
        val report = GitHubIntegrationParticipation.attach(GitHubIntegrationExecutionMode.APPLICATION_CHECKS, completed)
        assertEquals(JsonPrimitive(true), report["completion_verified"])
        assertEquals(JsonPrimitive(false), report["primary_ai_invoked"])
        assertEquals(JsonPrimitive(false), report["ai_participation_verified"])
    }

    @Test fun aiModeRequiresPhysicalSelectedInvocationProofAndDoesNotEraseWork() {
        val pending = GitHubIntegrationParticipation.attach(GitHubIntegrationExecutionMode.AI_ASSISTED, completed)
        assertEquals(JsonPrimitive(false), pending["completion_verified"])
        assertEquals(JsonPrimitive(true), pending["work_completion_verified"])
        assertEquals(JsonPrimitive("PARTIAL"), pending["task_outcome"])
        assertEquals(JsonPrimitive(GitHubIntegrationParticipation.REQUIRED), pending["verification_failure"])
        val workForAnalysis = GitHubIntegrationParticipation.workForAnalysis(pending)
        assertEquals(JsonPrimitive(true), workForAnalysis["completion_verified"])
        assertEquals(JsonPrimitive(false), pending["completion_verified"])
        val naked = buildJsonObject {
            put("status", "COMPLETE")
            put("invocation_id", "selected-invocation")
        }
        assertFalse(GitHubIntegrationParticipation.verified(naked))
        assertFalse(GitHubIntegrationParticipation.verified(JsonObject(analysis + ("invocation_id" to JsonPrimitive("other")))))
        val delivered = GitHubIntegrationParticipation.attach(GitHubIntegrationExecutionMode.AI_ASSISTED, pending, analysis)
        assertTrue(GitHubIntegrationParticipation.verified(analysis))
        assertEquals(JsonPrimitive(true), delivered["completion_verified"])
        assertEquals(JsonPrimitive("COMPLETED"), delivered["task_outcome"])
        assertFalse("verification_failure" in delivered)
    }

    @Test fun fulfilledAnalysisCannotCertifyFailedApiWork() {
        val failed = JsonObject(completed + mapOf("completion_verified" to JsonPrimitive(false), "task_outcome" to JsonPrimitive("PARTIAL"), "verification_failure" to JsonPrimitive("GITHUB_EVIDENCE_MISSING")))
        val report = GitHubIntegrationParticipation.attach(GitHubIntegrationExecutionMode.AI_ASSISTED, failed, analysis)
        assertEquals(JsonPrimitive(true), report["ai_participation_verified"])
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        assertEquals(JsonPrimitive("GITHUB_EVIDENCE_MISSING"), report["verification_failure"])
    }
}
