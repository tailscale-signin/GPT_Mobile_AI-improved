package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class ReplayJsonBytesTest {
    @Test fun matchesCompactSerializationAtExactAndAdjacentByteLimits() {
        val strings = listOf("", "ASCII", "é漢🚀", "\"\\\b\t\n\u000C\r\u0000\u001F", "\uD800", "\uDC00", "\uD800x\uDC00")
        val values = buildList<JsonElement> {
            add(JsonNull)
            add(JsonPrimitive(false))
            add(JsonPrimitive(-123.5))
            add(JsonArray(emptyList()))
            add(JsonObject(emptyMap()))
            for (value in strings) {
                add(JsonPrimitive(value))
                add(JsonObject(mapOf(value to JsonArray(listOf(JsonPrimitive(value), JsonNull)))))
            }
        }
        for (value in values) {
            val characters = value.toString().length
            for (limit in 0..(characters + 1)) {
                assertEquals(value.toString(), minOf(characters.toLong(), limit.toLong() + 1), ReplayJsonBytes.countCharactersUpTo(value, limit))
            }
            val exact = value.toString().toByteArray(Charsets.UTF_8).size
            for (limit in 0..(exact + 1)) {
                assertEquals(value.toString(), minOf(exact.toLong(), limit.toLong() + 1), ReplayJsonBytes.countUpTo(value, limit))
            }
        }
    }

    @Test fun largeAndExcessivelyNestedRecordsCannotBeMistakenForFitting() {
        val large = JsonObject(mapOf("content" to JsonPrimitive("漢🚀\n".repeat(100_000))))
        assertEquals(257L, ReplayJsonBytes.countUpTo(large, 256))
        assertEquals(257L, ReplayJsonBytes.countCharactersUpTo(large, 256))
        var nested: JsonElement = JsonPrimitive("leaf")
        repeat(1000) { nested = JsonArray(listOf(nested)) }
        assertEquals(4097L, ReplayJsonBytes.countUpTo(nested, 4096))
        assertEquals(4097L, ReplayJsonBytes.countCharactersUpTo(nested, 4096))
    }
}
