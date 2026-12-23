package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubTransportWaitTest {
    private val binding = "a".repeat(64)
    private val sha = "b".repeat(40)
    private val name = "github_ci__connection"
    private val arguments = json("""{"action":"jobs","run_id":42,"run_attempt":2,"expected_head_sha":"$sha","owner":"owner","repo":"repo"}""")
    private val tools = listOf(AgentToolDefinition(name, "CI", json("""{"type":"object","properties":{"action":{"enum":["jobs"]},"run_id":{"type":"integer"}},"required":["action","run_id"]}""")))
    private fun json(value: String) = Json.parseToJsonElement(value) as JsonObject
    private fun failure(id: String = "first", call: String = "read-1", retry: Long = 0): JsonObject = json(
        """{"receipt_id":"$id","call_id":"$call","binding":"$binding","tool":"$name","repository":"owner/repo","branch":"main","arguments":$arguments,"trusted":true,"verification_eligible":true,"dispatched":true,"success":false,"remote_mutation":false,"error_code":"GITHUB_TRANSIENT_NETWORK","execution":{"schema":"github.dispatch.v1","phase":"READ_FAILED","requires_reconciliation":false,"mutation_requests":0,"accepted_mutations":0,"rejected_mutations":0,"unknown_mutations":0,"retry_not_before_ms":$retry}}"""
    )
    private fun after(receipt: JsonObject, predecessor: String) = JsonObject(receipt + ("previous_attempt_ids" to JsonArray(listOf(JsonPrimitive(predecessor)))))

    private fun plan(receipts: Map<String, JsonObject>, now: Long = 1000) = GitHubTransportWait.plan(binding, tools, receipts, now, 60_000)
    private fun checkpoint(plan: GitHubTransportWait.Plan, outputContinuations: Int = 0) = GitHubTransportWait.checkpoint(plan, "original-tool-turn", "c".repeat(64), "run", 7, outputContinuations)

    @Test fun durableWakeCannotOutliveOrRenewThePhysicalRetryDeadline() {
        val source = failure(retry = 7000)
        val execution = source.getValue("execution") as JsonObject
        fun receipt(deadline: JsonPrimitive?) = JsonObject(
            source + (
                "execution" to JsonObject(
                    execution + (
                        "retry_allowance" to JsonObject(
                            mapOf("retries_remaining" to JsonPrimitive(1)) + listOfNotNull(deadline?.let { "deadline_ms" to it }).toMap()
                        )
                        )
                )
                )
        )
        val receipts = mapOf("first" to receipt(JsonPrimitive(8000)))
        val plan = requireNotNull(plan(receipts))
        assertEquals(8000L, plan.taskDeadlineMillis)
        val saved = checkpoint(plan)
        assertEquals(GitHubTransportWait.Resume.Ready(plan.call), GitHubTransportWait.resume(saved, binding, tools, receipts, 7000))
        assertEquals(GitHubTransportWait.Resume.Blocked("TASK_DEADLINE"), GitHubTransportWait.resume(saved, binding, tools, receipts, 8000))
        assertNull(plan(receipts, now = 8000))
        for (deadline in listOf(null, JsonPrimitive("8000"), JsonPrimitive(-1), JsonPrimitive(7000))) {
            assertNull(plan(mapOf("first" to receipt(deadline))))
        }
    }

    @Test fun aLostConnectionWaitsLongerThanABusyServer() {
        fun offline(id: String, call: String): JsonObject {
            val source = failure(id, call)
            return JsonObject(source + ("execution" to JsonObject((source.getValue("execution") as JsonObject) + ("github_transport_kind" to JsonPrimitive("DNS")))))
        }
        val first = offline("first", "read-1")
        val opening = requireNotNull(GitHubTransportWait.plan(binding, tools, mapOf("first" to first), 1000, 3_600_000))
        assertEquals(16_000L, opening.retryAtMillis)
        val second = after(offline("second", opening.call.callId), "first")
        val next = requireNotNull(GitHubTransportWait.plan(binding, tools, mapOf("first" to first, "second" to second), 20_000, 3_600_000))
        assertEquals(80_000L, next.retryAtMillis)
        assertEquals(6_000L, requireNotNull(plan(mapOf("first" to failure()))).retryAtMillis)
    }

    @Test fun outputContinuationAllowanceIsBoundedAndCannotDisappearAcrossTransportWake() {
        val receipts = mapOf("first" to failure())
        val plan = requireNotNull(plan(receipts))
        for (spent in 0..2) {
            val saved = checkpoint(plan, spent)
            assertEquals(JsonPrimitive(spent), saved["output_continuation_attempts"])
            assertEquals(spent, GitHubTransportWait.continuationAttempts(saved))
            assertEquals(GitHubTransportWait.Resume.Ready(plan.call), GitHubTransportWait.resume(saved, binding, tools, receipts, plan.retryAtMillis))
            assertEquals(plan, GitHubTransportWait.restoredPlan(saved, binding, tools, receipts, 1000))
        }
        val saved = checkpoint(plan, 2)
        val malformed = listOf(
            JsonObject(saved - "output_continuation_attempts"),
            JsonObject(saved + ("output_continuation_attempts" to JsonPrimitive("2"))),
            JsonObject(saved + ("output_continuation_attempts" to JsonPrimitive(-1))),
            JsonObject(saved + ("output_continuation_attempts" to JsonPrimitive(3))),
            JsonObject(saved + ("output_continuation_attempts" to JsonPrimitive(1.5))),
            JsonObject(saved + ("output_continuation_attempts" to JsonPrimitive(true)))
        )
        for (changed in malformed) {
            assertTrue(runCatching { GitHubTransportWait.continuationAttempts(changed) }.isFailure)
            assertEquals(GitHubTransportWait.Resume.Blocked("TRANSPORT_OUTPUT_ALLOWANCE_UNAVAILABLE"), GitHubTransportWait.resume(changed, binding, tools, receipts, plan.retryAtMillis))
            assertNull(GitHubTransportWait.restoredPlan(changed, binding, tools, receipts, 1000))
        }
        for (invalid in listOf(-1, 3)) assertTrue(runCatching { checkpoint(plan, invalid) }.isFailure)
        assertTrue(GitHubTransportWait.reference(checkpoint(plan, 1)) != GitHubTransportWait.reference(saved))
    }

    @Test fun savedWaitRetainsExactReadRevisionCauseAndOriginalDeadline() {
        val receipts = linkedMapOf("first" to failure(retry = 11_000))
        val plan = requireNotNull(GitHubTransportWait.plan(binding, tools, receipts, 1000, 60_000, 12_000))
        assertEquals(arguments, plan.call.arguments)
        assertEquals(11_000L, plan.retryAtMillis)
        assertEquals(12_000L, plan.taskDeadlineMillis)
        assertEquals("GITHUB_TRANSIENT_NETWORK", plan.failureCode)
        val saved = checkpoint(plan)
        val reference = GitHubTransportWait.reference(saved)
        assertTrue(reference.matches(saved))
        assertFalse(reference.expired(11_999))
        assertTrue(reference.expired(12_000))
        assertEquals(GitHubTransportWait.Resume.Waiting(11_000), GitHubTransportWait.resume(saved, binding, tools, receipts, 5000))
        assertEquals(plan, GitHubTransportWait.restoredPlan(saved, binding, tools, receipts, 5000))
        assertEquals(GitHubTransportWait.Resume.Ready(plan.call), GitHubTransportWait.resume(saved, binding, tools, receipts, 11_000))
        assertEquals(GitHubTransportWait.Resume.Blocked("TASK_DEADLINE"), GitHubTransportWait.resume(saved, binding, tools, receipts, 12_000))
    }

    @Test fun settledWakeIsConsumedAfterCrashAndDoesNotRepeatTheRead() {
        val receipts = linkedMapOf("first" to failure())
        val plan = requireNotNull(plan(receipts))
        val saved = checkpoint(plan)
        receipts["settled-wake"] = after(JsonObject(failure("settled-wake", plan.call.callId) + ("success" to JsonPrimitive(true))), "first")
        assertEquals(GitHubTransportWait.Resume.Consumed, GitHubTransportWait.resume(saved, binding, tools, receipts, plan.retryAtMillis))
        assertNull(plan(receipts))
        assertNull(GitHubTransportWait.restoredPlan(saved, binding, tools, receipts, plan.retryAtMillis))
    }

    @Test fun laterExactSuccessOrDeterministicRefusalRetiresAnOlderWakeWithoutDispatch() {
        val initial = linkedMapOf("first" to failure())
        val pending = requireNotNull(plan(initial))
        val saved = checkpoint(pending)
        val observations = listOf(
            JsonObject(failure("later", "independent-read") + ("success" to JsonPrimitive(true))),
            JsonObject(failure("later", "independent-read") + ("error_code" to JsonPrimitive("GITHUB_VALIDATION_FAILED")))
        )
        for (observation in observations) {
            val receipts = initial + ("later" to after(observation, "first"))
            // Supersession also prevents an early worker from scheduling the old wait again.
            for (now in listOf(1000L, pending.retryAtMillis)) {
                for (restored in listOf(receipts, receipts.toList().reversed().toMap())) {
                    assertEquals(GitHubTransportWait.Resume.Consumed, GitHubTransportWait.resume(saved, binding, tools, restored, now))
                    assertNull(GitHubTransportWait.restoredPlan(saved, binding, tools, restored, now))
                    assertNull(plan(restored, now))
                }
            }
        }
    }

    @Test fun laterRetryableObservationOwnsItsCooldownAndCannotBeBypassedByAnOlderWake() {
        val initial = linkedMapOf("first" to failure())
        val pending = requireNotNull(plan(initial))
        val saved = checkpoint(pending)
        val receipts = initial + ("later" to after(failure("later", "independent-read", retry = 25_000), "first"))
        assertEquals(GitHubTransportWait.Resume.Consumed, GitHubTransportWait.resume(saved, binding, tools, receipts, pending.retryAtMillis))
        assertNull(GitHubTransportWait.restoredPlan(saved, binding, tools, receipts, pending.retryAtMillis))
        val replacement = requireNotNull(plan(receipts, pending.retryAtMillis))
        assertEquals("later", replacement.sourceReceiptId)
        assertEquals(25_000L, replacement.retryAtMillis)
        assertEquals(GitHubTransportWait.Resume.Waiting(25_000), GitHubTransportWait.resume(checkpoint(replacement), binding, tools, receipts, pending.retryAtMillis))
    }

    @Test fun olderUntrustedOrDifferentOperationObservationsCannotConsumeTheSavedWake() {
        val earlier = JsonObject(failure("earlier", "earlier-read") + ("success" to JsonPrimitive(true)))
        val initial = linkedMapOf("earlier" to earlier, "first" to after(failure(), "earlier"))
        val pending = requireNotNull(plan(initial))
        val saved = checkpoint(pending)
        val later = failure("later", "independent-read")
        val unrelated = listOf(
            JsonObject(later + ("trusted" to JsonPrimitive(false))),
            JsonObject(later + ("verification_eligible" to JsonPrimitive(false))),
            JsonObject(later + ("binding" to JsonPrimitive("d".repeat(64)))),
            JsonObject(later + ("repository" to JsonPrimitive("other/repo"))),
            JsonObject(later + ("branch" to JsonPrimitive("feature"))),
            JsonObject(later + ("arguments" to JsonObject(arguments + ("run_id" to JsonPrimitive(43))))),
            JsonObject(later + ("arguments" to JsonObject(arguments + ("expected_head_sha" to JsonPrimitive("e".repeat(40))))))
        )
        assertEquals(GitHubTransportWait.Resume.Ready(pending.call), GitHubTransportWait.resume(saved, binding, tools, initial, pending.retryAtMillis))
        for (observation in unrelated) {
            assertEquals(GitHubTransportWait.Resume.Ready(pending.call), GitHubTransportWait.resume(saved, binding, tools, initial + ("later" to observation), pending.retryAtMillis))
        }
    }

    @Test fun restoredMapOrderCannotRetireAWakeFromAnOlderSuccessOrIgnoreANewerObservation() {
        fun observed(receipt: JsonObject, at: Long) = JsonObject(receipt + ("observed_at_ms" to JsonPrimitive(at)))
        val earlier = observed(JsonObject(failure("earlier", "earlier-read") + ("success" to JsonPrimitive(true))), 500)
        val source = observed(failure(), 1000)
        val initial = linkedMapOf("first" to source, "earlier" to earlier)
        val pending = requireNotNull(plan(initial))
        val saved = checkpoint(pending)
        for (restored in listOf(initial, initial.toList().reversed().toMap())) {
            assertEquals("first", requireNotNull(plan(restored)).sourceReceiptId)
            assertEquals(GitHubTransportWait.Resume.Ready(pending.call), GitHubTransportWait.resume(saved, binding, tools, restored, pending.retryAtMillis))
        }
        val later = observed(failure("later", "later-read", retry = 25_000), 2000)
        val updated = linkedMapOf("later" to later) + initial
        for (restored in listOf(updated, updated.toList().reversed().toMap())) {
            assertEquals(GitHubTransportWait.Resume.Consumed, GitHubTransportWait.resume(saved, binding, tools, restored, pending.retryAtMillis))
            assertEquals("later", requireNotNull(plan(restored)).sourceReceiptId)
            assertEquals(25_000L, requireNotNull(plan(restored)).retryAtMillis)
        }
    }

    @Test fun tiedOrMissingTimesNeedCausalLinksAndAmbiguousOrCyclicHistoryCannotReplay() {
        for (time in listOf<Long?>(null, 1000L)) {
            val timestamp = time?.let { mapOf("observed_at_ms" to JsonPrimitive(it)) }.orEmpty()
            val source = JsonObject(failure() + timestamp)
            val pending = requireNotNull(plan(mapOf("first" to source)))
            val saved = checkpoint(pending)
            val later = JsonObject(failure("later", "later-read", retry = 25_000) + timestamp)
            val ambiguous = linkedMapOf("later" to later, "first" to source)
            for (restored in listOf(ambiguous, ambiguous.toList().reversed().toMap())) {
                assertEquals(GitHubTransportWait.Resume.Blocked("TRANSPORT_OBSERVATION_ORDER_UNAVAILABLE"), GitHubTransportWait.resume(saved, binding, tools, restored, pending.retryAtMillis))
                assertNull(GitHubTransportWait.restoredPlan(saved, binding, tools, restored, pending.retryAtMillis))
                assertNull(plan(restored))
            }
            val middle = after(JsonObject(failure("middle", "middle-read") + timestamp), "first")
            val linked = linkedMapOf("later" to after(later, "middle"), "first" to source, "middle" to middle)
            assertEquals(GitHubTransportWait.Resume.Consumed, GitHubTransportWait.resume(saved, binding, tools, linked, pending.retryAtMillis))
            assertEquals("later", requireNotNull(plan(linked)).sourceReceiptId)
            val cyclic = linkedMapOf("later" to after(later, "first"), "first" to after(source, "later"))
            assertEquals(GitHubTransportWait.Resume.Blocked("TRANSPORT_OBSERVATION_ORDER_UNAVAILABLE"), GitHubTransportWait.resume(saved, binding, tools, cyclic, pending.retryAtMillis))
            assertNull(plan(cyclic))
        }
    }

    @Test fun resumedReadRetainsSpentRoundsAndRejectsMissingOrMalformedAllowances() {
        val receipts = mapOf("first" to failure())
        val plan = requireNotNull(plan(receipts)).copy(roundsUsed = 17)
        val saved = checkpoint(plan)
        assertEquals(JsonPrimitive(17), saved["rounds_used"])
        assertEquals(17, GitHubTransportWait.restoredPlan(saved, binding, tools, receipts, 1000)?.roundsUsed)
        for (changed in listOf(
            JsonObject(saved - "rounds_used"),
            JsonObject(saved + ("rounds_used" to JsonPrimitive(-1))),
            JsonObject(saved + ("rounds_used" to JsonPrimitive("17"))),
            JsonObject(saved + ("rounds_used" to JsonPrimitive(Int.MAX_VALUE.toLong() + 1)))
        )) {
            assertEquals(GitHubTransportWait.Resume.Blocked("TRANSPORT_ROUND_ALLOWANCE_UNAVAILABLE"), GitHubTransportWait.resume(changed, binding, tools, receipts, 6000))
            assertNull(GitHubTransportWait.restoredPlan(changed, binding, tools, receipts, 6000))
        }
    }

    @Test fun catalogRevalidationAndJsonFieldOrderDoNotInvalidateAnUnchangedSavedRead() {
        val original = failure()
        val receipts = mapOf("first" to original)
        val plan = requireNotNull(plan(receipts))
        // EvidenceBook restores the immutable original, then appends today's
        // eligibility, migrated inventory and authority revalidation projections.
        val restored = JsonObject(
            original.filterKeys { it != "verification_eligible" }.toSortedMap(reverseOrder()) + mapOf(
                "verification_eligible" to JsonPrimitive(true),
                "revalidated_read_authorization_sha256" to JsonPrimitive("f".repeat(64)),
                "inventory_observation" to json("""{"schema":"github.inventory-observation.v1"}""")
            )
        )
        assertEquals(GitHubTransportWait.Resume.Ready(plan.call), GitHubTransportWait.resume(checkpoint(plan), binding, tools, mapOf("first" to restored), plan.retryAtMillis))
        val revoked = JsonObject(restored + ("verification_eligible" to JsonPrimitive(false)))
        assertEquals(GitHubTransportWait.Resume.Blocked("TRANSPORT_RECEIPT_CHANGED"), GitHubTransportWait.resume(checkpoint(plan), binding, tools, mapOf("first" to revoked), plan.retryAtMillis))
        val changed = JsonObject(restored + ("execution" to JsonObject((restored["execution"] as JsonObject) + ("retry_not_before_ms" to JsonPrimitive(100_000)))))
        assertEquals(GitHubTransportWait.Resume.Blocked("TRANSPORT_RECEIPT_CHANGED"), GitHubTransportWait.resume(checkpoint(plan), binding, tools, mapOf("first" to changed), plan.retryAtMillis))
    }

    @Test fun threeOwnedWakeFailuresExhaustTheAllowanceWithoutAReset() {
        val receipts = linkedMapOf("first" to failure())
        var now = 1000L
        repeat(GitHubTransportWait.MAX_WAKE_ATTEMPTS) { index ->
            val plan = requireNotNull(plan(receipts, now))
            assertEquals(index + 1, plan.attempt)
            assertEquals(now + (5000L shl index), plan.retryAtMillis)
            receipts["wake-$index"] = after(failure("wake-$index", plan.call.callId), receipts.keys.last())
            assertEquals(plan(receipts, plan.retryAtMillis)?.attempt, plan(receipts.toList().reversed().toMap(), plan.retryAtMillis)?.attempt)
            now = plan.retryAtMillis
        }
        assertNull(plan(receipts, now))
    }

    @Test fun onlyACausalSuccessBoundaryCanResetTheSpentWakeAllowanceAfterRestore() {
        val receipts = linkedMapOf("first" to failure())
        var now = 1000L
        repeat(GitHubTransportWait.MAX_WAKE_ATTEMPTS) { index ->
            val pending = requireNotNull(plan(receipts, now))
            receipts["wake-$index"] = after(failure("wake-$index", pending.call.callId), receipts.keys.last())
            now = pending.retryAtMillis
        }
        assertNull(plan(receipts.toList().reversed().toMap(), now))
        val success = after(JsonObject(failure("success", "recovered-read") + ("success" to JsonPrimitive(true))), receipts.keys.last())
        receipts["success"] = success
        receipts["new-outage"] = after(failure("new-outage", "new-read"), "success")
        for (restored in listOf(receipts, receipts.toList().reversed().toMap())) {
            val next = requireNotNull(plan(restored, now))
            assertEquals("new-outage", next.sourceReceiptId)
            assertEquals(1, next.attempt)
            assertEquals(now + 5000, next.retryAtMillis)
        }
    }

    @Test fun missingOrChangedAuthoritySchemaAndExactReceiptFailClosed() {
        val receipts = linkedMapOf("first" to failure())
        val plan = requireNotNull(plan(receipts))
        val saved = checkpoint(plan)
        assertNull(GitHubTransportWait.plan(binding, emptyList(), receipts, 1000, 60_000))
        assertTrue(GitHubTransportWait.resume(saved, "d".repeat(64), tools, receipts, 6000) is GitHubTransportWait.Resume.Blocked)
        assertEquals(GitHubTransportWait.Resume.Blocked("TRANSPORT_TOOL_UNAVAILABLE"), GitHubTransportWait.resume(saved, binding, emptyList(), receipts, 6000))
        val revoked = listOf(tools.single().copy(inputSchema = json("""{"type":"object","properties":{"action":{"const":"logs"}}}""")))
        assertEquals(GitHubTransportWait.Resume.Blocked("TRANSPORT_TOOL_SCHEMA_CHANGED"), GitHubTransportWait.resume(saved, binding, revoked, receipts, 6000))
        val changed = linkedMapOf("first" to JsonObject(failure() + ("repository" to JsonPrimitive("other/repo"))))
        assertEquals(GitHubTransportWait.Resume.Blocked("TRANSPORT_RECEIPT_CHANGED"), GitHubTransportWait.resume(saved, binding, tools, changed, 6000))
        assertFalse(GitHubTransportWait.reference(saved).matches(JsonObject(saved + ("owner_fence" to JsonPrimitive(8)))))
    }

    @Test fun noWaitCanOutliveTheAcceptedDeadlineOrReplayAnUncertainWrite() {
        val receipts = linkedMapOf("first" to failure())
        assertNull(GitHubTransportWait.plan(binding, tools, receipts, 1000, 5000))
        assertNull(GitHubTransportWait.plan(binding, tools, receipts, 1000, 60_000, 5999))
        val unknown = json("""{"receipt_id":"unknown","binding":"$binding","tool":"github_file__connection","trusted":true,"dispatched":true,"success":false,"remote_mutation":true,"error_code":"TOOL_OUTCOME_UNKNOWN","arguments":{"action":"write"}}""")
        assertNull(plan(receipts + ("unknown" to unknown)))
        val saved = checkpoint(requireNotNull(plan(receipts)))
        assertEquals(GitHubTransportWait.Resume.Blocked("RECONCILE_REMOTE_OUTCOME"), GitHubTransportWait.resume(saved, binding, tools, receipts + ("unknown" to unknown), 6000))
    }

    @Test fun permissionRefusalsMutationsAndUntrustedResultsCannotCreateWaits() {
        val original = failure()
        for (changed in listOf(
            original + ("trusted" to JsonPrimitive(false)),
            original + ("verification_eligible" to JsonPrimitive(false)),
            original + ("remote_mutation" to JsonPrimitive(true)),
            original + ("error_code" to JsonPrimitive("AUTHORIZATION_DENIED")),
            original + ("binding" to JsonPrimitive("d".repeat(64)))
        )) {
            assertNull(plan(linkedMapOf("first" to JsonObject(changed))))
        }
    }

    @Test fun typedGatewayReadPinsSourceAndPreservesRateLimitWithoutTreatingItAsAnIndex() {
        val graphName = "repository_graph__connection"
        val args = json("""{"action":"query","query":"runner"}""")
        val pinned = JsonObject(args + ("map_source" to JsonPrimitive("gateway")))
        val graph = JsonObject(
            failure() + mapOf(
                "tool" to JsonPrimitive(graphName),
                "arguments" to args,
                "error_code" to JsonPrimitive("REPOSITORY_GRAPH_UNAVAILABLE"),
                "execution" to json("""{"schema":"gptmobile.repository-graph.v1","retryable":true,"replay_safe":true,"request_replay_allowed":true,"mutation_state":"NOT_APPLICABLE_READ_ONLY","requires_reconciliation":false,"index_outcome_unknown":false,"current_index_outcome_unknown":false,"reason_code":"GATEWAY_RATE_LIMITED","http_status":429,"retry_not_before_ms":10000}"""),
                "result" to json("""{"recovery_call":{"tool":"$graphName","source_call_id":"read-1","arguments":$pinned}}""")
            )
        )
        val graphTools = listOf(AgentToolDefinition(graphName, "Graph", json("""{"type":"object"}""")))
        val plan = requireNotNull(GitHubTransportWait.plan(binding, graphTools, mapOf("first" to graph), 1000, 60_000))
        assertEquals(pinned, plan.call.arguments)
        assertEquals("GATEWAY_RATE_LIMITED", plan.reasonCode)
        assertEquals(429, plan.httpStatus)
        assertEquals(10_000L, plan.retryAtMillis)
        for (key in listOf("requires_reconciliation", "index_outcome_unknown", "current_index_outcome_unknown")) {
            val unknown = JsonObject(graph + ("execution" to JsonObject((graph["execution"] as JsonObject) + (key to JsonPrimitive(true)))))
            assertNull(GitHubTransportWait.plan(binding, graphTools, mapOf("first" to unknown), 1000, 60_000))
        }
        val index = JsonObject(graph + ("arguments" to JsonObject(args + ("action" to JsonPrimitive("index")))))
        assertNull(GitHubTransportWait.plan(binding, graphTools, mapOf("first" to index), 1000, 60_000))
    }
}
