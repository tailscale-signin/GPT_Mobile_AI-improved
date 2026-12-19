package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.RequestedFinalOutput
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GitHubFinalOutputTest {
    private val head = "a".repeat(40)
    private val accepted = buildJsonObject {
        put("binding", "task-accepted")
        put("repository", "fixture/repo")
        put("request_digest", "request-digest")
        put("current_head_sha", head)
        put("final_output_contract", RequestedFinalOutput.fromRequest("Return only the value of confirmation_code from the verified receipt.").json())
    }
    private val complete = buildJsonObject {
        put("completion_verified", true)
        put(
            "acceptance_ledger",
            buildJsonObject {
                put("completion_verified", true)
                put(
                    "requirements",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("id", "criterion-1")
                                put("state", "PASS")
                            }
                        )
                    )
                )
            }
        )
    }
    private fun receipt(id: String, value: String = "VALUE-7") = buildJsonObject {
        put("receipt_id", id)
        put("binding", "task-accepted")
        put("repository", "fixture/repo")
        put("source_head_sha", head)
        put("epoch", 2)
        put("success", true)
        put("trusted", true)
        put("verification_eligible", true)
        put("result", buildJsonObject { put("confirmation_code", value) })
    }
    private fun project(receipts: Map<String, JsonObject>, report: JsonObject = complete) =
        GitHubFinalOutput.project(accepted, report, receipts, 2, "confirmation_code", "Verified workflow report")

    @Test fun exactDeliveryComesFromAuthorizedPublicEvidenceWithoutAnExpectedAnswer() {
        val result = project(mapOf("r1" to receipt("r1")))
        assertEquals("VALUE-7", result.text)
        assertNull(result.failure)
        assertEquals(JsonPrimitive("confirmation_code"), result.diagnostic?.get("field"))
        assertEquals(JsonPrimitive("APPLICATION_RECEIPT_PROJECTION"), result.diagnostic?.get("owner"))
        assertEquals(JsonPrimitive(2), result.diagnostic?.get("verification_epoch"))
    }

    @Test fun absentConflictingStaleAndWrongTaskSourcesRemainUnresolved() {
        assertEquals("FINAL_OUTPUT_PUBLIC_VALUE_MISSING", project(emptyMap()).failure)
        assertEquals("FINAL_OUTPUT_PUBLIC_VALUE_CONFLICT", project(mapOf("r1" to receipt("r1"), "r2" to receipt("r2", "OTHER"))).failure)
        for ((key, value) in mapOf("binding" to JsonPrimitive("other-task"), "repository" to JsonPrimitive("other/repo"), "source_head_sha" to JsonPrimitive("b".repeat(40)), "epoch" to JsonPrimitive(1), "trusted" to JsonPrimitive(false), "verification_eligible" to JsonPrimitive(false), "success" to JsonPrimitive(false))) {
            assertEquals(key, "FINAL_OUTPUT_PUBLIC_VALUE_MISSING", project(mapOf("r1" to JsonObject(receipt("r1") + (key to value)))).failure)
        }
        assertEquals("FINAL_OUTPUT_TASK_UNVERIFIED", project(mapOf("r1" to receipt("r1")), buildJsonObject { put("completion_verified", false) }).failure)
        for (malformed in listOf(JsonNull, JsonPrimitive("broken"), JsonObject(emptyMap()), buildJsonObject { put("schema", "unknown") })) {
            val corrupted = JsonObject(accepted + ("final_output_contract" to malformed))
            assertEquals("FINAL_OUTPUT_CONTRACT_UNRESOLVED", GitHubFinalOutput.project(corrupted, complete, emptyMap(), 2, "draft", "verified report").failure)
        }
        assertNull(GitHubFinalOutput.project(JsonObject(accepted - "final_output_contract"), complete, emptyMap(), 2, "draft", "verified report").diagnostic)
    }

    @Test fun exactJsonIsProjectedFromVerifiedReportAndConstrainedProseCannotAcquireAnExplanation() {
        val jsonContract = JsonObject(accepted + ("final_output_contract" to RequestedFinalOutput("JSON_OBJECT").json()))
        val result = GitHubFinalOutput.project(jsonContract, complete, emptyMap(), 2, null, "Verified workflow report")
        assertEquals(complete.toString(), result.text)
        assertNull(result.failure)
        val prose = JsonObject(accepted + ("final_output_contract" to RequestedFinalOutput("CONSTRAINED_PROSE", minimumWords = 180, maximumWords = 220).json()))
        assertEquals("FINAL_OUTPUT_DRAFT_FACTS_UNVERIFIED", GitHubFinalOutput.project(prose, complete, emptyMap(), 2, "word ".repeat(200), "short verified report").failure)
    }

    @Test fun validShapedDraftsDeliverOnlyCurrentVerifiedFacts() {
        val jsonContract = JsonObject(accepted + ("final_output_contract" to RequestedFinalOutput.fromRequest("Return only JSON matching this schema: {\"type\":\"object\",\"properties\":{\"confirmation_code\":{\"type\":\"string\"}},\"required\":[\"confirmation_code\"],\"additionalProperties\":false}").json()))
        val current = mapOf("r1" to receipt("r1"))
        val draft = "{\"confirmation_code\":\"VALUE-7\"}"
        assertEquals(draft, GitHubFinalOutput.project(jsonContract, complete, current, 2, draft, "Verified report").text)
        assertEquals("FINAL_OUTPUT_DRAFT_FACTS_UNVERIFIED", GitHubFinalOutput.project(jsonContract, complete, current, 2, draft.replace("VALUE-7", "STALE"), "Verified report").failure)
        val stale = mapOf("r1" to JsonObject(receipt("r1") + ("epoch" to JsonPrimitive(1))))
        assertEquals("FINAL_OUTPUT_DRAFT_FACTS_UNVERIFIED", GitHubFinalOutput.project(jsonContract, complete, stale, 2, draft, "Verified report").failure)
        val tableContract = JsonObject(accepted + ("final_output_contract" to RequestedFinalOutput("MARKDOWN_TABLE").json()))
        val table = "| Field | Value |\n| --- | --- |\n| confirmation_code | VALUE-7 |"
        assertEquals(table, GitHubFinalOutput.project(tableContract, complete, current, 2, table, "Verified report").text)
        assertEquals("FINAL_OUTPUT_DRAFT_FACTS_UNVERIFIED", GitHubFinalOutput.project(tableContract, complete, current, 2, table.replace("VALUE-7", "UNVERIFIED"), "Verified report").failure)
        val proseContract = JsonObject(accepted + ("final_output_contract" to RequestedFinalOutput("CONSTRAINED_PROSE", minimumWords = 5, maximumWords = 10).json()))
        val prose = "The verified receipt contains the confirmation code."
        assertEquals(prose, GitHubFinalOutput.project(proseContract, complete, current, 2, prose, prose).text)
        assertEquals("FINAL_OUTPUT_DRAFT_FACTS_UNVERIFIED", GitHubFinalOutput.project(proseContract, complete, current, 2, "The remote repository was merged and published.", prose).failure)
        val contradictory = JsonObject(
            complete + (
                "acceptance_ledger" to buildJsonObject {
                    put("completion_verified", true)
                    put(
                        "requirements",
                        JsonArray(
                            listOf(
                                buildJsonObject {
                                    put("id", "criterion-1")
                                    put("state", "PENDING")
                                }
                            )
                        )
                    )
                }
                )
        )
        assertEquals("FINAL_OUTPUT_TASK_UNVERIFIED", GitHubFinalOutput.project(jsonContract, contradictory, current, 2, draft, "Verified report").failure)
    }
}
