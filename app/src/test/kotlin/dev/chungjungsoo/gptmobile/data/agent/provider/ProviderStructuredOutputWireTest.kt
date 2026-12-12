package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.dto.anthropic.request.MessageRequest
import dev.chungjungsoo.gptmobile.data.dto.google.request.GenerateContentRequest
import dev.chungjungsoo.gptmobile.data.dto.google.request.GenerationConfig
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponsesRequest
import dev.chungjungsoo.gptmobile.data.model.ClientType
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderStructuredOutputWireTest {
    private val schema = """{"type":"object","properties":{"status":{"type":"string"},"count":{"type":"integer"},"items":{"type":"array","items":{"type":"string"}}},"required":["status","count","items"],"additionalProperties":false}"""
    private val parsed = Json.parseToJsonElement(schema).jsonObject
    private val json = Json { encodeDefaults = true }

    @Test fun rawBenchmarkSchemaUsesStrictResponsesTextFormatWithoutAChatEnvelope() {
        val text = requireNotNull(ProviderResponseFormatPolicy.openAIResponses(schema, strict = true))
        assertEquals(setOf("format"), text.keys)
        val format = text.getValue("format").jsonObject
        assertEquals(setOf("type", "name", "strict", "schema"), format.keys)
        assertEquals(JsonPrimitive("json_schema"), format["type"])
        assertEquals(JsonPrimitive("final_response"), format["name"])
        assertEquals(JsonPrimitive(true), format["strict"])
        assertEquals(parsed, format["schema"])
    }

    @Test fun strictChatCompletionsIsOptInAndDoesNotRewriteTheSchema() {
        val strict = requireNotNull(ProviderResponseFormatPolicy.chatCompletions(ClientType.OPENROUTER, schema, strict = true)).getValue("json_schema").jsonObject
        val normal = requireNotNull(ProviderResponseFormatPolicy.chatCompletions(ClientType.OPENROUTER, schema)).getValue("json_schema").jsonObject
        assertEquals(JsonPrimitive(true), strict["strict"])
        assertFalse("strict" in normal)
        assertEquals(parsed, strict["schema"])
        assertEquals(parsed, normal["schema"])
        assertFalse("strict" in requireNotNull(ProviderResponseFormatPolicy.openAIResponses(schema)).getValue("format").jsonObject)
    }

    @Test fun namedUserEnvelopeRetainsNameDescriptionSchemaAndExplicitStrictness() {
        val named = """{"type":"json_schema","json_schema":{"name":"user_contract","description":"Original constraints","strict":false,"schema":$schema}}"""
        val original = Json.parseToJsonElement(named).jsonObject
        assertEquals(original, ProviderResponseFormatPolicy.chatCompletions(ClientType.OPENROUTER, named, strict = true))
        val format = requireNotNull(ProviderResponseFormatPolicy.openAIResponses(named, strict = true)).getValue("format").jsonObject
        assertEquals(JsonPrimitive("user_contract"), format["name"])
        assertEquals(JsonPrimitive("Original constraints"), format["description"])
        assertEquals(JsonPrimitive(false), format["strict"])
        assertEquals(parsed, format["schema"])
        assertEquals(parsed, requireNotNull(ProviderResponseFormatPolicy.anthropic(named)).getValue("format").jsonObject["schema"])
        assertEquals(parsed, ProviderResponseFormatPolicy.google(named))
    }

    @Test fun alreadyWrappedResponsesAndAnthropicFormatsAreNotNestedTwice() {
        val responses = """{"format":{"type":"json_schema","name":"saved_contract","strict":true,"schema":$schema}}"""
        assertEquals(Json.parseToJsonElement(responses), ProviderResponseFormatPolicy.openAIResponses(responses))
        assertEquals(parsed, ProviderResponseFormatPolicy.google(responses))
        val anthropic = """{"format":{"type":"json_schema","schema":$schema}}"""
        assertEquals(Json.parseToJsonElement(anthropic), ProviderResponseFormatPolicy.anthropic(anthropic))
        assertEquals(JsonPrimitive("final_response"), requireNotNull(ProviderResponseFormatPolicy.openAIResponses(anthropic)).getValue("format").jsonObject["name"])
    }

    @Test fun bareObjectKeepsCompatibleJsonModeOnlyWhereItExists() {
        val bare = """{"type":"object"}"""
        assertEquals(Json.parseToJsonElement("""{"format":{"type":"json_object"}}"""), ProviderResponseFormatPolicy.openAIResponses(bare, strict = true))
        assertEquals(Json.parseToJsonElement("""{"type":"json_object"}"""), ProviderResponseFormatPolicy.chatCompletions(ClientType.OPENROUTER, bare, strict = true))
        assertNull(ProviderResponseFormatPolicy.anthropic(bare))
        assertNull(ProviderResponseFormatPolicy.google(bare))
        for (mode in listOf("text", "json_object")) {
            val contract = """{"type":"$mode"}"""
            assertEquals(Json.parseToJsonElement("""{"format":$contract}"""), ProviderResponseFormatPolicy.openAIResponses(contract))
            assertNull(ProviderResponseFormatPolicy.anthropic(contract))
            assertNull(ProviderResponseFormatPolicy.google(contract))
        }
    }

    @Test fun constrainedSchemaAndUnionKeywordsAreNeverDiscardedForJsonMode() {
        for (raw in listOf("""{"type":"object","additionalProperties":false}""", """{"type":["object","null"],"properties":{"value":{"anyOf":[{"type":"integer"},{"type":"string"}]}},"required":["value"]}""")) {
            val expected = Json.parseToJsonElement(raw)
            assertEquals(expected, requireNotNull(ProviderResponseFormatPolicy.openAIResponses(raw)).getValue("format").jsonObject["schema"])
            assertEquals(expected, requireNotNull(ProviderResponseFormatPolicy.anthropic(raw)).getValue("format").jsonObject["schema"])
            assertEquals(expected, ProviderResponseFormatPolicy.google(raw))
        }
    }

    @Test fun schemaBearingJsonObjectRetainsItsConstraintsAcrossProviders() {
        val wrapped = """{"type":"json_object","schema":$schema}"""
        assertEquals(parsed, requireNotNull(ProviderResponseFormatPolicy.openAIResponses(wrapped)).getValue("format").jsonObject["schema"])
        assertEquals(parsed, requireNotNull(ProviderResponseFormatPolicy.anthropic(wrapped)).getValue("format").jsonObject["schema"])
        assertEquals(parsed, ProviderResponseFormatPolicy.google(wrapped))
    }

    @Test fun responsesRequestSerializesItsActualTextContract() {
        val text = ProviderResponseFormatPolicy.openAIResponses(schema, strict = true)
        val request = ResponsesRequest("model", emptyList(), text = text)
        val wire = Json.parseToJsonElement(json.encodeToString(request)).jsonObject
        assertEquals(text, wire["text"])
        assertEquals(parsed, wire.getValue("text").jsonObject.getValue("format").jsonObject["schema"])
        assertFalse("response_format" in wire)
        assertEquals(request, json.decodeFromString<ResponsesRequest>(json.encodeToString(request)))
    }

    @Test fun anthropicRequestSerializesOutputConfigWithTheOriginalSchema() {
        val output = ProviderResponseFormatPolicy.anthropic(schema)
        val request = MessageRequest("model", emptyList(), 2048, outputConfig = output)
        val wire = Json.parseToJsonElement(json.encodeToString(request)).jsonObject
        assertEquals(output, wire["output_config"])
        val format = wire.getValue("output_config").jsonObject.getValue("format").jsonObject
        assertEquals(setOf("type", "schema"), format.keys)
        assertEquals(parsed, format["schema"])
        assertFalse("response_format" in wire)
        assertFalse("output_format" in wire)
        assertEquals(request, json.decodeFromString<MessageRequest>(json.encodeToString(request)))
    }

    @Test fun googleRequestSerializesMimeTypeAndRawSchemaInGenerationConfig() {
        val request = GenerateContentRequest(emptyList(), GenerationConfig(responseMimeType = "application/json", responseJsonSchema = ProviderResponseFormatPolicy.google(schema)))
        val wire = Json.parseToJsonElement(json.encodeToString(request)).jsonObject
        val configuration = wire.getValue("generationConfig").jsonObject
        assertEquals(JsonPrimitive("application/json"), configuration["responseMimeType"])
        assertEquals(parsed, configuration["responseJsonSchema"])
        assertFalse("responseSchema" in configuration)
        assertFalse("response_format" in wire)
        assertEquals(request, json.decodeFromString<GenerateContentRequest>(json.encodeToString(request)))
    }

    @Test fun ordinaryRequestsOmitAllNewFieldsEvenWhenDefaultsAreEncoded() {
        assertFalse("text" in Json.parseToJsonElement(json.encodeToString(ResponsesRequest("model", emptyList()))).jsonObject)
        assertFalse("output_config" in Json.parseToJsonElement(json.encodeToString(MessageRequest("model", emptyList(), 2048))).jsonObject)
        val config = Json.parseToJsonElement(json.encodeToString(GenerationConfig())).jsonObject
        assertFalse("responseMimeType" in config)
        assertFalse("responseJsonSchema" in config)
        assertNull(ProviderResponseFormatPolicy.openAIResponses(null))
        assertNull(ProviderResponseFormatPolicy.anthropic(null))
        assertNull(ProviderResponseFormatPolicy.google(null))
    }

    @Test fun malformedContractsFailLocallyInsteadOfLosingTheirConstraints() {
        val adapters: List<(String?) -> JsonObject?> = listOf(
            { ProviderResponseFormatPolicy.openAIResponses(it) },
            ProviderResponseFormatPolicy::anthropic,
            ProviderResponseFormatPolicy::google
        )
        for (raw in listOf("[]", "{", """{"type":"json_schema"}""", """{"type":"json_object","schema":"not-a-schema"}""")) {
            adapters.forEach { assertTrue("Invalid contract was accepted: $raw", runCatching { it(raw) }.isFailure) }
        }
    }
}
