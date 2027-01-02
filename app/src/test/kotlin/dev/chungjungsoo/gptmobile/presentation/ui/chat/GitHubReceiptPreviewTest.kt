package dev.chungjungsoo.gptmobile.presentation.ui.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReceiptPreviewTest {
    @Test fun smallReceiptsKeepCompleteReadableJson() {
        val receipt = JsonObject(mapOf("status" to JsonPrimitive("saved"), "count" to JsonPrimitive(3)))
        val preview = GitHubReceiptPreview.render(receipt)
        assertEquals(receipt, Json.parseToJsonElement(preview))
        assertTrue(preview.contains('\n'))
        assertFalse(preview.contains("Preview limited"))
    }

    @Test fun largeReceiptsStopAtThePreviewBudgetAndRetainOriginalContent() {
        val largeText = "a".repeat(1_000_000)
        val receipt = JsonObject(mapOf("log" to JsonPrimitive(largeText), "tail" to JsonPrimitive("last item")))
        val preview = GitHubReceiptPreview.render(receipt)
        assertTrue(preview.endsWith("[Preview limited to 16 KB; the full saved receipt is unchanged.]"))
        assertEquals(GitHubReceiptPreview.MAX_BYTES, preview.substringBefore("\n[Preview limited").toByteArray().size)
        assertFalse(preview.contains("last item"))
        assertEquals(largeText, (receipt.getValue("log") as JsonPrimitive).content)
    }

    @Test fun boundedPreviewDoesNotTraverseFieldsPastItsLimit() {
        val fields = object : AbstractMap<String, JsonElement>() {
            override val entries: Set<Map.Entry<String, JsonElement>> = object : AbstractSet<Map.Entry<String, JsonElement>>() {
                override val size = 2
                override fun iterator(): Iterator<Map.Entry<String, JsonElement>> = object : Iterator<Map.Entry<String, JsonElement>> {
                    private var index = 0
                    override fun hasNext() = index < size
                    override fun next(): Map.Entry<String, JsonElement> {
                        check(index++ == 0) { "Preview traversed the receipt after its output limit" }
                        return java.util.AbstractMap.SimpleImmutableEntry("log", JsonPrimitive("a".repeat(100_000)))
                    }
                }
            }
        }
        assertTrue(GitHubReceiptPreview.render(JsonObject(fields)).contains("Preview limited"))
    }

    @Test fun previewNeverSplitsUnicodeScalarsOrAddsReplacementCharacters() {
        for (prefix in 0..3) {
            val receipt = JsonObject(mapOf("log" to JsonPrimitive("a".repeat(prefix) + "🪐".repeat(10_000))))
            val preview = GitHubReceiptPreview.render(receipt)
            val body = preview.substringBefore("\n[Preview limited")
            assertTrue(body.toByteArray().size <= GitHubReceiptPreview.MAX_BYTES)
            assertFalse(body.contains('\uFFFD'))
            assertEquals(body, body.toByteArray().decodeToString(throwOnInvalidSequence = true))
            assertFalse(body.last().isHighSurrogate())
        }
    }
}
