package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubExecutionIntelligenceEvidenceTest {
    private fun row(id: String, tool: String, action: String, facts: String, excerpts: String = "{}") = buildJsonObject {
        put("receipt_id", id)
        put("tool", tool)
        put("arguments", buildJsonObject { put("action", action) })
        put("trusted", true)
        put("success", true)
        put("execution", buildJsonObject { put("retention_metadata", "x".repeat(8644)) })
        put("facts", Json.parseToJsonElement(facts))
        put("excerpts", Json.parseToJsonElement(excerpts))
    }

    @Test fun fiveReceiptDiagnosisReservesFailedStepLogAndSourceWithoutExecutionMetadata() {
        val catalog = JsonArray(
            listOf(
                row("run", "github_ci", "run", """{"/id":17,"/head_sha":"${"a".repeat(40)}","/run_attempt":1,"/conclusion":"failure"}"""),
                row("jobs", "github_ci", "jobs", """{"/jobs/0/id":29,"/jobs/0/name":"Audit locked dependencies","/jobs/0/conclusion":"failure","/jobs/0/steps/0/name":"Run audit script","/jobs/0/steps/0/conclusion":"failure"}"""),
                row("log", "github_ci", "logs", """{"/run_id":17,"/job_id":29,"/run_attempt":1,"/log_complete":true}""", """{"/excerpts/0/text#L1":{"value":"Dependency audit failed","resource":"CI log","start_line":1,"end_line":1}}"""),
                row("source", "github_read", "read", """{"/items/0/path":"scripts/audit.py"}""", """{"/items/0/content#L1":{"value":"raise RuntimeError(problem)","resource":"scripts/audit.py","start_line":1,"end_line":1}}"""),
                row("noise", "github_ci", "workflows", """{"/total_count":57}""")
            )
        )
        val requirements = listOf("Inspect the current workflow attempt, failed jobs and relevant log ranges", "Separate infrastructure and code hypotheses", "Suggest specific repairs")
        val reserved = GitHubVerificationCatalog.reserve(catalog, requirements)
        val ids = reserved.entries.map { it["receipt_id"] }.toSet()
        assertTrue(ids.containsAll(listOf("run", "jobs", "log", "source").map(::JsonPrimitive)))
        assertEquals(requirements.size, reserved.coverage.size)
        assertFalse(JsonArray(reserved.entries).toString().contains("retention_metadata"))
        assertTrue(JsonArray(reserved.entries).toString().contains("Run audit script"))
        assertTrue(JsonArray(reserved.entries).toString().contains("Dependency audit failed"))
        assertTrue(JsonArray(reserved.entries).toString().encodeToByteArray().size < 6000)
        val missing = GitHubVerificationCatalog.reserve(JsonArray(catalog.filter { it.jsonObject["receipt_id"] != JsonPrimitive("log") }), requirements)
        assertTrue(missing.coverage.toString().contains("UNAVAILABLE_IN_RETAINED_EVIDENCE"))
    }

    @Test fun aSavedLogCannotBorrowSourceCodeCoverageFromItsExcerptResource() {
        val sourceHash = "c".repeat(64)
        val original = buildJsonObject {
            put("tool", "github_ci__selected")
            put("trusted", true)
            put("success", true)
            put("binding", "task")
            put("repository", "o/r")
            put("source_result_sha256", sourceHash)
            put("arguments", buildJsonObject { put("action", "logs") })
        }
        val saved = buildJsonObject {
            put("tool", "github_ci__selected")
            put("trusted", true)
            put("success", true)
            put("binding", "task")
            put("repository", "o/r")
            put("source_observation_receipt_id", "native")
            put("arguments", buildJsonObject { put("view_cursor", "view:0:1536") })
            put("execution", buildJsonObject { put("saved_view_source_sha256", sourceHash) })
            put(
                "excerpts",
                buildJsonObject {
                    put(
                        "/text#L1-L1",
                        buildJsonObject {
                            put("resource", "src/Repair.kt")
                            put("value", "A file name mentioned in a log is not source inspection")
                        }
                    )
                }
            )
        }
        assertEquals(GitHubVerificationCatalog.Kind.CI_LOG, GitHubVerificationCatalog.receiptKind(saved, mapOf("native" to original)))
        assertEquals(GitHubVerificationCatalog.Kind.OBSERVATION, GitHubVerificationCatalog.receiptKind(saved, emptyMap()))
        assertEquals(GitHubVerificationCatalog.Kind.OBSERVATION, GitHubVerificationCatalog.receiptKind(saved, mapOf("native" to JsonObject(original + ("repository" to JsonPrimitive("another/repo"))))))
        val projected = JsonObject(saved + mapOf("receipt_id" to JsonPrimitive("saved"), "evidence_kind" to JsonPrimitive("CI_LOG"), "facts" to JsonObject(emptyMap())))
        val reservation = GitHubVerificationCatalog.reserve(JsonArray(listOf(projected)), listOf("Review source correctness"))
        assertTrue(reservation.entries.isEmpty())
        assertTrue(reservation.coverage.toString().contains("UNAVAILABLE_IN_RETAINED_EVIDENCE"))
    }

    @Test fun semanticSelectionRetainsEveryShortRepairAndNeverAnOrphanHeading() {
        val repairs = (1..6).map { "$it. Repair the exact source path for finding $it, then validate the same revision." }
        val draft = "## Observations\n\n" + "Workflow status remains failed.\n\n".repeat(40) + "## Suggested repairs\n\n" + repairs.joinToString("\n") + "\n\n## Limits\n\nThe actual failure cause remains unverified."
        val selected = GitHubCandidateBlocks.select(draft, listOf("Suggest specific repairs and report limitations"))
        repairs.forEach { assertTrue(it, selected.contains(it)) }
        assertTrue(selected.contains("actual failure cause remains unverified"))
        for (limit in 1..150) {
            val fitted = GitHubCandidateBlocks.select(draft, listOf("Suggested repairs"), limit)
            assertTrue(fitted.length <= limit)
            if (fitted.contains("## Suggested repairs")) assertTrue(repairs.any(fitted::contains))
        }
    }

    private fun overflow(pointer: String = "/value"): Pair<JsonObject, GitHubClaimBatches.Request> {
        val claims = (0..8).map { index ->
            buildJsonObject {
                put("kind", "fact")
                put("receipt_id", "r$index")
                put("pointer", if (index == 8) pointer else "/value")
                put("value", index)
            }
        }
        val answer = buildJsonObject {
            put("claims", JsonArray(claims))
            put(
                "requirement_claims",
                buildJsonObject {
                    put("all", JsonArray((0..8).map(::JsonPrimitive)))
                    put("last", JsonArray(listOf(JsonPrimitive(8))))
                }
            )
            put("acceptance", buildJsonObject { put("all", buildJsonObject { put("test_receipts", JsonArray(listOf(JsonPrimitive("r8")))) }) })
        }
        val request = GitHubClaimBatches.Request(
            buildJsonObject {
                put("claim_limit", 8)
                put(
                    "catalog",
                    JsonArray(
                        (0..8).map { index ->
                            buildJsonObject {
                                put("receipt_id", "r$index")
                                put("facts", buildJsonObject { put("/value", index) })
                            }
                        }
                    )
                )
            }.toString(),
            setOf("all", "last")
        )
        return answer to request
    }

    @Test fun nineValidClaimsSplitLocallyWithoutLosingMappingsOrAcceptingInvalidPointers() {
        val (answer, request) = overflow()
        val validated = GitHubClaimBatches.validate(answer, request)
        assertEquals(9, (validated.getValue("claims") as JsonArray).size)
        assertEquals(JsonPrimitive(2), validated["local_split_batches"])
        assertEquals((0..8).toList(), (validated.getValue("requirement_claims").jsonObject.getValue("all") as JsonArray).map { it.jsonPrimitive.intOrNull })
        assertEquals(JsonArray(listOf(JsonPrimitive(8))), validated.getValue("requirement_claims").jsonObject["last"])
        val (bad, same) = overflow("/invented")
        assertTrue(runCatching { GitHubClaimBatches.validate(bad, same) }.isFailure)
        assertEquals(validated.getValue("claims"), GitHubClaimBatches.validate(validated, request).getValue("claims"))
    }

    @Test fun providerSchemaUsesTheExactRequestLimitAndSupportsAnExplicitCapabilityFallback() {
        val strict = Json.parseToJsonElement(GitHubClaimBatches.responseSchemaForRequest("""{"claim_limit":4}""")).jsonObject
        val claims = strict.getValue("json_schema").jsonObject.getValue("schema").jsonObject.getValue("properties").jsonObject.getValue("claims").jsonObject
        assertEquals(JsonPrimitive(1), claims["minItems"])
        assertEquals(JsonPrimitive(4), claims["maxItems"])
        // This is the production request factory used by ChatRepositoryImpl.openVerifier.
        val unknownProvider = GitHubClaimBatches.providerRequest("""{"claim_limit":4}""")
        assertEquals("""{"claim_limit":4}""", unknownProvider.payload)
        assertFalse(unknownProvider.responseSchemaJson.contains("maxItems"))
        assertFalse(unknownProvider.responseSchemaJson.contains("minItems"))
        assertEquals(strict, Json.parseToJsonElement(GitHubClaimBatches.providerRequest(unknownProvider.payload, arrayCardinalitySupported = true).responseSchemaJson))
        assertTrue(runCatching { GitHubClaimBatches.responseSchemaForRequest("""{"claim_limit":999}""") }.isFailure)
    }
}
