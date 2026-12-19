package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubOperationPlannerTest {
    @Test fun actionTakenPolicyChangesOnlyTheExplicitClosureDependency() {
        for (request in listOf(
            "Fix all issues and close them after action is taken.",
            "Examine all issues, fix them all, and then start closing them. As long as there was action taken, it should be considered resolved.",
            "Examine all issues, fix them all, and then start closing them. As long as there was action taken, it should be considered resolved. " +
                "Base it off the latest PR branch if available. All new changes and implementations need to be on the latest branch if available."
        )) {
            val steps = GitHubOperationPlanner.plan(request).filterIsInstance<JsonObject>()
            assertTrue(steps.any { it["id"] == JsonPrimitive("issue_fix_verification") })
            val close = steps.single { it["id"] == JsonPrimitive("issue_closure") }
            assertEquals(JsonPrimitive("issue_action"), (close["depends_on"] as kotlinx.serialization.json.JsonArray).single())
            assertTrue(steps.any { it["id"] == JsonPrimitive("issue_closure_verify") })
        }
        for (request in listOf("Fix all issues but do not close them.", "Fix all issues. Close them only after tests pass.", "Fix all issues and close them after action is taken. Keep them open.")) {
            assertFalse(GitHubOperationPlanner.plan(request).filterIsInstance<JsonObject>().any { it["id"] == JsonPrimitive("issue_action") })
        }
    }

    @Test fun resolvingEveryIssuePlansItsRepairAndClosureEvidence() {
        val steps = GitHubOperationPlanner.plan("Resolve every issue").filterIsInstance<JsonObject>()
        val ids = steps.map { it["id"] }
        for (step in listOf("list_issues", "issue_context", "issue_diagnosis", "stage_patch", "commit_staged_patch", "issue_fix_verification", "issue_closure", "issue_closure_verify")) {
            assertTrue(step, JsonPrimitive(step) in ids)
        }
        val close = steps.single { it["id"] == JsonPrimitive("issue_closure") }
        assertEquals(JsonPrimitive("issue_fix_verification"), (close["depends_on"] as kotlinx.serialization.json.JsonArray).single())
    }

    @Test fun closureOnlyDoesNotAcquireRepairObligationsFromThePlan() {
        val steps = GitHubOperationPlanner.plan("Close all issues").filterIsInstance<JsonObject>()
        val ids = steps.map { it["id"] }
        for (step in listOf("stage_patch", "commit_staged_patch", "issue_diagnosis", "issue_fix_verification")) {
            assertFalse(step, JsonPrimitive(step) in ids)
        }
        val close = steps.single { it["id"] == JsonPrimitive("issue_closure") }
        assertEquals(JsonPrimitive("issue_context"), (close["depends_on"] as kotlinx.serialization.json.JsonArray).single())
        assertTrue(JsonPrimitive("issue_closure_verify") in ids)
        assertFalse(steps.single { it["id"] == JsonPrimitive("list_issues") }.toString().contains("Repair the reports"))
    }

    @Test fun issueConstraintsCannotBecomeExtraClosureOrRepairSteps() {
        val repairOnly = GitHubOperationPlanner.plan("Fix all issues but do not close them.").filterIsInstance<JsonObject>().map { it["id"] }
        assertTrue(JsonPrimitive("issue_fix_verification") in repairOnly)
        assertFalse(JsonPrimitive("issue_closure") in repairOnly)
        assertFalse(JsonPrimitive("issue_closure_verify") in repairOnly)
        for (request in listOf("Resolve all issues, do not fix.", "Read-only: fix all issues")) {
            val ids = GitHubOperationPlanner.plan(request).filterIsInstance<JsonObject>().map { it["id"] }
            assertFalse(request, JsonPrimitive("stage_patch") in ids)
            assertFalse(request, JsonPrimitive("issue_closure") in ids)
        }
    }

    @Test fun implementationCoverageQuestionDoesNotAdoptPastedMutationInstructions() {
        val request = """
            Would you say the below has all the implemented changes and if not what would be recommended?
            :
            Worked for 35m 31s
            # Implementation update
            Fix the source context.
            Merge the PR and publish a release.
        """.trimIndent()
        val steps = GitHubOperationPlanner.plan(request).map { it.jsonObject }
        val ids = steps.map { it["id"] }
        assertTrue(JsonPrimitive("read_ranges") in ids)
        assertTrue(JsonPrimitive("implementation_coverage_review") in ids)
        for (mutation in listOf("stage_patch", "commit_staged_patch", "merge_gate", "publish_release")) {
            assertFalse(mutation, JsonPrimitive(mutation) in ids)
        }
        assertEquals(JsonPrimitive("read_ranges"), (steps.single { it["id"] == JsonPrimitive("implementation_coverage_review") }["depends_on"] as kotlinx.serialization.json.JsonArray).single())
    }

    @Test fun explicitImplementationAndPublicationRequestsKeepTheirPlan() {
        val request = "Implement all changes below and publish a release.\n:\n# Requested changes\nFix source context and keep exact revision evidence."
        val ids = GitHubOperationPlanner.plan(request).map { it.jsonObject["id"] }
        assertTrue(JsonPrimitive("stage_patch") in ids)
        assertTrue(JsonPrimitive("commit_staged_patch") in ids)
        assertTrue(JsonPrimitive("publish_release") in ids)
        assertFalse(JsonPrimitive("implementation_coverage_review") in ids)
    }

    @Test fun lifecyclePlansQualifyExplicitInputsAndRetainedProofBeforeAnyExistingWorkspace() {
        val requests = mapOf(
            "Create a private repository" to "create_repository",
            "Fork upstream/project" to "fork_repository",
            "Import repository upstream/project with full history" to "import_repository",
            "Clone upstream/project to the gateway" to "clone_repository"
        )
        for ((request, operation) in requests) {
            val steps = GitHubOperationPlanner.plan(request).map { it.jsonObject }
            val ids = steps.map { it["id"] }
            assertFalse(request, JsonPrimitive("resolve_context") in ids)
            assertTrue(ids.indexOf(JsonPrimitive("repository_identity")) < ids.indexOf(JsonPrimitive(operation)))
            assertTrue(ids.indexOf(JsonPrimitive(operation)) < ids.indexOf(JsonPrimitive("repository_lifecycle_status")))
            val submit = steps.single { it["id"] == JsonPrimitive(operation) }
            assertEquals(JsonPrimitive("github_repository"), submit["tool"])
            assertEquals(JsonPrimitive(operation.removeSuffix("_repository")), submit["action"])
            val status = steps.last()
            assertEquals(JsonPrimitive("status"), status["action"])
            assertTrue(status.toString().contains("expected_repository_id"))
            assertTrue(status.toString().contains("operation_id"))
        }
    }

    @Test fun compoundCreationStopsAtExplicitRepositorySelectionBeforeImplementationAndTests() {
        val steps = GitHubOperationPlanner.plan("Create a private repository and implement a feature").filterIsInstance<JsonObject>()
        val ids = steps.map { it["id"] }
        val boundary = steps.last()
        assertTrue(ids.indexOf(JsonPrimitive("repository_lifecycle_status")) < ids.indexOf(JsonPrimitive("select_verified_repository")))
        assertEquals(JsonPrimitive("CHANGE_REPOSITORY"), boundary["user_action"])
        assertEquals(JsonPrimitive(true), boundary["user_input_required"])
        assertEquals(JsonPrimitive(false), boundary["automatic_dispatch"])
        assertFalse(boundary.containsKey("tool"))
        assertFalse(JsonPrimitive("bind_created_repository") in ids)
        assertFalse(JsonPrimitive("resolve_context") in ids)
        assertFalse(JsonPrimitive("stage_patch") in ids)
        assertTrue(GitHubRepositoryAcceptance.requiresAdditionalEvidence("Create a private repository and implement a feature"))
    }

    @Test fun ordinaryRepositoryWorkKeepsItsExistingPlanAndExplanationDoesNotCreateAnything() {
        assertEquals(JsonPrimitive("resolve_context"), GitHubOperationPlanner.plan("Fix the repository bug").first().jsonObject["id"])
        assertFalse(GitHubOperationPlanner.plan("Explain how to create a repository").any { it.jsonObject["id"] == JsonPrimitive("create_repository") })
    }
}
