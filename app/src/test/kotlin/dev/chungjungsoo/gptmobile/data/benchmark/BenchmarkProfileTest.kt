package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterOptions
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkProfileTest {
    @Test fun settingsReceiptRetainsPolicyRequestBeforeLocalSchemaSafety() {
        val profile = PlatformV2(name = "Local", compatibleType = ClientType.LITERT_LM, reasoning = true)
        val fixture = BenchmarkIntelligenceFixtures.batches(0).first()
        val sample = BenchmarkSample(fixture.id, fixture.label, fixture.category, BenchmarkOutcome.PASSED)
        val policy = BenchmarkExecutionPolicy.PROFILE_SETTINGS_V1
        val receipt = benchmarkSettingsReceipt(profile, fixture, policy, sample, BenchmarkRequestContext(policy, requireNotNull(fixture.responseSchemaJson)))

        assertEquals(true, receipt.policyRequested?.reasoning)
        assertFalse(receipt.requested.reasoning)
        assertEquals("false", receipt.appAppliedSafetyOverrides["thinking"])
        assertNull(receipt.sent)
        assertNull(receipt.acknowledged)
        assertEquals(receipt, Json.decodeFromString<BenchmarkSettingsReceipt>(Json.encodeToString(receipt)))
        val legacy = receipt.copy(policyRequested = null)
        val legacyJson = Json.encodeToString(legacy)
        assertFalse("policyRequested" in legacyJson)
        assertNull(Json.decodeFromString<BenchmarkSettingsReceipt>(legacyJson).policyRequested)
    }

    @Test fun settingsReceiptKeepsRemotePolicyRequestDistinctFromSavedProfileAndWireEvidence() {
        val profile = PlatformV2(name = "Remote", compatibleType = ClientType.OPENROUTER, reasoning = true)
        val fixture = BenchmarkCase("task", "Task", "task", "Reply OK", "OK")
        val sample = BenchmarkSample(fixture.id, fixture.label, fixture.category, BenchmarkOutcome.PASSED)
        val receipt = benchmarkSettingsReceipt(profile, fixture, BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1, sample)

        assertTrue(receipt.profile.reasoning)
        assertEquals(false, receipt.policyRequested?.reasoning)
        assertEquals(receipt.policyRequested, receipt.requested)
        assertTrue(receipt.appAppliedSafetyOverrides.isEmpty())
        assertNull(receipt.sent)
        assertNull(receipt.acknowledged)
    }

    @Test fun intelligentExecutionIsBoundedAndUsesItsOwnConfigurationIdentity() {
        val profile = PlatformV2(name = "Remote", compatibleType = ClientType.OPENROUTER, reasoning = true)
        val policy = BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1
        val fixture = BenchmarkCase(
            id = "engineering",
            label = "Engineering",
            category = "tools",
            prompt = "Test",
            workload = GitHubEngineeringBenchmarkSuite.WORKLOAD
        )
        val category = fixture.requestCategoryFor(policy)
        assertEquals("tools", fixture.requestCategoryFor(BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1))
        assertEquals("tools", fixture.requestCategoryFor(BenchmarkExecutionPolicy.PROFILE_SETTINGS_V1))
        assertEquals("engineering_tools_output_4096", category)
        assertEquals(4096, benchmarkProfile(profile, true, category, policy).maxTokens)
        assertTrue(benchmarkProfile(profile, true, category, policy).reasoning)
        assertFalse(benchmarkProfile(profile.copy(reasoning = false), true, category, policy).reasoning)
        assertFalse(benchmarkProfile(profile, true, "tools", policy).reasoning)
        assertFalse(benchmarkProfile(profile, false, "speed", policy).reasoning)
        assertEquals(3, BenchmarkExecutionPolicy.entries.map { benchmarkConfigKey(profile, executionPolicy = it) }.distinct().size)
    }

    @Test
    fun intelligencePreservesReasoningWhileKeepingLocalOutputBounded() {
        val profile = PlatformV2(name = "Local", compatibleType = ClientType.LITERT_LM, reasoning = true)
        assertTrue(benchmarkProfile(profile, false, IntelligenceBenchmark.CATEGORY).reasoning)
        assertEquals(2048, benchmarkProfile(profile, false, IntelligenceBenchmark.CATEGORY).maxTokens)
        assertEquals(512, benchmarkProfile(profile.copy(reasoning = false), false, IntelligenceBenchmark.CATEGORY).maxTokens)
        assertFalse(benchmarkProfile(profile, false, "speed").reasoning)
        assertEquals(256, benchmarkProfile(profile, false, "task").maxTokens)
    }

    @Test fun correctnessAndThroughputHaveDifferentBudgetsForMandatoryReasoningModels() {
        val profile = PlatformV2(name = "Groq", model = "openai/gpt-oss-120b", compatibleType = ClientType.GROQ)
        assertEquals(4096, benchmarkProfile(profile, false, "speed").maxTokens)
        assertEquals(8192, benchmarkProfile(profile, false, "task").maxTokens)
        assertEquals(2048, benchmarkProfile(profile.copy(model = "other"), false, "json").maxTokens)
        assertEquals(4096, benchmarkProfile(profile.copy(model = "other"), false, IntelligenceBenchmark.CATEGORY).maxTokens)
    }

    @Test
    fun `fixture bounds override provider settings without modifying saved profile`() {
        val original = PlatformV2(name = "Remote", compatibleType = ClientType.OPENROUTER, maxTokens = null, reasoning = true, stream = false, openRouterRouting = "{\"temperature\":1.5,\"stream\":false,\"max_tokens\":9999,\"provider\":{\"sort\":\"latency\"}}")
        val bounded = benchmarkProfile(original, true)
        val options = Json.parseToJsonElement(bounded.openRouterRouting!!).jsonObject
        assertEquals("0.0", options.getValue("temperature").jsonPrimitive.content)
        assertEquals("true", options.getValue("stream").jsonPrimitive.content)
        assertEquals("768", options.getValue("max_tokens").jsonPrimitive.content)
        assertEquals("latency", options.getValue("provider").jsonObject.getValue("sort").jsonPrimitive.content)
        assertFalse(bounded.reasoning)
        assertFalse(bounded.disableAllTools)
        assertTrue(bounded.stream)
        assertNull(original.maxTokens)
        assertTrue(original.reasoning)
    }

    @Test
    fun `benchmark preserves a profile that explicitly has reasoning disabled`() {
        val original = PlatformV2(
            name = "Non-reasoning",
            compatibleType = ClientType.OPENROUTER,
            reasoning = false
        )

        val bounded = benchmarkProfile(original, false)

        assertFalse(bounded.reasoning)
        assertFalse(original.reasoning)
    }

    @Test
    fun `legacy OpenRouter routing is preserved when adding benchmark settings`() {
        val original = PlatformV2(name = "Legacy", compatibleType = ClientType.OPENROUTER, openRouterRouting = "{\"order\":[\"provider-a\"],\"allow_fallbacks\":false}")
        val result = Json.parseToJsonElement(benchmarkProfile(original, false).openRouterRouting!!).jsonObject
        assertEquals(Json.parseToJsonElement(original.openRouterRouting!!), result["provider"])
    }

    @Test
    fun `Ollama retains hardware settings while forcing deterministic bounded generation`() {
        val original = PlatformV2(name = "Ollama", compatibleType = ClientType.OLLAMA, ollamaOptions = "{\"temperature\":1.2,\"num_thread\":6}")
        val result = Json.parseToJsonElement(benchmarkProfile(original, false).ollamaOptions!!).jsonObject
        assertEquals("0.0", result.getValue("temperature").jsonPrimitive.content)
        assertEquals("6", result.getValue("num_thread").jsonPrimitive.content)
        assertTrue(benchmarkProfile(original, false).disableAllTools)
    }

    @Test
    fun `OpenRouter batch variant is normalized only for benchmark requests`() {
        val original = PlatformV2(
            name = "Batch remote",
            compatibleType = ClientType.OPENROUTER,
            model = "google/gemini-3.8-flash:batch",
            batchMode = true
        )

        val result = benchmarkProfile(original, false)

        assertEquals("google/gemini-3.8-flash", result.model)
        assertFalse(result.batchMode)
        assertEquals("google/gemini-3.8-flash:batch", original.model)
        assertTrue(original.batchMode)
    }

    @Test
    fun `default OpenRouter routing survives omitted default JSON fields`() {
        val profile = PlatformV2(name = "Default", compatibleType = ClientType.OPENROUTER)
        val result = Json.decodeFromString<OpenRouterOptions>(benchmarkProfile(profile, false).openRouterRouting!!)
        assertEquals(OpenRouterOptions.DEFAULT_PROVIDER, result.provider)
        assertEquals(0f, result.temperature)
    }
}
