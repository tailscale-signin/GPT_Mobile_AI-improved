package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ToolCatalogInventorySelectionTest {
    private val names = setOf("github_read__selected", "github_context__selected")
    private val original = Json.parseToJsonElement("""{"inventory_version":"issued-current","names":["github_read__selected"]}""").jsonObject
    private fun recover(arguments: JsonObject = original, listedVersion: String? = "issued-current", currentVersion: String = "issued-current", listed: Set<String> = names, visible: Set<String> = names) =
        ToolCatalogInventorySelection.recover(arguments, listedVersion, currentVersion, listed, visible)

    @Test fun currentIssuedVersionPreservesExactNamesAndLimitsSelectionToLocalInspection() {
        val expected = JsonObject(original - "inventory_version" + ("catalog_only" to JsonPrimitive(true)))
        assertEquals(expected, recover())
        assertEquals(expected, recover(JsonObject(original + ("catalog_only" to JsonPrimitive(true)))))
        val allNames = JsonArray(names.map(::JsonPrimitive))
        assertEquals(
            JsonObject(expected + ("names" to allNames)),
            recover(JsonObject(original + ("names" to allNames)))
        )
    }

    @Test fun staleUnissuedOrWrongTypedVersionsDoNotRecover() {
        assertNull(recover(listedVersion = null))
        assertNull(recover(listedVersion = "older"))
        assertNull(recover(currentVersion = "newer"))
        for (version in listOf(JsonNull, JsonPrimitive(12), JsonPrimitive(false), JsonPrimitive("invented"))) {
            assertNull(recover(JsonObject(original + ("inventory_version" to version))))
        }
        assertNull(recover(JsonObject(original - "inventory_version")))
    }

    @Test fun unlistedHiddenUnknownAndCrossConnectionNamesDoNotRecover() {
        assertNull(recover(listed = emptySet()))
        assertNull(recover(visible = emptySet()))
        for (name in listOf("github_read__other", "github_read", "missing", "private_reader")) {
            assertNull(recover(JsonObject(original + ("names" to JsonArray(listOf(JsonPrimitive(name)))))))
        }
        assertNull(recover(JsonObject(original + ("names" to JsonArray(listOf(JsonPrimitive(names.first()), JsonPrimitive("missing")))))))
    }

    @Test fun acquisitionOrAmbiguousIntentIsNeverDiscarded() {
        for (field in listOf("query", "action", "inventory_cursor", "repository_hint", "unknown")) {
            assertNull(recover(JsonObject(original + (field to JsonPrimitive("value")))))
        }
        for (setting in listOf(JsonPrimitive(false), JsonNull, JsonPrimitive("true"))) {
            assertNull(recover(JsonObject(original + ("catalog_only" to setting))))
        }
    }

    @Test fun malformedEmptyDuplicateAndOversizedNamesDoNotRecover() {
        for (value in listOf(JsonNull, JsonPrimitive(names.first()), JsonPrimitive(1), JsonObject(emptyMap()), JsonArray(emptyList()), JsonArray(listOf(JsonPrimitive(1))))) {
            assertNull(recover(JsonObject(original + ("names" to value))))
        }
        assertNull(recover(JsonObject(original - "names")))
        assertNull(recover(JsonObject(original + ("names" to JsonArray(listOf(JsonPrimitive(names.first()), JsonPrimitive(names.first())))))))
        val tooMany = (1..13).map { "operation_$it" }.toSet()
        assertNull(recover(JsonObject(original + ("names" to JsonArray(tooMany.map(::JsonPrimitive)))), listed = tooMany, visible = tooMany))
    }
}
