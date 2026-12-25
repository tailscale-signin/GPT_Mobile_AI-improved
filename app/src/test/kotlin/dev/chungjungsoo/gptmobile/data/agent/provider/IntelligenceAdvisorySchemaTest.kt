package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterCatalogLimits
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterModelItem
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IntelligenceAdvisorySchemaTest {
    private val schema = """{"type":"json_schema","json_schema":{"name":"intelligence_plan","strict":true,"schema":{"type":"object","properties":{"steps":{"type":"array","items":{"type":"object","properties":{"goal":{"type":"string"},"check":{"type":"string"}},"required":["goal","check"],"additionalProperties":false}}},"required":["steps"],"additionalProperties":false}}}"""

    @Test fun onlyFreshExactModelsReceiveTheUnchangedNativeSchema() {
        val model = "advisory/exact"
        OpenRouterCatalogLimits.remember(listOf(OpenRouterModelItem(model, supportedParameters = listOf("structured_outputs"))))
        for (routing in listOf(null, """{"provider":{"only":["host"],"data_collection":"deny"}}""")) {
            val catalog = OpenRouterCatalogLimits.observation("OPENROUTER", "https://openrouter.ai/api/v1", model, routing)
            val selected = IntelligenceAdvisorySchema.select(schema, model, catalog)
            assertEquals(IntelligenceAdvisorySchema.Status.NATIVE_SCHEMA, selected.status)
            assertEquals("NATIVE_SCHEMA", selected.mode)
            assertEquals(schema, selected.schemaJson)
            assertEquals(Json.parseToJsonElement(schema), ProviderResponseFormatPolicy.chatCompletions(dev.chungjungsoo.gptmobile.data.model.ClientType.OPENROUTER, selected.schemaJson))
        }
    }

    @Test fun unsupportedAndUnknownCapabilitiesStayPromptValidatedWithTypedReasons() {
        for (
        (observed, reason) in listOf(
            OpenRouterCatalogLimits.ObservationStatus.NOT_OPENROUTER to IntelligenceAdvisorySchema.Status.PROVIDER_UNSUPPORTED,
            OpenRouterCatalogLimits.ObservationStatus.CUSTOM_ENDPOINT to IntelligenceAdvisorySchema.Status.ENDPOINT_UNQUALIFIED,
            OpenRouterCatalogLimits.ObservationStatus.CATALOG_MISSING to IntelligenceAdvisorySchema.Status.CATALOG_MISSING,
            OpenRouterCatalogLimits.ObservationStatus.CATALOG_STALE to IntelligenceAdvisorySchema.Status.CATALOG_STALE,
            OpenRouterCatalogLimits.ObservationStatus.MODEL_UNKNOWN to IntelligenceAdvisorySchema.Status.MODEL_UNKNOWN
        )
        ) {
            val selected = IntelligenceAdvisorySchema.select(schema, "advisory/exact", OpenRouterCatalogLimits.Observation(observed, null, null))
            assertEquals(reason, selected.status)
            assertEquals("PROMPT_VALIDATED", selected.mode)
            assertNull(selected.schemaJson)
        }
        val unadvertised = OpenRouterCatalogLimits.Observation(OpenRouterCatalogLimits.ObservationStatus.AVAILABLE, OpenRouterCatalogLimits.Limits(null, null), 1L)
        assertEquals(IntelligenceAdvisorySchema.Status.STRUCTURED_OUTPUT_UNSUPPORTED, IntelligenceAdvisorySchema.select(schema, "advisory/exact", unadvertised).status)
    }

    @Test fun aliasesAndOtherEndpointsCannotBorrowGlobalModelCapabilities() {
        val model = "advisory/exact"
        OpenRouterCatalogLimits.remember(listOf(OpenRouterModelItem(model, supportedParameters = listOf("structured_outputs"))))
        val known = OpenRouterCatalogLimits.observation("OPENROUTER", null, model)
        for (alias in listOf("", "~preset", "openrouter/auto", "openrouter/free")) {
            assertEquals(IntelligenceAdvisorySchema.Status.MODEL_SELECTOR_UNRESOLVED, IntelligenceAdvisorySchema.select(schema, alias, known).status)
        }
        for (endpoint in listOf("https://eu.openrouter.ai/api/v1", "https://custom.example/v1", "https://openrouter.ai.example/api/v1")) {
            val selected = IntelligenceAdvisorySchema.select(schema, model, OpenRouterCatalogLimits.observation("OPENROUTER", endpoint, model))
            assertNull(selected.schemaJson)
            assertEquals(IntelligenceAdvisorySchema.Status.ENDPOINT_UNQUALIFIED, selected.status)
        }
        assertEquals(IntelligenceAdvisorySchema.Status.MODEL_UNKNOWN, IntelligenceAdvisorySchema.select(schema, "advisory/other", OpenRouterCatalogLimits.observation("OPENROUTER", null, "advisory/other")).status)
        assertEquals(IntelligenceAdvisorySchema.Status.NOT_STRUCTURED_ROLE, IntelligenceAdvisorySchema.select(null, model, known).status)
    }
}
