package dev.chungjungsoo.gptmobile.data.benchmark

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class GitHubIntelligenceScoreTest {
    private val revision = "a".repeat(64)
    private fun response(partial: Boolean, claimedTotal: Double? = null): JsonObject {
        val rubric = linkedMapOf("task_completion" to 25, "code_correctness" to 20, "repository_understanding" to 15, "error_recovery" to 15, "context_retention" to 10, "tool_efficiency" to 5, "evidence_accuracy" to 5, "response_quality" to 5)
        return buildJsonObject {
            put("schema", "gateway.profile-intelligence-score.v1")
            put("profile_revision", revision)
            put(
                "report",
                buildJsonObject {
                    put("id", "qual_" + "1".repeat(32))
                    put("profile_uid", "selected")
                    put("model", "model")
                    put("base_sha", "b".repeat(40))
                    put(
                        "score",
                        buildJsonObject {
                            put("schema", "gateway.github-intelligence.v1")
                            put("pointsOutOf100", claimedTotal)
                            put(
                                "dimensions",
                                buildJsonObject {
                                    rubric.forEach { (name, weight) ->
                                        put(
                                            name,
                                            buildJsonObject {
                                                put("weight", weight)
                                                val missing = partial && name == "task_completion"
                                                put("observed", if (missing) 0 else 1)
                                                put("planned", 1)
                                                if (missing) put("points", JsonNull) else put("points", weight)
                                            }
                                        )
                                    }
                                }
                            )
                        }
                    )
                }
            )
        }
    }

    @Test fun exactBindingRetainsEightDimensionsAndObservedZero() {
        val complete = requireNotNull(GitHubIntelligenceScore.read(response(false, 100.0), "selected", "model", revision))
        assertEquals(8, complete.dimensions.size)
        assertEquals(100.0, requireNotNull(complete.total), 0.001)
        val partial = requireNotNull(GitHubIntelligenceScore.read(response(true), "selected", "model", revision))
        assertNull(partial.total)
        assertEquals(0, partial.dimensions.first().observed)
        assertNull(partial.dimensions.first().points)
    }

    private fun modernResponse(qualified: Boolean, backed: Boolean): JsonObject {
        val response = response(false, 100.0)
        val report = response.getValue("report") as JsonObject
        val score = report.getValue("score") as JsonObject
        val dimensions = score.getValue("dimensions") as JsonObject
        val counts = mapOf(
            "task_completion" to 8,
            "code_correctness" to 2,
            "repository_understanding" to 2,
            "error_recovery" to 3,
            "context_retention" to 1,
            "tool_efficiency" to 2,
            "evidence_accuracy" to 2,
            "response_quality" to 2
        )
        val updated = JsonObject(
            dimensions.mapValues { (name, item) ->
                val count = counts.getValue(name)
                JsonObject(
                    (item as JsonObject) + mapOf(
                        "planned" to JsonPrimitive(count),
                        "observed" to JsonPrimitive(count),
                        "evidenceBacked" to JsonPrimitive(if (backed) count else 0),
                        "evidenceQuality" to JsonPrimitive(if (backed) "EVIDENCE_BACKED" else "STRUCTURALLY_VALID")
                    )
                )
            }
        )
        val updatedScore = JsonObject(
            score + mapOf(
                "dimensions" to updated,
                "evidencePolicy" to JsonPrimitive("gateway.github-intelligence-evidence.v1"),
                "evidenceQualified" to JsonPrimitive(qualified)
            )
        )
        return JsonObject(response + ("report" to JsonObject(report + ("score" to updatedScore))))
    }

    @Test fun historicalNumericScoreDoesNotClaimEvidenceQualification() {
        val legacy = requireNotNull(GitHubIntelligenceScore.read(response(false, 100.0), "selected", "model", revision))
        assertNull(legacy.evidenceQualified)
        assertNull(legacy.dimensions.first().evidenceBacked)
        val historical = requireNotNull(GitHubIntelligenceScore.read(modernResponse(false, false), "selected", "model", revision))
        assertEquals(false, historical.evidenceQualified)
        assertEquals(0, historical.dimensions.first().evidenceBacked)
        assertEquals(100.0, requireNotNull(historical.total), 0.001)
    }

    @Test fun modernQualifiedScoreRequiresFullEvidenceCoverage() {
        val qualified = requireNotNull(GitHubIntelligenceScore.read(modernResponse(true, true), "selected", "model", revision))
        assertEquals(true, qualified.evidenceQualified)
        assertEquals(8, qualified.dimensions.first().evidenceBacked)
        assertThrows(IllegalArgumentException::class.java) { GitHubIntelligenceScore.read(modernResponse(true, false), "selected", "model", revision) }
        assertThrows(IllegalArgumentException::class.java) { GitHubIntelligenceScore.read(modernResponse(false, true), "selected", "model", revision) }
    }

    @Test fun changedIdentityAndUnsupportedTotalsCannotBeDisplayed() {
        val full = response(false, 100.0)
        assertThrows(IllegalArgumentException::class.java) { GitHubIntelligenceScore.read(full, "other", "model", revision) }
        assertThrows(IllegalArgumentException::class.java) { GitHubIntelligenceScore.read(full, "selected", "other", revision) }
        assertThrows(IllegalArgumentException::class.java) { GitHubIntelligenceScore.read(full, "selected", "model", "changed") }
        assertThrows(IllegalArgumentException::class.java) { GitHubIntelligenceScore.read(response(true, 75.0), "selected", "model", revision) }
    }
}
