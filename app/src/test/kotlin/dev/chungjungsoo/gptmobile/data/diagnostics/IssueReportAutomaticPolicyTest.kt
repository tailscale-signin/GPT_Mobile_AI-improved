package dev.chungjungsoo.gptmobile.data.diagnostics

import java.util.UUID
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class IssueReportAutomaticPolicyTest {
    private val approved = IssueReportRoute(
        IssueReportRoute.Kind.GITHUB,
        connectionUid = "connection",
        accountId = "42",
        accountLogin = "author"
    )

    @Test fun onlyTheApprovedAvailableDestinationCanReceiveAutomaticReports() {
        assertTrue(IssueReportAutomaticPolicy.allowed(true, false, approved, listOf(approved)))
        assertFalse(IssueReportAutomaticPolicy.allowed(true, false, null, listOf(approved)))
        assertFalse(IssueReportAutomaticPolicy.allowed(true, false, approved, emptyList()))
        assertFalse(IssueReportAutomaticPolicy.allowed(true, false, approved, listOf(approved.copy(accountId = "43"))))
        val invalid = approved.copy(accountId = null)
        assertFalse(IssueReportAutomaticPolicy.allowed(true, false, invalid, listOf(invalid)))
    }

    @Test fun debugAndNonPrivateSessionAreRequired() {
        assertFalse(IssueReportAutomaticPolicy.allowed(false, false, approved, listOf(approved)))
        assertFalse(IssueReportAutomaticPolicy.allowed(true, true, approved, listOf(approved)))
    }

    @Test fun ordinaryExternalOutcomesAreNeverPublishedWithoutAPerson() {
        val external = listOf(
            report("read_url", "NETWORK_TIMEOUT"),
            report("read_url", "SOURCE_ACCESS_BLOCKED"),
            report("read_url", "SOURCE_PAYMENT_REQUIRED"),
            report("web_search", "SOURCE_ACCESS_BLOCKED", "search_failure_observation" to "UPSTREAM_CHALLENGE"),
            report("web_search", "SOURCE_UNAVAILABLE", "search_failure_observation" to "NO_ENGINE_SUCCEEDED"),
            report("github_pr", "GITHUB_TRANSIENT_NETWORK", "github_transport_kind" to "DNS"),
            chatFailure("REPOSITORY_TARGET_UNVERIFIED", "repository_admission"),
            chatFailure("TOOL_UNAVAILABLE", "tool_readiness", fields = arrayOf("app_search_user_action" to "ENABLE_PROFILE_TOOLS")),
            modelRefusal("SOURCE_ACCESS_BLOCKED", "PERMISSION"),
            modelAnswer(410),
            // #4198: ten reports about models that OpenRouter no longer offers to the account.
            modelRefusal("SOURCE_UNAVAILABLE", "NOT_FOUND"),
            report("github_pr", "GITHUB_PR_HEAD_CHANGED", "pr_context_revision_changed" to true),
            chatFailure("PROVIDER_INVOCATION_FAILED", "provider_admission"),
            // #4204: nothing listened at the address of the Gateway.
            gatewayUnreachable("CONNECTION"),
            gatewayUnreachable("CONNECT_TIMEOUT")
        )
        external.forEach { assertTrue("${it.context?.operation} ${it.errorCode}", IssueReportAutomaticPolicy.external(it)) }
        assertNull(IssueReportAutomaticPolicy.publication(IssueReportBatch.snapshot(external, 1_800_000_000_000), 1_800_000_000_000))
        assertNull(IssueReportAutomaticPolicy.publication(IssueReportBatch.snapshot(external.take(1), 1_800_000_000_000), 1_800_000_000_000))
    }

    @Test fun failuresOfTheAppItselfAreStillPublished() {
        val own = listOf(
            report("web_search", "PARSING_ERROR", "search_failure_observation" to "NO_ENGINE_SUCCEEDED"),
            report("web_search", "SOURCE_UNAVAILABLE"),
            modelAnswer(404),
            modelRefusal("SOURCE_UNAVAILABLE", "NOT_FOUND", provider = "CUSTOM"),
            modelRefusal("SELECTED_MODEL_NOT_AVAILABLE", "MODEL_UNAVAILABLE", status = 400, provider = "CUSTOM"),
            report("github_pr", "GITHUB_PR_HEAD_CHANGED"),
            report("github_pr", "GITHUB_PR_CONTEXT_FAILED", "pr_context_revision_changed" to true),
            report("read_url", "READER_FAILED"),
            report("github_pr", "GITHUB_TRANSIENT_NETWORK", "github_transport_kind" to "TIMEOUT"),
            report("github_context", "GITHUB_LIVE_OBSERVATION_REQUIRED"),
            report("read_url", "NETWORK_TIMEOUT", "requires_reconciliation" to true),
            report("read_url", "NETWORK_TIMEOUT").copy(context = null),
            chatFailure("GITHUB_TOOL_CONTEXT_BUDGET", "provider_admission"),
            chatFailure("REPOSITORY_TARGET_UNVERIFIED", "repository_admission", dispatched = true),
            chatFailure("TOOL_UNAVAILABLE", "tool_readiness", fields = arrayOf("app_search_user_action" to "REVIEW_EFFECTIVE_SEARCH_INVENTORY")),
            chatFailure("TOOL_UNAVAILABLE", "tool_readiness"),
            modelRefusal("SOURCE_UNAVAILABLE", "UNAVAILABLE", status = 503),
            chatFailure("PROVIDER_INVOCATION_FAILED", "model_invocation"),
            gatewayUnreachable("DECODE_REJECTED"),
            gatewayUnreachable("CONNECTION", dispatched = true),
            chatFailure("COMBINED_REQUIREMENTS_UNMET", "final_synthesis")
        )
        own.forEach { assertFalse("${it.context?.operation} ${it.errorCode}", IssueReportAutomaticPolicy.external(it)) }
        val snapshot = IssueReportBatch.snapshot(own, 1_800_000_000_000)
        assertSame(snapshot, IssueReportAutomaticPolicy.publication(snapshot, 1_800_000_000_000))
    }

    /** #4196: 18 page failures left no room for the details of the 4 failures that mattered. */
    @Test fun ordinaryOutcomesNeverCrowdOutTheDetailsOfTheAppsOwnFailures() {
        val own = listOf(chatFailure("CONTEXT_CAPACITY_EXCEEDED", "provider_admission")) + List(3) { report("web_search", "TOOL_FAILURE") }
        val pages = List(18) { report("read_url", "NETWORK_TIMEOUT") }
        val reviewed = IssueReportBatch.snapshot(pages + own, 1_800_000_000_000)
        val sent = requireNotNull(IssueReportAutomaticPolicy.publication(reviewed, 1_800_000_000_000))
        assertEquals(own, sent.originals)
        assertTrue(sent.valid())
        val incidents = requireNotNull(sent.report.batch).incidents
        assertTrue("The capacity failure is complete", incidents.first().complete)
        assertEquals("The 8 KB limit holds three of the four; the fourth keeps its identity and hash", 3, incidents.count { it.complete })

        val byHand = requireNotNull(reviewed.report.batch).incidents
        assertEquals("A person can still send everything", 22, byHand.size)
        assertTrue("The app's own failures get their details first", byHand.single { it.errorCode == "CONTEXT_CAPACITY_EXCEEDED" }.complete)
        assertTrue(byHand.filter { it.errorCode == "NETWORK_TIMEOUT" }.none { it.complete })

        val single = requireNotNull(IssueReportAutomaticPolicy.publication(IssueReportBatch.snapshot(pages + own.first(), 1_800_000_000_000), 1_800_000_000_000))
        assertEquals(own.first(), single.report)
    }

    /** #4203: the server at a custom address does not know the model name. The chat names the setting to change. */
    @Test fun aModelNameThatACustomServerDoesNotKnowIsNotFiled() {
        assertTrue(IssueReportAutomaticPolicy.external(modelRefusal("SELECTED_MODEL_NOT_AVAILABLE", "MODEL_UNAVAILABLE", provider = "CUSTOM")))
    }

    /** #4226 to #4229: pages that no longer fit beside the ones already read. Too many calls would be a fault of the plan. */
    @Test fun aPageThatNoLongerFitsIsNotFiled() {
        fun page(kind: String, operation: String = "read_url") = report(operation, "TOOL_BUDGET_EXHAUSTED", "dispatched" to true, "tool_budget_kind" to kind, "tool_budget_phase" to "AFTER_DISPATCH")
        assertTrue(IssueReportAutomaticPolicy.external(page("RESULT_BYTES")))
        assertFalse(IssueReportAutomaticPolicy.external(page("CALLS")))
        assertFalse(IssueReportAutomaticPolicy.external(page("RESULT_BYTES", "github_read")))
    }

    /** #4217: an account without credit refused the request with 400, another one uses 402. A refusal for another reason is filed. */
    @Test fun anAccountWithoutCreditIsNotFiled() {
        for (status in listOf(400, 402)) {
            assertTrue(IssueReportAutomaticPolicy.external(modelRefusal("SOURCE_PAYMENT_REQUIRED", "BILLING_UNAVAILABLE", status, "ANTHROPIC")))
        }
        assertFalse(IssueReportAutomaticPolicy.external(modelRefusal("PROVIDER_PAYLOAD_ERROR", "INVALID_REQUEST", 400, "ANTHROPIC")))
    }

    /** #4342, #4346, #4349: a price, a GitHub permission and an Android permission that only the person can supply. */
    @Test fun aPermissionOrPriceThatOnlyThePersonCanSupplyIsNotFiled() {
        fun read(code: String, status: Int, phase: String = "READ_FAILED", operation: String = "github_pr") =
            report(operation, code, "http_status" to status, "tool_dispatch_phase" to phase)
        fun phone(scope: String?, dispatched: Boolean = false) =
            report("device_location", "PERMISSION_DENIED", "dispatched" to dispatched, "failed_stage" to "tool_precheck", *listOfNotNull(scope?.let { "tool_permission_scope" to it }).toTypedArray())
        fun research(criterion: String, searches: Int) = chatFailure("RESEARCH_PARTIAL", "delivery", fields = arrayOf("research_delivery_criterion" to criterion, "research_searches" to searches))
        assertTrue(IssueReportAutomaticPolicy.external(read("GITHUB_FORBIDDEN_UNKNOWN", 403)))
        assertTrue(IssueReportAutomaticPolicy.external(phone("ANDROID_LOCATION")))
        assertTrue(IssueReportAutomaticPolicy.external(research("RESEARCH_COMPLETION_PRICE_UNKNOWN", 0)))
        for (own in listOf(
            read("GITHUB_FORBIDDEN_UNKNOWN", 500),
            read("GITHUB_FORBIDDEN_UNKNOWN", 403, operation = "read_url"),
            read("GITHUB_UNEXPECTED_RESPONSE", 403),
            phone(null),
            phone("ANDROID_LOCATION", dispatched = true),
            research("RESEARCH_COMPLETION_PRICE_UNKNOWN", 4),
            research("RESEARCH_COMPLETION_BUDGET_UNFUNDED", 0)
        )) {
            assertFalse("${own.errorCode} ${own.context}", IssueReportAutomaticPolicy.external(own))
        }
    }

    /** #4348, #4354, #4355: a wrong action name that was corrected, a model that is not downloaded and a phone without a connection. */
    @Test fun aCorrectedLookupAMissingDownloadAndALostConnectionAreNotFiled() {
        fun lookup(field: String = "action", kind: String = "INVALID_ENUM", count: Int = 1, dispatched: Boolean = false) = report(
            "discover_available_tools",
            "INVALID_ARGUMENTS",
            "dispatched" to dispatched,
            "failed_stage" to "tool_precheck",
            "catalog_selector_state" to "OTHER_SCHEMA_CONSTRAINT",
            "catalog_selector_count" to count,
            "invalid_field_classes" to listOf(kind),
            "validation_field_names" to listOf(field)
        )
        fun model(readiness: String?) = chatFailure("LOCAL_INITIALIZATION_FAILED", "backend_admission", fields = listOfNotNull(readiness?.let { "local_readiness_failure" to it }).toTypedArray())
        fun search(dispatched: Boolean) = report("web_search", "DNS_RESOLUTION_FAILED", "dispatched" to dispatched, "retryable" to true)
        listOf(lookup(), model("MISSING_MODEL"), search(false)).forEach { assertTrue("${it.errorCode} ${it.context}", IssueReportAutomaticPolicy.external(it)) }
        listOf(lookup(field = "names"), lookup(kind = "WRONG_TYPE"), lookup(count = 2), lookup(dispatched = true), model("INCOMPATIBLE_MODEL"), model(null), search(true))
            .forEach { assertFalse("${it.errorCode} ${it.context}", IssueReportAutomaticPolicy.external(it)) }
    }

    @Test fun explicitQuotaRefusalsStayLocalButAmbiguousAndPartialGenerationsRemainReportable() {
        val values = buildJsonObject {
            put("provider_failure_kind", JsonPrimitive("BUDGET"))
            put("provider_budget_kind", JsonPrimitive("PROVIDER_QUOTA"))
            put("provider_budget_retry", JsonPrimitive("AFTER_CONFIGURATION_CHANGE"))
            put("request_replay_allowed", JsonPrimitive(false))
            put("stream_event_type", JsonPrimitive("response.failed"))
            put("upstream_error_type", JsonPrimitive("insufficient_quota"))
            put("generation_completed", JsonPrimitive(false))
            put("visible_output_bytes", JsonPrimitive(0))
            put("reasoning_output_bytes", JsonPrimitive(0))
        }
        val diagnostics = IssueReportDiagnostics(3, "PROVIDER", 1_800_000_000_000L, "INCIDENT", values, emptyList())
        val context = IssueReportContext(
            7, 1_800_000_000_000L, "CHAT_FAILURE", emptyList(),
            provider = "OPENAI", stage = "response_stream", httpStatus = 200, dispatched = true,
            remoteAcceptance = "UNKNOWN", retryable = false, diagnostics = diagnostics
        )
        val failed = report("chat", "SOURCE_PAYMENT_REQUIRED").copy(feature = "chat", context = context)
        assertTrue(IssueReportAutomaticPolicy.external(failed))
        val cached = context.copy(stage = "provider_admission", httpStatus = null, dispatched = false, remoteAcceptance = "NO")
        assertTrue(IssueReportAutomaticPolicy.external(failed.copy(context = cached)))
        for (ambiguous in listOf(
            cached.copy(dispatched = true),
            cached.copy(diagnostics = diagnostics.copy(values = values + ("http_request_dispatched" to JsonPrimitive(true)))),
            cached.copy(diagnostics = diagnostics.copy(values = values + ("reasoning_output_bytes" to JsonPrimitive(12)))),
            context.copy(diagnostics = diagnostics.copy(values = values + ("failed_event_provider_text_seen" to JsonPrimitive(true)))),
            context.copy(diagnostics = diagnostics.copy(values = values + ("failed_event_answer_emitted" to JsonPrimitive(true)))),
            context.copy(diagnostics = diagnostics.copy(values = values + ("http_request_dispatched" to JsonPrimitive(false)))),
            context.copy(requiresReconciliation = true),
            context.copy(remoteAcceptance = "YES"),
            context.copy(diagnostics = diagnostics.copy(values = values - "upstream_error_type")),
            context.copy(diagnostics = diagnostics.copy(values = values + ("visible_output_bytes" to JsonPrimitive(1)))),
            context.copy(diagnostics = diagnostics.copy(values = values + ("request_replay_allowed" to JsonPrimitive(true))))
        )) {
            assertFalse(IssueReportAutomaticPolicy.external(failed.copy(context = ambiguous)))
        }
    }

    /** #4212, #4213: the app had answered the same read three times and stopped the fourth. That is no failure of the app. */
    @Test fun aRefusedRepeatOfAnAnsweredReadIsNotFiled() {
        fun repeat(vararg outcomes: String, reason: String = "REPEAT_LIMIT") = report(
            "github_pr",
            "TOOL_FAILURE",
            "dispatched" to false,
            "failed_stage" to "tool_precheck",
            "dependency_admission_reasons" to listOf(reason),
            "dependency_repeat_scope" to "TOOL_NAME_AND_ARGUMENTS",
            "dependency_repeat_prior_admissions" to 3,
            "dependency_repeat_batch_admissions" to 0,
            "dependency_repeat_used" to 3,
            "dependency_repeat_limit" to 3,
            "dependency_repeat_prior_call_id_hashes" to listOf("a", "b", "c").map { it.repeat(64) },
            "dependency_repeat_prior_outcomes" to outcomes.toList(),
            "dependency_repeat_prior_coverage" to "COMPLETE",
            "dependency_repeat_batch_call_id_hashes" to emptyList<String>(),
            "dependency_repeat_batch_coverage" to "COMPLETE"
        )
        assertTrue(IssueReportAutomaticPolicy.external(repeat("DISPATCHED_SUCCESS", "DISPATCHED_SUCCESS", "DISPATCHED_SUCCESS")))
        // A read that never worked is still a failure that nobody has seen.
        assertFalse(IssueReportAutomaticPolicy.external(repeat("DISPATCHED_FAILURE", "DISPATCHED_FAILURE", "DISPATCHED_FAILURE")))
        assertFalse(IssueReportAutomaticPolicy.external(repeat("DISPATCHED_SUCCESS", "DISPATCHED_SUCCESS", "DISPATCHED_SUCCESS", reason = "CALL_ALLOWANCE")))
    }

    /** #4196, #4200, #4213: entries without details had only an error code. Nobody could tell which tool had failed. */
    @Test fun everyOwnFailureNamesItsOperationAndStage() {
        val own = listOf("github_ci", "github_pr", "web_search", "github_read", "github_issue", "read_url").map { report(it, "TOOL_FAILURE") }
        val batch = requireNotNull(IssueReportBatch.snapshot(own, 1_800_000_000_000).also { assertTrue(it.valid()) }.report.batch)
        assertTrue(batch.incidents.any { !it.complete })
        for ((member, original) in batch.incidents.zip(own)) {
            val context = member.detail?.get("context") as kotlinx.serialization.json.JsonObject
            assertEquals(JsonPrimitive(original.context?.operation), context["operation"])
            assertEquals(JsonPrimitive("tool_execution"), context["stage"])
        }
    }

    private fun modelAnswer(status: Int) = chatFailure(
        "SOURCE_UNAVAILABLE",
        "model_invocation",
        fields = arrayOf("dispatched" to true, "remote_acceptance" to "NO", "provider" to "NVIDIA", "http_status" to status, "diagnostic_area" to "PROVIDER", "provider_failure_code" to "HTTP_ERROR")
    )

    private fun gatewayUnreachable(kind: String, dispatched: Boolean = false) = chatFailure(
        "GATEWAY_CAPABILITY_UNAVAILABLE",
        "connection_preflight",
        fields = arrayOf("diagnostic_area" to "PROVIDER", "provider_failure_code" to "GATEWAY_CAPABILITY_UNAVAILABLE", "gateway_capability_failure_kind" to kind, "http_request_dispatched" to dispatched)
    )

    private fun modelRefusal(code: String, category: String, status: Int = 404, provider: String = "OPENROUTER") = chatFailure(
        code,
        "model_invocation",
        fields = arrayOf("dispatched" to true, "provider" to provider, "http_status" to status, "diagnostic_area" to "PROVIDER", "provider_failure_code" to "HTTP_ERROR", "provider_rejection_category" to category)
    )

    private fun chatFailure(code: String, stage: String, dispatched: Boolean = false, fields: Array<Pair<String, Any?>> = emptyArray()) = report("chat", code).copy(
        feature = "chat",
        context = IssueReportContext.fromFields(
            "CHAT_FAILURE",
            mapOf("failed_stage" to stage, "dispatched" to dispatched, "remote_acceptance" to if (dispatched) "YES" else "NO", "retryable" to false, "diagnostic_area" to "INCIDENT") + fields,
            1_800_000_000_000
        )
    )

    private fun report(operation: String, code: String, vararg fields: Pair<String, Any?>) = IssueReport(
        UUID.randomUUID().toString(), "debug", "0.9.66.19", 153, "42aec14", "16", 36, "Fixture",
        feature = "tools",
        errorCode = code,
        context = IssueReportContext.fromFields(
            "TOOL_RESULT",
            IssueReportIncidentCapsule.fields(
                ReportFeature.TOOLS,
                "TOOL_RESULT",
                code,
                mapOf("run_id" to "run", "call_id" to "call", "tool" to operation, "dispatched" to true, "requires_reconciliation" to false, "failed_stage" to "tool_execution") + fields
            ),
            1_800_000_000_000
        )
    )
}
