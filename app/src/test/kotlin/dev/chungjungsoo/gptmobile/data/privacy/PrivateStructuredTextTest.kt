package dev.chungjungsoo.gptmobile.data.privacy

import dev.chungjungsoo.gptmobile.data.database.entity.CombinedModelResponse
import dev.chungjungsoo.gptmobile.presentation.ui.chat.combinedSynthesisPrompt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateStructuredTextTest {
    private val term = "O'Brien \"Northwind\" plan"
    private val contribution = "Call the clinic:\n555-201-3344\nomar.haddad@fixture.example\npassword: hunter2\nThe codename is $term."
    private val secrets = listOf("555-201-3344", "omar.haddad@fixture.example", "hunter2", "Northwind")

    private fun mask() = PrivateTextMask(PrivacyCategory.entries.toSet(), listOf(term))

    @Test fun valuesInsideAnEscapedDocumentAreHiddenAndRestoredExactly() {
        val document = buildJsonObject {
            put("content", contribution)
            put("nested", buildJsonObject { put("text", contribution) }.toString())
            put("sourceIds", "S1,S2")
        }
        for (input in listOf(document.toString(), "App local tool receipts:\nresult: $document\nEnd local receipt\n", "$document\n\nResume from the saved cursor.")) {
            val mask = mask()
            mask.seedIdentities(listOf(input))
            val protected = mask.protect(input)
            for (secret in secrets) assertFalse("$secret in $protected", protected.contains(secret))
            // A greedy pattern must stop at the end of its own string.
            assertTrue(protected, protected.contains("\"sourceIds\":\"S1,S2\""))
            assertTrue(protected, protected.contains("The codename is "))
            assertEquals(input, mask.sealForResponse()(protected))
        }
    }

    @Test fun theMergePromptStaysAValidDocumentAfterMasking() {
        val prompt = combinedSynthesisPrompt("Summarize the notes.", listOf(CombinedModelResponse("one", "One", content = contribution), CombinedModelResponse("two", "Two", content = "No contact details.")))
        val mask = mask()
        mask.seedIdentities(listOf(prompt))
        val protected = mask.protect(prompt)
        for (secret in secrets) assertFalse(secret, protected.contains(secret))
        assertEquals((Json.parseToJsonElement(prompt) as JsonObject).keys, (Json.parseToJsonElement(protected) as JsonObject).keys)
        assertEquals(prompt, mask.sealForResponse()(protected))
    }

    @Test fun unicodeEscapesAndEveryJsonEscapeMapBackToTheirSource() {
        val input = """{"a":"line\r\n\tuser\u0040fixture.example\\ \/ \b\f \"555-201-3344\""}"""
        val view = requireNotNull(PrivateStructuredText.of(input))
        val email = view.text.indexOf("user@fixture.example")
        val range = view.original(email until email + "user@fixture.example".length).single()
        assertEquals("user\\u0040fixture.example", input.substring(range.first, range.last + 1))
        val protected = mask().protect(input)
        assertFalse(protected.contains("fixture.example"))
        assertFalse(protected.contains("3344"))
        assertTrue((Json.parseToJsonElement(protected) as JsonObject).getValue("a").jsonPrimitive.isString)
    }

    @Test fun aPrivateValueThatIsItselfADocumentIsHiddenAsAWhole() {
        val value = """{"type":"note","text":"a \"quoted\" plan","lines":[1,"two"]}"""
        for (input in listOf("input=$value", "$value\nand ${buildJsonObject { put("other", "text") }}")) {
            val mask = PrivateTextMask(setOf(PrivacyCategory.CUSTOM), listOf(value))
            val protected = mask.protect(input)
            assertFalse(protected, protected.contains("quoted"))
            assertFalse(protected, protected.contains("lines"))
            assertEquals(input, mask.sealForResponse()(protected))
        }
    }

    @Test fun proseAndCodeKeepTheirDirectInspection() {
        for (text in listOf("Plain prose.", "She said \"hello\" twice.", "fun main() { println(\"x\") }", "{ not json", "[1, 2, 3]", "{\"unfinished\": \"value")) {
            assertNull(text, PrivateStructuredText.of(text))
        }
    }

    @Test fun unbalancedBracesStayWithinABoundedScan() {
        val hostile = "{\"a\": [".repeat(40_000) + " 555-201-3344"
        val started = System.nanoTime()
        assertFalse(mask().protect(hostile).contains("3344"))
        assertTrue((System.nanoTime() - started) / 1_000_000 < 20_000)
    }
}
