package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubDiagnosticScopeTest {
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject

    @Test fun budgetPreflightShowsEveryContributorAndTheBindingProfileCap() {
        val budget = GitHubIntegrationBudgetView.resolve(50, 512, 256, 256)
        assertEquals(50, budget.effective)
        assertEquals(listOf("PROFILE"), budget.binding)
        assertEquals(4, budget.ceilings.size)
        assertTrue(budget.summary.contains("Effective allowance: 50 calls"))
        assertEquals(JsonPrimitive(false), budget.json()["grants_execution"])
        assertNull(GitHubIntegrationBudgetView.resolve(null, null, null, null).effective)
        assertNull(GitHubIntegrationBudgetView.resolve(null, 512, 256, 256).effective)
        assertNull(GitHubIntegrationBudgetView.resolve(50, 512, null, 256).effective)
        assertEquals(0, GitHubIntegrationBudgetView.resolve(50, 0, 256, 256).effective)
    }

    @Test fun onlyANewExplicitRepresentativeSelectionChangesTheRequiredSample() {
        val original = "Test all GitHub integration operations in read-only mode.\n${GitHubChecklistScope.BOUNDED_SCOPE}"
        assertNull(GitHubRepresentativeScope.operations(original))
        val sample = original + "\n" + GitHubRepresentativeScope.marker(50)
        val selected = requireNotNull(GitHubRepresentativeScope.operations(sample))
        assertTrue("github_context:checks" in selected)
        assertFalse("github_pr:merge" in selected)
        assertFalse(GitHubRepresentativeScope.includes(sample, "github_pr", "reviews"))
        assertNotNull(GitHubRepresentativeScope.accepted(sample, 50))
        assertNull(GitHubRepresentativeScope.operations(original.replace(GitHubChecklistScope.BOUNDED_SCOPE, GitHubChecklistScope.PRESET_SCOPE) + "\n" + GitHubRepresentativeScope.marker(50)))
        assertNull(GitHubRepresentativeScope.operations(sample + "\n" + GitHubRepresentativeScope.marker(10)))
    }

    @Test fun sampleSelectionIsFrozenBeforeEvidenceAndRespectsSmallCeilings() {
        val small = "Test GitHub integration read-only.\n${GitHubChecklistScope.BOUNDED_SCOPE}\n${GitHubRepresentativeScope.marker(10)}"
        val large = small.substringBeforeLast('\n') + "\n" + GitHubRepresentativeScope.marker(50)
        val selected = requireNotNull(GitHubRepresentativeScope.operations(small))
        assertEquals(setOf("github_context:status", "github_context:repository", "github_context:branches"), selected)
        assertTrue(requireNotNull(GitHubRepresentativeScope.operations(large)).containsAll(selected))
        assertEquals(JsonPrimitive(false), GitHubRepresentativeScope.accepted(small, 10)?.get("full_inventory_claim"))
    }

    @Test fun bothExecutionModesKeepBranchReadsPinnedAfterAnUnrelatedPullObservation() {
        val head = "a".repeat(40)
        val other = "b".repeat(40)
        val source = json("""{"tool":"github_context__one","trusted":true,"success":true,"arguments":{"action":"status"},"result":{"commit_sha":"$head"}}""")
        val pull = json("""{"tool":"github_pr__one","trusted":true,"success":true,"arguments":{"action":"list"},"result":{"pull_requests":[{"number":2,"head_sha":"$other"}]}}""")
        val sample = "Test GitHub integration read-only.\n${GitHubChecklistScope.BOUNDED_SCOPE}\n${GitHubRepresentativeScope.marker(32)}"
        val accepted = JsonObject(mapOf("integration_sample_scope" to requireNotNull(GitHubRepresentativeScope.accepted(sample, 32))))
        for (mode in GitHubIntegrationExecutionMode.entries) {
            val request = GitHubRepresentativeScope.effectiveTask(mode.prompt(sample), accepted)
            val scope = requireNotNull(GitHubRepresentativeScope.branchSample(request, listOf(source, pull)))
            val checks = json("""{"action":"checks","commit_sha":"$head"}""")
            assertTrue(scope.accepts("github_context_inspect__one", checks))
            assertFalse(scope.accepts("github_context__two", checks))
            assertFalse(scope.accepts(json("""{"tool":"github_context__one","repository":"other/repo","arguments":$checks}""")))
            assertFalse(scope.accepts("github_context__one", json("""{"action":"checks","commit_sha":"$other"}""")))
            assertFalse(scope.accepts("github_ci__one", json("""{"action":"runs","commit_sha":"$other","page":2}""")))
            assertTrue(scope.accepts("github_ci__one", json("""{"action":"runs","commit_sha":"$head","page":2}""")))
            assertTrue(scope.accepts("github_ci__one", json("""{"action":"workflows"}""")))
            assertNull(GitHubRepresentativeScope.branchSample("Test the latest PR.\n$request", listOf(source)))
            assertNull(GitHubRepresentativeScope.branchSample(request.replace(GitHubChecklistScope.BOUNDED_SCOPE, GitHubChecklistScope.PRESET_SCOPE), listOf(source)))
        }
    }

    @Test fun continuingCannotReplaceTheSavedSampleOrDowngradeAnOlderFullContract() {
        val original = "Test GitHub integration read-only.\n${GitHubChecklistScope.BOUNDED_SCOPE}\n${GitHubRepresentativeScope.marker(50)}"
        val narrower = original.substringBeforeLast('\n') + "\n" + GitHubRepresentativeScope.marker(4)
        val saved = JsonObject(mapOf("integration_sample_scope" to requireNotNull(GitHubRepresentativeScope.accepted(original, 50))))
        assertEquals(GitHubRepresentativeScope.operations(original), GitHubRepresentativeScope.operations(GitHubRepresentativeScope.effectiveTask(narrower, saved)))
        assertNull(GitHubRepresentativeScope.operations(GitHubRepresentativeScope.effectiveTask(narrower, JsonObject(emptyMap()))))
        val malformed = json("""{"integration_sample_scope":{"schema":"github.representative-scope.v1","mode":"REPRESENTATIVE_READ_ONLY","selected_operations":["github_context:status",{}]}}""")
        assertNull(GitHubRepresentativeScope.operations(GitHubRepresentativeScope.effectiveTask(narrower, malformed)))
    }

    @Test fun retainedProofRecoveryRequiresTheExactTaskRepositoryRevisionAndKnownReceipt() {
        val id = "ev_" + "a".repeat(24)
        val foreign = "ev_" + "b".repeat(24)
        val sha = "c".repeat(40)
        val report = json("""{"binding":"task","repository":"owner/repo","head_sha":"$sha","requirements":[{"missing_evidence_ids":["$id","$foreign","$id","invented"]}]}""")
        assertEquals(listOf(id), GitHubRetainedProofRecovery.ids(report, "task", "owner/repo", sha, setOf(id)))
        for ((binding, repository, head) in listOf(Triple("other", "owner/repo", sha), Triple("task", "other/repo", sha), Triple("task", "owner/repo", "d".repeat(40)))) {
            assertTrue(GitHubRetainedProofRecovery.ids(report, binding, repository, head, setOf(id)).isEmpty())
        }
        val receipt = json("""{"receipt_id":"$id","binding":"task","repository":"owner/repo","source_head_sha":"$sha","trusted":true,"success":true}""")
        assertTrue(GitHubRetainedProofRecovery.matches(receipt, id, "task", "owner/repo", sha))
        assertFalse(GitHubRetainedProofRecovery.matches(JsonObject(receipt + ("repository_role" to JsonPrimitive("READ_SOURCE"))), id, "task", "owner/repo", sha))
    }
}
