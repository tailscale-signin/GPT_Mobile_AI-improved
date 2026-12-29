package dev.chungjungsoo.gptmobile.data.openrouter

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenRouterRouteWindowTest {
    private fun floor(rows: String, model: String = "org/model") = OpenRouterRouteWindow.floor(
        model,
        Json.parseToJsonElement("""{"data":{"id":"org/model","endpoints":[$rows]}}""").jsonObject
    )

    @Test fun acceptsOnlyExactGlobalModelIds() {
        assertTrue(OpenRouterRouteWindow.supported("https://openrouter.ai/api/v1/", "openai/gpt-5.6-luna"))
        assertFalse(OpenRouterRouteWindow.supported("https://eu.openrouter.ai/api/v1", "org/model"))
        assertFalse(OpenRouterRouteWindow.supported("https://openrouter.ai/alternate", "org/model"))
        for (model in listOf("openrouter/auto", "openrouter/free", "./path", "org/..", "org/model?", "org/model:free")) {
            assertFalse(OpenRouterRouteWindow.supported(null, model))
        }
    }

    @Test fun everyPossibleHostAndPromptCeilingMatters() {
        assertEquals(1050000, floor("""{"context_length":1050000}"""))
        assertEquals(65536, floor("""{"context_length":1050000},{"context_length":131072,"max_prompt_tokens":65536}"""))
        assertEquals(8192, floor("""{"context_length":8192},{"context_length":1050000}"""))
    }

    @Test fun unknownMalformedOrWrongModelNeverQualifies() {
        assertNull(floor(""))
        assertNull(floor("""{"context_length":1050000}""", "org/other"))
        assertNull(floor("""{"context_length":1050000},{}"""))
        assertNull(floor("""{"context_length":"1050000"}"""))
        assertNull(floor("""{"context_length":-1}"""))
        assertNull(floor("""{"context_length":2147483647}"""))
    }
}
