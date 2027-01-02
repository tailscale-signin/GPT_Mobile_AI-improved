package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.context.TextTokenEstimate
import dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubClaimRepairTest {
    private val valid = """{"claims":[{"kind":"fact","receipt_id":"receipt","pointer":"/value","value":43}],"requirement_claims":{"r":[0]},"acceptance":{},"questions":[]}"""
    private val invalid = valid.replace("[0]", "[9]")

    // No usable claim is left in this one, so neither attempt can keep anything.
    private val unusable = valid.replace(""""/value"""", """"value"""")

    private fun request(candidate: String = "Unverified candidate"): GitHubClaimBatches.Request = GitHubClaimBatches.Request(
        buildJsonObject {
            put("claim_limit", 8)
            put("candidate", candidate)
            put("requirements", Json.parseToJsonElement("""[{"id":"r","text":"Report the observed value"}]"""))
            put("catalog", Json.parseToJsonElement("""[{"receipt_id":"receipt","result":{"value":43}}]"""))
        }.toString(),
        setOf("r")
    )

    private fun completed(text: String) = flowOf(ProviderEvent.TextDelta(text), ProviderEvent.Completed)

    private class Harness(val request: GitHubClaimBatches.Request, val initialMaxClaims: Int = request.maxClaims) {
        val prompts = mutableListOf<JsonObject>()
        val checkpoints = mutableListOf<JsonObject>()
        var retained: JsonObject? = null
        var inputLimit = 8192
        var outputAllowance: Int? = null
        var allowCapacityRecovery = false
        var validate: suspend () -> Unit = {}
        var onSaved: suspend (JsonObject) -> Unit = {}

        suspend fun collect(events: (Int) -> Flow<ProviderEvent>): JsonObject = GitHubClaimExtraction.collectBatch(
            request,
            openVerifier = { payload ->
                prompts += Json.parseToJsonElement(payload).jsonObject
                object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> {
                        assertTrue(tools.isEmpty())
                        assertTrue(exchanges.isEmpty())
                        return events(prompts.size)
                    }
                }
            },
            computationDispatcher = Dispatchers.Unconfined,
            attempt = GitHubClaimExtraction.Attempt(),
            inputLimit = { inputLimit },
            validate = { validate() },
            saveRepair = {
                checkpoints += it
                retained = it
                onSaved(it)
            },
            retainedRepair = retained,
            initialMaxClaims = initialMaxClaims,
            now = { 1000 },
            admittedOutputTokens = { outputAllowance },
            allowCapacityRecovery = allowCapacityRecovery
        )

        fun limits() = prompts.map { it.getValue("claim_limit").jsonPrimitive.content.toInt() }
    }

    private suspend fun failure(block: suspend () -> Unit): GitHubClaimExtraction.Failure = try {
        block()
        throw AssertionError("Expected an extraction failure")
    } catch (failure: GitHubClaimExtraction.Failure) {
        failure
    }

    private val reviewRequest = GitHubClaimBatches.Request(
        """{"claim_limit":8,"requirements":[{"id":"f","text":"Evidence-backed findings"},{"id":"r","text":"Recommendations are clearly labeled and distinguish evidence from inference"}],"catalog":[{"receipt_id":"receipt","facts":{"/value":43}}]}""",
        setOf("f", "r")
    )
    private val finding = """{"kind":"fact","receipt_id":"receipt","pointer":"/value","value":43}"""
    private val observationsOnly = """{"claims":[$finding],"requirement_claims":{"f":[0],"r":[0]},"questions":["Keep this question?"]}"""
    private val adviceOnly = """{"claims":[{"kind":"recommendation","text":"Review this observation.","sources":[$finding]}],"requirement_claims":{"r":[0]}}"""

    // Phone reports #4369 and #4371: valid claims were lost because one receipt mapping stayed malformed.
    @Test fun aMalformedReceiptMapAfterTheCorrectionKeepsTheValidClaims() = runBlocking {
        val broken = """[{"requirement_id":"r","receipt_ids":["receipt"]},{"requirement_id":"invented","groups":[]},"text"]"""
        val harness = Harness(request())
        val result = harness.collect { completed(valid.replace(""""acceptance":{}""", """"acceptance":$broken""")) }
        assertEquals(2, harness.prompts.size)
        assertTrue("format_correction" in harness.prompts.last())
        assertEquals(1, (result.getValue("claims") as JsonArray).size)
        assertEquals(Json.parseToJsonElement("""{"r":[0]}"""), result["requirement_claims"])
        // Same as a response that leaves the mapping out: nothing counts as accepted because of it.
        assertEquals(JsonObject(emptyMap()), result["acceptance"])
        assertEquals(result, GitHubClaimBatches.validate(result, request()))
    }

    @Test fun oneReceiptGroupPerRowIsReadAsOneMapping() = runBlocking {
        val rows = """[{"requirement_id":"r","groups":[{"role":"test_receipts","receipt_ids":["receipt"]}]},{"requirement_id":"r","groups":[{"role":"operation_receipts","receipt_ids":["receipt","receipt"]}]}]"""
        val result = Harness(request()).collect { completed(valid.replace(""""acceptance":{}""", """"acceptance":$rows""")) }
        assertEquals(Json.parseToJsonElement("""{"r":{"test_receipts":["receipt"],"operation_receipts":["receipt"]}}"""), result["acceptance"])
    }

    @Test fun aWrongClaimIndexAfterTheCorrectionLeavesOnlyThatCriterionOpen() = runBlocking {
        val two = GitHubClaimBatches.Request(
            """{"claim_limit":8,"requirements":[{"id":"a","text":"First"},{"id":"b","text":"Second"}],"catalog":[{"receipt_id":"receipt","result":{"value":43}}]}""",
            setOf("a", "b")
        )
        val answer = valid.replace("""{"r":[0]}""", """[{"requirement_id":"a","claim_indexes":[0]},{"requirement_id":"b","claim_indexes":[0,9]},{"requirement_id":"c","claim_indexes":[0]}]""")
        val result = Harness(two).collect { completed(answer) }
        assertEquals(Json.parseToJsonElement("""{"a":[0],"b":[]}"""), result["requirement_claims"])
    }

    // Phone report #4382: every row pointed outside the list twice, and all checked claims were lost.
    @Test fun wrongIndexesInEveryRowAfterTheCorrectionStillKeepTheCheckedClaims() = runBlocking {
        val harness = Harness(request())
        val result = harness.collect { completed(invalid) }
        assertEquals(2, harness.prompts.size)
        assertTrue(harness.prompts.last().getValue("format_correction").jsonPrimitive.content.contains("0, 1 and 2"))
        assertEquals(JsonPrimitive(43), (result.getValue("claims") as JsonArray).single().jsonObject["value"])
        assertEquals(Json.parseToJsonElement("""{"r":[]}"""), result["requirement_claims"])
        assertEquals(JsonPrimitive(false), harness.retained?.get("exhausted"))
    }

    // Phone report #4380: a long corrected answer with one unusable record.
    @Test fun aLongCorrectedAnswerDropsOnlyItsUnusableRecord() {
        val finding = """{"kind":"fact","receipt_id":"receipt","pointer":"/value","value":43}"""
        val noPointer = """{"kind":"fact","receipt_id":"receipt","pointer":"value","value":43}"""
        val answer = Json.parseToJsonElement(
            """{"claims":[${List(8) { finding }.joinToString(",")},$noPointer],"requirement_claims":{"r":[0,8]},"acceptance":{},"questions":[]}"""
        ).jsonObject
        val original = request().let { it.copy(payload = JsonObject(Json.parseToJsonElement(it.payload).jsonObject - "catalog").toString()) }
        assertTrue(runCatching { GitHubClaimBatches.validate(answer, original) }.isFailure)
        val kept = GitHubClaimBatches.validate(answer, GitHubClaimBatches.withSchemaCorrection(original, "SCHEMA_REJECTED", "CLAIM_RECORD"))
        assertEquals(JsonPrimitive(43), (kept.getValue("claims") as JsonArray).first().jsonObject["value"])
        // This criterion also relied on the unusable record, so it stays open.
        assertEquals(Json.parseToJsonElement("""{"r":[]}"""), kept["requirement_claims"])
    }

    @Test fun adviceOnlyCorrectionPreservesTheOriginalFindingAndReindexesTheAdvice() = runBlocking {
        val harness = Harness(reviewRequest)
        val result = harness.collect { completed(if (it == 1) observationsOnly else adviceOnly) }
        assertEquals(2, harness.prompts.size)
        assertEquals(Json.parseToJsonElement("""{"f":[0],"r":[1]}"""), result["requirement_claims"])
        assertEquals(Json.parseToJsonElement(finding), (result.getValue("claims") as JsonArray).first())
        assertEquals(JsonPrimitive("recommendation"), (result.getValue("claims") as JsonArray).last().jsonObject["kind"])
        assertEquals(Json.parseToJsonElement("""["Keep this question?"]"""), result["questions"])
        assertEquals(result, GitHubClaimBatches.validate(result, reviewRequest))
    }

    private fun targetedRequest() = GitHubClaimBatches.Request(
        """{"claim_limit":8,"candidate":"Existing finding and new source result","requirements":[{"id":"a","text":"Report original value"},{"id":"b","text":"Report new value"},{"id":"c","text":"Report unobserved tests"}],"catalog":[{"receipt_id":"receipt","trusted":true,"success":true,"facts":{"/value":43}},{"receipt_id":"new","trusted":true,"success":true,"facts":{"/value":44}}],"criterion_evidence":[{"requirement_id":"b","evidence_slots":[{"receipt_id":"new","availability":"SELECTED_OBSERVATION_NOT_VERIFIED"}]},{"requirement_id":"c","evidence_slots":[{"availability":"UNAVAILABLE_IN_RETAINED_EVIDENCE"}]}]}""",
        setOf("a", "b", "c")
    )
    private val originalTargeted = """{"claims":[$finding],"requirement_claims":{"a":[0]},"questions":["Keep original question"]}"""
    private val correctedTargeted = """{"claims":[{"kind":"fact","receipt_id":"new","pointer":"/value","value":44}],"requirement_claims":{"b":[0]},"acceptance":{"b":{"verification_receipts":["new"]}}}"""

    // A single verification batch can retain several exact facts without linking them to their criteria.
    private fun ciGaps() = GitHubClaimBatches.Request(
        """{"claim_limit":8,"requirements":[{"id":"a","text":"Existing finding"},{"id":"b","text":"Which run?"},{"id":"c","text":"Which job?"},{"id":"d","text":"Which log?"}],
        "catalog":[{"receipt_id":"receipt","trusted":true,"success":true,"facts":{"/value":43}},
        {"receipt_id":"run","trusted":true,"success":true,"facts":{"/id":12}},
        {"receipt_id":"job","trusted":true,"success":true,"facts":{"/id":21}},
        {"receipt_id":"log","trusted":true,"success":true,"facts":{"/line":72}}],
        "criterion_evidence":[{"requirement_id":"b","evidence_slots":[{"receipt_id":"run","availability":"SELECTED_OBSERVATION_NOT_VERIFIED"}]},
        {"requirement_id":"c","evidence_slots":[{"receipt_id":"job","availability":"SELECTED_OBSERVATION_NOT_VERIFIED"}]},
        {"requirement_id":"d","evidence_slots":[{"receipt_id":"log","availability":"SELECTED_OBSERVATION_NOT_VERIFIED"}]}]}""",
        setOf("a", "b", "c", "d")
    )
    private val runFact = """{"kind":"fact","receipt_id":"run","pointer":"/id","value":12}"""
    private val jobFact = """{"kind":"fact","receipt_id":"job","pointer":"/id","value":21}"""
    private val logFact = """{"kind":"fact","receipt_id":"log","pointer":"/line","value":72}"""
    private val mappedCi = """{"claims":[$jobFact,$runFact,$logFact],"requirement_claims":{"b":[1],"c":[0],"d":[2]},"acceptance":{"b":{"verification_receipts":["run"]},"c":{"verification_receipts":["job"]}}}"""

    @Test fun threeOmittedCiCriteriaShareOneCorrectionAndReuseRetainedFacts() = runBlocking {
        val harness = Harness(ciGaps())
        val existing = originalTargeted.replace("[$finding]", "[$finding,$runFact]")
        val result = harness.collect { completed(if (it == 1) existing else mappedCi) }
        assertEquals(listOf(8, 3), harness.limits())
        val prompt = harness.prompts.last()
        assertEquals(listOf("b", "c", "d"), (prompt.getValue("requirements") as JsonArray).map { it.jsonObject.getValue("id").jsonPrimitive.content })
        assertEquals(3, (prompt.getValue("criterion_evidence") as JsonArray).size)
        assertEquals(listOf("run", "job", "log"), (prompt.getValue("catalog") as JsonArray).map { it.jsonObject.getValue("receipt_id").jsonPrimitive.content })
        assertEquals(Json.parseToJsonElement("[$finding,$runFact,$jobFact,$logFact]"), result["claims"])
        assertEquals(Json.parseToJsonElement("""{"a":[0],"b":[1],"c":[2],"d":[3]}"""), result["requirement_claims"])
        assertEquals(Json.parseToJsonElement("""["Keep original question"]"""), result["questions"])
        assertEquals(Json.parseToJsonElement(mappedCi).jsonObject["acceptance"], result["acceptance"])
        assertEquals(result, GitHubClaimBatches.validate(result, ciGaps()))
    }

    @Test fun multiCriterionRepairKeepsCompactComparisonEndpointsWithoutGrantingEvidenceSlots() = runBlocking {
        val request = ciGaps().let {
            it.copy(
                payload = it.payload.replace(
                    """"catalog":[""",
                    """"review_state":{"comparison_receipt_ids":["first","last"]},"retained_receipts":10,"omitted_from_context":4,
                    "catalog":[{"receipt_id":"first","trusted":true,"facts":{"/base_sha":"base","/page":1,"/unrelated":1}},
                    {"receipt_id":"last","trusted":true,"facts":{"/head_sha":"head","/page":11}},"""
                )
            )
        }
        val harness = Harness(request)
        val unrelated = """{"kind":"fact","receipt_id":"first","pointer":"/page","value":1}"""
        val result = harness.collect { completed(if (it == 1) originalTargeted else mappedCi.replace(runFact, unrelated)) }
        assertEquals(listOf(8, 3), harness.limits())
        val retry = harness.prompts.last()
        val rows = (retry.getValue("catalog") as JsonArray).map { it.jsonObject }
        assertEquals(listOf("first", "last", "run", "job", "log"), rows.map { it.getValue("receipt_id").jsonPrimitive.content })
        assertEquals(Json.parseToJsonElement("""{"/base_sha":"base","/page":1}"""), rows.first()["facts"])
        assertEquals(Json.parseToJsonElement("""{"/head_sha":"head","/page":11}"""), rows[1]["facts"])
        assertEquals(JsonPrimitive(5), retry["omitted_from_context"])
        assertEquals(Json.parseToJsonElement("""{"a":[0],"c":[1],"d":[2]}"""), result["requirement_claims"])

        // An upgrade must neither discard the interrupted task nor widen an already reserved dispatch.
        val saved = harness.checkpoints.first { "criterion_correction_sha256" in it && it["attempt_state"] == JsonPrimitive("READY") }
        val current = GitHubClaimRepair(request, saved).request()
        assertEquals(retry, Json.parseToJsonElement(current.payload))
        val priorPayload = JsonObject(retry + mapOf("catalog" to JsonArray(rows.drop(2)), "omitted_from_context" to JsonPrimitive(4)))
        val prior = current.copy(payload = priorPayload.toString())
        val legacy = JsonObject(saved + ("criterion_correction_sha256" to JsonPrimitive(GitHubClaimRepair.identity(prior))))
        val restored = GitHubClaimRepair(request, legacy)
        assertEquals(prior, restored.request())
        assertEquals(legacy["criterion_correction_sha256"], restored.checkpoint()["criterion_correction_sha256"])
    }

    @Test fun sevenPriorClaimsAndFifteenObservationsDoNotForceAnotherFullExtraction() = runBlocking {
        val prior = (1..7).map { """{"kind":"fact","receipt_id":"extra$it","pointer":"/id","value":$it}""" }
        val otherRows = (1..11).joinToString(",") { """{"receipt_id":"extra$it","trusted":true,"success":true,"facts":{"/id":$it}}""" }
        val request = ciGaps().let { it.copy(payload = it.payload.replace(""""catalog":[""", """"catalog":[$otherRows,""")) }
        val harness = Harness(request)
        val existing = """{"claims":[${prior.joinToString(",")}],"requirement_claims":{"a":[0,1,2,3,4,5,6]}}"""
        val result = harness.collect { completed(if (it == 1) existing else mappedCi) }
        assertEquals(listOf(8, 3), harness.limits())
        assertEquals(listOf(15, 3), harness.prompts.map { (it.getValue("catalog") as JsonArray).size })
        assertEquals(10, (result.getValue("claims") as JsonArray).size)
        assertEquals(Json.parseToJsonElement("""{"a":[0,1,2,3,4,5,6],"b":[7],"c":[8],"d":[9]}"""), result["requirement_claims"])
        assertFalse(GitHubClaimBatches.hasCriterionGaps(result, request.requirementIds))
    }

    @Test fun duplicateRevokedAndFailedObservationsDoNotTriggerRepair() = runBlocking {
        val base = ciGaps()
        val request = base.copy(
            payload = base.payload
                .replace(""""run","trusted":true""", """"run","trusted":true,"verification_eligible":false""")
                .replace(""""job","trusted":true,"success":true""", """"job","trusted":true,"success":false""")
                .replace(""""catalog":[""", """"catalog":[{"receipt_id":"log","trusted":false},""")
        )
        val harness = Harness(request)
        val result = harness.collect { completed(originalTargeted) }
        assertEquals(listOf(8), harness.limits())
        assertEquals(Json.parseToJsonElement("""{"a":[0]}"""), result["requirement_claims"])
    }

    @Test fun invalidOrCrossLinkedCorrectionsLeaveOnlyTheirOwnCriteriaOpen() = runBlocking {
        val harness = Harness(ciGaps())
        val broken = mappedCi.replace("21", "99").replace(""""d":[2]""", """"d":[1]""")
        val result = harness.collect { completed(if (it == 1) originalTargeted else broken) }
        assertEquals(2, harness.prompts.size)
        assertEquals(Json.parseToJsonElement("[$finding,$runFact]"), result["claims"])
        assertEquals(Json.parseToJsonElement("""{"a":[0],"b":[1]}"""), result["requirement_claims"])
        assertEquals(Json.parseToJsonElement("""{"b":{"verification_receipts":["run"]}}"""), result["acceptance"])
    }

    @Test fun reducedCapacityAndUntrustedReceiptsNarrowTheCorrection() = runBlocking {
        val request = ciGaps().let { it.copy(payload = it.payload.replace(""""run","trusted":true""", """"run","trusted":false""")) }
        val harness = Harness(request, initialMaxClaims = 2)
        val result = harness.collect {
            completed(if (it == 1) originalTargeted else """{"claims":[$jobFact],"requirement_claims":{"c":[0]}}""")
        }
        assertEquals(listOf(2, 1), harness.limits())
        assertEquals(Json.parseToJsonElement("""{"a":[0],"c":[1]}"""), result["requirement_claims"])
        assertEquals(Json.parseToJsonElement("""[{"id":"c","text":"Which job?"}]"""), harness.prompts.last()["requirements"])
    }

    @Test fun restartPreservesTheExactMultiCriterionReservationAndRejectsChangedScope() = runBlocking {
        val first = Harness(ciGaps())
        val stop = CancellationException("save the reserved correction")
        first.onSaved = { if (it["schema_repairs_reserved"] == JsonPrimitive(1)) throw stop }
        try {
            first.collect { completed(originalTargeted) }
            throw AssertionError("Expected interruption")
        } catch (cancelled: CancellationException) {
            assertSame(stop, cancelled)
        }
        val saved = requireNotNull(first.retained)
        val resumed = Harness(ciGaps()).also { it.retained = saved }
        val result = resumed.collect { completed(mappedCi) }
        assertEquals(listOf(3), resumed.limits())
        assertEquals(4, result.getValue("requirement_claims").jsonObject.size)
        val changed = Harness(ciGaps()).also { it.retained = JsonObject(saved + ("criterion_correction_sha256" to JsonPrimitive("0".repeat(64)))) }
        assertEquals("GITHUB_EXTRACTION_REPAIR_STATE_INVALID", failure { changed.collect { error("changed reservation dispatched") } }.code)
        assertTrue(changed.prompts.isEmpty())
        val legacy = Harness(ciGaps()).also { it.retained = JsonObject(saved - "criterion_correction_sha256") }
        legacy.collect { completed("""{"claims":[$runFact],"requirement_claims":{"b":[0]}}""") }
        assertEquals(listOf(2), legacy.limits())
        assertEquals(Json.parseToJsonElement("""[{"id":"b","text":"Which run?"}]"""), legacy.prompts.single()["requirements"])
    }

    @Test fun omittedCriterionWithReservedEvidenceGetsOneNarrowCorrection() = runBlocking {
        val harness = Harness(targetedRequest())
        val result = harness.collect { completed(if (it == 1) originalTargeted else correctedTargeted) }
        assertEquals(2, harness.prompts.size)
        assertEquals(listOf(8, 2), harness.limits())
        val narrowed = harness.prompts.last()
        assertEquals(Json.parseToJsonElement("""[{"id":"b","text":"Report new value"}]"""), narrowed["requirements"])
        assertEquals(1, (narrowed.getValue("criterion_evidence") as JsonArray).size)
        assertEquals(harness.prompts.first()["catalog"], narrowed["catalog"])
        assertEquals(Json.parseToJsonElement("""{"a":[0],"b":[1]}"""), result["requirement_claims"])
        assertEquals(Json.parseToJsonElement(finding), (result.getValue("claims") as JsonArray).first())
        assertEquals(Json.parseToJsonElement("""["Keep original question"]"""), result["questions"])
        assertEquals(Json.parseToJsonElement("""{"b":{"verification_receipts":["new"]}}"""), result["acceptance"])
        assertEquals(result, GitHubClaimBatches.validate(result, targetedRequest()))
    }

    @Test fun singleUnmappedCriterionCanUseReservedEvidenceWithoutRepeatingOtherFacts() = runBlocking {
        val original = targetedRequest()
        val payload = Json.parseToJsonElement(original.payload).jsonObject
        val isolated = GitHubClaimBatches.Request(
            JsonObject(
                payload + mapOf(
                    "requirements" to Json.parseToJsonElement("""[{"id":"b","text":"Report new value"}]"""),
                    "criterion_evidence" to JsonArray(
                        (payload.getValue("criterion_evidence") as JsonArray).filter {
                            it.jsonObject["requirement_id"] == JsonPrimitive("b")
                        }
                    )
                )
            ).toString(),
            setOf("b")
        )
        val harness = Harness(isolated)
        val unmapped = """{"claims":[$finding],"requirement_claims":{},"questions":["Keep original question"]}"""
        val result = harness.collect { completed(if (it == 1) unmapped else correctedTargeted) }
        assertEquals(2, harness.prompts.size)
        assertEquals(listOf(8, 2), harness.limits())
        assertEquals(Json.parseToJsonElement("""{"b":[1]}"""), result["requirement_claims"])
        assertEquals(Json.parseToJsonElement(finding), (result.getValue("claims") as JsonArray).first())
        assertEquals(Json.parseToJsonElement("""["Keep original question"]"""), result["questions"])
    }

    @Test fun whollyUnmappedBatchStillNeedsTrustedReservedEvidence() = runBlocking {
        val harness = Harness(targetedRequest())
        val unmapped = """{"claims":[$finding],"requirement_claims":{}}"""
        val result = harness.collect { completed(if (it == 1) unmapped else correctedTargeted) }
        assertEquals(2, harness.prompts.size)
        assertEquals(Json.parseToJsonElement("""{"b":[1]}"""), result["requirement_claims"])

        val untrusted = targetedRequest().let {
            it.copy(payload = it.payload.replace("""{"receipt_id":"new","trusted":true""", """{"receipt_id":"new","trusted":false"""))
        }
        val blocked = Harness(untrusted)
        val partial = blocked.collect { completed(unmapped) }
        assertEquals(1, blocked.prompts.size)
        assertEquals(JsonObject(emptyMap()), partial["requirement_claims"])
    }

    @Test fun omittedCriterionCorrectionResumesFromTheSameDurableReservation() = runBlocking {
        val first = Harness(targetedRequest())
        val interruption = CancellationException("stop after targeted reservation")
        first.onSaved = {
            if (it["schema_repairs_reserved"] == JsonPrimitive(1)) throw interruption
        }
        try {
            first.collect { completed(originalTargeted) }
            throw AssertionError("Expected interruption")
        } catch (cancelled: CancellationException) {
            assertSame(interruption, cancelled)
        }
        assertEquals(JsonPrimitive("CRITERION_MAPPING"), first.retained?.get("validation_stage"))
        val resumed = Harness(targetedRequest()).also { it.retained = first.retained }
        val result = resumed.collect { completed(correctedTargeted) }
        assertEquals(1, resumed.prompts.size)
        assertEquals(listOf(2), resumed.limits())
        assertEquals(Json.parseToJsonElement("""{"a":[0],"b":[1]}"""), result["requirement_claims"])
    }

    @Test fun explicitGapsAndUnreservedCriteriaDoNotSpendAnotherCorrection() = runBlocking {
        val harness = Harness(targetedRequest())
        val response = """{"claims":[$finding,{"kind":"not_measured","subject":"New value not established"}],"requirement_claims":{"a":[0],"b":[1]}}"""
        val result = harness.collect { completed(response) }
        assertEquals(1, harness.prompts.size)
        assertEquals(Json.parseToJsonElement("""{"a":[0],"b":[1]}"""), result["requirement_claims"])
    }

    @Test fun invalidTargetedValueCannotReplaceOriginalFindingsOrMappings() = runBlocking {
        val harness = Harness(targetedRequest())
        val result = harness.collect { completed(if (it == 1) originalTargeted else correctedTargeted.replace("44", "99")) }
        assertEquals(2, harness.prompts.size)
        assertEquals(Json.parseToJsonElement("[$finding]"), result["claims"])
        assertEquals(Json.parseToJsonElement("""{"a":[0]}"""), result["requirement_claims"])
        assertEquals(JsonObject(emptyMap()), result["acceptance"])
    }

    @Test fun recommendationRepairResumesWithoutRepeatingOrReplacingOriginalFindings() = runBlocking {
        val first = Harness(reviewRequest)
        val interrupted = CancellationException("interrupt after reservation")
        first.onSaved = {
            if (it["schema_repairs_reserved"] == JsonPrimitive(1)) throw interrupted
        }
        try {
            first.collect { completed(observationsOnly) }
            throw AssertionError("Expected interruption")
        } catch (cancelled: CancellationException) {
            assertSame(interrupted, cancelled)
        }
        val resumed = Harness(reviewRequest).also { it.retained = first.retained }
        val result = resumed.collect { completed(adviceOnly) }
        assertEquals(1, resumed.prompts.size)
        assertEquals(Json.parseToJsonElement("""{"f":[0],"r":[1]}"""), result["requirement_claims"])
        val changed = Harness(request()).also { it.retained = first.retained }
        assertEquals(1, (changed.collect { completed(valid) }.getValue("claims") as JsonArray).size)
    }

    @Test fun unusableAdviceLeavesTheOriginalFindingsOpenForIndependentVerification() = runBlocking {
        for (reply in listOf("{", "x".repeat(33_000), observationsOnly, valid.replace("43", "99"))) {
            val harness = Harness(reviewRequest)
            val result = harness.collect { completed(if (it == 1) observationsOnly else reply) }
            assertEquals(2, harness.prompts.size)
            assertEquals(Json.parseToJsonElement("[$finding]"), result["claims"])
            assertEquals(Json.parseToJsonElement("""{"f":[0],"r":[0]}"""), result["requirement_claims"])
        }
        val tight = Harness(reviewRequest).also { it.inputLimit = TextTokenEstimate.estimate(reviewRequest.payload) }
        val result = tight.collect { completed(observationsOnly) }
        assertEquals(1, tight.prompts.size)
        assertEquals(Json.parseToJsonElement("[$finding]"), result["claims"])
    }

    @Test fun aCorrectionCannotRemoveAnExplicitGapOrChangeAcceptanceForOtherRequirements() = runBlocking {
        val harness = Harness(reviewRequest)
        val gap = """{"claims":[{"kind":"not_measured","subject":"No advice available"}],"requirement_claims":{"f":[0],"r":[0]},"acceptance":{"f":{"test_receipts":["unrelated"]}}}"""
        val result = harness.collect { completed(if (it == 1) observationsOnly else gap) }
        assertEquals(Json.parseToJsonElement("""{"f":[0],"r":[1]}"""), result["requirement_claims"])
        assertEquals(JsonPrimitive("not_measured"), (result.getValue("claims") as JsonArray).last().jsonObject["kind"])
        assertEquals(JsonObject(emptyMap()), result["acceptance"])
        val saved = harness.checkpoints.first { it["attempt_state"] == JsonPrimitive("READY") }
        val damaged = Harness(reviewRequest).also {
            it.retained = JsonObject(saved + ("review_findings" to Json.parseToJsonElement(adviceOnly)))
        }
        assertEquals("GITHUB_EXTRACTION_REPAIR_STATE_INVALID", failure { damaged.collect { error("Damaged batch") } }.code)
    }

    @Test fun uncertainCorrectionRemainsBlockedAndNeverExposesFindingsInDiagnostics() = runBlocking {
        val harness = Harness(reviewRequest)
        val failed = failure {
            harness.collect { if (it == 1) completed(observationsOnly) else flowOf(ProviderEvent.Failed("transport interrupted", errorCode = "TRANSPORT_EOF")) }
        }
        assertEquals("TRANSPORT_EOF", failed.code)
        assertFalse(failed.observations.toString().contains("Keep this question"))
        assertEquals(2, harness.prompts.size)
        val resumed = Harness(reviewRequest).also { it.retained = harness.retained }
        assertEquals("GITHUB_EXTRACTION_REPAIR_STATE_INVALID", failure { resumed.collect { error("No replay") } }.code)
    }

    @Test fun resumedSingleClaimCanReceiveOneTargetedCorrectionWithoutChangingEvidence() = runBlocking {
        val original = request()
        val harness = Harness(original, initialMaxClaims = 1)
        val result = harness.collect { completed(if (it == 1) invalid else valid) }
        assertEquals(listOf(1, 1), harness.limits())
        assertEquals(JsonPrimitive(43), result.getValue("claims").let { it as JsonArray }.single().jsonObject["value"])
        assertEquals(Json.parseToJsonElement("""{"r":[0]}"""), result["requirement_claims"])
        val repaired = harness.prompts.last()
        assertTrue(repaired.getValue("format_correction").jsonPrimitive.content.contains("zero-based"))
        for (key in listOf("catalog", "requirements")) assertEquals(harness.prompts.first()[key], repaired[key])
        assertEquals(JsonPrimitive(1), harness.retained?.get("schema_repairs_reserved"))
        assertFalse(harness.checkpoints.toString().contains("Unverified candidate"))
        assertFalse(harness.checkpoints.toString().contains(invalid))
    }

    @Test fun completedSchemaFailuresExhaustOneDurableLadderAndCannotRestartIt() = runBlocking {
        val harness = Harness(request())
        val failed = failure { harness.collect { completed(unusable) } }
        assertEquals(listOf(8, 8), harness.limits())
        assertEquals("GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED", failed.code)
        assertEquals(JsonPrimitive(1), failed.observations?.get("claim_extraction_schema_repairs_reserved"))
        assertEquals(JsonPrimitive(true), harness.retained?.get("exhausted"))
        assertEquals(JsonPrimitive("CLAIM_RECORD"), failed.observations?.get("claim_extraction_validation_stage"))
        assertFalse(failed.repairAllowed)

        val resumed = Harness(harness.request).also { it.retained = harness.retained }
        val repeated = failure { resumed.collect { error("An exhausted repair cannot open a provider") } }
        assertEquals(failed.code, repeated.code)
        assertTrue(resumed.prompts.isEmpty())
        assertTrue(resumed.checkpoints.isEmpty())
    }

    @Test fun cancellationBeforeDispatchResumesTheReservedCorrectionWithoutRenewingIt() = runBlocking {
        val harness = Harness(request())
        var validations = 0
        val cancelled = CancellationException("owner cancelled before dispatch")
        harness.validate = { if (++validations == 2) throw cancelled }
        try {
            harness.collect { completed(invalid) }
            throw AssertionError("Expected cancellation")
        } catch (actual: CancellationException) {
            assertSame(cancelled, actual)
        }
        assertEquals(listOf(8), harness.limits())
        assertEquals(JsonPrimitive("READY"), harness.retained?.get("attempt_state"))
        val resumed = Harness(harness.request).also { it.retained = harness.retained }
        resumed.collect { completed(valid) }
        assertEquals(listOf(8), resumed.limits())
        assertEquals(JsonPrimitive(1), resumed.retained?.get("schema_repairs_reserved"))
        assertTrue("format_correction" in resumed.prompts.single())
    }

    @Test fun processInterruptionAfterDispatchAllowsOneExactReadOnlyRecovery() = runBlocking {
        for (interruptBeforeProvider in listOf(true, false)) {
            val harness = Harness(request())
            val cancelled = CancellationException("process interrupted")
            if (interruptBeforeProvider) {
                harness.onSaved = {
                    if (it["attempt_state"] == JsonPrimitive("IN_FLIGHT") && it["schema_repairs_reserved"] == JsonPrimitive(1)) throw cancelled
                }
            }
            try {
                harness.collect { if (it == 1) completed(invalid) else flow { throw cancelled } }
                throw AssertionError("Expected interruption")
            } catch (actual: CancellationException) {
                assertSame(cancelled, actual)
            }
            assertEquals(JsonPrimitive("IN_FLIGHT"), harness.retained?.get("attempt_state"))

            assertEquals(JsonPrimitive(true), harness.retained?.get("in_flight_recovery_eligible"))
            val legacy = Harness(harness.request).also {
                it.retained = JsonObject(requireNotNull(harness.retained) - "in_flight_recovery_eligible")
            }
            assertEquals("GITHUB_EXTRACTION_REPAIR_STATE_INVALID", failure { legacy.collect { error("Legacy state cannot authorize replay") } }.code)
            assertTrue(legacy.prompts.isEmpty())

            val resumed = Harness(harness.request).also { it.retained = harness.retained }
            resumed.collect { completed(valid) }
            assertEquals(listOf(8), resumed.limits())
            assertEquals(JsonPrimitive(true), resumed.retained?.get("in_flight_recovery_used"))
            assertEquals(JsonPrimitive(false), resumed.retained?.get("in_flight_recovery_eligible"))

            val retriedAgain = Harness(harness.request).also { it.retained = resumed.retained }
            val failed = failure { retriedAgain.collect { error("The bounded recovery allowance is exhausted") } }
            assertEquals("GITHUB_EXTRACTION_REPAIR_STATE_INVALID", failed.code)
            assertEquals(
                JsonPrimitive("SAVED_REPAIR_OUTCOME_UNKNOWN_RETRY_EXHAUSTED"),
                failed.observations?.get("claim_extraction_repair_blocker")
            )
            assertTrue(retriedAgain.prompts.isEmpty())
        }
    }

    @Test fun acceptedInterruptedExtractionCanStartOneFreshToolFreeAttempt() = runBlocking {
        val harness = Harness(request())
        val interrupted = ProviderEvent.Failed(
            "Accepted response interrupted",
            errorCode = "CONNECTION_ABORTED",
            invocationId = "initial-invocation",
            transportComplete = false,
            failureDetails = buildJsonObject {
                put("remote_acceptance", "YES")
                put("request_replay_allowed", false)
            }
        )
        val result = harness.collect {
            if (it == 1) flowOf(ProviderEvent.ThinkingDelta("partial reasoning"), interrupted) else completed(valid)
        }
        assertTrue(result.containsKey("claims"))
        assertEquals(listOf(8, 8), harness.limits())
        assertEquals(JsonPrimitive("IN_FLIGHT"), harness.checkpoints.first()["attempt_state"])
        assertEquals(JsonPrimitive(true), harness.retained?.get("stream_recovery_used"))
        assertEquals(harness.prompts.first(), harness.prompts.last())
    }

    @Test fun interruptedExtractionCannotRenewItsRecoveryOrReplayUnknownOutcomes() = runBlocking {
        val interrupted = ProviderEvent.Failed(
            "Accepted response interrupted",
            errorCode = "CONNECTION_ABORTED",
            failureDetails = buildJsonObject { put("remote_acceptance", "YES") }
        )
        val harness = Harness(request())
        val failed = failure { harness.collect { flowOf(interrupted) } }
        assertSame(interrupted, failed.providerFailure)
        assertEquals(listOf(8, 8), harness.limits())
        val resumed = Harness(harness.request).also { it.retained = harness.retained }
        assertEquals("GITHUB_EXTRACTION_REPAIR_STATE_INVALID", failure { resumed.collect { error("Accepted attempt must not be replayed") } }.code)
        assertTrue(resumed.prompts.isEmpty())
        for (details in listOf(
            buildJsonObject { put("remote_acceptance", "UNKNOWN") },
            buildJsonObject {
                put("remote_acceptance", "YES")
                put("requires_reconciliation", true)
            },
            buildJsonObject {
                put("remote_acceptance", "YES")
                put("automatic_retry_allowed", false)
            }
        )) {
            val blocked = Harness(request())
            failure { blocked.collect { flowOf(interrupted.copy(failureDetails = details)) } }
            assertEquals(listOf(8), blocked.limits())
        }
    }

    @Test fun thrownStreamCloseAfterOutputRecoversWithoutPublishingTheFragment() = runBlocking {
        val harness = Harness(request())
        val result = harness.collect {
            if (it == 1) {
                flow {
                    emit(ProviderEvent.TextDelta("{\"claims\":"))
                    throw java.nio.channels.ClosedChannelException()
                }
            } else {
                completed(valid)
            }
        }
        assertTrue(result.containsKey("claims"))
        assertEquals(listOf(8, 8), harness.limits())
        assertEquals(JsonPrimitive(true), harness.retained?.get("stream_recovery_used"))
    }

    @Test fun prematureEofRecoversOnlyAfterObservedOutput() = runBlocking {
        val harness = Harness(request())
        val result = harness.collect {
            if (it == 1) flowOf(ProviderEvent.TextDelta("{")) else completed(valid)
        }
        assertTrue(result.containsKey("claims"))
        assertEquals(listOf(8, 8), harness.limits())
        val empty = Harness(request())
        failure { empty.collect { flowOf() } }
        assertEquals(listOf(8), empty.limits())
    }

    @Test fun completedOutputReductionStillPermitsOneSchemaCorrectionAtTheMinimumSize() = runBlocking {
        val harness = Harness(request("🙂".repeat(700)))
        val limit = ProviderEvent.Failed("Output ceiling", errorCode = "OUTPUT_LIMIT", transportComplete = true)
        harness.collect {
            when (it) {
                1 -> flowOf(ProviderEvent.TextDelta("{"), limit, ProviderEvent.Completed)
                2 -> completed(invalid)
                else -> completed(valid)
            }
        }
        assertEquals(listOf(8, 1, 1), harness.limits())
        assertTrue(harness.prompts.last().getValue("candidate").jsonPrimitive.content.toByteArray().size <= 768)
        assertEquals(harness.prompts.first()["catalog"], harness.prompts.last()["catalog"])
        assertEquals(JsonPrimitive(true), harness.retained?.get("output_reduced"))
    }

    @Test fun unknownProviderOutcomesRemainOriginalFailuresAndBlockRepairReplay() = runBlocking {
        val original = ProviderEvent.Failed(
            "Inspect the original attempt",
            errorCode = "GATEWAY_OUTCOME_UNKNOWN",
            invocationId = "original-invocation",
            failureDetails = buildJsonObject { put("requires_reconciliation", true) }
        )
        val harness = Harness(request())
        val failed = failure { harness.collect { if (it == 1) completed(invalid) else flowOf(original, ProviderEvent.Completed) } }
        assertSame(original, failed.providerFailure)
        assertEquals(original.errorCode, failed.code)
        assertEquals(listOf(8, 8), harness.limits())
        assertFalse(failed.repairAllowed)
        assertEquals(JsonPrimitive(false), harness.retained?.get("in_flight_recovery_eligible"))
        val resumed = Harness(harness.request).also { it.retained = harness.retained }
        assertEquals("GITHUB_EXTRACTION_REPAIR_STATE_INVALID", failure { resumed.collect { error("Unknown outcomes cannot authorize replay") } }.code)
        assertTrue(resumed.prompts.isEmpty())
    }

    @Test fun providerFailuresAndUnexpectedOperationsNeverStartASchemaRepair() = runBlocking {
        val prohibited = ProviderEvent.Failed("Limit", errorCode = "OUTPUT_LIMIT", transportComplete = true, failureDetails = buildJsonObject { put("automatic_retry_allowed", false) })
        val streams = listOf(
            flowOf(prohibited, ProviderEvent.Completed),
            flowOf(ProviderEvent.Failed("Unknown", errorCode = "GATEWAY_OUTCOME_UNKNOWN")),
            flowOf(ProviderEvent.ToolCall("unexpected", "github_write", JsonObject(emptyMap())), ProviderEvent.TextDelta(valid), ProviderEvent.Completed)
        )
        for (stream in streams) {
            val harness = Harness(request())
            val failed = failure { harness.collect { stream } }
            assertEquals(listOf(8), harness.limits())
            assertFalse(failed.repairAllowed)
            assertEquals(JsonPrimitive("IN_FLIGHT"), harness.checkpoints.first()["attempt_state"])
            assertTrue(harness.retained?.get("attempt_state") in setOf(JsonPrimitive("IN_FLIGHT"), JsonPrimitive("BLOCKED")))
            val resumed = Harness(harness.request).also { it.retained = harness.retained }
            assertEquals("GITHUB_EXTRACTION_REPAIR_STATE_INVALID", failure { resumed.collect { error("Unsettled or blocked attempt must not be replayed") } }.code)
            assertTrue(resumed.prompts.isEmpty())
        }
    }

    @Test fun minimumClaimOutputLimitRetainsItsDiagnosisWithoutRedispatchAfterRestart() = runBlocking {
        val harness = Harness(request())
        val limited = ProviderEvent.Failed("Output ceiling", errorCode = "OUTPUT_LIMIT", transportComplete = true)
        val failed = failure {
            harness.collect { flowOf(ProviderEvent.TextDelta("{"), limited, ProviderEvent.Completed) }
        }
        assertSame(limited, failed.providerFailure)
        assertEquals("GITHUB_EXTRACTION_OUTPUT_LIMIT", failed.code)
        assertFalse(failed.repairAllowed)
        assertEquals(listOf(8, 1), harness.limits())
        assertEquals(JsonPrimitive("OUTPUT_LIMIT_EXHAUSTED"), harness.retained?.get("attempt_state"))
        val resumed = Harness(harness.request).also { it.retained = harness.retained }
        val repeated = failure { resumed.collect { error("An unchanged exhausted batch cannot reopen a provider") } }
        assertEquals(failed.code, repeated.code)
        assertEquals(JsonPrimitive(1), repeated.observations?.get("claim_extraction_max_claims"))
        assertEquals(JsonPrimitive("MINIMUM_CLAIM_OUTPUT_LIMIT"), repeated.observations?.get("claim_extraction_repair_blocker"))
        assertEquals(JsonPrimitive(false), repeated.observations?.get("retryable_without_new_input"))
        assertEquals("UPDATE_OUTPUT_CAPACITY_OR_REMAINING_REQUEST", GitHubClaimExtraction.outputLimitRecovery(repeated.observations))
        assertFalse(repeated.repairAllowed)
        assertTrue(resumed.prompts.isEmpty())
        assertTrue(resumed.checkpoints.isEmpty())
    }

    @Test fun explicitLargerAllowanceRecoversTheSameExhaustedBatchOnce() = runBlocking {
        val harness = Harness(request()).also { it.outputAllowance = 1536 }
        val limited = ProviderEvent.Failed("Output ceiling", errorCode = "OUTPUT_LIMIT", transportComplete = true)
        fun limit() = flowOf(ProviderEvent.TextDelta("{"), limited, ProviderEvent.Completed)
        assertEquals("GITHUB_EXTRACTION_OUTPUT_LIMIT", failure { harness.collect { limit() } }.code)
        val exhausted = harness.retained
        assertEquals(JsonPrimitive(1536), exhausted?.get("output_capacity_at_exhaustion"))
        for ((allow, capacity) in listOf(false to 4096, true to 1536, true to 1024, true to null)) {
            val blocked = Harness(harness.request).also {
                it.retained = exhausted
                it.outputAllowance = capacity
                it.allowCapacityRecovery = allow
            }
            assertEquals("GITHUB_EXTRACTION_OUTPUT_LIMIT", failure { blocked.collect { error("Recovery requires an explicit larger allowance") } }.code)
            assertTrue(blocked.prompts.isEmpty())
        }
        val successful = Harness(harness.request).also {
            it.retained = exhausted
            it.outputAllowance = 4096
            it.allowCapacityRecovery = true
        }
        val delivered = successful.collect { completed(valid) }
        assertEquals(listOf(1), successful.limits())
        assertEquals(JsonPrimitive(43), delivered.getValue("claims").let { it as JsonArray }.single().jsonObject["value"])
        assertEquals(JsonPrimitive(true), successful.retained?.get("capacity_recovery_used"))

        val resumed = Harness(harness.request).also {
            it.retained = exhausted
            it.outputAllowance = 4096
            it.allowCapacityRecovery = true
        }
        assertEquals("GITHUB_EXTRACTION_OUTPUT_LIMIT", failure { resumed.collect { limit() } }.code)
        assertEquals(listOf(1), resumed.limits())
        assertEquals(JsonPrimitive(true), resumed.retained?.get("capacity_recovery_used"))
        assertEquals(JsonPrimitive(4096), resumed.retained?.get("output_capacity_at_exhaustion"))
        val again = Harness(harness.request).also {
            it.retained = resumed.retained
            it.outputAllowance = 8192
            it.allowCapacityRecovery = true
        }
        assertEquals("GITHUB_EXTRACTION_OUTPUT_LIMIT", failure { again.collect { error("One recovery cannot be renewed") } }.code)
        assertTrue(again.prompts.isEmpty())
    }

    @Test fun capacityRecoveryCannotReplayUnsettledDispatchOrUseDecreasedAllowance() = runBlocking {
        val original = request()
        val limited = ProviderEvent.Failed("Output ceiling", errorCode = "OUTPUT_LIMIT", transportComplete = true)
        val harness = Harness(original).also { it.outputAllowance = 1536 }
        failure { harness.collect { flowOf(ProviderEvent.TextDelta("{"), limited, ProviderEvent.Completed) } }
        val exhausted = harness.retained
        val cancelled = CancellationException("capacity recovery interrupted")
        val resumed = Harness(original).also {
            it.retained = exhausted
            it.outputAllowance = 4096
            it.allowCapacityRecovery = true
            it.onSaved = { saved -> if (saved["attempt_state"] == JsonPrimitive("READY")) throw cancelled }
        }
        try {
            resumed.collect { error("No provider should be opened before the reserve is saved") }
            throw AssertionError("Expected cancellation")
        } catch (actual: CancellationException) {
            assertSame(cancelled, actual)
        }
        val ready = resumed.retained
        assertEquals(JsonPrimitive(true), ready?.get("capacity_recovery_used"))
        val decreased = Harness(original).also {
            it.retained = ready
            it.outputAllowance = 1536
            it.allowCapacityRecovery = true
        }
        assertEquals("GITHUB_EXTRACTION_OUTPUT_LIMIT", failure { decreased.collect { error("The capacity increase no longer applies") } }.code)
        val uncertain = ProviderEvent.Failed("Unknown result", errorCode = "GATEWAY_OUTCOME_UNKNOWN")
        val admitted = Harness(original).also {
            it.retained = ready
            it.outputAllowance = 4096
            it.allowCapacityRecovery = true
        }
        assertSame(uncertain, failure { admitted.collect { flowOf(uncertain) } }.providerFailure)
        val blocked = Harness(original).also {
            it.retained = admitted.retained
            it.outputAllowance = 8192
            it.allowCapacityRecovery = true
        }
        assertEquals("GITHUB_EXTRACTION_REPAIR_STATE_INVALID", failure { blocked.collect { error("Unknown dispatch cannot be replayed") } }.code)
        assertTrue(blocked.prompts.isEmpty())
    }

    @Test fun outputReductionUnknownOutcomeCannotDispatchAgainAfterRestart() = runBlocking {
        val uncertain = ProviderEvent.Failed(
            "Inspect the original reduced attempt",
            errorCode = "GATEWAY_OUTCOME_UNKNOWN",
            invocationId = "original-reduced-invocation",
            failureDetails = buildJsonObject { put("requires_reconciliation", true) }
        )
        val outputLimit = ProviderEvent.Failed("Output ceiling", errorCode = "OUTPUT_LIMIT", transportComplete = true)
        val harness = Harness(request())
        val failed = failure {
            harness.collect {
                if (it == 1) flowOf(ProviderEvent.TextDelta("{"), outputLimit, ProviderEvent.Completed) else flowOf(uncertain, ProviderEvent.Completed)
            }
        }
        assertSame(uncertain, failed.providerFailure)
        assertEquals(listOf(8, 1), harness.limits())
        assertFalse(failed.repairAllowed)
        assertEquals(JsonPrimitive("IN_FLIGHT"), harness.retained?.get("attempt_state"))
        val resumed = Harness(harness.request).also { it.retained = harness.retained }
        val blocked = failure { resumed.collect { error("An unsettled output reduction cannot dispatch again") } }
        assertEquals("GITHUB_EXTRACTION_REPAIR_STATE_INVALID", blocked.code)
        assertTrue(resumed.prompts.isEmpty())
    }

    @Test fun outputReductionInterruptionAfterReservationCannotReopenTheSavedPayload() = runBlocking {
        for (interruptBeforeProvider in listOf(true, false)) {
            val harness = Harness(request())
            val cancelled = CancellationException("output reduction interrupted")
            val outputLimit = ProviderEvent.Failed("Output ceiling", errorCode = "OUTPUT_LIMIT", transportComplete = true)
            if (interruptBeforeProvider) {
                harness.onSaved = {
                    if (it["attempt_state"] == JsonPrimitive("IN_FLIGHT") && it["output_reduced"] == JsonPrimitive(true)) throw cancelled
                }
            }
            try {
                harness.collect {
                    if (it == 1) flowOf(ProviderEvent.TextDelta("{"), outputLimit, ProviderEvent.Completed) else flow { throw cancelled }
                }
                throw AssertionError("Expected interruption")
            } catch (actual: CancellationException) {
                assertSame(cancelled, actual)
            }
            assertEquals(JsonPrimitive("IN_FLIGHT"), harness.retained?.get("attempt_state"))
            assertEquals(JsonPrimitive(0), harness.retained?.get("schema_repairs_reserved"))
            val resumed = Harness(harness.request).also { it.retained = harness.retained }
            assertEquals("GITHUB_EXTRACTION_REPAIR_STATE_INVALID", failure { resumed.collect { error("Inspect the saved dispatch first") } }.code)
            assertTrue(resumed.prompts.isEmpty())
        }
    }

    @Test fun knownRejectedOutputReductionKeepsItsSingleWaitAcrossRestart() = runBlocking {
        val rejected = ProviderEvent.Failed(
            "Known rejected rate limit",
            errorCode = "429",
            providerLimit = ProviderLimitDecision("OPENROUTER", "selected", "model", 1000, "scope", "RATE_LIMIT", true, httpStatus = 429),
            failureDetails = buildJsonObject {
                put("remote_acceptance", "NO")
                put("request_replay_allowed", true)
            }
        )
        val outputLimit = ProviderEvent.Failed("Output ceiling", errorCode = "OUTPUT_LIMIT", transportComplete = true)
        val harness = Harness(request())
        val cancelled = CancellationException("interrupted after known rejection")
        harness.onSaved = { if (it["rejection_wait_used"] == JsonPrimitive(true)) throw cancelled }
        try {
            harness.collect { if (it == 1) flowOf(ProviderEvent.TextDelta("{"), outputLimit, ProviderEvent.Completed) else flowOf(rejected) }
            throw AssertionError("Expected interruption")
        } catch (actual: CancellationException) {
            assertSame(cancelled, actual)
        }
        assertEquals(JsonPrimitive("READY"), harness.retained?.get("attempt_state"))
        val resumed = Harness(harness.request).also { it.retained = harness.retained }
        assertSame(rejected, failure { resumed.collect { flowOf(rejected) } }.providerFailure)
        assertEquals(listOf(1), resumed.limits())
        assertEquals(JsonPrimitive("READY"), resumed.retained?.get("attempt_state"))
        val again = Harness(harness.request).also { it.retained = resumed.retained }
        again.collect { completed(valid) }
        assertEquals(listOf(1), again.limits())
        assertEquals(JsonPrimitive(0), again.retained?.get("schema_repairs_reserved"))
        assertEquals(JsonPrimitive(true), again.retained?.get("rejection_wait_used"))
    }

    @Test fun aCorrectionThatDoesNotFitCannotBeDiscardedOrRenewItsAllowance() = runBlocking {
        val original = request()
        val harness = Harness(original).also { it.inputLimit = TextTokenEstimate.estimate(original.payload) }
        val failed = failure { harness.collect { completed(invalid) } }
        assertEquals("GITHUB_EXTRACTION_INPUT_LIMIT", failed.code)
        assertEquals(listOf(8), harness.limits())
        assertEquals(JsonPrimitive("INPUT_LIMIT"), failed.observations?.get("claim_extraction_repair_blocker"))
        assertFalse(failed.repairAllowed)
        val checkpoint = harness.retained
        val resumed = Harness(original).also {
            it.retained = checkpoint
            it.inputLimit = harness.inputLimit
        }
        assertEquals("GITHUB_EXTRACTION_INPUT_LIMIT", failure { resumed.collect { error("The correction must fit before dispatch") } }.code)
        assertEquals(checkpoint, resumed.retained)
        assertTrue(resumed.prompts.isEmpty())
        resumed.inputLimit = 8192
        resumed.collect { completed(valid) }
        assertEquals(listOf(8), resumed.limits())
        assertEquals(JsonPrimitive(1), resumed.retained?.get("schema_repairs_reserved"))
    }

    @Test fun oneKnownRejectedWaitIsRetainedAcrossRestartWithoutRenewingTheWaitOrSchemaAllowance() = runBlocking {
        val rejected = ProviderEvent.Failed(
            "Known rejected rate limit",
            errorCode = "429",
            providerLimit = ProviderLimitDecision("OPENROUTER", "selected", "model", 1000, "scope", "RATE_LIMIT", true, httpStatus = 429),
            failureDetails = buildJsonObject {
                put("remote_acceptance", "NO")
                put("request_replay_allowed", true)
            }
        )
        val harness = Harness(request())
        val cancelled = CancellationException("interrupted after rejection reservation")
        harness.onSaved = { if (it["rejection_wait_used"] == JsonPrimitive(true)) throw cancelled }
        try {
            harness.collect { if (it == 1) completed(invalid) else flowOf(rejected) }
            throw AssertionError("Expected interruption")
        } catch (actual: CancellationException) {
            assertSame(cancelled, actual)
        }
        assertEquals(JsonPrimitive("READY"), harness.retained?.get("attempt_state"))
        val resumed = Harness(harness.request).also { it.retained = harness.retained }
        val failed = failure { resumed.collect { flowOf(rejected) } }
        assertSame(rejected, failed.providerFailure)
        assertEquals(listOf(8), resumed.limits())
        assertEquals(JsonPrimitive(true), resumed.retained?.get("rejection_wait_used"))
        assertEquals(JsonPrimitive("READY"), resumed.retained?.get("attempt_state"))
        val again = Harness(harness.request).also { it.retained = resumed.retained }
        again.collect { completed(valid) }
        assertEquals(listOf(8), again.limits())
        assertEquals(JsonPrimitive(1), again.retained?.get("schema_repairs_reserved"))
        assertEquals(JsonPrimitive(true), again.retained?.get("rejection_wait_used"))
    }

    @Test fun onlyChangedPayloadOrSchemaBindingCanResetTheRepairAllowance() = runBlocking {
        val original = request()
        val harness = Harness(original)
        failure { harness.collect { completed(unusable) } }
        val saved = requireNotNull(harness.retained)
        val changed = Harness(request("Changed selected candidate")).also { it.retained = saved }
        changed.collect { completed(valid) }
        assertEquals(listOf(8), changed.limits())
        assertEquals(JsonPrimitive("IN_FLIGHT"), changed.checkpoints.single()["attempt_state"])

        for (damaged in listOf(JsonObject(saved + ("schema_repairs_reserved" to JsonPrimitive("3"))), JsonObject(saved - "attempt_state"))) {
            val resumed = Harness(original).also { it.retained = damaged }
            assertEquals("GITHUB_EXTRACTION_REPAIR_STATE_INVALID", failure { resumed.collect { error("Malformed state cannot reset the repair allowance") } }.code)
            assertTrue(resumed.prompts.isEmpty())
        }
    }

    @Test fun unchangedPlanRejectsMalformedOrMisdirectedCheckpointRowsWithoutLosingOtherBatches() {
        val original = request()
        val saved = GitHubClaimRepair(original).checkpoint()
        assertEquals(saved, GitHubClaimRepair.retained(original, JsonArray(listOf(JsonNull, saved)), 1, 2, samePlan = true))
        assertEquals(saved, GitHubClaimRepair.retained(original, JsonArray(listOf(saved)), 1, 2, samePlan = false))
        for (rows in listOf(JsonPrimitive("malformed"), JsonArray(emptyList()), JsonArray(listOf(JsonObject(emptyMap()))))) {
            val retained = GitHubClaimRepair.retained(original, rows, 0, 1, samePlan = true)
            val actual = runCatching { GitHubClaimRepair(original, retained).request() }.exceptionOrNull() as GitHubClaimExtraction.Failure
            assertEquals("GITHUB_EXTRACTION_REPAIR_STATE_INVALID", actual.code)
        }
        assertEquals(null, GitHubClaimRepair.retained(request("Changed payload"), JsonArray(listOf(saved)), 0, 1, samePlan = false))
        for (index in listOf(-1, 1, Int.MAX_VALUE)) {
            val retained = GitHubClaimRepair.retained(original, JsonArray(listOf(saved)), index, 1, samePlan = true)
            val failure = runCatching { GitHubClaimRepair(original, retained).request() }.exceptionOrNull() as GitHubClaimExtraction.Failure
            assertEquals("GITHUB_EXTRACTION_REPAIR_STATE_INVALID", failure.code)
            assertEquals(JsonPrimitive("SAVED_REPAIR_STATE_MALFORMED"), failure.observations?.get("claim_extraction_repair_blocker"))
            assertFalse(failure.repairAllowed)
        }
    }
}
