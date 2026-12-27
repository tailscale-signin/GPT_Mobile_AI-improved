package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.context.LlamaReasoningOptions
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.context.ReasoningPolicy
import dev.chungjungsoo.gptmobile.data.context.ReasoningTemplateControl
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReasoningControlReceiptTest {
    @Test fun liveIndicatorSeparatesRequestedEffortFromProviderAcknowledgement() {
        val request = ReasoningControlReceipt.fromPayload("""{"reasoning":{"effort":"high"}}""", true)
        assertEquals("requested high reasoning", request.progressLabel())
        assertEquals("provider reported low reasoning", request.copy(acknowledgedEffort = "low").progressLabel())
        assertEquals("requested high reasoning", request.copy(acknowledgedEffort = "untrusted text").progressLabel())
        assertEquals("no reasoning setting sent", ReasoningControlReceipt.fromPayload("{}", true).progressLabel())
        assertEquals("requested reasoning off", ReasoningControlReceipt.fromPayload("""{"reasoning":{"enabled":false}}""", false).progressLabel())
        assertEquals("conflicting reasoning settings sent", ReasoningControlReceipt.fromPayload("""{"reasoning":{"enabled":false,"max_tokens":512}}""", false).progressLabel())
    }

    @Test fun openRouterBudgetIsRecordedAsRequestedControlWithoutClaimingProviderExecution() {
        val receipt = ReasoningControlReceipt.fromPayload("""{"reasoning":{"max_tokens":4096,"exclude":true}}""", true)
        assertEquals("reasoning.max_tokens=4096", receipt.transmittedControl)
        assertEquals(JsonPrimitive(4096), receipt.serializedControls?.get("reasoning.max_tokens"))
        assertEquals("EFFORT_ONLY", receipt.providerSupport)
        assertFalse(receipt.transmitsDisable)
        assertEquals(kotlinx.serialization.json.JsonNull, receipt.evidence()["effective_reasoning"])
        for (invalid in listOf("\"4096\"", "-1", "16777217", "999999999999999999999")) {
            assertNull(ReasoningControlReceipt.fromPayload("""{"reasoning":{"max_tokens":$invalid}}""", true).transmittedControl)
        }
        assertFalse(ReasoningControlReceipt.fromPayload("""{"reasoning":{"max_tokens":0}}""", true).transmitsDisable)
        val conflict = ReasoningControlReceipt.fromPayload("""{"reasoning":{"enabled":false,"max_tokens":1024}}""", false)
        assertEquals("CONFLICTING", conflict.providerSupport)
        assertFalse(conflict.transmitsDisable)
    }

    @Test fun llamaControlsUseTheFinalOutputLimitAndNeverPublishTransitionText() {
        val initial = Json.parseToJsonElement("""{"max_tokens":16384,"chat_template_kwargs":{"other":1,"thinking":false}}""") as JsonObject
        val decision = ReasoningPolicy.resolve(ReasoningMode.ON, true, ReasoningTemplateControl.ENABLE_THINKING)
        val controls = LlamaReasoningOptions("max", 8192, "Private transition", false)
        val request = controls.resolve(decision.effective, null).applyTo(ReasoningPolicy.apply(initial, decision))
        val first = applyOutputAllowance(request, "LLAMA", 4096)
        assertEquals(JsonPrimitive(3072), first["reasoning_budget_tokens"])
        val final = applyOutputAllowance(first, "LLAMA", 880)
        assertEquals(JsonPrimitive(660), final["reasoning_budget_tokens"])
        assertEquals(final, applyOutputAllowance(final, "LLAMA", 880))
        assertEquals(JsonPrimitive("Private transition"), final["reasoning_budget_message"])
        assertEquals(JsonPrimitive("max"), final["reasoning_effort"])
        assertEquals(Json.parseToJsonElement("""{"enable_thinking":true,"other":1,"preserve_reasoning":false}"""), final["chat_template_kwargs"])
        val receipt = ReasoningControlReceipt.fromPayload(final.toString(), true)
        val evidence = receipt.evidence().toString()
        assertFalse(evidence.contains("Private transition"))
        assertTrue(evidence.contains("reasoning_budget_message_present"))
        assertTrue(evidence.contains("reasoning_budget_tokens=660"))
        assertFalse(receipt.transmitsDisable)
        assertEquals(JsonPrimitive(8192), applyOutputAllowance(request, "OPENAI", 880)["reasoning_budget_tokens"])
    }

    @Test fun llamaPositiveBudgetPreservesMandatoryVisibleOutputAcrossReplans() {
        val request = Json.parseToJsonElement("""{"max_tokens":16384,"reasoning_effort":"high","reasoning_budget_tokens":8192}""") as JsonObject
        val initial = applyOutputAllowance(request, "LLAMA", 4096, minimumVisibleTokens = 3072)
        assertEquals(JsonPrimitive(1024), initial["reasoning_budget_tokens"])
        val reduced = applyOutputAllowance(initial, "LLAMA", 880, minimumVisibleTokens = 768)
        assertEquals(JsonPrimitive(112), reduced["reasoning_budget_tokens"])
        assertEquals(reduced, applyOutputAllowance(reduced, "LLAMA", 880, minimumVisibleTokens = 768))
        assertEquals(JsonPrimitive(112), applyOutputAllowance(reduced, "LLAMA", 4096, minimumVisibleTokens = 3072)["reasoning_budget_tokens"])
        for (minimum in listOf(512L, 1024L)) {
            val final = applyOutputAllowance(reduced, "LLAMA", 512, minimumVisibleTokens = minimum)
            assertEquals(JsonPrimitive(0), final["reasoning_budget_tokens"])
            assertFalse(final.containsKey("reasoning_effort"))
            assertFalse(ReasoningControlReceipt.fromPayload(final.toString(), true).transmitsDisable)
        }
        assertEquals(JsonPrimitive(3072), applyOutputAllowance(request, "LLAMA", 4096)["reasoning_budget_tokens"])
    }

    @Test fun immediateEndAndInheritedBudgetRemainDistinctFromVerifiedTemplateOff() {
        for (tokens in listOf(-1, 0)) {
            val options = LlamaReasoningOptions("high", tokens, preserve = false)
            val configured = options.resolve(ReasoningMode.AUTO, null).applyTo(JsonObject(emptyMap()))
            val wire = applyOutputAllowance(configured, "LLAMA", 1)
            assertEquals(JsonPrimitive(tokens), wire["reasoning_budget_tokens"])
            assertFalse(ReasoningControlReceipt.fromPayload(wire.toString(), true).transmitsDisable)
            assertEquals(tokens != 0, wire.containsKey("reasoning_effort"))
        }
        val decision = ReasoningPolicy.resolve(ReasoningMode.OFF, true, ReasoningTemplateControl.THINKING)
        val options = LlamaReasoningOptions("high", 300, "Finish", true)
        val wire = options.resolve(decision.effective, null).applyTo(ReasoningPolicy.apply(JsonObject(emptyMap()), decision))
        assertEquals(Json.parseToJsonElement("""{"chat_template_kwargs":{"thinking":false}}"""), wire)
        assertTrue(ReasoningControlReceipt.fromPayload(wire.toString(), false).transmitsDisable)
    }

    @Test fun nativeWireControlsPreserveIntentWithoutConfusingVisibilityWithBackendDisable() {
        val config = ProviderRequestConfig(
            "https://private.example/v1",
            "credential-must-not-appear",
            profileRevision = "c".repeat(64),
            configuredProfileReasoning = true,
            allowReasoning = false,
            maximizeReasoning = true
        )
        val responses = ReasoningControlReceipt.fromPayload("""{"reasoning":{"effort":"high","secret":"private"},"input":"private prompt"}""", config)
        assertEquals("reasoning.effort=high", responses.transmittedControl)
        assertEquals("EFFORT_ONLY", responses.providerSupport)
        assertTrue(responses.disableRequested)
        assertFalse(responses.transmitsDisable)
        assertEquals(true, responses.requestedMaximizeReasoning)
        val anthropic = ReasoningControlReceipt.fromPayload("""{"thinking":{"type":"enabled","budget_tokens":1024,"display":"private"}}""", config)
        assertEquals("thinking.type=enabled;thinking.budget_tokens=1024", anthropic.transmittedControl)
        assertFalse(anthropic.transmitsDisable)
        val visibility = ReasoningControlReceipt.fromPayload("""{"generationConfig":{"thinkingConfig":{"includeThoughts":false}}}""", config)
        assertEquals("VISIBILITY_ONLY", visibility.providerSupport)
        assertFalse(visibility.transmitsDisable)
        val disabled = ReasoningControlReceipt.fromPayload("""{"generationConfig":{"thinkingConfig":{"thinkingBudget":0,"includeThoughts":false}}}""", config)
        assertTrue(disabled.transmitsDisable)
        for (receipt in listOf(responses, anthropic, visibility, disabled)) {
            val evidence = receipt.evidence()
            assertEquals(kotlinx.serialization.json.JsonNull, evidence["effective_reasoning"])
            assertEquals(kotlinx.serialization.json.JsonPrimitive("NOT_MEASURED"), evidence["effective_settings_source"])
            assertFalse(evidence.toString().contains("private"))
            assertFalse(evidence.toString().contains("credential"))
        }
        val malformed = ReasoningControlReceipt.fromPayload("""{"reasoning":{"enabled":"false","effort":"secret"},"thinking":{"budget_tokens":"1024"},"generationConfig":{"thinkingConfig":{"thinkingBudget":"0","includeThoughts":"false"}}}""", config)
        assertNull(malformed.transmittedControl)
        assertFalse(malformed.transmitsDisable)
        assertEquals("NOT_TRANSMITTED", malformed.providerSupport)
        assertNull(ReasoningControlReceipt.fromPayload("""{"generationConfig":{"thinkingConfig":{"thinkingBudget":999999999999999999999}}}""", config).transmittedControl)
    }

    @Test fun acceptedSliderAndNativeAnthropicWireEffortAreSeparateFromObservedBehavior() {
        val config = ProviderRequestConfig(
            "https://api.anthropic.com/v1",
            null,
            requestedIntelligenceEffort = dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.PRO
        )
        val receipt = ReasoningControlReceipt.fromPayload("""{"thinking":{"type":"adaptive"},"output_config":{"effort":"high","format":{"schema":{"secret":"private"}}}}""", config)
        val evidence = receipt.evidence()
        assertEquals(kotlinx.serialization.json.JsonPrimitive("PRO"), evidence["requested_intelligence_effort"])
        assertEquals("thinking.type=adaptive;output_config.effort=high", receipt.transmittedControl)
        assertFalse(receipt.transmitsDisable)
        assertEquals(kotlinx.serialization.json.JsonNull, evidence["effective_reasoning"])
        assertFalse(evidence.toString().contains("private"))
        val unsupported = ReasoningControlReceipt.fromPayload("""{"output_config":{"effort":"unrecognized"}}""", config)
        assertNull(unsupported.transmittedControl)
        assertEquals("NOT_TRANSMITTED", unsupported.providerSupport)
        assertEquals(kotlinx.serialization.json.JsonPrimitive("PRO"), unsupported.evidence()["requested_intelligence_effort"])
    }

    @Test fun explicitOffAndEitherSupportedTemplateParameterRemainObservableWithoutClaimingServerSupport() {
        for (parameter in listOf("enable_thinking", "thinking")) {
            val receipt = ReasoningControlReceipt.fromPayload("""{"chat_template_kwargs":{"$parameter":false}}""", allowReasoning = true, requestedMode = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF)
            assertTrue(receipt.disableRequested)
            assertEquals("chat_template_kwargs.$parameter=false", receipt.transmittedControl)
            assertTrue(receipt.transmitsDisable)
            assertEquals("UNVERIFIED", receipt.providerSupport)
        }
        val absent = ReasoningControlReceipt.fromPayload("{}", allowReasoning = true, requestedMode = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF)
        assertTrue(absent.disableRequested)
        assertFalse(absent.transmitsDisable)
        assertEquals("NOT_TRANSMITTED", absent.providerSupport)
    }

    @Test fun nativeGoogleLevelReceiptNeverClaimsDisableOrObservedComputation() {
        val config = ProviderRequestConfig(
            "https://generativelanguage.googleapis.com/",
            null,
            allowReasoning = false,
            requestedIntelligenceEffort = dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.INSTANT
        )
        val receipt = ReasoningControlReceipt.fromPayload("""{"generationConfig":{"thinkingConfig":{"thinkingLevel":"MINIMAL","private":"hidden"}}}""", config)
        assertTrue(receipt.disableRequested)
        assertFalse(receipt.transmitsDisable)
        assertEquals("generationConfig.thinkingConfig.thinkingLevel=MINIMAL", receipt.transmittedControl)
        assertEquals("EFFORT_ONLY", receipt.providerSupport)
        assertEquals(kotlinx.serialization.json.JsonNull, receipt.evidence()["effective_reasoning"])
        assertFalse(receipt.evidence().toString().contains("hidden"))
        assertNull(ReasoningControlReceipt.fromPayload("""{"generationConfig":{"thinkingConfig":{"thinkingLevel":"arbitrary"}}}""", config).transmittedControl)
    }

    @Test fun requestedDisableDoesNotInventATransmittedControl() {
        val receipt = ReasoningControlReceipt.fromPayload("""{"model":"automatic"}""", allowReasoning = false)
        assertTrue(receipt.disableRequested)
        assertNull(receipt.transmittedControl)
        assertFalse(receipt.transmitsDisable)
        assertEquals("NOT_TRANSMITTED", receipt.providerSupport)
    }

    @Test fun effortReductionAndDisableAreDifferentWireCapabilities() {
        val effort = ReasoningControlReceipt.fromPayload("""{"reasoning_effort":"low"}""", allowReasoning = false)
        assertEquals("reasoning_effort=low", effort.transmittedControl)
        assertFalse(effort.transmitsDisable)
        assertEquals("EFFORT_ONLY", effort.providerSupport)
        val disable = ReasoningControlReceipt.fromPayload("""{"reasoning":{"enabled":false}}""", allowReasoning = false)
        assertTrue(disable.transmitsDisable)
        assertEquals("UNVERIFIED", disable.providerSupport)
    }

    @Test fun requestSnapshotKeepsConfiguredIntentAndWireAcknowledgmentSeparateFromUnmeasuredEffectiveSetting() {
        val receipt = ReasoningControlReceipt.fromPayload(
            """{"reasoning_effort":"low"}""",
            allowReasoning = false,
            requestedMode = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF,
            profileRevision = "a".repeat(64),
            configuredProfileReasoning = false
        )
        val evidence = receipt.evidence()
        assertEquals(kotlinx.serialization.json.JsonPrimitive("a".repeat(64)), evidence["profile_revision"])
        assertEquals(kotlinx.serialization.json.JsonPrimitive(false), evidence["configured_profile_reasoning"])
        assertEquals(kotlinx.serialization.json.JsonPrimitive("OFF"), evidence["requested_mode"])
        assertEquals(kotlinx.serialization.json.JsonPrimitive("reasoning_effort=low"), evidence["serialized_control"])
        assertEquals(kotlinx.serialization.json.JsonPrimitive(false), evidence["serialized_disable"])
        assertEquals(kotlinx.serialization.json.JsonNull, evidence["effective_reasoning"])
        assertEquals(kotlinx.serialization.json.JsonPrimitive("NOT_MEASURED"), evidence["effective_settings_source"])
        assertEquals(kotlinx.serialization.json.JsonNull, receipt.copy(profileRevision = "invalid-revision").evidence()["profile_revision"])
    }

    @Test fun contradictoryNativeControlsCannotQualifyAnUnambiguousDisableReceipt() {
        val cases = listOf(
            """{"reasoning":{"enabled":false,"effort":"high"}}""",
            """{"reasoning":{"enabled":true},"reasoning_effort":"none"}""",
            """{"chat_template_kwargs":{"enable_thinking":false,"thinking":true}}""",
            """{"thinking":{"type":"disabled","budget_tokens":1024}}""",
            """{"generationConfig":{"thinkingConfig":{"thinkingBudget":0,"thinkingLevel":"LOW"}}}""",
            """{"reasoning_effort":"none","generationConfig":{"thinkingConfig":{"thinkingBudget":-1}}}"""
        )
        for (payload in cases) {
            val receipt = ReasoningControlReceipt.fromPayload(payload, allowReasoning = false)
            assertTrue(receipt.disableRequested)
            assertFalse(receipt.transmitsDisable)
            assertEquals("CONFLICTING", receipt.providerSupport)
            assertTrue(receipt.serializedControls.orEmpty().size >= 2)
            assertEquals(kotlinx.serialization.json.JsonPrimitive(false), receipt.evidence()["serialized_disable"])
            assertEquals(kotlinx.serialization.json.JsonNull, receipt.evidence()["effective_reasoning"])
        }
    }

    @Test fun documentedMaximumEffortsRemainObservableAndCannotHideConflicts() {
        for (effort in listOf("max", "ultra")) {
            for ((payload, control) in listOf(
                """{"reasoning_effort":"$effort"}""" to "reasoning_effort=$effort",
                """{"reasoning":{"effort":"$effort"}}""" to "reasoning.effort=$effort"
            )) {
                val receipt = ReasoningControlReceipt.fromPayload(payload, allowReasoning = false)
                assertEquals(control, receipt.transmittedControl)
                assertEquals("EFFORT_ONLY", receipt.providerSupport)
                assertFalse(receipt.transmitsDisable)
                assertEquals(kotlinx.serialization.json.JsonNull, receipt.evidence()["effective_reasoning"])
            }
            val conflict = ReasoningControlReceipt.fromPayload(
                """{"thinking":{"type":"disabled"},"reasoning_effort":"$effort"}""",
                allowReasoning = false
            )
            assertEquals("CONFLICTING", conflict.providerSupport)
            assertFalse(conflict.transmitsDisable)
            assertEquals(2, conflict.serializedControls.orEmpty().size)
        }
    }

    @Test fun visibilityAndOutputStyleDoNotTurnARealDisableIntoAConflict() {
        val cases = listOf(
            """{"generationConfig":{"thinkingConfig":{"thinkingBudget":0,"includeThoughts":true}}}""",
            """{"thinking":{"type":"disabled"},"output_config":{"effort":"high"}}""",
            """{"reasoning":{"enabled":false,"effort":"none"}}"""
        )
        for (payload in cases) {
            val receipt = ReasoningControlReceipt.fromPayload(payload, allowReasoning = false)
            assertTrue(receipt.transmitsDisable)
            assertEquals("UNVERIFIED", receipt.providerSupport)
            assertEquals(kotlinx.serialization.json.JsonNull, receipt.evidence()["effective_reasoning"])
        }
    }
}
