package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubThreadCommentsTest {
    private val head = "a".repeat(40)
    private val args = JsonObject(mapOf("pull_number" to JsonPrimitive(7)))
    private var nodePr = "PR7"
    private var actualHead = head
    private var cursor = "last"
    private var commentId = "\"C2\""
    private val calls = mutableListOf<JsonObject>()

    private suspend fun read(input: JsonObject): JsonObject = GitHubCollaboration.execute(
        "/repos/owner/repo",
        "pr_threads",
        input,
        "",
        { _, _, _ -> error("Unexpected REST request") }
    ) { query, variables ->
        calls += variables
        val text = if ("thread" in variables) {
            assertTrue(query.contains("pullRequest { id }"))
            assertEquals(JsonPrimitive("T1"), variables["thread"])
            val more = variables["after"] != JsonPrimitive("last")
            """{"data":{"repository":{"pullRequest":{"id":"PR7","headRefOid":"$actualHead"}},"node":{"id":"T1","pullRequest":{"id":"$nodePr"},"isResolved":false,"isOutdated":true,"path":"src/app.kt","line":9,"comments":{"nodes":[{"id":$commentId,"body":"Member reply"}],"pageInfo":{"hasNextPage":$more,"endCursor":"$cursor"}}}}}"""
        } else {
            """{"data":{"repository":{"pullRequest":{"headRefOid":"$head","reviewThreads":{"nodes":[{"id":"T1","path":"src/app.kt","line":9,"isResolved":false,"comments":{"nodes":[{"id":"C1"}],"pageInfo":{"hasNextPage":true,"endCursor":"next1"}}}],"pageInfo":{"hasNextPage":false,"endCursor":null}}}}}}"""
        }
        Json.parseToJsonElement(text).jsonObject
    }

    @Test
    fun paginatesNestedCommentsOnTheOriginalThreadAndHead() = runBlocking {
        val first = read(args)
        assertFalse("threads_continuation" in first)
        val next = first.getValue("threads").jsonObject.getValue("nodes").jsonArray.single().jsonObject.getValue("comments_continuation").jsonObject
        assertEquals(JsonPrimitive(head), next["expected_head_sha"])
        assertEquals(JsonPrimitive("next1"), next["after"])
        val page = read(next)
        val thread = page.getValue("thread").jsonObject
        assertEquals(JsonPrimitive("src/app.kt"), thread["path"])
        assertEquals(JsonPrimitive(9), thread["line"])
        assertEquals(JsonPrimitive(false), thread["isResolved"])
        assertEquals(JsonPrimitive(true), thread["isOutdated"])
        assertEquals(JsonPrimitive("Member reply"), thread.getValue("comments").jsonObject.getValue("nodes").jsonArray.single().jsonObject["body"])
        val last = read(page.getValue("comments_continuation").jsonObject)
        assertFalse("comments_continuation" in last)
        assertEquals(listOf(JsonPrimitive("next1"), JsonPrimitive("last")), calls.drop(1).map { it["after"] })
    }

    @Test
    fun rejectsInvalidCommentIdentityAndCursorTypes() = runBlocking {
        val next = read(args).getValue("threads").jsonObject.getValue("nodes").jsonArray.single().jsonObject.getValue("comments_continuation").jsonObject
        assertTrue(runCatching { read(JsonObject(next + ("after" to JsonPrimitive(123)))) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(1, calls.size)
        for (invalid in listOf("null", "0", "\"\"")) {
            commentId = invalid
            assertTrue(runCatching { read(next) }.exceptionOrNull() is GitHubApiContractFailure)
        }
    }

    @Test
    fun rejectsForeignParentMovedHeadAndRepeatedCommentCursor() = runBlocking {
        val next = read(args).getValue("threads").jsonObject.getValue("nodes").jsonArray.single().jsonObject.getValue("comments_continuation").jsonObject
        nodePr = "foreign"
        assertTrue(runCatching { read(next) }.exceptionOrNull() is GitHubPrReadFailure)
        nodePr = "PR7"
        actualHead = "b".repeat(40)
        assertTrue(runCatching { read(next) }.exceptionOrNull() is GitHubPrReadFailure)
        actualHead = head
        cursor = "next1"
        assertTrue(runCatching { read(next) }.exceptionOrNull() is GitHubPrReadFailure)
    }
}
