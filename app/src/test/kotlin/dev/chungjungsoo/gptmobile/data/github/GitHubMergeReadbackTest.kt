package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

class GitHubMergeReadbackTest {
    @Test fun requiresTheSamePullAndBaseAncestry() = runTest {
        val head = "a".repeat(40)
        val merge = "b".repeat(40)
        val later = "c".repeat(40)
        val response = Json.parseToJsonElement("""{"merged":true,"sha":"$merge"}""").jsonObject
        suspend fun confirmed(tip: String, observed: String, ancestor: String) =
            GitHubMergeReadback.confirm(response, 7, head, "main") { path ->
                val body = when (path) {
                    "pulls/7" -> """{"number":7,"merged":true,"state":"closed","merge_commit_sha":"$merge","head":{"sha":"$observed"},"base":{"ref":"main"}}"""
                    "branches/main" -> """{"name":"main","commit":{"sha":"$tip"}}"""
                    "compare/$merge...$later?per_page=1" -> """{"status":"ahead","merge_base_commit":{"sha":"$ancestor"}}"""
                    else -> error("Unexpected read")
                }
                Json.parseToJsonElement(body).jsonObject
            }["remote_state_verified"]
        assertEquals(JsonPrimitive(true), confirmed(merge, head, merge))
        assertEquals(JsonPrimitive(true), confirmed(later, head, merge))
        assertEquals(JsonPrimitive(false), confirmed(later, head, head))
        assertEquals(JsonPrimitive(false), confirmed(merge, later, merge))
        val interrupted = GitHubMergeReadback.confirm(response, 7, head, "main") { throw java.io.IOException() }
        assertEquals(JsonPrimitive("READBACK_REQUIRED"), interrupted["merge_observation"])
    }
}
