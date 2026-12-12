package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubFixtureTestModeTest {
    @Test fun newFreeformRunsFreezeReadOnlyWithoutChangingHistoricalTaskIdentity() {
        val raw = "Test all GitHub tools"
        val contract = buildJsonObject {
            put("requested_actions", raw)
            put("request_digest", GitHubEvidenceBook.digest(raw))
            put("integration_test_mode", requireNotNull(GitHubIntegrationTestMode.newlyAccepted(raw)).name)
        }
        val restored = Json.parseToJsonElement(contract.toString()) as kotlinx.serialization.json.JsonObject
        val effective = GitHubIntegrationTestMode.effectiveTask(raw, restored)
        assertEquals(GitHubIntegrationTestMode.READ_ONLY, GitHubIntegrationTestMode.selected(effective))
        assertEquals(GitHubIntegrationTestMode.READ_ONLY, GitHubIntegrationTestMode.newlyAccepted("GitHub workspace: owner/repo\nBranch: main\n\n$raw"))
        assertEquals(contract, restored)
        assertEquals(raw, GitHubIntegrationTestMode.effectiveTask(raw, buildJsonObject { put("requested_actions", raw) }))
        assertTrue(GitHubIntegrationTestMode.automaticFixturePolicyAllowed(raw))
        assertFalse(GitHubIntegrationTestMode.automaticFixturePolicyAllowed(effective))
        assertEquals(GitHubRequestCompletion.requirements(raw), GitHubRequestCompletion.requirements(effective))
        assertEquals(GitHubRequestCompletion.intentText(raw), GitHubRequestCompletion.intentText(effective))
        val checkpoint = GitHubTestChecklist.checkpoint(effective, emptyMap(), emptyList())
        assertFalse(checkpoint["requirements"].toString().contains("github-integration-mode"))
    }

    @Test fun quotedModeExamplesCannotSelectFixtureModeForANewTask() {
        for (example in listOf("```text\n${GitHubIntegrationTestMode.FIXTURE.marker}\n```", "> ${GitHubIntegrationTestMode.FIXTURE.marker}", "\"${GitHubIntegrationTestMode.FIXTURE.marker}\"")) {
            assertEquals(GitHubIntegrationTestMode.READ_ONLY, GitHubIntegrationTestMode.newlyAccepted("Test all GitHub tools\n\n$example"))
        }
    }

    @Test fun existingFixtureSelectionAdmitsOnlyReadOnlyCoverage() {
        val original = GitHubWorkflowPreset.selected("test_integration").prompt()
        val selected = GitHubFixtureTestMode.EXISTING_READ_ONLY.prompt(original)
        assertTrue(GitHubChecklistScope.readOnly(selected))
        assertFalse(GitHubChecklistScope.supportedFixturePlan(selected))
        assertFalse(GitHubWorkflowPreset.implementation(selected))
        assertTrue(selected.contains("OUT_OF_SCOPE"))
        assertTrue(selected.contains("Reuse completed read receipts"))
        assertEquals(GitHubWorkflowPreset.fromRequest(original), GitHubWorkflowPreset.fromRequest(selected))
    }

    @Test fun supportedFixturesKeepTheOriginalAuthorizedWorkflowAndExplainItsPolicy() {
        val original = GitHubWorkflowPreset.selected("test_integration").prompt()
        val selected = GitHubFixtureTestMode.SUPPORTED_FIXTURES.prompt(original)
        assertTrue(selected.startsWith(original))
        assertEquals(GitHubIntegrationTestMode.FIXTURE, GitHubIntegrationTestMode.selected(selected))
        assertFalse(GitHubChecklistScope.readOnly(original))
        assertTrue(GitHubFixtureTestMode.SUPPORTED_FIXTURES.description.contains("General tool auto-approval does not approve fixture changes"))
    }

    @Test fun mutationAndProtectedSelectionsNeverReuseFixtureAutomaticApproval() {
        val original = GitHubWorkflowPreset.selected("test_integration").prompt()
        for ((selection, expected) in listOf(
            GitHubFixtureTestMode.EXACT_MUTATIONS to GitHubIntegrationTestMode.MUTATION,
            GitHubFixtureTestMode.PROTECTED_RESOURCES to GitHubIntegrationTestMode.PROTECTED_RESOURCE
        )) {
            val selected = selection.prompt(original)
            assertEquals(expected, GitHubIntegrationTestMode.selected(selected))
            assertFalse(GitHubIntegrationTestMode.automaticFixturePolicyAllowed(selected))
            assertTrue(selected.contains("approval"))
        }
        assertEquals(GitHubFixtureTestMode.EXISTING_READ_ONLY, GitHubFixtureTestMode.entries.first())
    }

    @Test fun conflictingOrUnknownModesCannotEscalateTheReadOnlySelection() {
        for (selection in listOf(
            "${GitHubIntegrationTestMode.READ_ONLY.marker}\n${GitHubIntegrationTestMode.MUTATION.marker}",
            "[github-integration-mode:unrecognized]"
        )) {
            val task = "Test all tools with writes\n$selection"
            assertEquals(GitHubIntegrationTestMode.READ_ONLY, GitHubIntegrationTestMode.selected(task))
            assertTrue(GitHubChecklistScope.readOnly(task))
            assertFalse(GitHubIntegrationTestMode.automaticFixturePolicyAllowed(task))
        }
    }

    @Test fun selectingAModeAddsScopeMetadataWithoutInventingAcceptanceWork() {
        val original = GitHubWorkflowPreset.selected("test_integration").prompt()
        val requirements = GitHubRequestCompletion.requirements(original)
        for (mode in GitHubFixtureTestMode.entries.filter { it !in setOf(GitHubFixtureTestMode.EXISTING_READ_ONLY, GitHubFixtureTestMode.COMPLETE_READ_ONLY_INVENTORY) }) {
            assertEquals(requirements, GitHubRequestCompletion.requirements(mode.prompt(original)))
        }
    }
}
