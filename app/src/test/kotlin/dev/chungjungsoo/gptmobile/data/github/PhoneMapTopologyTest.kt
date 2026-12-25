package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneMapTopologyTest {
    @Test fun expandedTreeCannotRestoreOrRepublishAnEarlierPartialTopology() = runBlocking {
        val context = GitHubTaskSnapshot("account", "connection", "chat", "task", "owner", "repo", "main", "a".repeat(40), "b".repeat(40))
        val store = GitHubRepositoryStateStore()
        val scope = "account:owner/repo"
        fun tree(vararg paths: String, truncated: Boolean) = buildJsonObject {
            put("sha", context.treeSha)
            put("truncated", truncated)
            put(
                "tree",
                JsonArray(
                    paths.mapIndexed { index, path ->
                        buildJsonObject {
                            put("path", path)
                            put("type", "blob")
                            put("mode", "100644")
                            put("sha", "%040x".format(index + 1))
                        }
                    }
                )
            )
        }
        val earlier = tree("src/A.kt", truncated = true)
        val expanded = tree("src/A.kt", "src/B.kt", truncated = false)
        val args = buildJsonObject { put("action", "architecture") }
        val status = JsonObject(emptyMap())
        val earlierKey = PhoneMapTopology.key(context, emptyMap(), null, earlier)
        var earlierTopology: PhoneMapTopology? = null
        PhoneRepositoryGraph.execute(context, earlier, emptyMap(), status, args) { earlierTopology = it }
        requireNotNull(earlierTopology).save(store, scope, earlierKey)

        val expandedKey = PhoneMapTopology.key(context, emptyMap(), null, expanded)
        assertNotEquals(earlierKey, expandedKey)
        val retained = PhoneMapTopology.load(store, scope, expandedKey)
        assertNull(retained)
        var expandedTopology: PhoneMapTopology? = null
        var snapshot: String? = null
        val result = PhoneRepositoryGraph.execute(context, expanded, emptyMap(), status, args, retained, snapshotOutput = { snapshot = it }) { expandedTopology = it }
        assertTrue((result.getValue("nodes") as JsonArray).any { it.jsonObject["id"] == JsonPrimitive("src/B.kt") })
        assertEquals(JsonPrimitive(true), result.getValue("graph").jsonObject["tree_complete"])

        val indexKey = PhoneGraphQueryIndex.key(context, expanded, emptySet(), args)
        assertTrue(PhoneGraphQueryIndex.save(store, scope, indexKey, requireNotNull(expandedTopology), result, requireNotNull(snapshot)))
        val query = buildJsonObject {
            put("action", "query")
            put("query", "B.kt")
            put("indexed_only", false)
        }
        val warm = requireNotNull(PhoneGraphQueryIndex.query(store, scope, indexKey, query))
        assertEquals(listOf(JsonPrimitive("src/B.kt")), (warm.getValue("nodes") as JsonArray).map { it.jsonObject["id"] })
        assertEquals(JsonPrimitive(true), warm.getValue("graph").jsonObject["tree_complete"])
    }
}
