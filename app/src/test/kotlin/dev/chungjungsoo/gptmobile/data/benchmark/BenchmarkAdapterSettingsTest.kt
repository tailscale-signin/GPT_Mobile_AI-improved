package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class BenchmarkAdapterSettingsTest {
    @Test fun splitWireReceiptPreservesBudgetAndLaterCapacityUpdatePreservesFormat() {
        val schema = benchmarkHash("schema")
        val format = benchmarkHash("wire format")
        val events = listOf(
            ProviderEvent.RequestConfigured(requestedOutputTokens = 2048, effectiveOutputTokens = 1024, reasoningEffort = "low"),
            ProviderEvent.RequestConfigured(responseFormatMode = "JSON_SCHEMA_STRICT", responseSchemaDigest = schema, responseSchemaContract = "CHAT_COMPLETIONS", responseFormatDigest = format),
            ProviderEvent.RequestConfigured(effectiveOutputTokens = 512, serializedOutputTokens = 512)
        )
        val settings = events.fold(emptyMap<String, String>(), ::benchmarkMergeAdapterSettings)
        assertEquals("2048", settings["requestedOutputTokens"])
        assertEquals("512", settings["effectiveOutputTokens"])
        assertEquals("512", settings["serializedOutputTokens"])
        assertEquals("low", settings["reasoningEffort"])
        assertEquals("JSON_SCHEMA_STRICT", settings["responseFormatMode"])
        assertEquals(schema, settings["responseSchemaDigest"])
        assertEquals(format, settings["responseFormatDigest"])
        assertEquals("CHAT_COMPLETIONS", settings["responseSchemaContract"])
    }

    @Test fun subsequentFormatObservationCannotInheritPriorSchemaEvidence() {
        val strict = benchmarkAdapterSettings(ProviderEvent.RequestConfigured(requestedOutputTokens = 2048, responseFormatMode = "JSON_SCHEMA_STRICT", responseSchemaDigest = benchmarkHash("schema"), responseSchemaContract = "CHAT_COMPLETIONS", responseFormatDigest = benchmarkHash("wire")))
        val prompt = benchmarkMergeAdapterSettings(strict, ProviderEvent.RequestConfigured(responseFormatMode = "PROMPT_ONLY", responseSchemaDigest = benchmarkHash("schema"), responseSchemaContract = "CHAT_COMPLETIONS"))
        assertEquals("PROMPT_ONLY", prompt["responseFormatMode"])
        assertNull(prompt["responseFormatDigest"])
        val text = benchmarkMergeAdapterSettings(prompt, ProviderEvent.RequestConfigured(responseFormatMode = "TEXT"))
        assertEquals("2048", text["requestedOutputTokens"])
        assertFalse("responseSchemaDigest" in text)
        assertFalse("responseSchemaContract" in text)
        assertFalse("responseFormatDigest" in text)
    }

    @Test fun wireReceiptProjectionAcceptsOnlyClosedLabelsAndDigests() {
        val settings = benchmarkAdapterSettings(ProviderEvent.RequestConfigured(responseFormatMode = "private mode", responseSchemaDigest = "private schema", responseSchemaContract = "private endpoint", responseFormatDigest = "private body"))
        assertEquals(emptyMap<String, String>(), settings)
    }
}
