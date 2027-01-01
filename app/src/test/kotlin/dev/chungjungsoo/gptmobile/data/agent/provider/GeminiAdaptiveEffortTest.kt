package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.network.applyOutputAllowance
import dev.chungjungsoo.gptmobile.data.network.requireExplicitGeminiThinkingBudget
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiAdaptiveEffortTest {
    private val endpoint = "https://generativelanguage.googleapis.com/"
    private val model = "gemini-2.5-flash-lite"
    private val pro = RequestConstraints(intelligenceEffort = IntelligenceEffort.PRO)

    @Test fun instantDisablesNativeOptionalThinkingAndDoesNotReenableItThroughProfileFallback() {
        for (id in listOf("gemini-2.5-flash", "gemini-2.5-flash-lite")) {
            for (mode in ReasoningMode.entries) {
                val request = pro.copy(intelligenceEffort = IntelligenceEffort.INSTANT, reasoningModeOverride = mode)
                assertTrue(GeminiAdaptiveEffort.explicitOff(endpoint, id, request))
                assertNull(GeminiAdaptiveEffort.target(endpoint, id, true, request))
                assertFalse(GeminiAdaptiveEffort.explicitOnForDisabledProfile(endpoint, id, 4096, request))
                assertNull(GeminiAdaptiveEffort.explicitOnBudget(endpoint, id, 4096, request))
                assertFalse(GeminiAdaptiveEffort.explicitOff("https://proxy.example", id, request))
            }
        }
    }

    @Test fun intermediateBudgetsRespectRoutingAndVisibleOutputBoundaries() {
        for (level in listOf(IntelligenceEffort.MEDIUM, IntelligenceEffort.BALANCED)) {
            val request = pro.copy(intelligenceEffort = level)
            assertNull(GeminiAdaptiveEffort.target(endpoint, model, false, request))
            assertNull(GeminiAdaptiveEffort.target(endpoint, model, true, request.copy(allowReasoning = false)))
            assertNull(GeminiAdaptiveEffort.target(endpoint, model, true, request.copy(allowTools = false, sourceTranslation = true)))
            assertNull(GeminiAdaptiveEffort.target(endpoint, model, true, request.forRole("title")))
            assertNull(GeminiAdaptiveEffort.target(endpoint, model, true, request.copy(maximizeReasoning = true)))
            assertNull(GeminiAdaptiveEffort.target(endpoint, "gemini-3-flash-preview", true, request))
            assertNull(GeminiAdaptiveEffort.target("https://proxy.example", model, true, request))
        }
    }

    @Test fun targetsAreCapabilityBoundAndDoNotOverrideExplicitPolicies() {
        val expected = listOf(null, 1024, 2048, 3072, 4096, 8192, 8192)
        assertEquals(
            expected,
            IntelligenceEffort.orderedLevels.map { GeminiAdaptiveEffort.target(endpoint, model, true, pro.copy(intelligenceEffort = it)) }
        )
        assertNull(GeminiAdaptiveEffort.target("https://proxy.example", model, true, pro))
        assertNull(GeminiAdaptiveEffort.target(endpoint, "gemini-3-flash-preview", true, pro))
        assertNull(GeminiAdaptiveEffort.target(endpoint, model, false, pro))
        assertEquals(8192, GeminiAdaptiveEffort.target(endpoint, model, true, pro.copy(reasoningModeOverride = ReasoningMode.ON)))
        assertNull(GeminiAdaptiveEffort.target(endpoint, model, true, pro.copy(reasoningModeOverride = ReasoningMode.OFF)))
        assertNull(GeminiAdaptiveEffort.target(endpoint, model, true, pro.copy(allowReasoning = false)))
        assertNull(GeminiAdaptiveEffort.target(endpoint, model, true, pro.copy(maximizeReasoning = true)))
        assertNull(GeminiAdaptiveEffort.target(endpoint, model, true, pro.copy(requestRole = "title")))
        assertNull(GeminiAdaptiveEffort.target(endpoint, model, true, pro.copy(sourceTranslation = true, allowTools = false)))
    }

    @Test fun actualOutputCapReboundsOptionalThinkingWithoutRemovingSchemaOrTools() {
        val source = Json.parseToJsonElement(
            """{"generationConfig":{"maxOutputTokens":16000,"thinkingConfig":{"includeThoughts":true},"responseMimeType":"application/json","responseJsonSchema":{"type":"object"}},"tools":[]}"""
        ) as JsonObject
        fun budget(root: JsonObject) = ((root["generationConfig"] as JsonObject)["thinkingConfig"] as JsonObject)["thinkingBudget"]
        val capped = applyOutputAllowance(source, "GOOGLE", 4096, 8192, 1024)
        assertEquals(JsonPrimitive(2048), budget(capped))
        val shrunk = applyOutputAllowance(capped, "GOOGLE", 1800, 8192, 1024)
        assertEquals(JsonPrimitive(776), budget(shrunk))
        val readmitted = applyOutputAllowance(shrunk, "GOOGLE", 4096, 8192, 1024)
        assertEquals(JsonPrimitive(776), budget(readmitted))
        assertEquals(shrunk["tools"], readmitted["tools"])
        val low = applyOutputAllowance(shrunk, "GOOGLE", 1400, 8192, 1024)
        assertEquals(JsonPrimitive(0), budget(low))
        assertEquals(JsonPrimitive(1400), (low["generationConfig"] as JsonObject)["maxOutputTokens"])
        assertEquals((source["generationConfig"] as JsonObject)["responseJsonSchema"], (low["generationConfig"] as JsonObject)["responseJsonSchema"])
        assertEquals(source["tools"], low["tools"])
        assertEquals(JsonPrimitive(0), budget(applyOutputAllowance(low, "GOOGLE", 4096, 8192, 1024)))
        assertNull(budget(applyOutputAllowance(source, "GOOGLE", 4096)))
    }

    @Test fun malformedOwnedBudgetsCannotBecomePositiveOptionalReasoning() {
        fun wire(fields: String) = Json.parseToJsonElement(
            """{"generationConfig":{"thinkingConfig":{"includeThoughts":true,$fields}}}"""
        ) as JsonObject
        fun budget(root: JsonObject) = ((root["generationConfig"] as JsonObject)["thinkingConfig"] as JsonObject)["thinkingBudget"]
        for (invalid in listOf("\"0\"", "null", "true", "-2", "1", "511", "512.5", "{}")) {
            val root = wire("\"thinkingBudget\":$invalid")
            val error = runCatching { applyOutputAllowance(root, "GOOGLE", 4096, 8192) }.exceptionOrNull()
            assertTrue(error is IllegalArgumentException)
            assertTrue(error?.message.orEmpty().contains("GEMINI_ADAPTIVE_BUDGET_INVALID"))
            assertEquals(budget(root), budget(applyOutputAllowance(root, "GOOGLE", 4096)))
        }
        val mixed = wire("\"thinkingBudget\":0,\"thinkingLevel\":\"LOW\"")
        val error = runCatching { applyOutputAllowance(mixed, "GOOGLE", 4096, 8192) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertTrue(error?.message.orEmpty().contains("GEMINI_ADAPTIVE_CONTROLS_CONFLICT"))
        assertEquals(JsonPrimitive(2048), budget(applyOutputAllowance(wire("\"thinkingBudget\":-1"), "GOOGLE", 4096, 8192)))
        for (zero in listOf("0", "-0")) {
            val root = wire("\"thinkingBudget\":$zero")
            assertEquals(budget(root), budget(applyOutputAllowance(root, "GOOGLE", 4096, 8192)))
        }
        for (value in listOf("\"MINIMAL\"", "\"LOW\"", "\"MEDIUM\"", "\"HIGH\"", "\"UNKNOWN\"", "null", "true", "0", "{}")) {
            val level = wire("\"thinkingLevel\":$value")
            val rejected = runCatching { applyOutputAllowance(level, "GOOGLE", 4096, 8192) }.exceptionOrNull()
            assertTrue(rejected is IllegalArgumentException)
            assertTrue(rejected?.message.orEmpty().contains("GEMINI_ADAPTIVE_CONTROLS_CONFLICT"))
            val unowned = applyOutputAllowance(level, "GOOGLE", 4096)
            assertNull(budget(unowned))
            assertEquals(
                (level["generationConfig"] as JsonObject)["thinkingConfig"],
                (unowned["generationConfig"] as JsonObject)["thinkingConfig"]
            )
        }
    }

    @Test fun hiddenThoughtsCannotBypassOwnedBudgetReserve() {
        fun wire(fields: String) = Json.parseToJsonElement(
            """{"generationConfig":{"thinkingConfig":{$fields},"responseJsonSchema":{"type":"object"}},"tools":[]}"""
        ) as JsonObject
        fun config(root: JsonObject) = (root["generationConfig"] as JsonObject)["thinkingConfig"] as JsonObject
        for (fields in listOf("\"includeThoughts\":false,\"thinkingBudget\":8192", "\"thinkingBudget\":8192")) {
            val root = wire(fields)
            val capped = applyOutputAllowance(root, "GOOGLE", 2048, 8192)
            assertEquals(JsonPrimitive(1024), config(capped)["thinkingBudget"])
            assertEquals(config(root)["includeThoughts"], config(capped)["includeThoughts"])
            assertEquals(root["tools"], capped["tools"])
            assertEquals((root["generationConfig"] as JsonObject)["responseJsonSchema"], (capped["generationConfig"] as JsonObject)["responseJsonSchema"])
            val shrunk = applyOutputAllowance(capped, "GOOGLE", 1400, 8192)
            assertEquals(JsonPrimitive(0), config(shrunk)["thinkingBudget"])
            assertEquals(JsonPrimitive(0), config(applyOutputAllowance(shrunk, "GOOGLE", 4096, 8192))["thinkingBudget"])
        }
        for (root in listOf(
            wire("\"includeThoughts\":false"),
            wire("\"includeThoughts\":\"true\",\"thinkingBudget\":8192"),
            wire("\"includeThoughts\":null,\"thinkingBudget\":8192"),
            JsonObject(emptyMap())
        )) {
            val error = runCatching { applyOutputAllowance(root, "GOOGLE", 2048, 8192) }.exceptionOrNull()
            assertTrue(error is IllegalArgumentException)
            assertTrue(error?.message.orEmpty().contains("GEMINI_ADAPTIVE_CONFIG_INVALID"))
            applyOutputAllowance(root, "GOOGLE", 2048)
        }
        val zero = wire("\"includeThoughts\":false,\"thinkingBudget\":0")
        assertEquals(JsonPrimitive(0), config(applyOutputAllowance(zero, "GOOGLE", 4096, 8192))["thinkingBudget"])
    }

    @Test fun explicitOnCannotSilentlyBecomeZeroAfterFinalOutputAdmission() {
        val source = Json.parseToJsonElement(
            """{"generationConfig":{"thinkingConfig":{"includeThoughts":true},"responseJsonSchema":{"type":"object"}},"tools":[]}"""
        ) as JsonObject
        val admitted = applyOutputAllowance(source, "GOOGLE", 1800, 1024, 1024)
        requireExplicitGeminiThinkingBudget(admitted, "GOOGLE", ReasoningMode.ON, 1024)
        val reduced = applyOutputAllowance(admitted, "GOOGLE", 1400, 1024, 1024)
        val rejected = runCatching {
            requireExplicitGeminiThinkingBudget(reduced, "GOOGLE", ReasoningMode.ON, 1024)
        }.exceptionOrNull()
        assertTrue(rejected is IllegalArgumentException)
        assertTrue(rejected?.message.orEmpty().contains("GEMINI_EXPLICIT_ON_RESERVE_UNAVAILABLE"))
        assertEquals(source["tools"], reduced["tools"])
        assertEquals(
            (source["generationConfig"] as JsonObject)["responseJsonSchema"],
            (reduced["generationConfig"] as JsonObject)["responseJsonSchema"]
        )
        val missing = runCatching {
            requireExplicitGeminiThinkingBudget(source, "GOOGLE", ReasoningMode.ON, 1024)
        }.exceptionOrNull()
        assertTrue(missing is IllegalArgumentException)
        requireExplicitGeminiThinkingBudget(reduced, "GOOGLE", ReasoningMode.AUTO, 1024)
        requireExplicitGeminiThinkingBudget(reduced, "GOOGLE", ReasoningMode.OFF, 1024)
        requireExplicitGeminiThinkingBudget(reduced, "GOOGLE", ReasoningMode.ON, null)
        requireExplicitGeminiThinkingBudget(reduced, "CUSTOM", ReasoningMode.ON, 1024)
    }

    @Test fun explicitOnRequiresExactFinalBudgetAndVisibleReserve() {
        fun wire(cap: String, budget: String, extra: String = "") = Json.parseToJsonElement(
            """{"generationConfig":{"maxOutputTokens":$cap,"thinkingConfig":{"includeThoughts":true,"thinkingBudget":$budget$extra}}}"""
        ) as JsonObject
        requireExplicitGeminiThinkingBudget(wire("1536", "512"), "GOOGLE", ReasoningMode.ON, 1024)
        requireExplicitGeminiThinkingBudget(wire("2048", "1024"), "GOOGLE", ReasoningMode.ON, 1024)
        requireExplicitGeminiThinkingBudget(wire("3000", "1000"), "GOOGLE", ReasoningMode.ON, 1024, 2000)
        val invalid = listOf(
            wire("1535", "512") to 1L,
            wire("2048", "1025") to 1L,
            wire("8192", "2048") to 1L,
            wire("3000", "1001") to 2000L,
            wire("\"2048\"", "1024") to 1L,
            wire("2048", "\"1024\"") to 1L,
            wire("2048", "1024", ",\"thinkingLevel\":\"HIGH\"") to 1L,
            JsonObject(emptyMap()) to 1L
        )
        for ((root, reserve) in invalid) {
            val rejected = runCatching {
                requireExplicitGeminiThinkingBudget(root, "GOOGLE", ReasoningMode.ON, 1024, reserve)
            }.exceptionOrNull()
            assertTrue(rejected is IllegalArgumentException)
            assertTrue(rejected?.message.orEmpty().contains("GEMINI_EXPLICIT_ON_RESERVE_UNAVAILABLE"))
        }
        val mixed = wire("8192", "2048", ",\"thinkingLevel\":\"HIGH\"")
        requireExplicitGeminiThinkingBudget(mixed, "GOOGLE", ReasoningMode.AUTO, 1024)
        requireExplicitGeminiThinkingBudget(mixed, "GOOGLE", ReasoningMode.OFF, 1024)
        requireExplicitGeminiThinkingBudget(mixed, "CUSTOM", ReasoningMode.ON, 1024)
        requireExplicitGeminiThinkingBudget(mixed, "GOOGLE", ReasoningMode.ON, null)
    }

    @Test fun nativeLevelsRespectModelCapabilitiesAndExistingPolicies() {
        fun levels(id: String) = IntelligenceEffort.orderedLevels.map { GeminiAdaptiveEffort.level(endpoint, id, true, pro.copy(intelligenceEffort = it)) }
        assertEquals(listOf("MINIMAL", "LOW", "MEDIUM", "MEDIUM", "HIGH", "HIGH", "HIGH"), levels("gemini-3-flash-preview"))
        assertEquals(listOf("LOW", "LOW", null, null, "HIGH", "HIGH", "HIGH"), levels("gemini-3-pro-preview"))
        assertEquals(listOf("LOW", "LOW", "MEDIUM", "MEDIUM", "HIGH", "HIGH", "HIGH"), levels("gemini-3.8-flash"))
        assertEquals(List(7) { null }, levels("gemini-3-unknown"))
        assertEquals(List(7) { null }, levels(model))
        val id = "gemini-3-flash-preview"
        assertNull(GeminiAdaptiveEffort.level("https://proxy.example", id, true, pro))
        assertNull(GeminiAdaptiveEffort.level(endpoint, id, false, pro))
        assertEquals("HIGH", GeminiAdaptiveEffort.level(endpoint, id, true, pro.copy(reasoningModeOverride = ReasoningMode.ON)))
        assertNull(GeminiAdaptiveEffort.level(endpoint, id, true, pro.copy(reasoningModeOverride = ReasoningMode.OFF)))
        assertNull(GeminiAdaptiveEffort.level(endpoint, id, true, pro.copy(allowReasoning = false)))
        assertNull(GeminiAdaptiveEffort.level(endpoint, id, true, pro.copy(maximizeReasoning = true)))
        assertNull(GeminiAdaptiveEffort.level(endpoint, id, true, pro.copy(requestRole = "title")))
        assertNull(GeminiAdaptiveEffort.level(endpoint, id, true, pro.copy(sourceTranslation = true, allowTools = false)))
        assertFalse(GeminiAdaptiveEffort.explicitOff(endpoint, id, pro.copy(allowReasoning = false)))
    }

    @Test fun benchmarkRolesUseTheSameNativeLevelsAsChatWithoutOverridingRestrictions() {
        val id = "gemini-3-flash-preview"
        val expected = listOf("MINIMAL", "LOW", "MEDIUM", "MEDIUM", "HIGH", "HIGH", "HIGH")
        for (role in listOf("primary", "synthesis", "benchmark", "benchmark-readiness")) {
            assertEquals(
                expected,
                IntelligenceEffort.orderedLevels.map {
                    GeminiAdaptiveEffort.level(endpoint, id, true, pro.copy(intelligenceEffort = it, requestRole = role))
                }
            )
            val scoped = pro.copy(requestRole = role)
            assertNull(GeminiAdaptiveEffort.level(endpoint, id, false, scoped))
            assertNull(GeminiAdaptiveEffort.level(endpoint, id, true, scoped.copy(allowReasoning = false)))
            assertNull(GeminiAdaptiveEffort.level(endpoint, id, true, scoped.copy(reasoningModeOverride = ReasoningMode.OFF)))
            assertEquals("HIGH", GeminiAdaptiveEffort.level(endpoint, id, true, scoped.copy(reasoningModeOverride = ReasoningMode.ON)))
            assertNull(GeminiAdaptiveEffort.level(endpoint, id, true, scoped.copy(maximizeReasoning = true)))
            assertNull(GeminiAdaptiveEffort.level(endpoint, id, true, scoped.copy(intelligenceEffort = null)))
        }
        for (role in listOf("title", "assist", "reviewer", "unknown")) {
            assertNull(GeminiAdaptiveEffort.level(endpoint, id, true, pro.copy(requestRole = role)))
        }
    }

    @Test fun levelDtoOmitsBudgetAndPreservesExistingOutputCapAndSchema() {
        val config = dev.chungjungsoo.gptmobile.data.dto.google.request.GenerationConfig(
            maxOutputTokens = 4096,
            thinkingConfig = dev.chungjungsoo.gptmobile.data.dto.google.request.ThinkingConfig(includeThoughts = true, thinkingLevel = "LOW"),
            responseMimeType = "application/json",
            responseJsonSchema = JsonObject(mapOf("type" to JsonPrimitive("object")))
        )
        val json = Json { encodeDefaults = true }
        val encoded = json.encodeToJsonElement(dev.chungjungsoo.gptmobile.data.dto.google.request.GenerationConfig.serializer(), config) as JsonObject
        val root = JsonObject(mapOf("generationConfig" to encoded))
        val capped = applyOutputAllowance(root, "GOOGLE", 2048)
        val generation = capped["generationConfig"] as JsonObject
        val thinking = generation["thinkingConfig"] as JsonObject
        assertEquals(JsonPrimitive("LOW"), thinking["thinkingLevel"])
        assertNull(thinking["thinkingBudget"])
        assertEquals(JsonPrimitive(2048), generation["maxOutputTokens"])
        assertEquals(encoded["responseJsonSchema"], generation["responseJsonSchema"])
    }

    @Test fun nativeEndpointRejectsEncodedRootAndOtherDestinationAliasesForEveryControl() {
        val on = pro.copy(reasoningModeOverride = ReasoningMode.ON)
        val off = pro.copy(reasoningModeOverride = ReasoningMode.OFF)
        val levelModel = "gemini-3-flash-preview"
        val valid = listOf(
            "https://generativelanguage.googleapis.com",
            endpoint,
            "https://generativelanguage.googleapis.com:443/"
        )
        for (url in valid) {
            assertEquals(8192, GeminiAdaptiveEffort.target(url, model, true, pro))
            assertEquals("HIGH", GeminiAdaptiveEffort.level(url, levelModel, true, pro))
            assertTrue(GeminiAdaptiveEffort.explicitOff(url, model, off))
            assertEquals(1024, GeminiAdaptiveEffort.explicitOnBudget(url, model, 2048, on))
        }
        val rejected = listOf(
            "https://generativelanguage.googleapis.com%2F",
            "https://generativelanguage.googleapis.com/%2e",
            "https://generativelanguage.googleapis.com/%2f",
            "https://generativelanguage.googleapis.com:444/",
            "https://user@generativelanguage.googleapis.com/",
            "https://generativelanguage.googleapis.com/?",
            "https://generativelanguage.googleapis.com/#",
            "http://generativelanguage.googleapis.com/",
            "https://generativelanguage.googleapis.com.evil.example/"
        )
        for (url in rejected) {
            assertNull(GeminiAdaptiveEffort.target(url, model, true, pro))
            assertNull(GeminiAdaptiveEffort.level(url, levelModel, true, pro))
            assertFalse(GeminiAdaptiveEffort.explicitOff(url, model, off))
            assertNull(GeminiAdaptiveEffort.explicitOnBudget(url, model, 2048, on))
        }
    }

    @Test fun explicitOffUsesOnlyKnownDisableCapableNativeRoutes() {
        val off = pro.copy(reasoningModeOverride = ReasoningMode.OFF)
        assertTrue(GeminiAdaptiveEffort.explicitOff(endpoint, model, off))
        assertTrue(GeminiAdaptiveEffort.explicitOff(endpoint, model, pro.copy(allowReasoning = false)))
        assertFalse(GeminiAdaptiveEffort.explicitOff(endpoint, "gemini-2.5-pro", off))
        assertFalse(GeminiAdaptiveEffort.explicitOff("https://proxy.example", model, off))
        assertFalse(GeminiAdaptiveEffort.explicitOff(endpoint, model, pro))
    }
}
