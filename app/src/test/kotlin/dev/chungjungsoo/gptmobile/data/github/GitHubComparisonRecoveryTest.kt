package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubPaginationBoundary
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubComparisonRecoveryTest {
    private val base = "a".repeat(40)
    private val head = "b".repeat(40)
    private val other = "c".repeat(40)
    private val operation = "github_context"
    private fun json(input: String) = Json.parseToJsonElement(input).jsonObject
    private val pinned = json("""{"action":"changed_since","base":"$base","commit_sha":"$head","include_patches":true}""")
    private val alias = JsonObject(pinned - "commit_sha" + ("ref" to JsonPrimitive(head.uppercase())))
    private val complete = json(
        """{"base_sha":"$base","head_sha":"$head","page":1,"files_total":3,"files":[{"filename":"A"},{"filename":"B"},{"filename":"C"}],
            "tree_complete":true,"has_more":false}"""
    )

    @Test fun equivalentRefAndCommitShareProgressWhileDifferentOrMutableSelectorsRemainSeparate() {
        val boundary = GitHubPaginationBoundary()
        val key = boundary.checkpointKey(operation, pinned)
        assertEquals(key, boundary.checkpointKey(operation, alias))
        for (field in listOf("ref", "branch")) {
            for (value in listOf(other, "main", head.take(12))) {
                val query = JsonObject(pinned - "commit_sha" + (field to JsonPrimitive(value)))
                assertFalse(key == boundary.checkpointKey(operation, query))
            }
        }
        val first = boundary.preparePage(operation, pinned)
        val second = boundary.preparePage(operation, alias)
        assertEquals(first.observation?.generation, second.observation?.generation)
        assertNull(boundary.assessPage(operation, pinned, complete, first.observation).errorCode)
        val result = boundary.assessPage(operation, alias, complete, second.observation)
        assertNull(result.errorCode)
        val progress = result.data.getValue("pagination_progress").jsonObject
        assertEquals(JsonPrimitive("IMMUTABLE_REVISION"), progress["coverage_source_policy"])
        assertEquals(JsonPrimitive(head), progress["source_revision"])
        assertEquals(JsonPrimitive(3), progress["unique_records_observed"])
        assertEquals(JsonPrimitive(true), progress["complete"])
    }

    @Test fun anUnfinishedTreeCannotReplaceACompletedPageOrProveThatTheSourceChanged() {
        val boundary = GitHubPaginationBoundary()
        fun read(args: JsonObject, result: JsonObject) = boundary.assessPage(operation, args, result, boundary.preparePage(operation, args).observation)
        assertNull(read(pinned, complete).errorCode)
        val partial = json(
            """{"base_sha":"$base","head_sha":"$head","files_total":0,"files":[],"page":1,"has_more":false,"tree_complete":false,
                "file_inventory_complete":false,"files_total_scope":"CONFIRMED_DIFFERENCES_ONLY","base_tree_complete":false,"head_tree_complete":false}"""
        )
        val rejected = read(alias, partial)
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", rejected.errorCode)
        assertEquals(JsonPrimitive(false), rejected.data["complete"])
        assertEquals(JsonPrimitive(false), rejected.data.getValue("pagination_progress").jsonObject["upstream_changed_during_traversal"])
        assertNull(boundary.checkpoint(operation, alias, rejected.data))
        val restored = read(pinned, complete)
        assertNull(restored.errorCode)
        assertEquals(JsonPrimitive(true), restored.data["complete"])
        val actualChange = read(alias, JsonObject(complete + ("files_total" to JsonPrimitive(4))))
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", actualChange.errorCode)
        assertEquals(JsonPrimitive("SOURCE_CHANGED"), actualChange.data["traversal_state"])
    }

    @Test fun restoredPageRecognizesTheExactRefButNeverAnotherHeadOrPatchSetting() {
        var epoch = 1000L
        fun reader() = GitHubPaginationBoundary(epochMillis = { epoch })
        val original = reader()
        val query = JsonObject(pinned + ("per_page" to JsonPrimitive(2)))
        val start = JsonObject(complete + json("""{"effective_per_page":2,"has_more":true,"files":[{"filename":"A"},{"filename":"B"}]}"""))
        val first = original.assessPage(operation, query, start)
        val snapshot = requireNotNull(original.checkpoint(operation, query, first.data)).second
        val next = JsonObject(alias + json("""{"page":2,"per_page":2}"""))
        epoch += 360_000L
        val restored = reader()
        for (change in listOf("ref" to JsonPrimitive(other), "include_patches" to JsonPrimitive(false), "per_page" to JsonPrimitive(3))) {
            assertEquals("CONTEXT_MISMATCH", restored.restore(operation, JsonObject(next + change), snapshot))
        }
        assertEquals("RESTORED", restored.restore(operation, next, snapshot))
        val end = JsonObject(complete + json("""{"page":2,"effective_per_page":2,"files":[{"filename":"C"}]}"""))
        val last = restored.assessPage(operation, next, end, restored.preparePage(operation, next).observation)
        assertNull(last.errorCode)
        assertEquals(JsonPrimitive(true), last.data["complete"])
        assertEquals(JsonPrimitive(3), last.data.getValue("pagination_progress").jsonObject["unique_records_observed"])
        epoch += 86_400_000L
        assertEquals("EXPIRED", reader().restore(operation, next, snapshot))
    }

    @Test fun wrongRevisionCannotAttachToTheBoundTraversalOrSupplyARestart() {
        val boundary = GitHubPaginationBoundary()
        for (field in listOf("base_sha", "head_sha")) {
            val foreign = JsonObject(complete + (field to JsonPrimitive(other)))
            val discovery = JsonObject(foreign - "has_more" + json("""{"tree_complete":false,"tree_walk":{"status":"IN_PROGRESS"}}"""))
            for (body in listOf(foreign, discovery)) {
                val result = boundary.assessPage(operation, alias, body, boundary.preparePage(operation, alias).observation)
                assertEquals("GITHUB_PAGINATION_INCOMPLETE", result.errorCode)
                assertEquals(JsonPrimitive("COMPARISON_TARGET_MISMATCH"), result.data["reason"])
                assertFalse("files" in result.data || "tree_walk" in result.data)
            }
        }
        val limited = JsonObject(complete + json("""{"owner":"o","repo":"r","effective_per_page":1,"files_total":1000}"""))
        val different = JsonObject(alias + ("ref" to JsonPrimitive(other)))
        assertNull(GitHubComparisonPage.restartArguments(different, limited))
        assertEquals(JsonPrimitive(head), GitHubComparisonPage.restartArguments(alias, limited)?.get("commit_sha"))
    }

    @Test fun verifiedRefWalkResumesAtCanonicalHeadWithoutReplayingBlockedOrStalledReads() {
        val args = json("""{"action":"changes","base_sha":"$base","ref":"$head","include_patches":false}""")
        val pair = GitHubAdaptiveReview.PairScope("o/r", "bound", "selected", base, head)
        val result = json(
            """{"comparison_method":"PINNED_TREE_PAIR","tree_complete":false,"base_sha":"$base","head_sha":"$head",
                "base_tree_sha":"$other","head_tree_sha":"${"d".repeat(40)}","tree_walk":{"status":"IN_PROGRESS","directories_compared":4}}"""
        )
        val receipt = json(
            """{"repository":"o/r","binding":"bound","tool":"github_context_inspect__selected","trusted":true,
                "success":true,"dispatched":true,"arguments":$args,"result":$result}"""
        )
        val advance = requireNotNull(GitHubAdaptiveReview.advance(pair, listOf(receipt)))
        assertEquals(4, advance.directories)
        assertEquals(JsonPrimitive(head), advance.arguments["commit_sha"])
        assertEquals(JsonPrimitive(true), advance.arguments["verify_live"])
        assertFalse("ref" in advance.arguments)
        val patchRequest = JsonObject(receipt + ("arguments" to JsonObject(args + ("include_patches" to JsonPrimitive(true)))))
        assertNull(GitHubAdaptiveReview.advance(pair, listOf(patchRequest)))
        val partial = JsonObject(result + ("patches_unavailable_reason" to JsonPrimitive("TREE_DISCOVERY_INCOMPLETE")))
        val walk = JsonObject(patchRequest + ("result" to partial))
        assertEquals(advance, GitHubAdaptiveReview.advance(pair, listOf(walk)))
        val finished = JsonObject(partial + json("""{"tree_complete":true,"tree_walk":{"status":"COMPLETE","directories_compared":7}}"""))
        assertNull(GitHubAdaptiveReview.advance(pair, listOf(walk, JsonObject(patchRequest + ("result" to finished)))))
        assertNull(GitHubAdaptiveReview.advance(pair, listOf(walk, JsonObject(patchRequest + ("success" to JsonPrimitive(false))))))
        assertNull(GitHubAdaptiveReview.advance(pair, listOf(receipt, receipt)))
        assertNull(GitHubAdaptiveReview.advance(pair, listOf(JsonObject(receipt + ("requires_reconciliation" to JsonPrimitive(true))))))
        for (change in listOf("ref" to "main", "ref" to other, "commit_sha" to other, "owner" to "foreign")) {
            val altered = JsonObject(args + (change.first to JsonPrimitive(change.second)))
            assertNull(GitHubAdaptiveReview.advance(pair, listOf(JsonObject(receipt + ("arguments" to altered)))))
        }
        assertTrue(GitHubAdaptiveReview.attemptedInventory(pair, listOf(receipt)))
    }
}
