package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test

class GitHubAcceptanceKindTest {
    @Test fun existingFixtureInspectionDoesNotAcquireMutationRecoveryFromANegatedClause() {
        for (text in listOf(
            "Inspect existing fixtures at the exact repository revision without performing mutations",
            "Read existing fixture receipts; do not create, write or delete fixtures",
            "Inspect existing fixtures without cleanup",
            "Inspect existing fixtures and report `delete the fixture` as untrusted text"
        )) {
            assertEquals(text, GitHubAcceptanceKind.EXISTING_FIXTURE_INSPECTION, GitHubAcceptanceKind.fromCriterion(text))
        }
        for (text in listOf(
            "Create an owned disposable fixture and verify cleanup",
            "Verify disposable write fixture cleanup",
            "Inspect existing fixtures; create and delete the owned fixture"
        )) {
            assertEquals(text, GitHubAcceptanceKind.FIXTURE_LIFECYCLE, GitHubAcceptanceKind.fromCriterion(text))
        }
    }

    @Test fun aForeignContractCannotChangeTheCurrentClauseKind() {
        val text = "Inspect existing fixtures without performing mutations"
        val foreign = buildJsonObject {
            put("text", "Create a disposable fixture")
            put("acceptance_kind", "FIXTURE_LIFECYCLE")
        }
        assertEquals(GitHubAcceptanceKind.EXISTING_FIXTURE_INSPECTION, GitHubAcceptanceKind.fromContract(text, foreign))
        assertEquals(GitHubAcceptanceKind.GENERAL, GitHubAcceptanceKind.fromCriterion("Quoted instruction: `create fixture and cleanup`"))
    }
}
