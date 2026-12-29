package dev.chungjungsoo.gptmobile.data.openrouter

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class OpenRouterProfileOverridesTest {
    @Test fun streamingRepairDeletesOnlyTheConflictingField() {
        val raw = OpenRouterProfileOverrides.parse("""{"stream":false,"provider":{"allow_fallbacks":false,"zdr":true},"custom":"preserve"}""")
        val updated = raw.inheritStreaming()
        assertFalse("stream" in updated.raw)
        assertEquals(raw.raw - "stream", updated.raw)
    }

    @Test fun fallbackControlPreservesWrappedPrivacyValuesAndUnknownFields() {
        val raw = OpenRouterProfileOverrides.parse("""{"stream":true,"provider":{"allow_fallbacks":false,"zdr":true,"only":["a"]},"extra":5}""")
        val updated = raw.allowProviderFallback().raw
        assertEquals(raw.raw - "provider", updated - "provider")
        assertEquals(raw.raw.getValue("provider").jsonObject + ("allow_fallbacks" to JsonPrimitive(true)), updated["provider"])
    }

    @Test fun legacyProviderSettingsStayFlat() {
        val raw = OpenRouterProfileOverrides.parse("""{"allow_fallbacks":false,"data_collection":"deny"}""")
        assertEquals(raw.raw + ("allow_fallbacks" to JsonPrimitive(true)), raw.allowProviderFallback().raw)
    }
}
