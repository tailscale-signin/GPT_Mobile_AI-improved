package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayEngineeringModelsTest {
    @Test fun enterprisePreflightAndWireKeepTheOriginalHost() {
        val request = GatewayEngineeringRequest("owner/repo", "work", "main", "Read source", "local", chatId = 1, requestId = "command", taskScope = "read", githubHost = "git.example.test:8443")
        val restored = Json.decodeFromString<GatewayEngineeringRequest>(Json.encodeToString(request))
        assertEquals(request.githubHost, restored.githubHost)
        val preflight = GatewayEngineeringPreflight(ready = true, objectiveSha256 = GitHubRepositoryStateStore.digest(request.objective), githubHost = request.githubHost)
        assertEquals(request, restored.withPreflight(preflight))
        for (other in listOf(null, "github.com", "other.test:8443")) {
            assertTrue(runCatching { restored.withPreflight(preflight.copy(githubHost = other)) }.isFailure)
        }
        assertTrue(runCatching { request.copy(githubHost = "https://git.example.test:8443") }.isFailure)
    }

    @Test fun acceptedPrerequisitesSurviveWireRecoveryAndRejectInvalidGraphs() {
        val first = GatewayEngineeringAcceptance("first", listOf("file"), listOf("tests"))
        val next = GatewayEngineeringAcceptance("next", listOf("file"), listOf("tests"), dependsOn = listOf("first"))
        val request = GatewayEngineeringRequest("owner/repo", "feature/job", "main", "Implement both", "local", chatId = 1, requestId = "stable", acceptance = listOf(next, first))
        val restored = Json.decodeFromString<GatewayEngineeringRequest>(Json.encodeToString(request))
        assertEquals(listOf("first"), restored.acceptance.first().dependsOn)
        val legacy = GatewayEngineeringCapabilities("gateway", 1)
        legacy.requireAcceptanceProtocol(listOf(first))
        assertTrue(runCatching { legacy.requireAcceptanceProtocol(restored.acceptance) }.isFailure)
        legacy.copy(acceptanceDependenciesProtocol = 1).requireAcceptanceProtocol(restored.acceptance)
        assertFalse(Json.encodeToString(first).contains("depends_on"))
        assertTrue(runCatching { first.copy(dependsOn = listOf("first")) }.isFailure)
        assertTrue(runCatching { next.copy(dependsOn = listOf("first", "first")) }.isFailure)
        assertTrue(runCatching { request.copy(acceptance = listOf(next)) }.isFailure)
        assertTrue(runCatching { request.copy(acceptance = listOf(first.copy(dependsOn = listOf("next")), next)) }.isFailure)
        val released = GatewayEngineeringAcceptance("released", emptyList(), listOf("tests"), listOf(GatewayRequirementEvidence("artifact", "package.zip")), "RELEASE_PUBLICATION", "POST_MERGE")
        assertTrue(runCatching { request.copy(acceptance = listOf(first.copy(dependsOn = listOf("released")), released)) }.isFailure)
        assertEquals(request.acceptance, restored.acceptance)
    }

    @Test fun exactVerificationPreflightSurvivesSerializedAdmissionWithoutInventingAChange() {
        val behavior = GatewayEngineeringAcceptance("verify", emptyList(), listOf("tests"), type = "BEHAVIOR_VERIFICATION")
        val request = GatewayEngineeringRequest("owner/repo", "feature/job", "main", "Verify without committing", "local", chatId = 1, requestId = "original-command", sourceBranch = "feature/job", sourceSha = "a".repeat(40))
        val selection = GatewayPullRequestAdoption(7, "a".repeat(40), "b".repeat(40))
        val preflight = GatewayEngineeringPreflight("github.engineering-admission.v1", true, listOf(behavior), objectiveSha256 = GitHubRepositoryStateStore.digest(request.objective), sourceSha = request.sourceSha, adoptPr = selection)
        val admitted = request.withPreflight(Json.decodeFromString(Json.encodeToString(preflight)))
        val wire = Json.encodeToString(admitted)
        val restored = Json.decodeFromString<GatewayEngineeringRequest>(wire)
        assertEquals("original-command", restored.requestId)
        assertEquals(request.sourceSha, restored.sourceSha)
        assertEquals(selection, restored.adoptPr)
        assertEquals(listOf(behavior), restored.acceptance)
        assertTrue(wire.contains("\"adopt_pr\""))
        assertFalse(Json.encodeToString(request).contains("\"adopt_pr\""))
        requireGatewayCommitPermission(restored.objective, restored.taskScope, restored.acceptance)
        assertTrue(runCatching { requireGatewayCommitPermission(request.objective, request.taskScope) }.isFailure)
        for (changed in listOf(
            request.copy(sourceSha = "c".repeat(40)),
            request.copy(sourceBranch = "other"),
            request.copy(branch = "main", sourceBranch = "main"),
            request.copy(adoptPr = selection.copy(number = 8)),
            request.copy(draftRepair = GitHubDraftRepair("owner/repo", 7, "a".repeat(40), "feature/job", "main"))
        )) {
            assertTrue(runCatching { changed.withPreflight(preflight.copy(sourceSha = changed.sourceSha)) }.isFailure)
        }
        assertTrue(runCatching { request.withPreflight(preflight.copy(adoptPr = null)) }.isFailure)
        assertTrue(runCatching { request.withPreflight(preflight.copy(acceptance = listOf(GatewayEngineeringAcceptance("change", listOf("file"), listOf("tests"))))) }.isFailure)
    }

    @Test fun typedAcceptanceRoundTripsWithoutTurningVerificationIntoARequiredChange() {
        val behavior = GatewayEngineeringAcceptance("verify", emptyList(), listOf("tests"), type = "BEHAVIOR_VERIFICATION")
        val release = GatewayEngineeringAcceptance("release", emptyList(), listOf("tests"), listOf(GatewayRequirementEvidence("artifact", "package.zip")), "RELEASE_PUBLICATION", "POST_MERGE")
        for (value in listOf(behavior, release)) assertEquals(value, Json.decodeFromString<GatewayEngineeringAcceptance>(Json.encodeToString(value)))
        assertTrue(runCatching { GatewayEngineeringAcceptance("change", emptyList(), listOf("tests")) }.isFailure)
        assertTrue(runCatching { behavior.copy(phase = "POST_MERGE") }.isFailure)
        assertTrue(runCatching { release.copy(evidence = listOf(GatewayRequirementEvidence("behavior_test", "label"))) }.isFailure)
    }

    @Test fun backupRetainsSettingsJobIdentityAndReconnectCursorWithoutApproval() {
        val request = GatewayEngineeringRequest("owner/repo", "feature/job", "main", "Fix tests", "local", 12, 5, 1, "stable-request")
        val job = GatewayEngineeringJob("eng_" + "a".repeat(32), request.repository, request.branch, 1, "MERGE_READY", 15, 1000.0, 5000.0, "Review commit", 7, 10, pr = 7, headSha = "b".repeat(40), mergeReady = true)
        val binding = GatewayEngineeringBinding("profile", "http://gateway:8090/v1", request, job, syncedRevision = 15)
        val settings = AppFeatureSettings(githubEngineeringSettings = GatewayEngineeringSettings(12, 5), gatewayEngineeringJobs = listOf(binding))
        val encoded = Json.encodeToString(settings)
        val restored = Json.decodeFromString<AppFeatureSettings>(encoded)
        assertEquals(settings.githubEngineeringSettings, restored.githubEngineeringSettings)
        assertEquals(binding, restored.gatewayEngineeringJobs.single())
        assertFalse(encoded.contains("approve-and-merge"))
    }

    @Test fun progressUsesMilestonesAndNewSettingsDefaultToUltraDuration() {
        val job = GatewayEngineeringJob("id", "owner/repo", "feature", state = "CI", revision = 2, createdAt = 1.0, deadline = 999999.0, message = "CI", milestonesCompleted = 6, milestonesTotal = 10)
        assertEquals(.6f, job.progress)
        assertFalse(job.mergeReady)
        assertFalse(job.terminal)
        assertTrue(job.copy(state = "COMPLETED").terminal)
        assertEquals(24, GatewayEngineeringSettings().durationHours)
    }

    @Test fun derivedWorkingBranchMatchesOnlyThePinnedCanonicalRequestAndNeverTheBase() {
        val request = GatewayEngineeringRequest("owner/repo", "main", "main", "Implement the change", "model", chatId = 7, requestId = "request", taskScope = "implement", sourceBranch = "main", sourceSha = "a".repeat(40))
        val derived = "codex/gateway-74ae4eaeb8567f989cf6"
        assertEquals(derived, gatewayDerivedWorkingBranch(request))
        assertTrue(gatewayWorkingBranchMatches(request, derived, "main", "a".repeat(40), derived))
        assertFalse(gatewayWorkingBranchMatches(request, "main", "main", "a".repeat(40), "main"))
        assertFalse(gatewayWorkingBranchMatches(request, "codex/gateway-unrelated", "main", "a".repeat(40), "codex/gateway-unrelated"))
        assertFalse(gatewayWorkingBranchMatches(request, derived, "main", "b".repeat(40), derived))
        assertEquals(null, gatewayDerivedWorkingBranch(request.copy(sourceSha = null)))
        assertEquals(null, gatewayDerivedWorkingBranch(request.copy(taskScope = "read")))
        assertTrue(gatewayWorkingBranchMatches(request.copy(branch = "selected-work"), "selected-work", "main", "a".repeat(40), "selected-work"))
        assertFalse(gatewayWorkingBranchMatches(request.copy(branch = "selected-work"), derived, "main", "a".repeat(40), derived))
    }
}
