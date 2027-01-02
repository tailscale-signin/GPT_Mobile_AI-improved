package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class GitHubTaskTargetTest {
    @Test fun ordinaryTargetUsesAcceptedBranchAndRevision() {
        val target = requireNotNull(GitHubTaskTarget.project(contract(latest = false), null))
        assertEquals(JsonPrimitive("accepted-branch"), target["branch"])
        assertEquals(JsonPrimitive("a".repeat(40)), target["head_sha"])
        assertEquals(JsonPrimitive("ACCEPTED_TASK_CONTRACT"), target["source"])
        assertEquals(JsonPrimitive(false), target["execution_authority"])
        assertNull(target["pull_number"])
        assertNull(target["requested_actions"])
    }

    @Test fun latestTargetNeverFallsBackToTheWorkspaceBranchWhileSelectionIsPending() {
        val target = requireNotNull(GitHubTaskTarget.project(contract(), null))
        assertEquals(JsonPrimitive("AWAITING_PULL_SELECTION"), target["state"])
        assertNull(target["branch"])
        assertNull(target["head_sha"])
        assertNull(target["pull_number"])
    }

    @Test fun selectedTargetRequiresExactAcceptedTaskIdentityAndObservedPrRevision() {
        val target = requireNotNull(GitHubTaskTarget.project(contract(), source()))
        assertEquals(JsonPrimitive("BOUND"), target["state"])
        assertEquals(JsonPrimitive(42), target["pull_number"])
        assertEquals(JsonPrimitive("feature/pr-42"), target["branch"])
        assertEquals(JsonPrimitive("b".repeat(40)), target["head_sha"])
        assertEquals(JsonPrimitive("c".repeat(40)), target["base_sha"])
        assertEquals(JsonPrimitive("VERIFIED_PULL_SELECTION"), target["source"])
        assertFalse(target.toString().contains("head_observation_receipt_id"))
    }

    @Test fun staleOrMalformedSourceCannotSelectAnotherPull() {
        val invalid = listOf(
            "binding" to JsonPrimitive("f".repeat(64)), "repository" to JsonPrimitive("other/repo"),
            "request_digest" to JsonPrimitive("wrong"), "head_sha" to JsonPrimitive("branch"),
            "base_sha" to JsonPrimitive("c".repeat(39)), "pull_number" to JsonPrimitive("42"),
            "pull_number" to JsonPrimitive(0), "head_observation_receipt_id" to JsonPrimitive(""),
            "selector" to JsonPrimitive("CURRENT_WORKSPACE")
        )
        for (replacement in invalid) {
            val target = requireNotNull(GitHubTaskTarget.project(contract(), JsonObject(source() + replacement)))
            assertEquals(replacement.first, JsonPrimitive("AWAITING_PULL_SELECTION"), target["state"])
            assertNull(target["head_sha"])
        }
    }

    @Test fun malformedAcceptedContractDoesNotProduceATarget() {
        assertNull(GitHubTaskTarget.project(null, source()))
        for (replacement in listOf("binding" to "short", "request_digest" to "wrong", "repository" to "not-a-repository", "schema" to "unknown")) {
            assertNull(GitHubTaskTarget.project(JsonObject(contract() + (replacement.first to JsonPrimitive(replacement.second))), source()))
        }
    }

    @Test fun retainedResolvedTargetNeedsTheExactProtectedVerificationBinding() {
        val accepted = contract()
        val target = requireNotNull(GitHubTaskTarget.project(accepted, source()))
        val verification = verification(target)
        assertEquals(target, GitHubTaskTarget.retained(accepted, verification))
        assertNull(GitHubTaskTarget.retained(accepted, JsonObject(verification + ("binding" to JsonPrimitive("other")))))
        assertNull(GitHubTaskTarget.retained(accepted, JsonObject(verification + ("request_digest" to JsonPrimitive("other")))))
        assertNull(GitHubTaskTarget.retained(contract(latest = false), verification))
    }

    @Test fun retainedProjectionRejectsTypeSourceStateOrAuthoritySubstitution() {
        val target = requireNotNull(GitHubTaskTarget.project(contract(), source()))
        val invalid = listOf(
            "pull_number" to JsonPrimitive("42"), "pull_number" to JsonPrimitive(-1),
            "head_sha" to JsonPrimitive("main"), "base_sha" to JsonPrimitive(""),
            "branch" to JsonPrimitive("bad\nbranch"), "repository" to JsonPrimitive("other/repo"),
            "state" to JsonPrimitive("COMPLETE"), "source" to JsonPrimitive("CURRENT_WORKSPACE"),
            "selector" to JsonPrimitive("ARBITRARY_PR"), "execution_authority" to JsonPrimitive(true),
            "request_digest" to JsonPrimitive("wrong"), "raw_request" to JsonPrimitive("private")
        )
        for (replacement in invalid) {
            assertNull(replacement.first, GitHubTaskTarget.retained(contract(), verification(JsonObject(target + replacement))))
        }
    }

    @Test fun retainedPendingAndOrdinaryProjectionsMustBeCanonical() {
        for (latest in listOf(false, true)) {
            val accepted = contract(latest)
            val target = requireNotNull(GitHubTaskTarget.project(accepted, null))
            assertNotNull(GitHubTaskTarget.retained(accepted, verification(target)))
            assertNull(GitHubTaskTarget.retained(accepted, verification(JsonObject(target + ("branch" to JsonPrimitive("mutable-workspace"))))))
        }
    }

    private fun contract(latest: Boolean = true): JsonObject {
        val request = if (latest) "Review the latest PR" else "Inspect the current branch"
        return buildJsonObject {
            put("schema", "github.task-contract.v1")
            put("binding", "d".repeat(64))
            put("repository", "owner/repo")
            put("requested_actions", request)
            put("request_digest", GitHubEvidenceBook.digest(request))
            put("accepted_branch", "accepted-branch")
            put("accepted_head_sha", "a".repeat(40))
        }
    }

    private fun source(): JsonObject = buildJsonObject {
        put("schema", "github.task-source-binding.v1")
        put("binding", "d".repeat(64))
        put("repository", "owner/repo")
        put("request_digest", GitHubEvidenceBook.digest("Review the latest PR"))
        put("selector", "LATEST_OPEN_PR")
        put("pull_number", 42)
        put("head_sha", "b".repeat(40))
        put("base_sha", "c".repeat(40))
        put("branch", "feature/pr-42")
        put("head_observation_receipt_id", "observed-head")
    }

    private fun verification(target: JsonObject): JsonObject = buildJsonObject {
        put("binding", target.getValue("binding"))
        put("request_digest", target.getValue("request_digest"))
        put("task_target", target)
    }
}
