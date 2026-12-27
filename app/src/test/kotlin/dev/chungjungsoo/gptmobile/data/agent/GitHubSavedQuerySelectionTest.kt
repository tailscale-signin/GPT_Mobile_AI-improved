package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GitHubSavedQuerySelectionTest {
    private val names = listOf("github_pr__active", "github_search__active")
    private val request = Json.parseToJsonElement(
        """{"names":["github_pr__active","github_search__active"],"action":"saved_query","repository_hint":{"feature_ids":["planner"],"symbols":["Reader"],"paths":[]}}"""
    ).jsonObject

    @Test fun exactVisibleContractsSupportBothSavedQueriesWithoutDiscardingTheHint() {
        assertEquals(names, GitHubSavedQuerySelection.resolve(request, names::contains))
        val local = JsonObject(request + ("catalog_only" to JsonPrimitive(true)))
        assertEquals(names, GitHubSavedQuerySelection.resolve(local, names::contains))
        assertEquals("planner Reader", RepositoryToolHint.parse(local)?.terms)
    }

    @Test fun invalidOrUnscopedBatchesAreRejectedInFull() {
        assertNull(GitHubSavedQuerySelection.resolve(request) { it == names.first() })
        for (invalid in listOf(
            "catalog_only" to JsonPrimitive(false),
            "action" to JsonPrimitive("merge"),
            "inventory_cursor" to JsonPrimitive(0),
            "names" to JsonArray(emptyList()),
            "names" to JsonArray(listOf(JsonPrimitive(names.first()), JsonPrimitive("github_search__different"))),
            "names" to JsonArray(List(2) { JsonPrimitive(names.first()) }),
            "names" to JsonArray(List(13) { JsonPrimitive("github_read_$it") }),
            "names" to JsonArray(listOf(JsonPrimitive(names.first()), JsonPrimitive(true))),
            "repository_hint" to Json.parseToJsonElement("""{"paths":[true]}""")
        )) {
            assertNull(invalid.toString(), GitHubSavedQuerySelection.resolve(JsonObject(request + invalid)) { true })
        }
    }
}
