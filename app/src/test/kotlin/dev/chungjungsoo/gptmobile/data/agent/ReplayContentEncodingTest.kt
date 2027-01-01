package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplayContentEncodingTest {
    @Test fun streamingIdentityMatchesTheExistingWireBytesAcrossEscapesAndChunkBoundaries() {
        val strings = listOf("", "ASCII", "é漢🚀", "\"\\\b\t\n\u000C\r\u0000\u001F", "\uD800", "\uDC00", "a".repeat(4095) + "🚀\uD800x\uDC00")
        val values = strings.flatMap { text ->
            listOf(ToolResultContent.Text(text), ToolResultContent.Json(JsonObject(mapOf(text to JsonArray(listOf(JsonPrimitive(text), JsonNull, JsonPrimitive(-123.5)))))))
        } + ToolResultContent.ResourceLinks(strings.map(::AgentResourceLink))
        for (content in values) {
            val rendered = render(content)
            val observed = ReplayContentEncoding.observe(content)
            assertEquals(ReplayUtf8.observe(rendered).sha256, observed.sha256)
            assertEquals(ReplayUtf8.byteCount(rendered), observed.bytes)
            assertEquals(rendered.length.toLong(), observed.characters)
            assertEquals(observed.bytes, ReplayContentEncoding.bytes(content))
            for (limit in listOf(0, 64, 4096, rendered.length, rendered.length + 1)) {
                assertEquals(rendered.length <= limit, ReplayContentEncoding.fitsCharacters(content, limit))
            }
        }
    }

    @Test fun measuringSixLargeBodiesDoesNotCacheSixSerializedCopies() {
        val cache = ToolExchangeCompactor.RenderCache()
        val bodies = (1..6).map { index -> ToolResultContent.Json(JsonObject(mapOf("id" to JsonPrimitive(index), "body" to JsonPrimitive("log \"漢🚀\n".repeat(12_000))))) }
        for (body in bodies) {
            val observed = cache.measure(body)
            assertEquals(ReplayUtf8.observe(render(body)).sha256, observed.digest)
            assertEquals(ContextTokenEstimate.estimate(render(body)), observed.tokens)
        }
        assertEquals(6, cache.retainedMeasurements())
        assertEquals("Digest/count caches must not retain a body-sized encoded copy", 0, cache.retainedCharacters())
        assertEquals(0L, cache.releaseOptionalMemory())
        assertEquals(0, cache.retainedMeasurements())
    }

    @Test fun consecutiveLoneHighSurrogatesCannotGrowTheEncodingChunkToTheWholeBody() {
        val source = ToolResultContent.Json(JsonPrimitive("\uD800".repeat(100_000) + "tail"))
        val rendered = render(source)
        val measured = ReplayContentEncoding.observe(source)
        assertEquals(ReplayUtf8.observe(rendered).sha256, measured.sha256)
        assertEquals(ReplayUtf8.byteCount(rendered), measured.bytes)
        assertTrue("Measured encoded chunks stay bounded even for malformed UTF-16", measured.maximumChunkCharacters <= 4097)
        assertTrue(ReplayContentEncoding.preview(source.value, 120).length <= 120)
    }

    @Test fun boundedPreviewDoesNotVisitTheOmittedTail() {
        val source = JsonObject(object : AbstractMap<String, JsonElement>() {
            override val entries: Set<Map.Entry<String, JsonElement>> = object : AbstractSet<Map.Entry<String, JsonElement>>() {
                override val size = 2
                override fun iterator() = object : Iterator<Map.Entry<String, JsonElement>> {
                    var visited = false
                    override fun hasNext() = true
                    override fun next(): Map.Entry<String, JsonElement> {
                        check(!visited) { "The omitted tail must not be visited" }
                        visited = true
                        return java.util.AbstractMap.SimpleImmutableEntry("body", JsonPrimitive("x".repeat(20_000)))
                    }
                }
            }
        })
        val preview = ReplayContentEncoding.preview(source, 120)
        assertEquals(120, preview.length)
        assertTrue(preview.startsWith("{\"body\":\""))
    }

    @Test fun streamingExcerptsKeepTheExistingLeadingAndTrailingMaterial() {
        val marker = "\n[shortened]\n"
        val contents = listOf(
            ToolResultContent.Text("line\n".repeat(800)),
            ToolResultContent.Json(JsonObject(mapOf("body" to JsonPrimitive("漢🚀\"\n".repeat(800)))))
        )
        for (content in contents) {
            val rendered = render(content)
            for (limit in listOf(0, 64, 256, rendered.length, rendered.length + 1)) {
                val available = (limit - marker.length).coerceAtLeast(64)
                val head = available * 2 / 3
                val expected = if (rendered.length <= limit) rendered else rendered.take(head) + marker + rendered.takeLast(available - head)
                assertEquals(expected, ReplayContentEncoding.excerpt(content, limit, marker))
            }
        }
    }

    private fun render(content: ToolResultContent): String = when (content) {
        is ToolResultContent.Text -> content.text
        is ToolResultContent.Json -> Json.encodeToString(content.value)
        is ToolResultContent.ResourceLinks -> Json.encodeToString(content.links.map { it.uri })
    }
}
