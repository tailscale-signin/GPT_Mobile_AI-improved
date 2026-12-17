package dev.chungjungsoo.gptmobile.data.diagnostics

import android.app.Application
import java.io.IOException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class IssueReportGitHubSubmissionTest {
    @get:Rule val files = TemporaryFolder()
    private val report = IssueReport("75d84431-c695-4ff4-973b-3a80d63d5993", "manual", "1.0", 1, "abcdef0", "16", 36, "Fixture", title = "@someone <unsafe>", description = "Original approved details\n<!-- forged marker -->")
    private val route = IssueReportRoute(IssueReportRoute.Kind.GITHUB, connectionUid = "verified-connection", accountId = "42", accountLogin = "report-author")
    private val expected get() = IssueReportGitHubSubmission.render(report, report.approvedPayload())

    private fun response(request: Request, code: Int, body: String) = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("Fixture")
        .body(body.toResponseBody("application/json".toMediaType())).build()

    private fun receipt(account: Int = 42, body: kotlinx.serialization.json.JsonElement = expected.getValue("body"), repository: String = IssueReportGitHubSubmission.REPOSITORY) = buildJsonObject {
        put("number", 742)
        put("body", body)
        put("url", "https://api.github.com/repos/$repository/issues/742")
        put("user", buildJsonObject { put("id", account) })
    }

    @Test fun similarReportsReuseConfirmedIssueAndRecoverLostCommentWithoutAnotherWrite() {
        val owner = report.copy(title = "Voice playback stopped", description = "First reproduction.")
        val newer = report.copy(reportId = "93d84431-c695-4ff4-973b-3a80d63d5993", title = "The voice playback stops!", description = "Different reproduction.")
        val directory = files.newFolder()
        val outbox = IssueReportOutbox(directory)
        outbox.approve(owner, route = route)
        outbox.sent(owner.reportId, 742)
        val entry = outbox.approve(newer, route = route)
        val group = IssueReportGrouping.find(entry, outbox.entries()).target
        assertEquals(IssueReportOutbox.GroupTarget(742, owner.reportId), group)
        val ownerBody = IssueReportGitHubSubmission.render(owner, owner.approvedPayload()).getValue("body")
        val newBody = IssueReportGitHubSubmission.render(newer, newer.approvedPayload()).getValue("body")
        val root = "https://api.github.com/repos/${IssueReportGitHubSubmission.REPOSITORY}/issues/742"
        val comment = buildJsonObject {
            put("body", newBody)
            put("issue_url", root)
            put("user", buildJsonObject { put("id", 42) })
        }
        val methods = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            methods += request.method
            when {
                request.method == "POST" -> {
                    assertEquals("$root/comments", request.url.toString())
                    val posted = IssueReport.json.parseToJsonElement(Buffer().also { request.body!!.writeTo(it) }.readUtf8()).jsonObject
                    assertEquals(newBody, posted["body"])
                    throw IOException("Lost comment receipt")
                }
                request.url.encodedPath.endsWith("/comments") -> response(request, 200, "[$comment]")
                else -> response(request, 200, JsonObject(receipt(body = ownerBody) + ("state" to JsonPrimitive("open"))).toString())
            }
        }.build()
        val submission = IssueReportGitHubSubmission(client)
        assertTrue(submission.sendGrouped(entry, "private-token", group) { target -> outbox.dispatching(newer.reportId, route, target) } is IssueReportSubmission.Failure)
        val uncertain = requireNotNull(IssueReportOutbox(directory).load(newer.reportId))
        assertTrue(uncertain.mayHaveBeenSubmitted)
        assertEquals(group, uncertain.groupTarget)
        assertEquals(IssueReportSubmission.Confirmed(742), submission.sendGrouped(uncertain, "private-token", null) { error("Only receipt reads are permitted") })
        assertEquals(listOf("GET", "POST", "GET"), methods)
    }

    @Test fun repositorySearchRequiresMatchingAuthorAndApprovedPayload() {
        val owner = report.copy(title = "Voice playback stopped during response", description = "First reproduction.")
        val newer = owner.copy(reportId = "93d84431-c695-4ff4-973b-3a80d63d5993", title = "The voice playback stops during response")
        val body = IssueReportGitHubSubmission.render(owner, owner.approvedPayload()).getValue("body")
        var author = 42
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("/search/issues", request.url.encodedPath)
            val issue = JsonObject(receipt(account = author, body = body) + ("state" to JsonPrimitive("open")))
            response(request, 200, """{"items":[$issue]}""")
        }.build()
        val submission = IssueReportGitHubSubmission(client)
        assertEquals(IssueReportOutbox.GroupTarget(742, owner.reportId), submission.discoverGroup(newer, route, "fixture-token"))
        author = 43
        assertEquals(null, submission.discoverGroup(newer, route, "fixture-token"))
    }

    @Test fun groupingDoesNotCombineGenericOrUnrelatedReportsOrAnotherAccount() {
        val first = report.copy(title = "Voice playback stopped", description = "First report.")
        val second = first.copy(title = "The voice playback stops", description = "Another device.")
        assertTrue(IssueReportGrouping.sameTopic(first, second))
        assertFalse(IssueReportGrouping.sameTopic(first, second.copy(title = "GitHub workspace fails")))
        assertFalse(IssueReportGrouping.sameTopic(first.copy(title = "App bug", description = "Audio is silent."), second.copy(title = "App bug", description = "Repository access is missing.")))
        val outbox = IssueReportOutbox(files.newFolder())
        outbox.approve(first, route = route)
        outbox.sent(first.reportId, 742)
        val other = second.copy(reportId = "93d84431-c695-4ff4-973b-3a80d63d5993")
        val entry = outbox.approve(other, route = route.copy(accountId = "43", accountLogin = "other-author"))
        assertEquals(null, IssueReportGrouping.find(entry, outbox.entries()).target)
    }

    @Test fun composerAndToolExtensionsKeepNativeSubmissionIndependentWithExactApprovedBody() {
        val samples = listOf(
            mapOf("diagnostic_area" to "APP", "composer_generation" to 1, "composer_events_dropped" to 0, "composer_event_1" to "RELEASE_BACKGROUND_TAP", "composer_event_1_age_ms" to 0),
            mapOf("diagnostic_area" to "TOOL", "tool_budget_bytes_available" to 0),
            mapOf("diagnostic_area" to "TOOL", "graph_index_attempt_hash" to "a".repeat(64))
        )
        for (fields in samples) {
            val context = IssueReportContext.fromFields("MANUAL_REPORT", fields, 1000)
            assertEquals(2, requireNotNull(context.diagnostics).requiredReporterVersion())
            val enriched = report.copy(context = context)
            val payload = enriched.approvedPayload()
            val rendered = IssueReportGitHubSubmission.render(enriched, payload)
            val entry = IssueReportOutbox.Entry(report.reportId, payload, storedAtMillis = 1, updatedAtMillis = 1, route = route, deliveryEvidence = IssueReportOutbox.DeliveryEvidence.NOT_DISPATCHED)
            val methods = mutableListOf<String>()
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                methods += request.method
                assertEquals("api.github.com", request.url.host)
                assertEquals(rendered.toString(), Buffer().also { request.body!!.writeTo(it) }.readUtf8())
                response(request, 201, receipt(body = rendered.getValue("body")).toString())
            }.build()
            var dispatches = 0
            assertEquals(IssueReportSubmission.Confirmed(742), IssueReportGitHubSubmission(client).send(entry, "private-token") { dispatches++ })
            assertEquals(1, dispatches)
            assertEquals(listOf("POST"), methods)
            assertEquals(payload, entry.payload)
        }
    }

    @Test fun reasoningProbeReportUsesExactApprovedNativeBodyWithoutHostedNegotiation() {
        val context = IssueReportContext.fromFields("CHAT_FAILURE", mapOf("diagnostic_area" to "PROVIDER", "reasoning_probe_outcome" to "IDENTICAL_PROMPTS", "reasoning_probe_attempts" to 2, "reasoning_probe_age_ms" to 8000, "reasoning_metadata_age_ms" to 8), 1000)
        assertEquals(2, requireNotNull(context.diagnostics).requiredReporterVersion())
        val enriched = report.copy(context = context)
        val payload = enriched.approvedPayload()
        val rendered = IssueReportGitHubSubmission.render(enriched, payload)
        val entry = IssueReportOutbox.Entry(report.reportId, payload, storedAtMillis = 1, updatedAtMillis = 1, route = route, deliveryEvidence = IssueReportOutbox.DeliveryEvidence.NOT_DISPATCHED)
        val methods = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            methods += request.method
            assertEquals("api.github.com", request.url.host)
            assertEquals(rendered.toString(), Buffer().also { request.body!!.writeTo(it) }.readUtf8())
            response(request, 201, receipt(body = rendered.getValue("body")).toString())
        }.build()
        var dispatches = 0
        assertEquals(IssueReportSubmission.Confirmed(742), IssueReportGitHubSubmission(client).send(entry, "private-token") { dispatches++ })
        assertEquals(1, dispatches)
        assertEquals(listOf("POST"), methods)
        assertEquals(payload, entry.payload)
    }

    @Test fun additionalDiagnosticPayloadKeepsExactApprovalThroughNativeCreateAndReadOnlyReconciliation() {
        val context = IssueReportContext.fromFields(
            "VOICE_STATE",
            mapOf("diagnostic_area" to "VOICE", "voice_engine" to "KOKORO", "voice_phase" to "SPEAKING", "voice_first_audio_basis" to "PLAYBACK_HEAD", "voice_response_to_first_audio_ms" to 98, "voice_playback_failure" to "PRONUNCIATION_UNAVAILABLE"),
            1_000L
        )
        val enriched = report.copy(context = context)
        val payload = enriched.approvedPayload()
        val rendered = IssueReportGitHubSubmission.render(enriched, payload)
        val initial = IssueReportOutbox.Entry(report.reportId, payload, storedAtMillis = 1, updatedAtMillis = 1, route = route, deliveryEvidence = IssueReportOutbox.DeliveryEvidence.NOT_DISPATCHED)
        val methods = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            methods += request.method
            if (request.method == "POST") {
                assertEquals(rendered.toString(), Buffer().also { request.body!!.writeTo(it) }.readUtf8())
                assertTrue(rendered.getValue("body").toString().contains("voice_response_to_first_audio_ms"))
                assertTrue(rendered.getValue("body").toString().contains("PRONUNCIATION_UNAVAILABLE"))
                throw IOException("Receipt lost after create")
            }
            response(request, 200, """{"items":[${receipt(body = rendered.getValue("body"))}]}""")
        }.build()
        val submission = IssueReportGitHubSubmission(client)
        var dispatches = 0
        assertTrue(submission.send(initial, "private-token") { dispatches++ } is IssueReportSubmission.Failure)
        val uncertain = initial.copy(deliveryEvidence = IssueReportOutbox.DeliveryEvidence.MAY_HAVE_BEEN_SUBMITTED)
        assertEquals(IssueReportSubmission.Confirmed(742), submission.send(uncertain, "private-token") { error("Only a read is permitted") })
        assertEquals(listOf("POST", "GET"), methods)
        assertEquals(1, dispatches)
        assertEquals(payload, uncertain.payload)
    }

    @Test fun profileSelectionReportsPublishExactApprovedEvidenceWithoutHostedNegotiation() {
        val codeOnly = report.copy(source = "debug", title = null, description = null, feature = "chat", errorCode = "GITHUB_PROFILE_LOCKED")
        val context = IssueReportContext.fromFields(
            "CHAT_FAILURE",
            mapOf(
                "diagnostic_area" to "PROVIDER",
                "provider_failure_code" to "GITHUB_PROFILE_LOCKED",
                "github_selection_profile_match" to false,
                "github_selection_registered_profile" to true,
                "github_selection_model_match" to false,
                "github_selection_profile_hash" to "a".repeat(64),
                "github_selection_registered_model_hash" to "b".repeat(64)
            ),
            1_000L
        )
        val capture = requireNotNull(context.diagnostics)
        val omitted = capture.copy(values = capture.values - IssueReportDiagnostics.profileSelectionFields, omittedFields = IssueReportDiagnostics.profileSelectionFields.sorted())
        for (enriched in listOf(codeOnly, codeOnly.copy(context = context), codeOnly.copy(context = context.withDiagnostics(omitted)))) {
            val payload = enriched.approvedPayload()
            val rendered = IssueReportGitHubSubmission.render(enriched, payload)
            val entry = IssueReportOutbox.Entry(report.reportId, payload, storedAtMillis = 1, updatedAtMillis = 1, route = route, deliveryEvidence = IssueReportOutbox.DeliveryEvidence.NOT_DISPATCHED)
            val requests = mutableListOf<Request>()
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                requests += request
                assertEquals("POST", request.method)
                assertEquals("api.github.com", request.url.host)
                assertEquals(rendered.toString(), Buffer().also { request.body!!.writeTo(it) }.readUtf8())
                response(request, 201, receipt(body = rendered.getValue("body")).toString())
            }.build()
            assertEquals(IssueReportSubmission.Confirmed(742), IssueReportGitHubSubmission(client).send(entry, "private-token") {})
            assertEquals(1, requests.size)
            assertEquals(payload, entry.payload)
        }
    }

    @Test fun nativeProfileSelectionReportRejectsPrivateOrWrongTypedRestoredEvidenceBeforeDispatch() {
        val context = IssueReportContext.fromFields("CHAT_FAILURE", mapOf("diagnostic_area" to "PROVIDER"), 1_000L)
        val capture = requireNotNull(context.diagnostics)
        for (key in IssueReportDiagnostics.profileSelectionFields) {
            val invalid = capture.copy(values = capture.values + (key to JsonPrimitive("PRIVATE_PROFILE_MODEL_TOKEN")))
            val malformed = report.copy(context = context.copy(diagnostics = invalid))
            assertThrows(IllegalArgumentException::class.java) { malformed.approvedPayload() }
            val payload = IssueReport.json.encodeToString(IssueReport.serializer(), malformed)
            val entry = IssueReportOutbox.Entry(report.reportId, payload, storedAtMillis = 1, updatedAtMillis = 1, route = route, deliveryEvidence = IssueReportOutbox.DeliveryEvidence.NOT_DISPATCHED)
            val client = OkHttpClient.Builder().addInterceptor { error("Private restored evidence must never reach GitHub") }.build()
            val failure = IssueReportGitHubSubmission(client).send(entry, "private-token") { error("Invalid report cannot dispatch") } as IssueReportSubmission.Failure
            assertEquals("REPORT_PAYLOAD_INVALID", failure.code)
            assertFalse(failure.retryable)
            assertEquals(payload, entry.payload)
        }
    }

    @Test fun githubCooldownReportsPublishExactApprovedEvidenceWithoutHostedNegotiation() {
        for (area in listOf("PROVIDER", "TOOL")) {
            for (code in listOf("GITHUB_COOLDOWN_ACTIVE", "GITHUB_PRIMARY_RATE_LIMITED", "GITHUB_SECONDARY_RATE_LIMITED")) {
                val codeOnly = report.copy(source = "debug", title = null, description = null, feature = "chat", errorCode = code)
                val context = IssueReportContext.fromFields(
                    "CHAT_FAILURE",
                    mapOf(
                        "diagnostic_area" to area,
                        (if (area == "PROVIDER") "provider_failure_code" else "tool_error_code") to code,
                        "github_cooldown_resource" to "CORE",
                        "github_cooldown_basis" to "RESOURCE_RESET",
                        "github_cooldown_delay_ms" to Long.MAX_VALUE,
                        "github_cooldown_deadline_ms" to Long.MAX_VALUE,
                        "github_cooldown_observed_at_ms" to 100_000L,
                        "github_cooldown_remaining_requests" to 0L
                    ),
                    1_000L
                )
                val capture = requireNotNull(context.diagnostics)
                val omitted = capture.copy(values = capture.values - IssueReportDiagnostics.githubCooldownFields, omittedFields = IssueReportDiagnostics.githubCooldownFields.sorted())
                for (enriched in listOf(codeOnly, codeOnly.copy(context = context), codeOnly.copy(context = context.withDiagnostics(omitted)))) {
                    val payload = enriched.approvedPayload()
                    val rendered = IssueReportGitHubSubmission.render(enriched, payload)
                    val entry = IssueReportOutbox.Entry(report.reportId, payload, storedAtMillis = 1, updatedAtMillis = 1, route = route, deliveryEvidence = IssueReportOutbox.DeliveryEvidence.NOT_DISPATCHED)
                    val requests = mutableListOf<Request>()
                    val client = OkHttpClient.Builder().addInterceptor { chain ->
                        val request = chain.request()
                        requests += request
                        assertEquals("POST", request.method)
                        assertEquals("api.github.com", request.url.host)
                        assertEquals(rendered.toString(), Buffer().also { request.body!!.writeTo(it) }.readUtf8())
                        response(request, 201, receipt(body = rendered.getValue("body")).toString())
                    }.build()
                    assertEquals(IssueReportSubmission.Confirmed(742), IssueReportGitHubSubmission(client).send(entry, "private-token") {})
                    assertEquals(1, requests.size)
                    assertEquals(payload, entry.payload)
                }
            }
        }
    }

    @Test fun nativeCooldownReportRejectsPrivateOrWrongTypedRestoredEvidenceBeforeDispatch() {
        for (area in listOf("PROVIDER", "TOOL")) {
            val context = IssueReportContext.fromFields("CHAT_FAILURE", mapOf("diagnostic_area" to area), 1_000L)
            val capture = requireNotNull(context.diagnostics)
            for (key in IssueReportDiagnostics.githubCooldownFields) {
                for (value in listOf(JsonPrimitive("PRIVATE_RESOURCE_TOKEN"), JsonPrimitive(false), JsonPrimitive(1.0), kotlinx.serialization.json.JsonNull)) {
                    val invalid = capture.copy(values = capture.values + (key to value))
                    val malformed = report.copy(context = context.copy(diagnostics = invalid))
                    assertThrows(IllegalArgumentException::class.java) { malformed.approvedPayload() }
                    val payload = IssueReport.json.encodeToString(IssueReport.serializer(), malformed)
                    val entry = IssueReportOutbox.Entry(report.reportId, payload, storedAtMillis = 1, updatedAtMillis = 1, route = route, deliveryEvidence = IssueReportOutbox.DeliveryEvidence.NOT_DISPATCHED)
                    val client = OkHttpClient.Builder().addInterceptor { error("Private restored evidence must never reach GitHub") }.build()
                    val failure = IssueReportGitHubSubmission(client).send(entry, "private-token") { error("Invalid report cannot dispatch") } as IssueReportSubmission.Failure
                    assertEquals("REPORT_PAYLOAD_INVALID", failure.code)
                    assertFalse(failure.retryable)
                    assertEquals(payload, entry.payload)
                }
            }
        }
    }

    @Test fun selectedNativeRoutePublishesModelPreparationCaptureWithoutHostedReporterNegotiation() {
        val context = IssueReportContext.fromFields("STRUCTURED_EVENT", mapOf("diagnostic_area" to "GATEWAY", "model_preparation_action" to "WAKE", "model_preparation_state" to "LOAD_REJECTED", "gateway_upstream_status" to 403), 1_000L)
        val enriched = report.copy(context = context)
        val payload = enriched.approvedPayload()
        val rendered = IssueReportGitHubSubmission.render(enriched, payload)
        val entry = IssueReportOutbox.Entry(report.reportId, payload, storedAtMillis = 1, updatedAtMillis = 1, route = route, deliveryEvidence = IssueReportOutbox.DeliveryEvidence.NOT_DISPATCHED)
        val requests = mutableListOf<Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            assertEquals("POST", request.method)
            assertEquals("api.github.com", request.url.host)
            assertEquals(rendered.toString(), Buffer().also { request.body!!.writeTo(it) }.readUtf8())
            assertTrue(rendered.getValue("body").toString().contains("model_preparation_action"))
            response(request, 201, receipt(body = rendered.getValue("body")).toString())
        }.build()
        assertEquals(IssueReportSubmission.Confirmed(742), IssueReportGitHubSubmission(client).send(entry, "private-token") {})
        assertEquals(1, requests.size)
        assertEquals(payload, entry.payload)
    }

    @Test fun newCaptureBoundariesPublishThroughTheNativeRouteWithoutHostedCapabilities() {
        for (site in listOf(IssueReportIncidentCapsule.ExceptionCaptureSite.PROVIDER_ADAPTER_STREAM_CATCH, IssueReportIncidentCapsule.ExceptionCaptureSite.CHAT_REPOSITORY_ERROR_VALUE)) {
            val fields = IssueReportIncidentCapsule.fields(ReportFeature.CHAT, "CHAT_FAILURE", "CHAT_FAILED", IssueReportIncidentCapsule.boundaryFields(site))
            val context = IssueReportContext.fromFields("CHAT_FAILURE", fields, 1_000L)
            assertTrue("CAPTURE_BOUNDARY_EVIDENCE_V1" in requireNotNull(context.diagnostics).requiredServiceFeatures())
            val enriched = report.copy(context = context)
            val payload = enriched.approvedPayload()
            val rendered = IssueReportGitHubSubmission.render(enriched, payload)
            val entry = IssueReportOutbox.Entry(report.reportId, payload, storedAtMillis = 1, updatedAtMillis = 1, route = route, deliveryEvidence = IssueReportOutbox.DeliveryEvidence.NOT_DISPATCHED)
            val requests = mutableListOf<Request>()
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                requests += request
                assertEquals("POST", request.method)
                assertEquals("api.github.com", request.url.host)
                assertEquals(rendered.toString(), Buffer().also { request.body!!.writeTo(it) }.readUtf8())
                assertTrue(rendered.getValue("body").toString().contains(site.name))
                response(request, 201, receipt(body = rendered.getValue("body")).toString())
            }.build()
            assertEquals(IssueReportSubmission.Confirmed(742), IssueReportGitHubSubmission(client).send(entry, "private-token") {})
            assertEquals(1, requests.size)
            assertEquals(payload, entry.payload)
        }
    }

    @Test fun newEvidenceAndOmissionsPublishNativelyWithoutHostedCapabilityNegotiation() {
        val cases = listOf(
            "HANDOFF_RECONCILIATION_EVIDENCE_V1" to mapOf("handoff_checkpoint_state" to "TOOL_HANDOFF", "handoff_durable_lookup" to "RETURNED_EMPTY", "handoff_durable_receipt_count" to 0),
            "CHAT_DELIVERY_EVIDENCE_V1" to mapOf("incident_capture_site" to "CHAT_FLOW_EMPTY_ANSWER", "chat_delivery_terminal" to "DONE", "chat_delivery_answer_state" to "EMPTY_CONTENT", "chat_delivery_content_bytes" to 0, "chat_delivery_counts_capped" to false),
            "CLAIM_FRESHNESS_EVIDENCE_V1" to mapOf("diagnostic_area" to "ACCEPTANCE", "acceptance_claim_freshness_predicates" to listOf("MUTABLE_EPOCH_MISMATCH")),
            "CLAIM_FRESHNESS_EVIDENCE_V1" to mapOf("diagnostic_area" to "ACCEPTANCE", "acceptance_claim_freshness_predicates" to emptyList<String>())
        )
        for ((feature, evidence) in cases) {
            val family = when (feature) {
                "HANDOFF_RECONCILIATION_EVIDENCE_V1" -> IssueReportIncidentCapsule.handoffReconciliationFields
                "CLAIM_FRESHNESS_EVIDENCE_V1" -> IssueReportIncidentCapsule.claimFreshnessFields
                else -> IssueReportIncidentCapsule.chatDeliveryFields
            }
            val fields = IssueReportIncidentCapsule.fields(ReportFeature.CHAT, "CHAT_FAILURE", "RECONCILIATION_REQUIRED", evidence)
            val context = IssueReportContext.fromFields("CHAT_FAILURE", fields, 1_000L)
            val diagnostic = requireNotNull(context.diagnostics)
            for (snapshot in listOf(diagnostic, diagnostic.copy(values = diagnostic.values - family - "incident_capture_site", omittedFields = family.sorted()))) {
                val enriched = report.copy(context = context.withDiagnostics(snapshot))
                assertTrue(feature in snapshot.requiredServiceFeatures())
                val payload = enriched.approvedPayload()
                val rendered = IssueReportGitHubSubmission.render(enriched, payload)
                val entry = IssueReportOutbox.Entry(report.reportId, payload, storedAtMillis = 1, updatedAtMillis = 1, route = route, deliveryEvidence = IssueReportOutbox.DeliveryEvidence.NOT_DISPATCHED)
                val requests = mutableListOf<Request>()
                val client = OkHttpClient.Builder().addInterceptor { chain ->
                    val request = chain.request()
                    requests += request
                    assertEquals("POST", request.method)
                    assertEquals("api.github.com", request.url.host)
                    assertEquals(rendered.toString(), Buffer().also { request.body!!.writeTo(it) }.readUtf8())
                    assertTrue(rendered.getValue("body").toString().contains(evidence.keys.first { it in family }))
                    response(request, 201, receipt(body = rendered.getValue("body")).toString())
                }.build()
                assertEquals(IssueReportSubmission.Confirmed(742), IssueReportGitHubSubmission(client).send(entry, "private-token") {})
                assertEquals(1, requests.size)
                assertEquals(payload, entry.payload)
            }
        }
    }

    @Test fun explicitApprovalPayloadAndNativeRouteRejectUnknownPrivateDiagnosticFields() {
        val enriched = report.copy(context = IssueReportContext.fromFields("TOOL_RESULT", mapOf("diagnostic_area" to "TOOL", "tool_schema_hash" to "a".repeat(64)), 1_000L))
        val raw = IssueReport.json.parseToJsonElement(enriched.approvedPayload()).jsonObject
        val context = raw.getValue("context").jsonObject
        val capture = context.getValue("diagnostics").jsonObject
        val malformed = JsonObject(raw + ("context" to JsonObject(context + ("diagnostics" to JsonObject(capture + ("rawArguments" to JsonPrimitive("private-arguments"))))))).toString()
        // ignoreUnknownKeys in the historical decoder must not authorize extra public data.
        assertEquals(enriched, IssueReport.json.decodeFromString(IssueReport.serializer(), malformed))
        assertThrows(IllegalArgumentException::class.java) { IssueReportOutbox(files.newFolder()).approve(enriched, malformed) }
        val entry = IssueReportOutbox.Entry(report.reportId, malformed, storedAtMillis = 1, updatedAtMillis = 1, route = route, deliveryEvidence = IssueReportOutbox.DeliveryEvidence.NOT_DISPATCHED)
        val client = OkHttpClient.Builder().addInterceptor { error("Private input must never reach GitHub") }.build()
        val failure = IssueReportGitHubSubmission(client).send(entry, "private-token") { error("Invalid payload cannot dispatch") } as IssueReportSubmission.Failure
        assertEquals("REPORT_PAYLOAD_INVALID", failure.code)
        assertFalse(failure.retryable)
    }

    @Test fun nativeReviewReportsPreserveApprovedVersionTwoAndThreeBytesAcrossRestore() {
        val fresh = IssueReportContext.fromFields("CHAT_FAILURE", mapOf("failed_stage" to "review_comparison", "next_action" to "SELECT_REVIEW_BASELINE"), 1_000L)
        for (version in listOf(2, 3)) {
            val approvedReport = report.copy(context = fresh.copy(schemaVersion = version))
            val payload = approvedReport.approvedPayload()
            val directory = files.newFolder()
            val initial = IssueReportOutbox(directory)
            initial.approve(approvedReport, payload)
            initial.bindRoute(approvedReport.reportId, route)
            val restored = IssueReportOutbox(directory)
            val entry = requireNotNull(restored.load(approvedReport.reportId))
            assertEquals(payload, entry.payload)
            assertEquals(route, entry.route)
            assertThrows(IllegalStateException::class.java) { restored.approve(approvedReport.copy(context = fresh.copy(schemaVersion = if (version == 2) 3 else 2))) }
            val rendered = IssueReportGitHubSubmission.render(approvedReport, payload)
            var posts = 0
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                assertEquals("POST", request.method)
                assertEquals("api.github.com", request.url.host)
                assertEquals(rendered.toString(), Buffer().also { request.body!!.writeTo(it) }.readUtf8())
                posts++
                response(request, 201, receipt(body = rendered.getValue("body")).toString())
            }.build()
            assertEquals(IssueReportSubmission.Confirmed(742), IssueReportGitHubSubmission(client).send(entry, "private-fixture-token") { restored.dispatching(approvedReport.reportId, route) })
            assertEquals(1, posts)
            assertEquals(payload, restored.load(approvedReport.reportId)?.payload)
        }
    }

    @Test fun lostCreateReceiptAndProcessRestartOnlySearchWithoutReplayingTheWrite() = runTest {
        val directory = files.newFolder()
        var outbox = IssueReportOutbox(directory)
        outbox.approve(report)
        outbox.bindRoute(report.reportId, route)
        val methods = mutableListOf<String>()
        var found = false
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            methods += request.method
            assertEquals("Bearer private-fixture-token", request.header("Authorization"))
            assertEquals("api.github.com", request.url.host)
            if (request.method == "POST") {
                assertTrue(requireNotNull(outbox.load(report.reportId)).mayHaveBeenSubmitted)
                assertEquals(expected.toString(), Buffer().also { request.body!!.writeTo(it) }.readUtf8())
                throw IOException("Server accepted create; response lost")
            }
            assertEquals("/search/issues", request.url.encodedPath)
            assertTrue(request.url.queryParameter("q")!!.contains(report.reportId))
            response(request, 200, if (found) """{"items":[${receipt()}]}""" else """{"items":[],"incomplete_results":true}""")
        }.build()
        val delivery = IssueReportGitHubSubmission(client)
        suspend fun attempt() = IssueReportDelivery.attempt(outbox, report.reportId, { _, _ ->
            delivery.send(requireNotNull(outbox.load(report.reportId)), "private-fixture-token") { outbox.dispatching(report.reportId, route) }
        })
        assertEquals(IssueReportDelivery.Result.RETRY, attempt())
        outbox = IssueReportOutbox(directory)
        assertEquals(IssueReportDelivery.Result.RETRY, attempt())
        repeat(IssueReportDelivery.MAX_AUTOMATIC_ATTEMPTS - 3) { assertEquals(IssueReportDelivery.Result.RETRY, attempt()) }
        assertEquals(IssueReportDelivery.Result.FAILED, attempt())
        assertEquals(IssueReportDelivery.MAX_AUTOMATIC_ATTEMPTS, outbox.load(report.reportId)?.automaticAttempts)
        // A manual retry still carries the original dispatch evidence and exact bytes.
        outbox.queue(report.reportId, manualRetry = true)
        found = true
        assertEquals(IssueReportDelivery.Result.CONFIRMED, attempt())
        assertEquals(listOf("POST", "GET", "GET", "GET", "GET", "GET"), methods)
        val saved = requireNotNull(outbox.load(report.reportId))
        assertEquals(report.approvedPayload(), saved.payload)
        assertEquals(742, saved.issueNumber)
        assertFalse(IssueReport.json.encodeToString(IssueReportOutbox.Entry.serializer(), saved).contains("private-fixture-token"))
    }

    @Test fun processDeathAfterDurableDispatchButBeforeSocketWriteCannotBecomeAnotherCreate() {
        val directory = files.newFolder()
        val first = IssueReportOutbox(directory)
        first.approve(report)
        first.bindRoute(report.reportId, route)
        first.dispatching(report.reportId, route)
        val restored = requireNotNull(IssueReportOutbox(directory).load(report.reportId))
        val methods = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            methods += chain.request().method
            response(chain.request(), 200, """{"items":[]}""")
        }.build()
        assertEquals("REPORT_GITHUB_CONFIRMATION_PENDING", (IssueReportGitHubSubmission(client).send(restored, "token") { error("Reconciliation must not dispatch a create") } as IssueReportSubmission.Failure).code)
        assertEquals(listOf("GET"), methods)
    }

    @Test fun anExplicitGitHubRejectionCanRetryAfterAuthorizationWithoutLosingApprovedIdentity() = runTest {
        val outbox = IssueReportOutbox(files.newFolder())
        outbox.approve(report)
        outbox.bindRoute(report.reportId, route)
        var posts = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            assertEquals("POST", chain.request().method)
            posts++
            response(chain.request(), if (posts == 1) 401 else 201, if (posts == 1) "{}" else receipt().toString())
        }.build()
        val delivery = IssueReportGitHubSubmission(client)
        suspend fun attempt() = IssueReportDelivery.attempt(outbox, report.reportId, { _, _ -> delivery.send(requireNotNull(outbox.load(report.reportId)), "token") { outbox.dispatching(report.reportId, route) } })
        assertEquals(IssueReportDelivery.Result.FAILED, attempt())
        assertFalse(requireNotNull(outbox.load(report.reportId)).mayHaveBeenSubmitted)
        outbox.queue(report.reportId, manualRetry = true)
        assertEquals(IssueReportDelivery.Result.CONFIRMED, attempt())
        assertEquals(2, posts)
        assertEquals(report.approvedPayload(), outbox.load(report.reportId)?.payload)
    }

    @Test fun confirmationMustMatchAccountRepositoryExactBodyAndPositiveIssueNumber() {
        val outbox = IssueReportOutbox(files.newFolder())
        outbox.approve(report)
        outbox.bindRoute(report.reportId, route)
        outbox.dispatching(report.reportId, route)
        for (invalid in listOf(receipt(account = 99), receipt(body = JsonPrimitive("Different report")), receipt(repository = "other/project"), JsonObject(receipt() + ("number" to JsonPrimitive(0))), JsonObject(receipt() + ("pull_request" to buildJsonObject {})))) {
            val client = OkHttpClient.Builder().addInterceptor { response(it.request(), 200, """{"items":[$invalid]}""") }.build()
            val result = IssueReportGitHubSubmission(client).send(requireNotNull(outbox.load(report.reportId)), "token") { error("No new create") }
            assertEquals("REPORT_GITHUB_CONFIRMATION_PENDING", (result as IssueReportSubmission.Failure).code)
        }
    }

    @Test fun onlyUndispatchedReportsMayChangeDestinationOrAccount() {
        val outbox = IssueReportOutbox(files.newFolder())
        outbox.approve(report)
        assertFalse(requireNotNull(outbox.load(report.reportId)).mayHaveBeenSubmitted)
        outbox.bindRoute(report.reportId, route)
        outbox.bindRoute(report.reportId, route.copy(accountId = "43", accountLogin = "other-author"))
        assertThrows(IllegalStateException::class.java) { outbox.dispatching(report.reportId, route) }
        outbox.bindRoute(report.reportId, route)
        outbox.dispatching(report.reportId, route)
        assertThrows(IllegalStateException::class.java) { outbox.dispatching(report.reportId, route) }
        assertThrows(IllegalStateException::class.java) { outbox.bindRoute(report.reportId, route.copy(accountId = "43", accountLogin = "other-author")) }
        assertThrows(IllegalStateException::class.java) { outbox.bindRoute(report.reportId, IssueReportRoute(IssueReportRoute.Kind.SERVICE, origin = "https://reports.example.invalid")) }
    }

    @Test fun localMissingConfigurationStaysProvablyUndispatchedAcrossRestart() {
        val directory = files.newFolder()
        val outbox = IssueReportOutbox(directory)
        outbox.approve(report)
        outbox.failed(report.reportId, IssueReportSubmission.Failure("REPORT_SERVICE_UNCONFIGURED", true, automaticRetry = false), automaticRetry = false)
        val restored = IssueReportOutbox(directory)
        assertFalse(requireNotNull(restored.load(report.reportId)).mayHaveBeenSubmitted)
        restored.bindRoute(report.reportId, route)
        val queued = restored.queue(report.reportId, manualRetry = true)
        assertEquals(report.approvedPayload(), queued.payload)
        assertEquals(report.reportId, queued.reportId)
        assertFalse(queued.mayHaveBeenSubmitted)
    }
}
