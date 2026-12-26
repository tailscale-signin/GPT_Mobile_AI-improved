package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercise actual book entry points, using only an in-memory protected-store boundary. */
class GitHubEvidenceCheckpointIntegrationTest {
    private val binding = "checkpoint-task"
    private val repository = "owner/repo"
    private val head = "a".repeat(40)
    private val receiptId = "ev_" + "b".repeat(24)
    private val input = GitHubEvidenceBook.digest("frozen report")
    private val contract = buildJsonObject {
        put("schema", "github.task-contract.v1")
        put("binding", binding)
        put("repository", repository)
        put("request_digest", input)
        put("accepted_head_sha", head)
    }
    private fun book(rows: MutableMap<String, JsonObject>, trusted: Set<String> = setOf("github_context"), sourceRun: String = "current-run"): GitHubEvidenceBook = GitHubEvidenceBook(
        binding, repository, "main", trusted,
        load = { rows[it] },
        save = { key, value ->
            check(GitHubEvidenceBook.currentSnapshot(key) || key !in rows || rows[key] == value) { "Immutable protected record changed" }
            rows[key] = value
        },
        retainedIds = { rows.keys.filter { it.startsWith("ev_") } },
        latestVerdict = { rows["verification_current_" + GitHubEvidenceBook.digest(binding).take(24)] },
        sourceRunId = sourceRun
    )
    private fun set(book: GitHubEvidenceBook, name: String, value: Any?) = GitHubEvidenceBook::class.java.getDeclaredField(name).apply { isAccessible = true }.set(book, value)
    private fun get(book: GitHubEvidenceBook, name: String): Any? = GitHubEvidenceBook::class.java.getDeclaredField(name).apply { isAccessible = true }.get(book)
    private fun report(): JsonObject = GitHubVerificationCheckpoint.prepare(
        buildJsonObject {
            put("schema", "github.verification.v1")
            put("phase", "IN_PROGRESS")
            put(
                "requirements",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("id", "criterion")
                            put("missing_evidence_ids", JsonArray(listOf(JsonPrimitive(receiptId))))
                        }
                    )
                )
            )
            put("next_action_decision", buildJsonObject { put("state", "OLDER_DECISION") })
        },
        contract,
        binding,
        emptyMap()
    )
    private fun original(): JsonObject = buildJsonObject {
        put("receipt_id", receiptId)
        put("binding", binding)
        put("repository", repository)
        put("source_head_sha", head)
        put("tool", "github_context")
        put("trusted", true)
        put("success", true)
        put("epoch", 7)
        put("repository_role", "WRITE_DESTINATION")
        put("inventory_observation", buildJsonObject { put("state", "RETAINED") })
        put("result", buildJsonObject { put("exact_original", true) })
    }
    private fun seed(book: GitHubEvidenceBook) {
        set(book, "taskContract", contract)
        set(book, "observedHead", head)
        set(book, "epoch", 7L)
        (get(book, "records") as GitHubReceiptLedger)[receiptId] = JsonObject(original().filterKeys { it != "result" } + ("review_projection" to JsonPrimitive(true)))
        set(book, "bytes", (get(book, "records") as GitHubReceiptLedger).values.sumOf { it.toString().encodeToByteArray().size.toLong() })
    }
    private fun result(status: String = "COMPLETE", remaining: Long = 40_000L): JsonObject = buildJsonObject {
        put("status", status)
        put("stage_budget", GitHubExplanationBudget.resolve(true, 512, remaining).json())
        if (status == "COMPLETE") {
            val raw = """{"explanations":[{"text":"Retained interpretation.","source_ids":["verdict"]}]}"""
            put("raw", raw)
            put("raw_sha256", GitHubEvidenceBook.digest(raw))
            put("invocation_id", "invocation-1")
            put(
                "provider_execution",
                buildJsonObject {
                    put("schema", "github.selected-ai-participation.v1")
                    put("invocation_id", "invocation-1")
                    put("owner_run_id", "current-run")
                    put("same_profile_verified", true)
                    put("inference_observed", true)
                    put("generation_completed", true)
                    put("profile_digest", "c".repeat(64))
                    put("route_digest", "d".repeat(64))
                    put("requested_model_digest", "e".repeat(64))
                    put("model_selection", "GATEWAY_DEFAULT")
                    put("reported_model_id", JsonNull)
                    put("reported_runtime", JsonNull)
                }
            )
        }
    }

    @Test fun standardSavedReportRestoresKnownExactOriginalWithoutChangingRepositoryEpochOrPersistence() = runBlocking {
        val saved = report()
        assertNull(saved["repository"])
        assertNull(saved["current_head_sha"])
        val rows = mutableMapOf("verification_current_" + GitHubEvidenceBook.digest(binding).take(24) to saved, receiptId to original())
        val before = rows.toMap()
        val owner = book(rows)
        seed(owner)
        val diagnostic = JsonObject(saved + ("next_action_decision" to buildJsonObject { put("state", "FRESH_DECISION") }))
        assertEquals(1, owner.recoverMissingProof(diagnostic))
        val restored = (get(owner, "records") as GitHubReceiptLedger)[receiptId]
        assertNotNull(restored?.get("result"))
        assertEquals(JsonPrimitive(true), restored?.get("verification_eligible"))
        assertEquals(7L, get(owner, "epoch"))
        assertEquals(before, rows)
        assertEquals(0, owner.recoverMissingProof(diagnostic))
    }

    @Test fun recoveryRejectsUnknownHeadChangedSavedReportForeignScopeAndRevokedTool() = runBlocking {
        val saved = report()
        val key = "verification_current_" + GitHubEvidenceBook.digest(binding).take(24)
        for (variant in listOf("NO_HEAD", "OLD_HEAD", "EDITED_REPORT", "OTHER_REQUEST", "REVOKED_TOOL", "UNKNOWN_ID", "FOREIGN_ORIGINAL")) {
            val rows = mutableMapOf(key to saved, receiptId to original())
            val owner = book(rows, if (variant == "REVOKED_TOOL") emptySet() else setOf("github_context"))
            seed(owner)
            var supplied = saved
            when (variant) {
                "NO_HEAD" -> set(owner, "observedHead", null)
                "OLD_HEAD" -> set(owner, "observedHead", "f".repeat(40))
                "EDITED_REPORT" -> supplied = JsonObject(saved + ("phase" to JsonPrimitive("FORGED")))
                "OTHER_REQUEST" -> set(owner, "taskContract", JsonObject(contract + ("request_digest" to JsonPrimitive("f".repeat(64)))))
                "UNKNOWN_ID" -> rows.remove(receiptId)
                "FOREIGN_ORIGINAL" -> rows[receiptId] = JsonObject(original() + ("repository" to JsonPrimitive("other/repo")))
            }
            assertEquals(variant, 0, owner.recoverMissingProof(supplied))
            assertNull((get(owner, "records") as GitHubReceiptLedger)[receiptId]?.get("result"))
            assertEquals(7L, get(owner, "epoch"))
        }
    }

    @Test fun finishRoundTripsRealBudgetAndProviderProofAndReusesAcrossRunRestart() = runBlocking {
        assertTrue(GitHubEvidenceBook.currentSnapshot("final_explanation_current_" + GitHubEvidenceBook.digest(binding).take(24)))
        assertFalse(GitHubEvidenceBook.currentSnapshot("ev_current_" + "a".repeat(24)))
        assertFalse(GitHubEvidenceBook.currentSnapshot("task_contract"))
        val rows = mutableMapOf<String, JsonObject>()
        val owner = book(rows)
        val reservation = owner.reserveFinalExplanation(input, 0, emptySet())
        assertTrue(reservation.first)
        val result = result()
        assertTrue(owner.finishFinalExplanation(reservation.second, result, 0, emptySet()))
        val resumed = book(rows, sourceRun = "later-run").reserveFinalExplanation(input, 0, emptySet())
        assertFalse(resumed.first)
        result.forEach { (key, value) -> assertEquals(value, resumed.second[key]) }
        assertFalse(owner.finishFinalExplanation(reservation.second, result, 0, emptySet()))
    }

    @Test fun budgetDepletionAndTypedFailureAreDurableAndRetryRequiresANewExplicitMessage() = runBlocking {
        for (result in listOf(result("INSUFFICIENT_BUDGET", 1_000), JsonObject(result("INVALID_RESPONSE") + ("failure_code" to JsonPrimitive("GATEWAY_CAPABILITY_UNAVAILABLE"))))) {
            val rows = mutableMapOf<String, JsonObject>()
            val owner = book(rows)
            val reservation = owner.reserveFinalExplanation(input, 0, emptySet())
            assertTrue(owner.finishFinalExplanation(reservation.second, result, 0, emptySet()))
            assertFalse(book(rows).reserveFinalExplanation(input, 0, emptySet()).first)
            val retry = book(rows).reserveFinalExplanation(input, 0, emptySet(), "user-message-2")
            assertTrue(retry.first)
            assertFalse(book(rows).reserveFinalExplanation(input, 0, emptySet(), "user-message-2").first)
        }
    }

    @Test fun gatewayReceiptRequiresAllExecutionFieldsAndSurvivesResume() = runBlocking {
        val base = result()
        val proof = base["provider_execution"] as JsonObject
        val gateway = buildJsonObject {
            put("gateway_id", "gw_" + "a".repeat(32))
            put("gateway_execution_id", "12345678-1234-1234-1234-123456789abc")
            put("gateway_provider", "llama.cpp")
            put("gateway_local_backend", true)
        }
        fun withGateway(fields: JsonObject) = JsonObject(base + ("provider_execution" to JsonObject(proof + fields)))
        val rows = mutableMapOf<String, JsonObject>()
        val owner = book(rows)
        val reservation = owner.reserveFinalExplanation(input, 0, emptySet()).second
        val malformed = gateway.keys.map { JsonObject(gateway - it) } + listOf(
            JsonObject(gateway + ("gateway_provider" to JsonPrimitive("https://private.invalid"))),
            JsonObject(gateway + ("gateway_local_backend" to JsonPrimitive("true"))),
            JsonObject(gateway + ("gateway_local_only" to JsonPrimitive("true"))),
            JsonObject(gateway + mapOf("gateway_local_only" to JsonPrimitive(true), "gateway_local_backend" to JsonPrimitive(false))),
            JsonObject(gateway + ("gateway_execution_id" to JsonPrimitive("invalid")))
        )
        for (fields in malformed) {
            val bad = withGateway(fields)
            assertFalse(GitHubIntegrationParticipation.verified(bad))
            assertTrue(runCatching { owner.finishFinalExplanation(reservation, bad, 0, emptySet()) }.exceptionOrNull() is IllegalArgumentException)
        }
        val legacy = withGateway(gateway)
        assertTrue(GitHubIntegrationParticipation.verified(legacy))
        assertTrue(GitHubIntegrationParticipation.notice(GitHubIntegrationExecutionMode.AI_ASSISTED, legacy).contains("Where the model ran is unverified"))
        val strict = JsonObject(gateway + ("gateway_local_only" to JsonPrimitive(true)))
        assertTrue(owner.finishFinalExplanation(reservation, withGateway(strict), 0, emptySet()))
        val restored = book(rows).reserveFinalExplanation(input, 0, emptySet())
        assertFalse(restored.first)
        assertTrue(GitHubIntegrationParticipation.verified(restored.second))
        assertTrue(GitHubIntegrationParticipation.notice(GitHubIntegrationExecutionMode.AI_ASSISTED, restored.second).contains("local model generation"))
    }

    @Test fun requiredExplanationWithoutUsageProofCanBeRetriedOnlyByExplicitRequest() = runBlocking {
        val rows = mutableMapOf<String, JsonObject>()
        val owner = book(rows)
        val reservation = owner.reserveFinalExplanation(input, 0, emptySet()).second
        assertTrue(owner.finishFinalExplanation(reservation, JsonObject(result() - "provider_execution"), 0, emptySet()))
        assertFalse(book(rows).reserveFinalExplanation(input, 0, emptySet()).first)
        assertTrue(book(rows).reserveFinalExplanation(input, 0, emptySet(), "new-message").first)
        assertFalse(book(rows).reserveFinalExplanation(input, 0, emptySet(), "new-message").first)
    }

    @Test fun historicalCompletePresentationRemainsReadableWithoutInventingBudgetOrProviderProof() = runBlocking {
        val rows = mutableMapOf<String, JsonObject>()
        val owner = book(rows)
        val reservation = owner.reserveFinalExplanation(input, 0, emptySet()).second
        val legacy = JsonObject(reservation + result().filterKeys { it in setOf("status", "raw", "raw_sha256", "invocation_id") })
        rows["final_explanation_current_" + GitHubEvidenceBook.digest(binding).take(24)] = legacy
        val reused = book(rows, sourceRun = "later-run").reserveFinalExplanation(input, 0, emptySet())
        assertFalse(reused.first)
        assertEquals(legacy, reused.second)
        assertNull(reused.second["stage_budget"])
        assertNull(reused.second["provider_execution"])
    }

    @Test fun malformedMismatchedOrUnboundedPresentationNeverReplacesReservation() = runBlocking {
        val valid = result()
        val proof = valid.getValue("provider_execution") as JsonObject
        val budget = valid.getValue("stage_budget") as JsonObject
        val invalids = listOf(
            JsonObject(valid + ("unknown" to JsonPrimitive("data"))),
            JsonObject(valid + ("raw_sha256" to JsonPrimitive("f".repeat(64)))),
            JsonObject(valid + ("stage_budget" to JsonObject(budget + ("renews_task_deadline" to JsonPrimitive(true))))),
            JsonObject(valid + ("provider_execution" to JsonObject(proof + ("owner_run_id" to JsonPrimitive("other-run"))))),
            JsonObject(valid + ("provider_execution" to JsonObject(proof + ("invocation_id" to JsonPrimitive("other-invocation"))))),
            JsonObject(valid + ("provider_execution" to JsonObject(proof + ("route_digest" to JsonPrimitive("private route"))))),
            JsonObject(valid + ("provider_execution" to JsonObject(proof + ("inference_observed" to JsonPrimitive(false))))),
            JsonObject(result("INVALID_RESPONSE") + ("failure_code" to JsonPrimitive("private message"))),
            JsonObject(valid + ("raw" to JsonPrimitive("x".repeat(GitHubFinalExplanation.MAXIMUM_OUTPUT_BYTES + 1))))
        )
        for (invalid in invalids) {
            val rows = mutableMapOf<String, JsonObject>()
            val owner = book(rows)
            val reservation = owner.reserveFinalExplanation(input, 0, emptySet()).second
            var rejected = false
            try {
                owner.finishFinalExplanation(reservation, invalid, 0, emptySet())
            } catch (_: IllegalArgumentException) {
                rejected = true
            }
            assertTrue(invalid.keys.toString(), rejected)
            assertEquals(reservation, owner.reserveFinalExplanation(input, 0, emptySet()).second)
        }
    }

    @Test fun changedReceiptOrEpochCannotFinishOrReserveTheOldSnapshot() = runBlocking {
        val owner = book(mutableMapOf())
        val reservation = owner.reserveFinalExplanation(input, 0, emptySet()).second
        set(owner, "epoch", 1L)
        assertFalse(owner.finishFinalExplanation(reservation, result(), 0, emptySet()))
        assertFalse(owner.reserveFinalExplanation(input, 0, emptySet()).first)
        set(owner, "epoch", 0L)
        (get(owner, "records") as GitHubReceiptLedger)[receiptId] = original()
        assertFalse(owner.finishFinalExplanation(reservation, result(), 0, emptySet()))
    }

    @Test fun participationCannotClaimADifferentSelectedProfileOrRequestedModel() {
        for ((profile, model) in listOf("f".repeat(64) to "e".repeat(64), "c".repeat(64) to "f".repeat(64))) {
            var rejected = false
            try {
                GitHubFinalExplanationCheckpoint.validate(result(), "current-run", profile, model)
            } catch (_: IllegalArgumentException) {
                rejected = true
            }
            assertTrue(rejected)
        }
        GitHubFinalExplanationCheckpoint.validate(result(), "current-run", "c".repeat(64), "e".repeat(64))
    }
}
