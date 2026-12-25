package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentToolCapability
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TemporaryGitHubToolTest {
    private val repository = GitHubRepositoryContext("sample-owner", "sample-repository", "feature/specific")
    private val target = mapOf("owner" to repository.owner, "repo" to repository.repo, "visibility" to "public")
    private val calls = mutableListOf<Map<String, String>>()
    private val result = json("""{"title":"example","body":"untrusted text"}""")

    private fun json(raw: String) = Json.parseToJsonElement(raw).jsonObject
    private fun tool(operation: String, privateAccess: Boolean = false, selection: GitHubRepositoryContext = repository) =
        TemporaryGitHubTool(operation, "selected", selection, privateAccess) {
            calls += it
            result
        }

    @Test fun onlyReadSchemasAreVisibleAndTheSelectionStaysOutOfTheirText() {
        val expected = mapOf(
            "github_context" to setOf("action", "page"),
            "github_issue" to setOf("action", "issue_number", "page"),
            "github_pr" to setOf("action", "pull_number", "page"),
            "github_read" to setOf("path", "start_line", "end_line", "page")
        )
        assertEquals(expected.keys.toList(), TemporaryGitHubTool.operations)
        for ((operation, fields) in expected) {
            val definition = tool(operation, privateAccess = true).definition
            assertEquals("${operation}__selected", definition.name)
            assertEquals(setOf(AgentToolCapability.GITHUB), definition.capabilities)
            assertEquals(fields, definition.inputSchema.getValue("properties").jsonObject.keys)
            assertEquals(JsonPrimitive(false), definition.inputSchema["additionalProperties"])
            listOf(repository.owner, repository.repo, repository.ref).forEach {
                assertFalse(it in definition.description || it in definition.inputSchema.toString())
            }
        }
        assertTrue(runCatching { tool("github_write") }.isFailure)
    }

    @Test fun statusCommitsAndFileReadsAreBoundToTheSelection() = runBlocking {
        val context = tool("github_context")
        val status = context.execute("1", json("""{"action":"status","owner":"Sample-Owner","repo":"sample-repository"}"""))
        assertFalse(status.isError)
        assertEquals(ToolResultContent.Json(result), status.content)
        assertEquals(target + ("action" to "get_repository"), calls.single())
        context.execute("2", json("""{"action":"commits","page":1000}"""))
        assertEquals(target + mapOf("action" to "list_commits", "ref" to repository.ref, "page" to "1000"), calls.last())
        val file = tool("github_read")
        file.execute("3", json("""{"path":"","page":2}"""))
        assertEquals(target + mapOf("action" to "get_file_contents", "path" to "", "ref" to repository.ref, "page" to "2"), calls.last())
        file.execute("4", json("""{"path":"src/App.kt","start_line":11,"end_line":210,"ref":"feature/specific"}"""))
        assertEquals(
            target + mapOf("action" to "get_file_contents", "path" to "src/App.kt", "start_line" to "11", "end_line" to "210", "ref" to repository.ref),
            calls.last()
        )
        tool("github_read", selection = repository.copy(ref = "")).execute("5", json("""{"path":"README.md"}"""))
        assertEquals(target + mapOf("action" to "get_file_contents", "path" to "README.md"), calls.last())
        assertEquals(5, calls.size)
    }

    @Test fun issueAndPullSelectorsAreActionSpecificAndPrivateAccessIsAppOwned() = runBlocking {
        for ((operation, noun, field) in listOf(Triple("github_issue", "issue", "issue_number"), Triple("github_pr", "pull_request", "pull_number"))) {
            val reader = tool(operation, privateAccess = true)
            val selected = target + ("visibility" to "private")
            reader.execute("list", json("""{"action":"list","page":2}"""))
            assertEquals(selected + mapOf("action" to "list_${noun}s", "page" to "2"), calls.last())
            for (action in listOf("headers", "context")) {
                reader.execute(action, json("""{"action":"$action","$field":42}"""))
                assertEquals(selected + mapOf("action" to "get_$noun", "number" to "42"), calls.last())
            }
        }
        assertEquals(6, calls.size)
    }

    @Test fun unknownFieldsRetargetingWritesAndInvalidNumbersNeverDispatch() = runBlocking {
        val invalid = listOf(
            "github_context" to """{"action":"status","userToken":"sensitive"}""",
            "github_context" to """{"action":"status","visibility":"private"}""",
            "github_context" to """{"action":"status","repo":"sample-repository","owner":"sensitive"}""",
            "github_context" to """{"action":"status","owner":"sample-owner","repo":"other"}""",
            "github_context" to """{"action":"status","owner":"sample-owner"}""",
            "github_context" to """{"action":"status","page":1}""",
            "github_context" to """{"action":"commits","ref":"main"}""",
            "github_context" to """{"action":"commits","page":1001}""",
            "github_issue" to """{"action":"create"}""",
            "github_issue" to """{"action":"list","issue_number":42}""",
            "github_issue" to """{"action":"context","issue_number":"42"}""",
            "github_issue" to """{"action":"headers","issue_number":0}""",
            "github_issue" to """{"action":"list","page":false}""",
            "github_pr" to """{"action":"merge","pull_number":1}""",
            "github_pr" to """{"action":"headers","issue_number":42}""",
            "github_pr" to """{"action":"context","pull_number":2,"page":1}""",
            "github_pr" to """{"action":"list","url":"https://sensitive"}""",
            "github_read" to """{"path":"file","start_line":2,"end_line":1}""",
            "github_read" to """{"path":"file","start_line":1,"end_line":201}""",
            "github_read" to """{"path":"file","start_line":1,"page":2}""",
            "github_read" to """{"path":"file","start_line":1000001}""",
            "github_read" to """{"path":"file","ref":"other"}""",
            "github_read" to """{"path":"","start_line":1}""",
            "github_read" to """{"path":null}""",
            "github_read" to """{}"""
        )
        invalid.forEach { (operation, raw) ->
            val failure = tool(operation).execute("test", json(raw))
            assertTrue(failure.isError)
            assertFalse(failure.dispatched)
            assertEquals("INVALID_ARGUMENTS", failure.errorCode)
            assertFalse("sensitive" in failure.content.toString())
        }
        assertTrue(calls.isEmpty())
    }

    @Test fun unsafePathsAreRejectedBeforeReading() = runBlocking {
        val reader = tool("github_read")
        for (path in listOf("../file", "a/../file", "/file", "a//b", "a\\file", "a\nfile", "https://host/file", "%2e%2e/file", "file?query", "x".repeat(1025))) {
            val failure = reader.execute("test", JsonObject(mapOf("path" to JsonPrimitive(path))))
            assertTrue(failure.isError)
            assertFalse(failure.dispatched)
        }
        for (selection in listOf(repository.copy(owner = "bad/owner"), repository.copy(repo = ".."), repository.copy(ref = "https://host"))) {
            val failure = tool("github_read", selection = selection).execute("test", json("""{"path":"file"}"""))
            assertTrue(failure.isError)
            assertFalse(failure.dispatched)
        }
        assertTrue(calls.isEmpty())
    }

    @Test fun failuresRevealNoPrivateDataAndCancellationPropagatesWithoutReplay() = runBlocking {
        val args = json("""{"action":"status"}""")
        var attempts = 0
        val broken = TemporaryGitHubTool("github_context", "selected", repository, true) {
            attempts++
            error("sensitive ${repository.fullName}")
        }
        val failure = broken.execute("test", args)
        assertTrue(failure.isError)
        assertEquals("GITHUB_TEMPORARY_ACCESS_UNAVAILABLE", failure.errorCode)
        assertFalse("sensitive" in failure.content.toString() || repository.owner in failure.content.toString())
        assertEquals(1, attempts)
        val cancellation = CancellationException("cancelled")
        val cancelled = TemporaryGitHubTool("github_context", "selected", repository) { throw cancellation }
        assertSame(cancellation, runCatching { cancelled.execute("test", args) }.exceptionOrNull())
    }
}
