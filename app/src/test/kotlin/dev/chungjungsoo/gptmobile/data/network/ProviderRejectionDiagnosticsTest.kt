package dev.chungjungsoo.gptmobile.data.network

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderRejectionDiagnosticsTest {
    @Test fun toolRejectionFingerprintsOnlyTheSerializedCatalogAndUsesClosedChoices() {
        val details = ProviderRejectionDiagnostics.typed(400, "tool_use_failed", contract = ProviderRejectionDiagnostics.Contract.CHAT_COMPLETIONS)
        val payload = """{"messages":[{"content":"private prompt"}],"tools":[{"function":{"name":"private_tool","parameters":{"type":"object"}}}],"tool_choice":"auto"}"""
        fun capture(body: String) = requireNotNull(ProviderRejectionDiagnostics.rejectedToolContract(details, body))
        val result = capture(payload)
        assertEquals(JsonPrimitive("AUTO"), result["rejected_tool_choice"])
        assertEquals(JsonPrimitive(1), result["rejected_tool_count"])
        assertTrue(requireNotNull(result["rejected_tool_catalog_sha256"]).toString().trim('"').matches(Regex("[0-9a-f]{64}")))
        assertEquals(result, capture(payload.replace("private prompt", "other content")))
        assertFalse(result == capture(payload.replace("private_tool", "changed")))
        assertFalse(result.toString().contains("private"))
        assertEquals(JsonPrimitive("UNKNOWN"), capture(payload.replace("auto", "private-choice"))["rejected_tool_choice"])
        assertEquals(details, capture("[".repeat(80) + "]".repeat(80)))
        assertEquals(details, capture(" ".repeat(524_289)))
        assertNull(ProviderRejectionDiagnostics.rejectedToolContract(null, payload))
        assertEquals(JsonPrimitive(0), ProviderRejectionDiagnostics.rejectedToolContract(null, "{}", "tool_use_failed")?.get("rejected_tool_count"))
        assertEquals(JsonPrimitive(0), ProviderRejectionDiagnostics.rejectedToolContract(null, "{}", type = "TOOL_USE_FAILED")?.get("rejected_tool_count"))
        assertNull(ProviderRejectionDiagnostics.rejectedToolContract(null, payload, code = "other_tool_use_failed"))
    }

    @Test fun nestedReasoningSamplingConflictKeepsOnlyTheParameterAndCorrectionPolicy() {
        val result = ProviderRejectionDiagnostics.response(
            400,
            """{"error":{"message":"Provider returned error","metadata":{"raw":{"error":{"message":"top_p is controlled by reasoning_effort for this model; omit it or use 1.0. private detail"}}}}}""",
            ProviderRejectionDiagnostics.Contract.CHAT_COMPLETIONS
        )
        assertEquals(JsonPrimitive("top_p"), result["provider_parameter"])
        assertEquals(JsonPrimitive(false), result["retryable"])
        assertFalse(result.toString().contains("private detail"))
    }

    @Test fun httpCredentialRefusalCannotBeMadeReplayableByProviderBody() {
        for (status in listOf(401, 403)) {
            val result = requireNotNull(structuredProviderFailure("""{"error":{"code":"invalid_api_key","retryable":true}}""", status))
            assertEquals(JsonPrimitive("invalid_api_key"), result["code"])
            assertEquals(JsonPrimitive(status), result["http_status"])
            assertEquals(JsonPrimitive(false), result["retryable"])
            assertEquals(JsonPrimitive(false), result["request_replay_allowed"])
        }
    }

    @Test fun explicitUnavailableModelRequiresConfigurationRepairForEitherTypedField() {
        for (field in listOf("code", "type")) {
            for (code in listOf("model_not_found", "model_unavailable")) {
                val body = """{"error":{"$field":"$code","message":"private model detail"}}"""
                val result = ProviderRejectionDiagnostics.response(404, body, ProviderRejectionDiagnostics.Contract.CHAT_COMPLETIONS)
                assertEquals("$field=$code", JsonPrimitive("MODEL_UNAVAILABLE"), result["provider_rejection_category"])
                assertEquals("$field=$code", JsonPrimitive(false), result["retryable"])
                assertEquals("$field=$code", JsonPrimitive("RETRY_AFTER_CONFIGURATION_CHANGE"), result["recovery_action"])
                assertFalse(result.toString().contains("private model detail"))
            }
        }
    }

    @Test fun knownAnthropicCreditDenialRequiresConfigurationRepairWithoutRetainingProviderText() {
        val body = """{"error":{"type":"invalid_request_error","message":"Your credit balance is too low to access the Anthropic API. private account detail"}}"""
        val result = ProviderRejectionDiagnostics.response(400, body, ProviderRejectionDiagnostics.Contract.ANTHROPIC_MESSAGES)
        assertEquals(JsonPrimitive("BILLING_UNAVAILABLE"), result["provider_rejection_category"])
        assertEquals(JsonPrimitive(false), result["retryable"])
        assertEquals(JsonPrimitive("RETRY_AFTER_CONFIGURATION_CHANGE"), result["recovery_action"])
        assertFalse(result.toString().contains("private account detail"))
        val unrelated = ProviderRejectionDiagnostics.response(400, body, ProviderRejectionDiagnostics.Contract.CHAT_COMPLETIONS)
        assertEquals(JsonPrimitive("INVALID_REQUEST"), unrelated["provider_rejection_category"])
    }

    @Test fun rejectedResponseSchemaRequiresAChangedRequest() {
        val rejection = ProviderRejectionDiagnostics.response(
            400,
            """{"error":{"code":"invalid_json_schema","param":"response_format","message":"private data"}}""",
            ProviderRejectionDiagnostics.Contract.CHAT_COMPLETIONS
        )
        assertEquals(JsonPrimitive(false), rejection["retryable"])
        assertEquals(JsonPrimitive(true), rejection["provider_schema_rejection"])
        assertFalse("provider_request_rejected" in rejection)
        assertEquals(JsonPrimitive("RETRY_AFTER_CONFIGURATION_CHANGE"), rejection["recovery_action"])
        assertFalse("private data" in rejection.toString())
    }

    @Test fun wrappedUpstreamSchemaRejectionRetainsOnlySanitizedParameterEvidence() {
        val result = ProviderRejectionDiagnostics.response(
            400,
            """{"error":{"code":400,"message":"Provider returned error","metadata":{"raw":"{\"error\":{\"code\":\"invalid_json_schema\",\"param\":\"response_format.private-field\",\"message\":\"private detail\"}}"}}}""",
            ProviderRejectionDiagnostics.Contract.CHAT_COMPLETIONS
        )
        assertEquals(JsonPrimitive(false), result["retryable"])
        assertEquals(JsonPrimitive("response_format"), result["provider_parameter"])
        assertEquals(JsonPrimitive(true), result["provider_schema_rejection"])
        assertTrue("provider_parameter_path_hash" in result)
        assertFalse("private" in result.toString())
    }

    @Test fun unrelatedHttpFailuresAndUnparsedProseNeverAcquireSchemaRejection() {
        for ((status, body) in listOf(401 to """{"error":{"code":"invalid_json_schema","param":"response_format"}}""", 400 to """{"error":{"param":"messages","message":"private invalid schema text"}}""", 400 to "Invalid schema for response_format")) {
            val result = ProviderRejectionDiagnostics.response(status, body, ProviderRejectionDiagnostics.Contract.CHAT_COMPLETIONS)
            assertFalse("provider_schema_rejection" in result)
            assertFalse("provider_request_rejected" in result)
        }
    }

    @Test fun responsesSchemaRejectionRequiresExactCodeOrSchemaParameter() {
        for (body in listOf("""{"error":{"code":"invalid_json_schema"}}""", """{"error":{"param":"text.format.schema.properties.private-field"}}""")) {
            val result = ProviderRejectionDiagnostics.response(400, body, ProviderRejectionDiagnostics.Contract.OPENAI_RESPONSES)
            assertEquals(JsonPrimitive(true), result["provider_schema_rejection"])
            assertEquals(JsonPrimitive("text"), result["provider_parameter"])
            assertFalse("provider_request_rejected" in result)
            assertFalse(result.toString().contains("private-field"))
        }
        for (parameter in listOf("text", "text.format", "text.format.schema_fake", "input")) {
            val result = ProviderRejectionDiagnostics.response(400, """{"error":{"param":"$parameter","message":"invalid schema"}}""", ProviderRejectionDiagnostics.Contract.OPENAI_RESPONSES)
            assertFalse("provider_schema_rejection" in result)
        }
    }

    @Test fun authenticationRejectionCanBeCorrelatedWithItsConfiguredRouteWithoutExportingSecrets() {
        fun denied(endpoint: String) = ProviderRejectionDiagnostics.response(401, "{}", ProviderRejectionDiagnostics.Contract.OPENAI_RESPONSES, endpoint)
        val plain = denied("https://example.com/v1/responses")
        val secret = denied("https://user:private@example.com/v1/responses?token=private#private")
        assertEquals(JsonPrimitive("AUTHENTICATION"), plain["provider_rejection_category"])
        assertEquals(JsonPrimitive(false), plain["retryable"])
        assertEquals(plain["provider_route_hash"], secret["provider_route_hash"])
        assertTrue(plain["provider_route_hash"] != null && plain["provider_route_hash"] != denied("https://example.com/v2/responses")["provider_route_hash"])
        assertFalse(secret.toString().contains("private"))
    }

    @Test fun responsesRejectionsRetainOnlyTheParameterRootAndTheWireContract() {
        val result = ProviderRejectionDiagnostics.response(400, """{"error":{"param":"input[3].private_field","message":"private text"}}""", ProviderRejectionDiagnostics.Contract.OPENAI_RESPONSES)
        assertEquals(JsonPrimitive("OPENAI_RESPONSES"), result["payload_contract"])
        assertEquals(JsonPrimitive("input"), result["provider_parameter"])
        assertFalse(result.toString().contains("private"))
    }

    @Test fun notFoundDistinguishesOnlyExplicitModelUnavailability() {
        val explicit = ProviderRejectionDiagnostics.response(404, """{"error":{"code":"model_not_found","message":"private model identifier"}}""", ProviderRejectionDiagnostics.Contract.CHAT_COMPLETIONS)
        assertEquals(JsonPrimitive("MODEL_UNAVAILABLE"), explicit["provider_rejection_category"])
        assertEquals(JsonPrimitive("RETRY_AFTER_CONFIGURATION_CHANGE"), explicit["recovery_action"])
        assertFalse(explicit.toString().contains("private model identifier"))
        val ambiguous = ProviderRejectionDiagnostics.response(404, """{"error":{"code":404,"message":"model_not_found in provider prose"}}""", ProviderRejectionDiagnostics.Contract.CHAT_COMPLETIONS)
        assertEquals(JsonPrimitive("NOT_FOUND"), ambiguous["provider_rejection_category"])
        assertFalse("provider_error_type_hash" in ambiguous)
        assertFalse("recovery_action" in ambiguous)
        fun route(endpoint: String) = ProviderRejectionDiagnostics.response(404, "{}", ProviderRejectionDiagnostics.Contract.CHAT_COMPLETIONS, endpoint)
        val privateRoute = route("https://user:secret@example.test/v1/chat?token=secret")
        assertEquals(route("https://example.test/v1/chat")["provider_route_hash"], privateRoute["provider_route_hash"])
        assertTrue(privateRoute["provider_route_hash"] != route("https://example.test/v2/chat")["provider_route_hash"])
        assertFalse("secret" in privateRoute.toString())
    }

    /** #4203: a custom address answered 404, and neither the chat nor the report said what was wrong. */
    @Test fun aCustomAddressTellsAWrongModelNameFromAWrongAddress() {
        val model = "Qwen3-Coder:30b"
        fun cause(body: String, status: Int = 404) = ProviderRejectionDiagnostics.notFoundCause(status, body, model)
        val missing = listOf(
            """{"error":{"message":"model \"qwen3-coder:30b\" not found, try pulling it first","type":"api_error","param":null,"code":null}}""",
            """{"error":"model 'qwen3-coder:30b' not found"}""",
            """{"object":"error","message":"The model `Qwen3-Coder:30b` does not exist.","type":"NotFoundError","code":404}""",
            """{"error":{"code":"model_not_found","message":"private text"}}""",
            """{"error":{"message":"No such model: Qwen3-Coder:30b"}}"""
        )
        for (body in missing) {
            assertEquals(body, ProviderRejectionDiagnostics.NotFoundCause.MODEL, cause(body))
            val fields = ProviderRejectionDiagnostics.response(404, body, ProviderRejectionDiagnostics.Contract.CHAT_COMPLETIONS, "https://models.example/v1/chat/completions", model)
            assertEquals(body, JsonPrimitive("MODEL_UNAVAILABLE"), fields["provider_rejection_category"])
            assertEquals(body, JsonPrimitive("RETRY_AFTER_CONFIGURATION_CHANGE"), fields["recovery_action"])
            assertFalse(body, fields.toString().contains("private text") || fields.toString().contains(model))
        }
        val elsewhere = listOf("404 page not found", "<html><title>404 Not Found</title></html>", """{"detail":"Not Found"}""", """{"error":{"message":"Invalid URL (POST /v1/chat)","type":"invalid_request_error"}}""")
        for (body in elsewhere) assertEquals(body, ProviderRejectionDiagnostics.NotFoundCause.ADDRESS, cause(body))
        // A reply that names the model for another reason, or gives no reason, leaves the cause open.
        val open = listOf("", "{}", """{"error":{"message":"Not Found"}}""", """{"error":{"message":"Tool of Qwen3-Coder:30b failed: file not found"}}""", """{"error":{"message":"model other not found"}}""")
        for (body in open) assertNull(body, cause(body))
        assertNull(cause(missing.first(), 400))
        // Without the name of a custom profile nothing changes for the known providers.
        assertEquals(JsonPrimitive("NOT_FOUND"), ProviderRejectionDiagnostics.response(404, missing.first(), ProviderRejectionDiagnostics.Contract.CHAT_COMPLETIONS)["provider_rejection_category"])

        val custom = ProviderRequestConfig(apiUrl = "https://models.example/v1", token = null, providerType = "CUSTOM")
        assertTrue(custom.customNotFound(404, missing.first(), model, "x").let { it.contains(model) && it.contains("model name") })
        assertTrue(custom.customNotFound(404, elsewhere.first(), model, "HTTP 404").contains("Check the API address"))
        assertTrue(custom.customNotFound(404, open[2], model, "Not Found").let { it.contains("address and the model name") && it.contains("Not Found") })
        assertEquals("detail", custom.customNotFound(500, missing.first(), model, "detail"))
        assertEquals("detail", custom.copy(providerType = "OPENROUTER").customNotFound(404, missing.first(), model, "detail"))
    }

    @Test fun openRouter404DistinguishesPolicyModelRouteAndUnknownWithoutExportingProviderText() {
        val endpoint = "https://openrouter.ai/api/v1/chat/completions"
        fun rejected(body: String, url: String = endpoint) = ProviderRejectionDiagnostics.response(404, body, ProviderRejectionDiagnostics.Contract.CHAT_COMPLETIONS, url)
        val policy = """{"error":{"code":404,"message":"No endpoints found matching your data policy. private detail"}}"""
        val cases = listOf(
            Triple(rejected(policy), "PERMISSION", "POLICY_RESTRICTED"),
            Triple(rejected("""{"error":{"code":404,"message":"Provider returned error","metadata":{"raw":"{\"error\":{\"code\":\"model_not_found\",\"message\":\"private detail\"}}"}}}"""), "MODEL_UNAVAILABLE", "model ID"),
            Triple(rejected("""{"error":{"code":404,"message":"No endpoints found for private detail"}}"""), "UNAVAILABLE", "matching provider endpoint"),
            Triple(rejected("""{"error":{"code":404,"message":"No endpoints found that can handle the requested parameters."}}"""), "UNAVAILABLE", "matching provider endpoint"),
            Triple(rejected("""{"error":{"code":404,"message":"No endpoints available for this request."}}"""), "UNAVAILABLE", "matching provider endpoint"),
            Triple(rejected("""{"error":{"code":404,"message":"private detail"}}"""), "NOT_FOUND", "model ID and provider routing")
        )
        for ((result, category, hint) in cases) {
            assertEquals(JsonPrimitive(category), result["provider_rejection_category"])
            val message = ProviderRejectionDiagnostics.openRouterNotFoundMessage(result)
            assertTrue(message.contains(hint))
            assertFalse("private detail" in result.toString() || "private detail" in message)
        }
        assertEquals(JsonPrimitive(false), cases.first().first["retryable"])
        assertFalse("retryable" in cases.last().first)
        assertEquals(JsonPrimitive("NOT_FOUND"), rejected(policy, "https://proxy.example/api/v1/chat/completions")["provider_rejection_category"])
    }

    @Test fun openRouterAccountRestrictionsAreNotReportedAsAMissingModel() {
        val endpoint = "https://openrouter.ai/api/v1/chat/completions"
        for (text in listOf(
            "No endpoints found matching your data policy.",
            "No endpoints available matching your guardrail restrictions and data policy. Configure: https://openrouter.ai/settings/privacy",
            "No allowed providers are available for the selected model."
        )) {
            val result = ProviderRejectionDiagnostics.response(404, """{"error":{"code":404,"message":"$text"}}""", ProviderRejectionDiagnostics.Contract.CHAT_COMPLETIONS, endpoint)
            assertEquals(text, JsonPrimitive("PERMISSION"), result["provider_rejection_category"])
            assertEquals("The same request would be refused again", JsonPrimitive(false), result["retryable"])
            assertEquals(JsonPrimitive("RETRY_AFTER_CONFIGURATION_CHANGE"), result["recovery_action"])
            val message = ProviderRejectionDiagnostics.openRouterNotFoundMessage(result)
            assertTrue(message, message.startsWith("POLICY_RESTRICTED:") && message.contains("allowed-provider") && message.contains("choose another model"))
            assertFalse(message, message.contains("model ID"))
        }
    }

    @Test fun httpGoneRecordsStatusCategoryWithoutInventingAModelDeprecation() {
        val result = ProviderRejectionDiagnostics.response(410, """{"message":"private-model has changed","error":{"type":"private-provider-type","message":"private endpoint detail"}}""", ProviderRejectionDiagnostics.Contract.CHAT_COMPLETIONS)
        assertEquals(JsonPrimitive("GONE"), result["provider_rejection_category"])
        assertEquals(JsonPrimitive(false), result["retryable"])
        assertEquals(JsonPrimitive("RETRY_AFTER_CONFIGURATION_CHANGE"), result["recovery_action"])
        assertEquals(JsonPrimitive("CHAT_COMPLETIONS"), result["payload_contract"])
        assertTrue((result["provider_error_type_hash"] as JsonPrimitive).content.matches(Regex("[a-f0-9]{64}")))
        assertFalse(result.toString().contains("private-"))
        assertFalse("provider_parameter" in result)
    }

    @Test fun rejectionRetainsOnlyKnownParameterRootAndHashedFullPath() {
        val result = ProviderRejectionDiagnostics.response(400, """{"type":"error","error":{"type":"invalid_request_error","param":"messages[3].private-field","message":"secret-prompt","value":"secret-value"}}""", ProviderRejectionDiagnostics.Contract.ANTHROPIC_MESSAGES)
        assertEquals(JsonPrimitive("INVALID_REQUEST"), result["provider_rejection_category"])
        assertEquals(JsonPrimitive("messages"), result["provider_parameter"])
        assertEquals(JsonPrimitive("ANTHROPIC_MESSAGES"), result["payload_contract"])
        assertTrue((result["provider_parameter_path_hash"] as JsonPrimitive).content.matches(Regex("[a-f0-9]{64}")))
        for (secret in listOf("private-field", "secret-prompt", "secret-value", "invalid_request_error")) assertFalse(result.toString().contains(secret))
        val unknown = ProviderRejectionDiagnostics.response(400, """{"error":{"type":"private-parameter","param":"private-parameter"}}""", ProviderRejectionDiagnostics.Contract.CHAT_COMPLETIONS)
        assertFalse("provider_parameter" in unknown)
        assertTrue(unknown["provider_error_type_hash"] != unknown["provider_parameter_path_hash"])
    }

    @Test fun rateLimitedRoutePreservesTheCooldownPolicyAndExcludesPrivateComponents() {
        fun response(endpoint: String) = ProviderRejectionDiagnostics.response(429, "{}", ProviderRejectionDiagnostics.Contract.CHAT_COMPLETIONS, endpoint)
        val route = response("https://private:secret@example.test/v1/chat?token=a#private")
        assertEquals(response("https://example.test/v1/chat")["provider_route_hash"], route["provider_route_hash"])
        assertTrue(route["provider_route_hash"] != response("https://example.test/v2/chat")["provider_route_hash"])
        assertEquals(JsonPrimitive("RATE_LIMIT"), route["provider_rejection_category"])
        assertFalse("retryable" in route || "recovery_action" in route)
        assertFalse(route.toString().contains("private"))
    }

    @Test fun malformedResponseAndUnknownTypeLeaveTheMissingCauseUnclaimed() {
        for (body in listOf("not JSON", "[]", "x".repeat(256 * 1024 + 1))) {
            val result = ProviderRejectionDiagnostics.response(400, body, ProviderRejectionDiagnostics.Contract.ANTHROPIC_MESSAGES)
            assertEquals(JsonPrimitive("INVALID_REQUEST"), result["provider_rejection_category"])
            assertFalse("provider_error_type_hash" in result)
            assertFalse("provider_parameter_path_hash" in result)
        }
        val stream = ProviderRejectionDiagnostics.typed(200, "rate_limit_error", contract = ProviderRejectionDiagnostics.Contract.ANTHROPIC_MESSAGES)
        assertEquals(JsonPrimitive("RATE_LIMIT"), stream["provider_rejection_category"])
    }
}
