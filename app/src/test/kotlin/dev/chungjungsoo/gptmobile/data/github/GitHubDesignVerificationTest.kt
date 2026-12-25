package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubDesignVerificationTest {
    private val feature = GitHubDesignFeature("chart", "Chart", acceptance = listOf("Shows CPU history", "Updates on refresh"))
    private val design = GitHubDesign("dashboard", "Dashboard", features = listOf(feature))
    private val criteria = GitHubDesignVerification.criteria(design, feature)
    private val request = "Implement the selected GitHub design features\n" +
        criteria.joinToString("\n") { "- $it" } + "\nDesign tracking: 42:" + "a".repeat(64) + ":dashboard"

    private fun report(
        run: String = "run",
        delivered: Boolean = true,
        retained: Boolean = true,
        unresolved: Int = 0,
        receipt: Boolean = true,
        state: String = "PASS"
    ) = buildJsonObject {
        put("response_delivered", delivered)
        put("evidence_retention_complete", retained)
        put("verdict_evidence_provenance", buildJsonObject { put("run_id", run) })
        put("execution_ledger", buildJsonObject { put("unresolved_remote_outcomes", unresolved) })
        put(
            "acceptance_ledger",
            buildJsonObject {
                put(
                    "requirements",
                    JsonArray(
                        criteria.map { criterion ->
                            buildJsonObject {
                                put("criterion", criterion)
                                put("required", true)
                                put("state", state)
                                put("receipt_ids", JsonArray(if (receipt) listOf(JsonPrimitive("observed")) else emptyList()))
                                put(
                                    "criterion_contract",
                                    buildJsonObject {
                                        put("text", criterion)
                                        put("evidence_producer", "REVISION_AND_TESTS")
                                    }
                                )
                                put(
                                    "proof_obligations",
                                    JsonArray(
                                        listOf("CHANGE", "VALIDATION").map { phase ->
                                            buildJsonObject {
                                                put("phase", phase)
                                                put("acceptance_state", state)
                                                put("receipt_ids", JsonArray(if (receipt) listOf(JsonPrimitive("observed")) else emptyList()))
                                            }
                                        }
                                    )
                                )
                            }
                        }
                    )
                )
            }
        )
    }

    @Test fun onlyExactApprovedCriteriaWithOwnedEvidenceCount() {
        val hashes = GitHubDesignVerification.project(report(), "run", request).toSet()
        assertEquals(2, hashes.size)
        assertEquals(setOf("chart"), GitHubDesignVerification.verifiedFeatures(design, hashes))
        assertTrue(GitHubDesignVerification.verifiedFeatures(design.copy(revision = 2), hashes).isEmpty())
        assertTrue(GitHubDesignVerification.verifiedFeatures(design, hashes.take(1).toSet()).isEmpty())
        assertTrue(GitHubDesignVerification.project(report(), "different", request).isEmpty())
        assertTrue(GitHubDesignVerification.project(report(), "run", request.replace("Shows CPU history", "Different")).size == 1)
    }

    @Test fun criterionRemainsWholeAndRequiresChangeAndValidation() {
        val criterion = GitHubDesignVerification.criteria(design, feature.copy(acceptance = listOf("Show history and update charts"))).single()
        assertEquals(listOf(criterion), GitHubAcceptanceContract.split(criterion))
        val accepted = "Implement the selected GitHub design features\n- $criterion\nDesign tracking: 42:" + "a".repeat(64) + ":dashboard"
        assertTrue(criterion in GitHubRequestCompletion.requirements(accepted))
        val contract = GitHubAcceptanceContract.criteria(criterion, listOf(criterion)).single()
        assertEquals(GitHubAcceptanceContract.Producer.REVISION_AND_TESTS, contract.producer)
        assertEquals(listOf("CHANGE", "VALIDATION"), contract.proofObligations.map { it.phase })
    }

    @Test fun missingOrUnsettledEvidenceNeverCounts() {
        listOf(
            report(delivered = false),
            report(retained = false),
            report(unresolved = 1),
            report(receipt = false),
            report(state = "NOT_TESTED"),
            report(run = "other")
        ).forEach { assertTrue(GitHubDesignVerification.project(it, "run", request).isEmpty()) }
        assertTrue(GitHubDesignVerification.project(report(), "run", null).isEmpty())
        assertTrue(GitHubDesignVerification.read(null, "run", 1, 42, 9, "answer").isEmpty())
    }
}
