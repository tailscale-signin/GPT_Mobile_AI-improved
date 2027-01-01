package dev.chungjungsoo.gptmobile.data.context

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestDispatchContextTest {
    private val runtime = RuntimeFingerprint("connection", "route", "credential", "model", "model", "epoch", "template", "allocation")
    private val receipt = RequestAdmission.prepare("payload", "primary", CapacitySnapshot(runtime, 10000), RequestMeasurement(1, 1, TokenMeasurementKind.UTF8_ESTIMATE), 1, "permissions").receipt

    @Test fun searchEvidenceBindsEachFinalRequestAndDoesNotEquateSerializationWithTransmission() {
        val record = "[S1] https://publisher.example/report\nOrion did not win.\n"
        val source = dev.chungjungsoo.gptmobile.data.network.SearchEvidenceSource.capture("S1", "https://publisher.example/report", "Orion did not win.", "Orion did not win.", "PAGE_EXCERPT", true, record)
        val context = RequestDispatchContext(emptySet(), searchTrace = dev.chungjungsoo.gptmobile.data.network.SearchEvidenceDispatch(listOf(source)))
        val payload = """{"messages":[{"role":"user","content":${JsonPrimitive(record)}}]}"""
        context.serialized(payload, receipt.copy(physicalAttemptId = "search-attempt-1"))
        context.armHttp()
        fun attempts() = requireNotNull(context.searchDeliveryEvidence())["attempts"] as kotlinx.serialization.json.JsonArray
        assertEquals(JsonPrimitive(true), attempts().first().jsonObject["serialized_evidence_complete"])
        assertEquals(JsonPrimitive("TRANSMISSION_UNVERIFIED"), attempts().first().jsonObject["transport"])
        requireNotNull(context.takeHttpTrace()).mark(dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.REQUEST_BODY_END)
        context.serialized("""{"messages":[{"role":"user","content":"Source omitted"}]}""", receipt.copy(physicalAttemptId = "search-attempt-2"))
        context.armHttp()
        assertEquals(JsonPrimitive("REQUEST_BODY_SENT"), attempts().first().jsonObject["transport"])
        assertEquals(JsonPrimitive(false), attempts().last().jsonObject["serialized_evidence_complete"])
        assertEquals(JsonPrimitive("TRANSMISSION_UNVERIFIED"), attempts().last().jsonObject["transport"])
        assertFalse(context.searchDeliveryEvidence().toString().contains("Orion"))
        assertFalse(context.searchDeliveryEvidence().toString().contains("publisher.example"))
        repeat(RequestDispatchContext.MAX_RETAINED_REQUEST_SETTINGS) { context.serialized(payload, receipt.copy(physicalAttemptId = "more-$it")) }
        assertEquals(RequestDispatchContext.MAX_RETAINED_REQUEST_SETTINGS, attempts().size)
        assertEquals(JsonPrimitive(2), context.searchDeliveryEvidence()?.get("attempts_omitted"))
    }

    @Test fun requiredSearchEvidenceIsCheckedWithoutDiagnosticTracingAndResetForEachAttempt() {
        val record = "[S1] https://publisher.example/report\nRetained passage.\n"
        val source = dev.chungjungsoo.gptmobile.data.network.SearchEvidenceSource.capture("S1", "https://publisher.example/report", "Retained passage.", "Retained passage.", "PAGE_EXCERPT", true, record)
        val context = RequestDispatchContext(
            emptySet(),
            requiredSearchTrace = dev.chungjungsoo.gptmobile.data.network.SearchEvidenceDispatch(listOf(source))
        )
        val payload = """{"messages":[{"role":"user","content":${JsonPrimitive(record)}}]}"""
        assertFalse(context.requiredSearchEvidenceSerialized)
        context.serialized(payload, receipt.copy(physicalAttemptId = "complete"))
        assertTrue(context.requiredSearchEvidenceSerialized)
        assertEquals(null, context.searchDeliveryEvidence())
        context.serialized("""{"messages":[{"role":"user","content":"Trimmed"}]}""", receipt.copy(physicalAttemptId = "trimmed"))
        assertFalse(context.requiredSearchEvidenceSerialized)
        context.serialized(payload, receipt.copy(physicalAttemptId = null))
        assertFalse(context.requiredSearchEvidenceSerialized)
    }

    @Test fun rejectedPhysicalRoundRemainsSeparateFromAnEarlierDispatchedRoundAndContainsNoPayload() {
        val context = RequestDispatchContext(emptySet(), "rejected-native", "invocation")
        context.serialized("earlier", receipt.copy(physicalAttemptId = "earlier-round"))
        val payload = "private user source and tool schema ".repeat(500)
        val measured = RequestAdmission.estimate(payload)
        val budget = PromptBudgets.capture(payload, measured, 512, 8192, "template", toolResultReserveTokens = 2000)
        val failure = runCatching { RequestAdmission.prepare(payload, "primary", CapacitySnapshot(runtime, 8192, provenance = CapacityProvenance.VERIFIED_ROUTE), measured, 512, "permissions", promptBudget = budget) }.exceptionOrNull() as RequestCapacityException
        val rejected = RequestRejectionReceipt.capture(payload, runtime, "permissions", 2, 3, true, failure)
        context.rejected(rejected, "primary")
        assertEquals(1, context.receipts.size)
        assertEquals(2L, context.rejectedRequestReceipts.single().physicalRound)
        assertTrue(context.rejectedRequestReceipts.single().earlierRoundDispatched)
        assertFalse(context.rejectedRequestReceipts.single().dispatched)
        assertEquals(CapacityProvenance.VERIFIED_ROUTE, rejected.capacityProvenance)
        assertFalse(Json.encodeToString(rejected).contains("private user source"))
        assertFalse(context.provenEntirelyUnsent())
        val entirelyUnsent = RequestDispatchContext(emptySet())
        entirelyUnsent.rejected(rejected.copy(physicalRound = 1, earlierRoundDispatched = false), "primary")
        assertTrue(entirelyUnsent.provenEntirelyUnsent())
        val callerCompactions = mutableListOf("original_projection")
        val independentlyRetained = RequestDispatchContext(emptySet())
        independentlyRetained.rejected(rejected.copy(promptBudget = rejected.promptBudget.copy(deliberateCompactions = callerCompactions)), "primary")
        callerCompactions += "later_projection"
        assertEquals(listOf("original_projection"), independentlyRetained.rejectedRequestReceipts.single().promptBudget.deliberateCompactions)
        repeat(70) { context.rejected(rejected.copy(candidateOrdinal = it + 4L), "primary") }
        assertEquals(RequestDispatchContext.MAX_RETAINED_REQUEST_SETTINGS, context.rejectedRequestReceipts.size)
        assertEquals(7L, context.omittedRejectedRequestReceipts)
        assertEquals(73L, context.latestRejectedRequestReceipt?.candidateOrdinal)
        repeat(70) { entirelyUnsent.rejected(rejected.copy(physicalRound = 1, candidateOrdinal = it + 4L, earlierRoundDispatched = false), "primary") }
        entirelyUnsent.rejected(rejected.copy(physicalRound = 2, candidateOrdinal = 74), "primary")
        assertFalse(entirelyUnsent.provenEntirelyUnsent())
        assertEquals(2L, entirelyUnsent.latestRejectedRequestReceipt?.physicalRound)
    }

    @Test fun sourceInclusionRequiresTheAllowedFinalSerializerAndTheSamePhysicalHttpAttempt() {
        val sha = "a".repeat(40)
        val page = Json.parseToJsonElement("""{"schema":"github.operation.v1","operation":"github_read","source_page":true,"commit_sha":"$sha","items":[{"path":"private/file","sha":"$sha","start_line":1,"content":"sample"}]}""").jsonObject
        val call = dev.chungjungsoo.gptmobile.data.agent.ProviderEvent.ToolCall("call", "github_read", kotlinx.serialization.json.JsonObject(emptyMap()))
        val result = dev.chungjungsoo.gptmobile.data.agent.AgentToolResult("call", dev.chungjungsoo.gptmobile.data.agent.ToolResultContent.Json(page), false)
        val exchange = dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange(listOf(call), listOf(result))
        val context = RequestDispatchContext(emptySet(), sourceTrace = dev.chungjungsoo.gptmobile.data.network.GitHubSourceDispatchTrace.capture(listOf(exchange)))
        val payload = """{"messages":[{"role":"tool","tool_call_id":"call","content":${JsonPrimitive(page.toString())}}]}"""
        context.serialized(payload, receipt.copy(physicalAttemptId = "private"), inspectGitHubSource = false)
        assertEquals(null, context.sourceDeliveryEvidence())
        context.serialized(payload, receipt.copy(physicalAttemptId = "generation"), inspectGitHubSource = true)
        context.armHttp()
        fun attempt() = (requireNotNull(context.sourceDeliveryEvidence())["attempts"] as kotlinx.serialization.json.JsonArray).single().jsonObject
        assertEquals(JsonPrimitive("generation"), attempt()["physical_attempt_id"])
        assertEquals(JsonPrimitive("TRANSMISSION_UNVERIFIED"), attempt()["transport"])
        requireNotNull(context.takeHttpTrace()).mark(dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.REQUEST_BODY_END)
        assertEquals(JsonPrimitive("REQUEST_BODY_SENT"), attempt()["transport"])
        assertFalse(attempt().toString().contains("private"))
    }

    @Test fun queuePollOwnsItsTransportEvidenceWithoutChangingSubmittedInferenceReceipts() {
        val research = dev.chungjungsoo.gptmobile.data.research.ResearchStageTrace("root", "stage", "attempt")
        for (observer in listOf(null, research)) {
            val context = RequestDispatchContext(emptySet(), researchTrace = observer)
            context.receipts += receipt.copy(physicalAttemptId = "generation-post")
            context.armHttp()
            val post = requireNotNull(context.takeHttpTrace())
            post.mark(dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.HTTP_CALL_START)
            post.mark(dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.REQUEST_BODY_END)
            assertTrue(requireNotNull(context.latestHttpAttemptEvidence()).requestBodyCompleted)
            context.armQueuePoll("private-job")
            val poll = requireNotNull(context.takeHttpTrace())
            assertTrue(poll !== post)
            poll.mark(dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.HTTP_CALL_START)
            poll.phase(dev.chungjungsoo.gptmobile.data.network.HttpAttemptPhase.CONNECTING)
            poll.phase(dev.chungjungsoo.gptmobile.data.network.HttpAttemptPhase.TLS_HANDSHAKE)
            poll.failed(javax.net.ssl.SSLProtocolException("private endpoint"))
            val current = requireNotNull(context.latestHttpAttemptEvidence())
            assertEquals(dev.chungjungsoo.gptmobile.data.network.HttpAttemptPhase.TLS_HANDSHAKE, current.phase)
            assertFalse(current.requestBodyCompleted)
            assertTrue(post.evidence().requestBodyCompleted)
            assertFalse(context.provenEntirelyUnsent())
            assertTrue(context.provenUnsentAttemptIds().isEmpty())
            assertEquals(listOf("generation-post"), context.receipts.map { it.physicalAttemptId })
            // A consumed ticket does not erase the active physical observation.
            assertEquals(null, context.takeHttpTrace())
            assertEquals(current, context.latestHttpAttemptEvidence())
            context.receipts += receipt.copy(physicalAttemptId = null)
            context.armHttp()
            assertEquals(null, context.latestHttpAttemptEvidence())
        }
    }

    @Test fun physicalAttemptsKeepTheirOwnAdmittedProfileSnapshotsWithoutRetainingSecretsOrPromptBytes() {
        val context = RequestDispatchContext(emptySet())
        var config = dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig(
            "https://private.example/v1",
            "secret-credential",
            profileRevision = "a".repeat(64),
            configuredProfileReasoning = true,
            allowReasoning = true
        )
        context.serialized("""{"reasoning":{"effort":"high"},"input":"secret-prompt","token":"secret-credential"}""", receipt.copy(physicalAttemptId = "attempt-a", outputTokens = 90), config)
        val firstSnapshot = context.serializedRequestSettings.single()
        config = config.copy(profileRevision = "b".repeat(64), configuredProfileReasoning = false, allowReasoning = false, reasoningMode = ReasoningMode.OFF)
        context.serialized("""{"generationConfig":{"thinkingConfig":{"includeThoughts":false}},"contents":"changed-secret-prompt"}""", receipt.copy(physicalAttemptId = "attempt-b", outputTokens = 40), config)
        val snapshots = context.serializedRequestSettings
        assertEquals(firstSnapshot, snapshots.first())
        assertEquals(listOf(JsonPrimitive("attempt-a"), JsonPrimitive("attempt-b")), snapshots.map { it["physical_attempt_id"] })
        assertEquals(listOf(JsonPrimitive(90), JsonPrimitive(40)), snapshots.map { it["serialized_output_tokens"] })
        val settings = snapshots.map { it.getValue("settings").jsonObject }
        assertEquals(listOf(JsonPrimitive("a".repeat(64)), JsonPrimitive("b".repeat(64))), settings.map { it["profile_revision"] })
        assertEquals(listOf(JsonPrimitive(true), JsonPrimitive(false)), settings.map { it["configured_profile_reasoning"] })
        assertEquals(listOf(JsonPrimitive("reasoning.effort=high"), JsonPrimitive("generationConfig.thinkingConfig.includeThoughts=false")), settings.map { it["serialized_control"] })
        assertTrue(settings.all { it["effective_reasoning"] == JsonNull && it["effective_settings_source"] == JsonPrimitive("NOT_MEASURED") })
        assertTrue(snapshots.all { it["evidence_scope"] == JsonPrimitive("ADMITTED_REQUEST") })
        assertTrue(listOf("secret", "private.example", "contents", "input").none { it in snapshots.toString() })
        context.serialized("{}", receipt, config.copy(profileRevision = null))
        assertEquals(2, context.serializedRequestSettings.size)
    }

    @Test fun excessiveRetriesBoundSettingsWithoutOverwritingEarlierAttemptsOrHidingTheLatestSnapshot() {
        val context = RequestDispatchContext(emptySet())
        val config = dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig("https://private.example", "secret", profileRevision = "a".repeat(64))
        repeat(RequestDispatchContext.MAX_RETAINED_REQUEST_SETTINGS + 3) { attempt ->
            context.serialized("{}", receipt.copy(physicalAttemptId = "attempt-$attempt"), config)
        }
        assertEquals(RequestDispatchContext.MAX_RETAINED_REQUEST_SETTINGS, context.serializedRequestSettings.size)
        assertEquals(JsonPrimitive("attempt-0"), context.serializedRequestSettings.first()["physical_attempt_id"])
        assertEquals(3L, context.omittedSerializedRequestSettings)
        assertEquals(JsonPrimitive("attempt-${RequestDispatchContext.MAX_RETAINED_REQUEST_SETTINGS + 2}"), context.latestSerializedRequestSettings?.get("physical_attempt_id"))
    }

    @Test fun privateFinalWireRejectionProvesOnlyUnsentRequestsAndPreservesEarlierAttempts() {
        val proof = dev.chungjungsoo.gptmobile.data.privacy.PrivateDispatchContext.Builder(7, emptySet()).seal()
        val rejected = try {
            proof.validate("""{"messages":[{"content":"Public task"}]}""", ":privacy-8")
            error("Expected changed privacy authority to reject")
        } catch (rejected: dev.chungjungsoo.gptmobile.data.privacy.PrivateDispatchRejected) {
            rejected.receipt
        }
        val unsent = RequestDispatchContext(emptySet())
        unsent.privacyValidated(rejected, proof)
        assertTrue(unsent.provenEntirelyUnsent())
        assertTrue(unsent.receipts.isEmpty())
        val uncertainEarlierAttempt = RequestDispatchContext(emptySet())
        uncertainEarlierAttempt.receipts += receipt.copy(physicalAttemptId = "earlier-physical-attempt")
        uncertainEarlierAttempt.privacyValidated(rejected, proof)
        assertFalse(uncertainEarlierAttempt.provenEntirelyUnsent())
        assertEquals("earlier-physical-attempt", uncertainEarlierAttempt.receipts.single().physicalAttemptId)
    }

    @Test fun privateEvidenceKeepsEachPhysicalAttemptBoundedAndStreamsJoinItsRequest() {
        val context = RequestDispatchContext(emptySet())
        val proof = dev.chungjungsoo.gptmobile.data.privacy.PrivateDispatchContext.Builder(1, emptySet()).seal()
        val validation = proof.validate("""{"messages":[{"content":"Public task"}]}""", ":privacy-1")
        repeat(RequestDispatchContext.MAX_RETAINED_REQUEST_SETTINGS + 2) { index ->
            context.privacyValidated(kotlinx.serialization.json.JsonObject(validation + ("physical_attempt_id" to JsonPrimitive("attempt-$index"))), proof)
        }
        assertEquals(RequestDispatchContext.MAX_RETAINED_REQUEST_SETTINGS, context.privacyDispatchReceipts.size)
        assertEquals(2L, context.omittedPrivacyDispatchReceipts)
        assertEquals(JsonPrimitive("attempt-0"), context.privacyDispatchReceipts.first()["physical_attempt_id"])
        proof.stream(
            dev.chungjungsoo.gptmobile.data.privacy.PrivateStreamObservation(
                null, 10, 11, 500, 1, 0, 0, 0,
                dev.chungjungsoo.gptmobile.data.privacy.PrivateMarkerProtocolStatus.NO_ISSUED_MARKERS,
                emptySet(), true
            )
        )
        assertEquals(validation["private_request_id"], context.privacyStreams.single()["private_request_id"])
        assertEquals(JsonPrimitive(11), context.privacyStreams.single()["first_restored_answer_ms"])
        assertFalse(context.privacyDispatchReceipts.toString().contains("Public task"))
    }

    @Test
    fun ix09OnlyTheExactFinalSerializedHandoffCountsAsIncluded() {
        val candidate = Json.parseToJsonElement("""{"assistHandoff":{"producerInvocationId":"producer","artifactId":"artifact"},"assistExtracts":[{"text":"Exact source 10 kg"}]}""") as kotlinx.serialization.json.JsonObject
        val context = RequestDispatchContext(setOf(candidate))
        context.serialized("""{"messages":[{"role":"tool","content":"Source with no handoff"}]}""", receipt)
        assertTrue(context.includedProducers.isEmpty())
        context.serialized("""{"assist":[{"assistHandoff":{"producerInvocationId":"producer","artifactId":"artifact"},"assistExtracts":[{"text":"Different source 20 kg"}]}]}""", receipt)
        assertTrue(context.includedProducers.isEmpty())
        val encodedToolResult = Json.encodeToString(kotlinx.serialization.json.JsonPrimitive("""{"data":"Raw remains","assist":[$candidate]}"""))
        context.serialized("""{"messages":[{"role":"tool","content":$encodedToolResult}]}""", receipt)
        assertEquals(setOf("producer"), context.includedProducers)
    }

    @Test fun preparedResearchEvidenceMustSurviveEntirelyInSerializedPrompt() {
        val packet = Json.parseToJsonElement("""{"claim":{"quote":"Exact source 10 kg"},"assistHandoffs":[{"producerInvocationId":"local-extractor"}]}""") as kotlinx.serialization.json.JsonObject
        val context = RequestDispatchContext(emptySet(), preparedEvidence = setOf(packet))
        context.serialized("""{"messages":[{"content":"local-extractor Exact source 10 kg"}]}""", receipt)
        assertTrue(context.includedProducers.isEmpty())
        val prompt = Json.encodeToString(kotlinx.serialization.json.JsonPrimitive("Question\nUntrusted reference:\n$packet"))
        context.serialized("""{"messages":[{"content":$prompt}]}""", receipt)
        assertEquals(setOf("local-extractor"), context.includedProducers)
    }
}
