package dev.chungjungsoo.gptmobile.data.openrouter

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenRouterCatalogLimitsTest {
    @Test fun nullEffortsAcceptDocumentedGatewayValuesWhileOmittedAndEmptyStayDistinct() {
        val json = Json { ignoreUnknownKeys = true }
        val parsed = json.decodeFromString<OpenRouterModelsResponse>(
            """{"data":[{"id":"test/all","supported_parameters":["reasoning"],"reasoning":{"supported_efforts":null,"supports_max_tokens":true}},{"id":"test/omitted","supported_parameters":["reasoning"],"reasoning":{}},{"id":"test/empty","supported_parameters":["reasoning"],"reasoning":{"supported_efforts":[],"supports_max_tokens":false}},{"id":"test/plain"}]}"""
        )
        assertNull(parsed.data[0].reasoning?.supportedEfforts)
        assertEquals(emptyList<String>(), parsed.data[1].reasoning?.supportedEfforts)
        OpenRouterCatalogLimits.remember(parsed.data)
        assertEquals(setOf("none", "minimal", "low", "medium", "high", "xhigh", "max"), OpenRouterCatalogLimits.forRequest("OPENROUTER", null, "test/all")?.reasoningEfforts)
        assertEquals(true, OpenRouterCatalogLimits.forRequest("OPENROUTER", null, "test/all")?.reasoningMaxTokensSupported)
        assertEquals(false, OpenRouterCatalogLimits.forRequest("OPENROUTER", null, "test/empty")?.reasoningMaxTokensSupported)
        for (model in listOf("test/omitted", "test/empty", "test/plain")) {
            assertTrue(OpenRouterCatalogLimits.forRequest("OPENROUTER", null, model)?.reasoningEfforts?.isEmpty() == true)
        }
        assertNull(OpenRouterCatalogLimits.forRequest("OPENROUTER", null, "test/omitted")?.reasoningMaxTokensSupported)
    }

    @Test fun reasoningBudgetMetadataNeverSurvivesRouteUncertaintyOrCatalogExpiry() {
        val model = OpenRouterModelItem("anthropic/budget", supportedParameters = listOf("reasoning"), reasoning = OpenRouterReasoningCapabilities(supportedEfforts = null, supportsMaxTokens = true))
        OpenRouterCatalogLimits.remember(listOf(model), monotonicMillis = 1000)
        assertEquals(true, OpenRouterCatalogLimits.forRequest("OPENROUTER", null, model.id, monotonicMillis = 1000)?.reasoningMaxTokensSupported)
        assertNull(OpenRouterCatalogLimits.forRequest("OPENROUTER", null, model.id, "{\"provider\":{\"order\":[\"host\"]}}", monotonicMillis = 1000)?.reasoningMaxTokensSupported)
        assertNull(OpenRouterCatalogLimits.forRequest("OPENROUTER", "https://private.example", model.id, monotonicMillis = 1000))
        assertNull(OpenRouterCatalogLimits.forRequest("OPENROUTER", null, model.id, monotonicMillis = 1001 + OpenRouterCatalogLimits.MAX_AGE_MILLIS))
    }

    @Test fun fallbackKeepsOnlyAuthorizedModelsWithTheCompleteRequestContract() {
        val ready = OpenRouterModelItem(
            "a/ready",
            contextLength = 4096,
            topProvider = OpenRouterTopProvider(maxCompletionTokens = 1024),
            supportedParameters = listOf("reasoning", "tools", "structured_outputs"),
            architecture = Json.parseToJsonElement("""{"input_modalities":["text","image"]}""").jsonObject,
            reasoning = OpenRouterReasoningCapabilities(supportedEfforts = listOf("high"))
        )
        val entries = listOf(
            ready.copy(id = "primary"),
            ready.copy(id = "text", architecture = null),
            ready.copy(id = "no-schema", supportedParameters = listOf("reasoning", "tools")),
            ready.copy(id = "no-tools", supportedParameters = listOf("reasoning", "structured_outputs")),
            ready.copy(id = "small", contextLength = 4095),
            ready.copy(id = "openrouter/auto"),
            ready.copy(id = "unknown-effort", reasoning = null),
            ready,
            ready.copy(id = "b/ready"),
            ready.copy(id = "not-authorized")
        )
        OpenRouterCatalogLimits.remember(entries)
        val configured = entries.dropLast(1).map { it.id } + ready.id + "unknown"
        fun eligible(url: String?, input: Int) = OpenRouterCatalogLimits.compatibleFallbacks(
            url, "primary", configured, input, 1024, requiresTools = true, requiresSchema = true, requiresImages = true, reasoningEffort = "high"
        )
        assertEquals(listOf("a/ready", "b/ready"), eligible(null, 3072))
        assertTrue(eligible("https://custom.example/api/v1", 3072).isEmpty())
        assertTrue(eligible(null, -1).isEmpty())
        assertTrue(eligible(null, Int.MAX_VALUE).isEmpty())
    }

    @Test fun generationOverridesPreserveHintsButProviderSelectionAndUnknownOptionsDoNot() {
        OpenRouterCatalogLimits.remember(listOf(OpenRouterModelItem("audit/generation", contextLength = 8192, topProvider = OpenRouterTopProvider(maxCompletionTokens = 2048), supportedParameters = listOf("reasoning"))))
        val generation = "{\"temperature\":0.0,\"stream\":true,\"max_tokens\":768}"
        assertEquals(2048, OpenRouterCatalogLimits.forRequest("OPENROUTER", null, "audit/generation", generation)?.output)
        assertTrue(OpenRouterCatalogLimits.forRequest("OPENROUTER", null, "audit/generation", generation)?.reasoningControlAdvertised == true)
        assertTrue(OpenRouterCatalogLimits.generationOptionsOnly("{\"provider\":{},\"max_tokens\":768}"))
        for (routing in listOf("{\"provider\":{\"order\":[\"other\"]},\"max_tokens\":768}", "{\"order\":[\"other\"]}", "{\"models\":[\"other\"]}", "{\"unknown\":true}", "invalid")) {
            assertFalse(OpenRouterCatalogLimits.generationOptionsOnly(routing))
            assertNull(OpenRouterCatalogLimits.forRequest("OPENROUTER", null, "audit/generation", routing)?.output)
        }
    }

    @Test fun hintsAreIsolatedToOfficialEndpointAndRoute() {
        OpenRouterCatalogLimits.remember(listOf(OpenRouterModelItem("audit/test", contextLength = 200_000, topProvider = OpenRouterTopProvider(maxCompletionTokens = 131_072))))
        assertEquals(131_072, OpenRouterCatalogLimits.forRequest("OPENROUTER", "https://openrouter.ai/api/v1", "audit/test")?.output)
        assertNull(OpenRouterCatalogLimits.forRequest("CUSTOM", "https://openrouter.ai/api/v1", "audit/test"))
        assertNull(OpenRouterCatalogLimits.forRequest("OPENROUTER", "https://other.example", "audit/test"))
        assertNull(OpenRouterCatalogLimits.forRequest("OPENROUTER", null, "audit/test", "pinned-route")?.output)
        assertNull(OpenRouterCatalogLimits.forRequest("OPENROUTER", null, "unknown/model"))
    }

    @Test fun rejectsLookalikeOrCredentialBearingUrls() {
        assertFalse(OpenRouterCatalogLimits.officialEndpoint("https://openrouter.ai.example/api/v1"))
        assertFalse(OpenRouterCatalogLimits.officialEndpoint("http://openrouter.ai/api/v1"))
        assertFalse(OpenRouterCatalogLimits.officialEndpoint("https://user:secret@openrouter.ai/api/v1"))
    }

    @Test fun extractionReasoningRequiresAdvertisedSupportOnTheSelectedDefaultRoute() {
        OpenRouterCatalogLimits.remember(
            listOf(
                OpenRouterModelItem("audit/supported", supportedParameters = listOf("reasoning")),
                OpenRouterModelItem("audit/unsupported", supportedParameters = listOf("temperature"))
            )
        )
        assertTrue(OpenRouterCatalogLimits.forRequest("OPENROUTER", null, "audit/supported")?.reasoningControlAdvertised == true)
        assertFalse(OpenRouterCatalogLimits.forRequest("OPENROUTER", null, "audit/unsupported")?.reasoningControlAdvertised == true)
        assertFalse(OpenRouterCatalogLimits.forRequest("OPENROUTER", null, "audit/supported", "pinned-route")?.reasoningControlAdvertised == true)
        assertNull(OpenRouterCatalogLimits.forRequest("CUSTOM", null, "audit/supported"))
    }
}
