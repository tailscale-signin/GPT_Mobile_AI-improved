package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.context.LlamaReasoningOptions
import dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPreference
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.context.ReasoningPreferenceOrigin
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ProviderConnection
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayExclusiveConnectionKey
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class GatewayExecutionSelectionTest {
    private val profile = PlatformV2(uid = "profile-a", name = "Chosen A", compatibleType = ClientType.LLAMA, apiUrl = "http://127.0.0.1:8080/v1", model = "A", secretRef = "vault-reference", temperature = .2f)

    @Test fun credentialsCanRefreshWithoutChangingSelectedIdentityOrPersistingSecrets() {
        val original = executionSelection(profile.copy(token = "first-secret"), null, "private-chat")
        val refreshed = executionSelection(profile.copy(token = "second-secret"), null, "private-chat")
        assertEquals(original, refreshed)
        assertFalse(Json.encodeToString(original).contains("secret"))
        assertEquals("vault-reference", original.credentialReference)
    }

    @Test fun modelEndpointAndSamplerEditsProduceNewSnapshotWhileOldSelectionSurvives() {
        val selected = executionSelection(profile, null, "private-chat")
        for (changed in listOf(profile.copy(model = "B"), profile.copy(apiUrl = "http://127.0.0.1:8081/v1"), profile.copy(temperature = .5f))) {
            assertNotEquals(selected.profileRevision, executionSelection(changed, null, "private-chat").profileRevision)
        }
        assertEquals("A", selected.requestedModelId)
        assertEquals("http://127.0.0.1:8080/v1", selected.configuredEndpoint)
    }

    @Test fun providerConnectionMismatchCannotSilentlySelectAnotherRoute() {
        val linked = profile.copy(providerConnectionUid = "connection-a")
        val other = ProviderConnection(uid = "connection-a", name = "Other route", compatibleType = ClientType.LLAMA, apiUrl = "http://127.0.0.1:9090/v1")
        assertThrows(IllegalStateException::class.java) { executionSelection(linked, other, "private-chat") }
        assertThrows(IllegalStateException::class.java) { executionSelection(linked, null, "private-chat") }
    }

    @Test fun normalizedEndpointKeepsHostPortAndEncodedPathIdentity() {
        assertEquals("http://example.test:8080/p%2Fath", selectedEndpoint("HTTP://EXAMPLE.TEST:8080/p%2Fath/"))
        assertThrows(IllegalArgumentException::class.java) { selectedEndpoint("http://user:secret@example.test") }
        assertThrows(IllegalArgumentException::class.java) { selectedEndpoint("http://example.test/v1?backend=other") }
        assertNotEquals(selectedEndpoint("http://localhost:8080"), selectedEndpoint("http://127.0.0.1:8080"))
    }

    @Test fun strictAdmissionRejectsServerModelOrProfileSubstitution() {
        val selection = executionSelection(profile, null, "private-chat")
        val result = admission(selection)
        result.verify(selection)
        assertThrows(IllegalStateException::class.java) {
            result.copy(binding = JsonObject(result.binding + ("requested_model_id" to JsonPrimitive("B")))).verify(selection)
        }
        assertThrows(IllegalStateException::class.java) {
            result.copy(capabilities = JsonObject(result.capabilities + ("reported_model_id" to JsonPrimitive("B")))).verify(selection)
        }
        assertEquals(result, Json.decodeFromString<GatewayExecutionAdmission>(Json.encodeToString(result)))
    }

    private val locked = AppFeatureSettings(
        localOnlyGatewayProfiles = mapOf(profile.uid to gatewayExclusiveConnectionKey(profile.uid, profile.apiUrl))
    )

    @Test fun localOnlyEngineeringRequiresExplicitModelAndTheLockedInferenceEndpoint() {
        val selected = locked.engineeringSelection(profile.copy(model = "chat-model"), null, "chat", null, null)
        assertEquals("chat-model", selected.requestedModelId)
        assertEquals(listOf("SELECTED_ONLY", "MODEL_IDENTITY", "CONTEXT_BUDGET", "LOCAL_ONLY"), selected.requiredCapabilityPolicy)
        assertEquals(selected, Json.decodeFromString<GatewayExecutionSelection>(Json.encodeToString(selected)))
        for (other in listOf(profile.copy(apiUrl = "http://localhost:8080/v1"), profile.copy(model = "auto"), profile.copy(model = "AUTOMATIC"))) {
            assertThrows(IllegalStateException::class.java) { locked.engineeringSelection(other, null, "chat", null, null) }
        }
    }

    @Test fun legacyGatewayCannotAcceptLockedEngineeringButUnrelatedProfilesAreUnchanged() {
        val legacy = Json.decodeFromString<GatewayEngineeringCapabilities>("""{"service":"engineering-gateway","protocol_version":1}""")
        val strict = locked.engineeringSelection(profile, null, "chat", null, null)
        assertThrows(IllegalStateException::class.java) { legacy.requireExecutionSupport(strict) }
        val compatible = Json.decodeFromString<GatewayEngineeringCapabilities>("""{"service":"engineering-gateway","protocol_version":1,"local_only_execution_v1":true}""")
        compatible.requireExecutionSupport(strict)
        val other = profile.copy(uid = "other")
        val ordinary = locked.engineeringSelection(other, null, "chat", null, null)
        assertEquals(executionSelection(other, null, "chat"), ordinary)
        legacy.requireExecutionSupport(ordinary)
        admission(ordinary).verify(ordinary)
    }

    @Test fun savedEngineeringCannotWeakenLocalOnlyOrRetrofitItOnAnUnlockedBinding() {
        val selection = locked.engineeringSelection(profile, null, "chat", null, null)
        val legacy = admission(selection)
        assertThrows(IllegalStateException::class.java) { legacy.verify(selection) }
        fun withPolicy(policy: List<String>) = legacy.copy(
            binding = JsonObject(legacy.binding + ("required_capability_policy" to JsonArray(policy.sorted().map(::JsonPrimitive))))
        )
        val original = withPolicy(selection.requiredCapabilityPolicy)
        original.verify(selection)
        val retained = AppFeatureSettings().engineeringSelection(profile, null, "chat", null, original.binding)
        assertEquals(selection, retained)
        val permissive = withPolicy(selection.requiredCapabilityPolicy - "LOCAL_ONLY")
        val newlyLocked = locked.engineeringSelection(profile, null, "chat", null, permissive.binding)
        assertThrows(IllegalStateException::class.java) { permissive.verifySelection(newlyLocked) }
        assertThrows(IllegalStateException::class.java) { withPolicy(listOf("LOCAL_ONLY")).verifySelection(selection) }
    }

    @Test fun unsupportedOllamaOptionsFailInsteadOfDroppingSelectedParameters() {
        assertThrows(IllegalStateException::class.java) {
            executionSelection(profile.copy(ollamaOptions = "{\"draft_model\":\"B\"}"), null, "private-chat")
        }
        val selected = executionSelection(profile.copy(ollamaOptions = "{\"num_ctx\":32768,\"seed\":7}"), null, "private-chat")
        assertEquals(JsonPrimitive(32768), selected.generationParameters["context_tokens"])
        assertEquals(JsonPrimitive(7), selected.generationParameters["seed"])
    }

    @Test fun selectedLlamaControlsRemainBoundWhileTheInstructionIsOnlySentOnAdmission() {
        val message = "Conclua agora. Give the result."
        val options = LlamaReasoningOptions("slider", budgetMessage = message, preserve = false)
        val preference = ProfileReasoningPreference(ReasoningMode.AUTO, ReasoningPreferenceOrigin.USER, options)
        val features = AppFeatureSettings(
            profileReasoningPreferences = mapOf(profile.uid to preference),
            conversationIntelligenceEffort = mapOf(8 to IntelligenceEffort.PRO, 9 to IntelligenceEffort.INSTANT)
        )
        val selected = executionSelection(profile, null, "private-chat", features.gatewayLlamaPolicy(profile, 8))
        assertFalse("reasoning" in selected.generationParameters)
        assertEquals(JsonPrimitive("xhigh"), selected.generationParameters["reasoning_effort"])
        assertEquals(JsonPrimitive(8192), selected.generationParameters["reasoning_budget_tokens"])
        assertEquals(JsonPrimitive(false), selected.generationParameters["preserve_reasoning"])
        assertFalse(Json.encodeToString(selected).contains(message))
        val admissionRequest = selected.forAdmission(message)
        assertEquals(JsonPrimitive(message), admissionRequest.generationParameters["reasoning_budget_message"])
        assertFalse("reasoning_budget_message_sha256" in admissionRequest.generationParameters)
        assertThrows(IllegalStateException::class.java) { selected.forAdmission(null) }
        assertThrows(IllegalStateException::class.java) { selected.forAdmission("different") }
        val fast = executionSelection(profile, null, "private-chat", features.gatewayLlamaPolicy(profile, 9))
        assertEquals(JsonPrimitive(0), fast.generationParameters["reasoning_budget_tokens"])
        assertNotEquals(selected.profileRevision, fast.profileRevision)
        admission(selected).verify(selected)
        assertThrows(IllegalStateException::class.java) { admission(selected).verify(fast) }
    }

    @Test fun conversationOffSuppressesProfileThinkingAndOtherProvidersStayIsolated() {
        val options = LlamaReasoningOptions("high", 256, "Finish", true)
        val preference = ProfileReasoningPreference(ReasoningMode.ON, ReasoningPreferenceOrigin.USER, options)
        val features = AppFeatureSettings(
            profileReasoningPreferences = mapOf(profile.uid to preference),
            conversationReasoning = mapOf(8 to false)
        )
        val policy = features.gatewayLlamaPolicy(profile, 8)
        val selected = executionSelection(profile, null, "private-chat", policy)
        assertEquals(JsonPrimitive(false), selected.generationParameters["reasoning"])
        assertFalse("reasoning_effort" in selected.generationParameters)
        assertFalse("reasoning_budget_message_sha256" in selected.generationParameters)
        assertFalse("reasoning_budget_tokens" in selected.generationParameters)
        assertEquals(null, features.gatewayLlamaPolicy(profile.copy(compatibleType = ClientType.OLLAMA), 8))
        assertThrows(IllegalArgumentException::class.java) {
            executionSelection(profile.copy(compatibleType = ClientType.OLLAMA), null, "private-chat", policy)
        }
    }

    private fun admission(selected: GatewayExecutionSelection) = GatewayExecutionAdmission(
        binding = buildJsonObject {
            put("binding_id", "bind_" + "a".repeat(32))
            put("routing_policy", "SELECTED_ONLY")
            put("profile_uid", selected.profileUid)
            put("profile_revision", selected.profileRevision)
            put("provider_connection_id", selected.providerConnectionId)
            put("provider_connection_revision", selected.providerConnectionRevision)
            put("provider_kind", selected.providerKind)
            put("requested_model_id", selected.requestedModelId)
            put("privacy_scope", selected.privacyScope)
            put("tool_owner", selected.toolOwner)
            put("configured_endpoint_identity", selectionDigest(JsonPrimitive(selected.configuredEndpoint)))
            put("generation_parameters", selected.generationParameters)
        },
        capabilities = buildJsonObject {
            put("requested_model_id", selected.requestedModelId)
            put("reported_model_id", selected.requestedModelId)
        }
    )
}
