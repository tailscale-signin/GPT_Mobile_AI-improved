package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReviewWaveTest {
    private val base = "b".repeat(40)
    private val head = "a".repeat(40)
    private fun read(id: String, sha: String, name: String = "github_read__selected") = ProviderEvent.ToolCall(
        id,
        name,
        buildJsonObject {
            put("commit_sha", sha)
            put(
                "ranges",
                JsonArray(
                    (1..4).map { index ->
                        buildJsonObject {
                            put("path", "src/File$index.kt")
                            put("start_line", 120)
                            put("max_lines", 160)
                        }
                    }
                )
            )
        }
    )

    @Test fun settledOutputLimitsCanDeferOnlyAnIntermediateInterpretation() {
        val limit = ProviderEvent.Failed("Output limit", errorCode = "OUTPUT_LIMIT", transportComplete = true)
        assertTrue(GitHubReviewWave.settledNoteLimit(limit))
        assertTrue(GitHubReviewWave.settledNoteLimit(limit.copy(errorCode = "MAX_TOKENS", taskOutcome = "PARTIAL")))
        assertFalse(GitHubReviewWave.settledNoteLimit(null))
        assertFalse(GitHubReviewWave.settledNoteLimit(limit.copy(transportComplete = false)))
        assertFalse(GitHubReviewWave.settledNoteLimit(limit.copy(errorCode = "OUTPUT_CONTINUATION_NO_PROGRESS")))
        assertFalse(GitHubReviewWave.settledNoteLimit(limit.copy(errorCode = "PERMISSION_DENIED")))
        for (state in listOf("BLOCKED", "WAITING_FOR_APPROVAL", "CONFIGURATION_INVALIDATED")) {
            assertFalse(GitHubReviewWave.settledNoteLimit(limit.copy(taskOutcome = state)))
        }
        for (key in listOf("requires_reconciliation", "user_input_required", "resume_requires_time_grant")) {
            assertFalse(GitHubReviewWave.settledNoteLimit(limit.copy(failureDetails = buildJsonObject { put(key, true) })))
        }
        assertFalse(GitHubReviewWave.settledNoteLimit(limit.copy(failureDetails = buildJsonObject { put("resume_allowed", false) })))
    }

    @Test fun knownBaseAndHeadReadsShareOneBoundedDispatchWithoutCrossingConnections() {
        val first = read("head", head)
        val second = read("base", base)
        assertEquals(listOf(first, second), GitHubReviewWave.independentReads(listOf(first, second, first), base, head, 8))
        assertEquals(listOf(first), GitHubReviewWave.independentReads(listOf(first, second), base, head, 1))
        assertTrue(GitHubReviewWave.independentReads(listOf(first, second), base, head, 0).isEmpty())
        val foreign = second.copy(name = "github_read__other")
        assertEquals(listOf(first), GitHubReviewWave.independentReads(listOf(first, foreign, second), base, head, 2))
    }

    @Test fun discoverySavedCursorsAndMutableSelectorsRemainSerialBarriers() {
        val source = read("head", head)
        val discovery = ProviderEvent.ToolCall("schema", GitHubAuthorizedCatalog.TOOL, JsonObject(emptyMap()))
        val page = source.copy(callId = "page", arguments = buildJsonObject { put("view_cursor", "retained:4:8192") })
        val mutable = read("branch", "main")
        for (barrier in listOf(discovery, page, mutable)) {
            assertEquals(listOf(barrier), GitHubReviewWave.independentReads(listOf(barrier, source), base, head, 2))
            assertEquals(listOf(source), GitHubReviewWave.independentReads(listOf(source, barrier, read("base", base)), base, head, 2))
        }
    }

    @Test fun smallContextReducesWindowsWithoutChangingTheRevisionOrRequestedWindow() {
        val input = read("head", head).arguments
        val one = GitHubReviewWave.boundedArguments(input, GitHubReviewWave.rangesPerCall(8192))
        assertEquals(input["commit_sha"], one["commit_sha"])
        assertEquals(JsonArray((input["ranges"] as JsonArray).take(1)), one["ranges"])
        assertEquals(2, (GitHubReviewWave.boundedArguments(input, GitHubReviewWave.rangesPerCall(16384))["ranges"] as JsonArray).size)
        assertEquals(input, GitHubReviewWave.boundedArguments(input, GitHubReviewWave.rangesPerCall(32768)))
        assertEquals(4, (input["ranges"] as JsonArray).size)
    }

    @Test fun eachAutomaticWaveYieldsBeforeAnotherAcquisitionAndAModelChoiceBreaksTheWave() {
        val wave = AgentToolExchange(listOf(read(GitHubReviewWave.CALL_PREFIX + "head", head), read(GitHubReviewWave.CALL_PREFIX + "base", base)), emptyList())
        assertTrue(GitHubReviewWave.needsSynthesis(listOf(wave), emptyMap()))
        val decision = AgentToolExchange(listOf(read("model-selected-symbol", head)), emptyList())
        assertFalse(GitHubReviewWave.needsSynthesis(listOf(wave, decision), emptyMap()))
    }

    @Test fun successMustBelongToTheCurrentAutomaticWaveIncludingAfterRestore() {
        val calls = listOf(read("${GitHubReviewWave.CALL_PREFIX}12-00000001", head), read("${GitHubReviewWave.CALL_PREFIX}12-00000002", base))
        fun row(call: ProviderEvent.ToolCall, success: Boolean) = buildJsonObject {
            put("tool", call.name)
            put("call_id", call.callId)
            put("arguments", call.arguments)
            put("trusted", true)
            put("verification_eligible", true)
            put("binding", "selected")
            put("repository", "owner/repo")
            put("success", success)
        }
        val comparison = buildJsonObject {
            put("binding", "selected")
            put("repository", "owner/repo")
            put("base_sha", base)
            put("head_sha", head)
        }
        val failed = linkedMapOf("head" to row(calls.first(), false), "base" to row(calls.last(), false))
        val earlier = row(read("${GitHubReviewWave.CALL_PREFIX}8-00000003", head), true)
        val partial = LinkedHashMap(failed).apply { put("head", row(calls.first(), true)) }
        for (exchanges in listOf(listOf(AgentToolExchange(calls, emptyList())), emptyList())) {
            assertTrue(GitHubReviewWave.needsSynthesis(exchanges, failed, comparison))
            assertFalse(GitHubReviewWave.hasSuccessfulSource(exchanges, failed, comparison))
            assertFalse(GitHubReviewWave.hasSuccessfulSource(exchanges, linkedMapOf("earlier" to earlier).apply { putAll(failed) }, comparison))
            assertTrue(GitHubReviewWave.hasSuccessfulSource(exchanges, partial, comparison))
            val revoked = LinkedHashMap(partial).apply { put("head", JsonObject(getValue("head") + ("verification_eligible" to JsonPrimitive(false)))) }
            assertFalse(GitHubReviewWave.hasSuccessfulSource(exchanges, revoked, comparison))
            assertFalse(GitHubReviewWave.hasSuccessfulSource(exchanges, partial, JsonObject(comparison + ("head_sha" to JsonPrimitive("c".repeat(40))))))
        }
    }

    @Test fun failedSavedPageRetainsSuccessfulSourceFromItsOwnWave() {
        val source = buildJsonObject {
            put("tool", "github_read__selected")
            put("call_id", "${GitHubReviewWave.CALL_PREFIX}12-00000001")
            put("trusted", true)
            put("binding", "selected")
            put("repository", "owner/repo")
            put("success", true)
        }
        val page = JsonObject(source + mapOf("call_id" to JsonPrimitive("saved-result-consume-page"), "source_observation_receipt_id" to JsonPrimitive("source"), "success" to JsonPrimitive(false)))
        val rows = linkedMapOf("source" to source, "page" to page)
        val call = ProviderEvent.ToolCall("saved-result-consume-page", "github_read__selected", buildJsonObject { put("view_cursor", "retained:4:8192") })
        for (exchanges in listOf(emptyList(), listOf(AgentToolExchange(listOf(call), emptyList())))) {
            assertTrue(GitHubReviewWave.hasSuccessfulSource(exchanges, rows))
            assertFalse(GitHubReviewWave.hasSuccessfulSource(exchanges, rows + ("source" to JsonObject(source + ("trusted" to JsonPrimitive(false))))))
        }
    }

    @Test fun trustedReceiptsRestoreTheSynthesisBoundaryWithoutGrantingFreshToolCalls() {
        val retained = buildJsonObject {
            put("tool", "github_read__selected")
            put("call_id", GitHubReviewWave.CALL_PREFIX + "head")
            put("trusted", true)
            put("verification_eligible", true)
        }
        assertTrue(GitHubReviewWave.needsSynthesis(emptyList(), mapOf("source" to retained)))
        assertFalse(GitHubReviewWave.needsSynthesis(emptyList(), mapOf("source" to JsonObject(retained + ("trusted" to JsonPrimitive(false))))))
        assertFalse(GitHubReviewWave.needsSynthesis(emptyList(), mapOf("source" to JsonObject(retained + ("verification_eligible" to JsonPrimitive(false))))))
        val model = JsonObject(retained + ("call_id" to JsonPrimitive("model-read")))
        assertFalse(GitHubReviewWave.needsSynthesis(emptyList(), linkedMapOf("wave" to retained, "model" to model)))
    }

    @Test fun automaticSavedPageDeliveryCannotHideItsSourceWave() {
        val root = buildJsonObject {
            put("tool", "github_read__selected")
            put("call_id", GitHubReviewWave.CALL_PREFIX + "head")
            put("trusted", true)
            put("binding", "selected")
            put("repository", "owner/repo")
        }
        val page = JsonObject(root + mapOf("call_id" to JsonPrimitive("saved-result-consume-page"), "source_observation_receipt_id" to JsonPrimitive("source")))
        val rows = linkedMapOf("source" to root, "page" to page)
        val call = ProviderEvent.ToolCall("saved-result-consume-page", "github_read__selected", buildJsonObject { put("view_cursor", "retained:4:8192") })
        assertTrue(GitHubReviewWave.needsSynthesis(listOf(AgentToolExchange(listOf(call), emptyList())), rows))
        assertTrue(GitHubReviewWave.needsSynthesis(emptyList(), rows))
        assertFalse(GitHubReviewWave.needsSynthesis(emptyList(), rows + ("page" to JsonObject(page + ("binding" to JsonPrimitive("foreign"))))))
        assertFalse(GitHubReviewWave.needsSynthesis(emptyList(), rows + ("source" to JsonObject(root + ("trusted" to JsonPrimitive(false))))))
    }

    @Test fun brokenOrCyclicSavedPageAncestryDoesNotCreateAnAutomaticWave() {
        val page = buildJsonObject {
            put("tool", "github_read")
            put("call_id", "page")
            put("trusted", true)
            put("source_observation_receipt_id", "page")
        }
        assertFalse(GitHubReviewWave.needsSynthesis(emptyList(), mapOf("page" to page)))
        assertFalse(GitHubReviewWave.needsSynthesis(emptyList(), mapOf("other" to page)))
    }

    @Test fun restoredWaveMustMatchTodaysComparisonAndCannotUseAReferenceRepository() {
        val comparison = buildJsonObject {
            put("repository", "owner/repo")
            put("binding", "selected")
            put("base_sha", base)
            put("head_sha", head)
        }
        val call = read(GitHubReviewWave.CALL_PREFIX + "head", head)
        val receipt = buildJsonObject {
            put("tool", call.name)
            put("call_id", call.callId)
            put("arguments", call.arguments)
            put("trusted", true)
            put("binding", "selected")
            put("repository", "owner/repo")
        }
        for (exchanges in listOf(emptyList(), listOf(AgentToolExchange(listOf(call), emptyList())))) {
            assertTrue(GitHubReviewWave.needsSynthesis(exchanges, mapOf("source" to receipt), comparison))
            assertFalse(GitHubReviewWave.needsSynthesis(exchanges, mapOf("source" to receipt), JsonObject(comparison + ("head_sha" to JsonPrimitive("c".repeat(40))))))
            assertFalse(GitHubReviewWave.needsSynthesis(exchanges, mapOf("source" to receipt), JsonObject(comparison + ("binding" to JsonPrimitive("new-profile")))))
            assertFalse(GitHubReviewWave.needsSynthesis(exchanges, mapOf("source" to JsonObject(receipt + ("repository_role" to JsonPrimitive("READ_SOURCE")))), comparison))
        }
    }

    @Test fun applicationReservedProofDoesNotClaimThatTheSourceWasInterpreted() {
        val call = read(GitHubReviewWave.CALL_PREFIX + "head", head)
        val proof = ProviderEvent.ToolCall(
            "verification-reserve-head",
            "github_ci",
            buildJsonObject {
                put("action", "runs")
                put("head_sha", head)
            }
        )
        val source = buildJsonObject {
            put("tool", call.name)
            put("call_id", call.callId)
            put("trusted", true)
        }
        val ci = buildJsonObject {
            put("tool", proof.name)
            put("call_id", proof.callId)
            put("trusted", true)
        }
        val exchanges = listOf(AgentToolExchange(listOf(call), emptyList()), AgentToolExchange(listOf(proof), emptyList()))
        assertTrue(GitHubReviewWave.needsSynthesis(exchanges, linkedMapOf("source" to source, "ci" to ci)))
        assertTrue(GitHubReviewWave.needsSynthesis(emptyList(), linkedMapOf("source" to source, "ci" to ci)))
        assertFalse(GitHubReviewWave.needsSynthesis(listOf(AgentToolExchange(listOf(proof), emptyList())), mapOf("ci" to ci)))
    }

    @Test fun unreadChangedSourceContinuesWithinTheEffortAndTimeOfTheRun() {
        val planned = listOf(read(GitHubReviewWave.CALL_PREFIX + "base", base), read(GitHubReviewWave.CALL_PREFIX + "head", head))
        fun following(effort: IntelligenceEffort?, used: Int, millis: Long? = 900_000, calls: List<ProviderEvent.ToolCall> = planned) = GitHubReviewWave.following(calls, effort, used, millis)
        assertEquals(planned, following(IntelligenceEffort.PRO, 0))
        assertEquals(planned, following(IntelligenceEffort.PRO, 5))
        assertTrue(following(IntelligenceEffort.PRO, 6).isEmpty())
        assertTrue(following(IntelligenceEffort.FAST, 0).isEmpty())
        assertTrue(following(null, 0).isEmpty())
        assertTrue("The written review needs its time", following(IntelligenceEffort.PRO, 0, GitHubReviewWave.ANSWER_RESERVE_MILLIS).isEmpty())
        assertTrue("Only planned source reads continue by themselves", following(IntelligenceEffort.PRO, 0, calls = planned + read("model-call", head)).isEmpty())
        assertEquals(planned, following(IntelligenceEffort.ULTRA, 9, millis = null))
    }

    @Test fun deferredWaveWarningsSurviveRepeatedAndOversizedNotes() {
        val repeated = "src/Reader.kt: inspect the retained retry observation."
        val notes = listOf(GitHubReviewWave.DEFERRED_NOTE, repeated) +
            (1..8).map { "distinct note $it " + "x".repeat(4_000) } +
            List(10) { repeated } + GitHubReviewWave.DEFERRED_NOTE
        for (more in listOf(true, false)) {
            val instruction = GitHubReviewWave.instruction(more, notes)
            assertTrue(instruction.contains("2 intermediate assessment(s) were incomplete"))
            assertTrue(instruction.contains(GitHubReviewWave.DEFERRED_NOTE))
            assertEquals(1, Regex(Regex.escape(repeated)).findAll(instruction).count())
            assertTrue(instruction.contains("distinct earlier note(s) omitted"))
            assertTrue(instruction.contains("distinct note 8"))
            assertFalse(instruction.contains("distinct note 1 "))
            assertTrue(instruction.length < 20_000)
        }
        val unicode = requireNotNull(GitHubReviewWave.note("🧪".repeat(3_000)))
        assertTrue(unicode.length <= 4_000)
        assertFalse(unicode.dropLast(1).last().isHighSurrogate())
    }

    @Test fun earlierNotesReachTheLastWaveAndStayBounded() {
        assertEquals(null, GitHubReviewWave.note("  "))
        val notes = (1..8).map { index -> requireNotNull(GitHubReviewWave.note("note $index " + "x".repeat(9_000))) }
        val last = GitHubReviewWave.instruction(moreFollows = false, notes = notes)
        assertTrue("note 8 " in last && "last source wave" in last)
        assertFalse("note 1 " in last)
        assertTrue(last.length < 20_000)
        assertEquals("", GitHubReviewWave.instruction(moreFollows = false, notes = emptyList()))
        assertTrue(GitHubReviewWave.NOTES_INSTRUCTION in GitHubReviewWave.instruction(moreFollows = true, notes = emptyList()))
    }
}
