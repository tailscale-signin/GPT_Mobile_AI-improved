package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.github.GitHubReasoningEffort
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class AnthropicAdaptiveEffortTest {
    private val endpoint = "https://api.anthropic.com/v1"
    private val model = "claude-opus-4-7"
    private fun constraints(effort: IntelligenceEffort) = RequestConstraints(intelligenceEffort = effort)
    private fun config(effort: IntelligenceEffort, tokens: Int = 16_000, model: String = this.model) =
        AnthropicAdaptiveEffort.outputConfig(null, endpoint, model, true, tokens, constraints(effort))

    @Test fun qualifiedNativeModelsHonorSoftEffortWithinTheExistingOutputCap() {
        assertEquals(JsonPrimitive("low"), config(IntelligenceEffort.INSTANT)?.get("effort"))
        assertEquals(JsonPrimitive("medium"), config(IntelligenceEffort.FAST)?.get("effort"))
        assertNull(config(IntelligenceEffort.BALANCED))
        assertEquals(JsonPrimitive("high"), config(IntelligenceEffort.DEEP)?.get("effort"))
        assertEquals(JsonPrimitive("high"), config(IntelligenceEffort.PRO)?.get("effort"))
        assertEquals(JsonPrimitive("high"), config(IntelligenceEffort.PRO, 65_535)?.get("effort"))
        assertEquals(JsonPrimitive("xhigh"), config(IntelligenceEffort.PRO, 65_536)?.get("effort"))
        assertEquals(JsonPrimitive("high"), config(IntelligenceEffort.PRO, 65_536, "claude-sonnet-4-6")?.get("effort"))
        assertEquals(JsonPrimitive("high"), config(IntelligenceEffort.PRO, 65_536, "claude-opus-4-6")?.get("effort"))
        assertNull(config(IntelligenceEffort.PRO, 1024))
    }

    @Test fun softEffortCannotOverrideExplicitReasoningOrEngineeringAndDoesNotReachHelpers() {
        val preference = constraints(IntelligenceEffort.INSTANT)
        for (restricted in listOf(
            preference.copy(allowReasoning = false),
            preference.copy(reasoningModeOverride = ReasoningMode.OFF),
            preference.copy(reasoningModeOverride = ReasoningMode.ON),
            preference.copy(maximizeReasoning = true),
            preference.copy(gitHubEffort = GitHubReasoningEffort.MAXIMUM),
            preference.copy(requestRole = "github-claim-extraction"),
            preference.copy(sourceTranslation = true, allowTools = false)
        )) {
            assertNull(AnthropicAdaptiveEffort.outputConfig(null, endpoint, model, true, 65_536, restricted))
        }
    }

    @Test fun nativeEndpointMustMatchTheExactMessagesApiBase() {
        val preference = constraints(IntelligenceEffort.PRO)
        val schema = JsonObject(mapOf("format" to JsonObject(emptyMap())))
        for (url in listOf(
            "https://api.anthropic.com",
            "https://api.anthropic.com/",
            "https://api.anthropic.com/v1",
            "https://api.anthropic.com/v1/",
            "https://api.anthropic.com:443/v1"
        )) {
            val merged = AnthropicAdaptiveEffort.outputConfig(schema, url, model, true, 16_000, preference)
            assertEquals(JsonPrimitive("high"), merged?.get("effort"))
            assertEquals(schema["format"], merged?.get("format"))
        }
        for (url in listOf(
            "https://api.anthropic.com:8443/v1",
            "https://api.anthropic.com/proxy/v1",
            "https://api.anthropic.com/%76%31",
            "https://api.anthropic.com/v1/../v1",
            "https://api.anthropic.com/v1?route=custom",
            "https://api.anthropic.com/v1#alternate",
            "https://user@api.anthropic.com/v1"
        )) {
            assertSame(schema, AnthropicAdaptiveEffort.outputConfig(schema, url, model, true, 16_000, preference))
            assertNull(AnthropicAdaptiveEffort.outputConfig(null, url, model, true, 16_000, preference))
        }
    }

    @Test fun unsupportedRoutesAndExistingOutputConfigRemainUnchanged() {
        val preference = constraints(IntelligenceEffort.PRO)
        for (url in listOf("http://api.anthropic.com/v1", "https://api.anthropic.com.evil.example/v1", "https://proxy.example/v1")) {
            assertNull(AnthropicAdaptiveEffort.outputConfig(null, url, model, true, 65_536, preference))
        }
        assertNull(config(IntelligenceEffort.PRO, 65_536, "claude-3-haiku"))
        assertNull(config(IntelligenceEffort.PRO, 65_536, "custom-claude-opus-4-7"))
        assertNull(AnthropicAdaptiveEffort.outputConfig(null, endpoint, model, false, 65_536, preference))
        val format = Json.parseToJsonElement("""{"format":{"type":"json_schema","schema":{"type":"object"}}}""") as JsonObject
        val merged = AnthropicAdaptiveEffort.outputConfig(format, endpoint, model, true, 16_000, preference)
        assertEquals(format["format"], merged?.get("format"))
        assertEquals(JsonPrimitive("high"), merged?.get("effort"))
        val preconfigured = JsonObject(format + ("effort" to JsonPrimitive("medium")))
        assertSame(preconfigured, AnthropicAdaptiveEffort.outputConfig(preconfigured, endpoint, model, true, 65_536, preference))
    }
}
