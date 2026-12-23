package dev.chungjungsoo.gptmobile.data.preview

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewOperationResolverTest {
    private fun tool(name: String, action: String? = null) = PreviewOperationResolver.tool(name, buildJsonObject { action?.let { put("action", it) } })

    @Test fun theRecordedToolAndActionDecideBeforeAnyWords() {
        val expected = mapOf(
            ("github_read" to null) to PreviewOperation.CODE_READING,
            ("github_ci" to "logs") to PreviewOperation.CI_LOGS,
            ("github_ci" to "jobs") to PreviewOperation.CI_JOBS,
            ("github_ci" to "runs") to PreviewOperation.CI_RUNS,
            ("github_ci" to "artifacts") to PreviewOperation.PACKAGING,
            ("github_ci" to "rerun") to PreviewOperation.CI_DISPATCH,
            ("github_context_inspect" to "checks") to PreviewOperation.CI_CHECKS,
            ("github_context" to "commits") to PreviewOperation.COMMIT_INSPECTION,
            ("github_context" to "changes") to PreviewOperation.CHANGE_COMPARISON,
            ("github_pr_inspect" to "reviews") to PreviewOperation.PULL_REQUEST_REVIEWS,
            ("github_pr" to "merge") to PreviewOperation.PULL_REQUEST_CREATION,
            ("github_pr" to "review") to PreviewOperation.PULL_REQUEST_CREATION,
            ("github_pr" to "agent_merge_status") to PreviewOperation.PULL_REQUEST_INSPECTION,
            ("github_issue" to "list") to PreviewOperation.ISSUE_INVENTORY,
            ("github_issue" to "close") to PreviewOperation.ISSUE_MANAGEMENT,
            ("github_release" to "tags") to PreviewOperation.RELEASE_INSPECTION,
            ("github_release" to "create_tag") to PreviewOperation.RELEASE_CREATION,
            ("github_commit" to "branch") to PreviewOperation.BRANCH_CREATION,
            ("github_read__work" to null) to PreviewOperation.CODE_READING,
            ("web_search" to null) to PreviewOperation.WEB_SEARCH,
            ("read_url" to null) to PreviewOperation.WEB_READING,
            ("delegate_to_model" to null) to PreviewOperation.MODEL_CONSULTATION
        )
        expected.forEach { (call, operation) -> assertEquals("$call", operation, tool(call.first, call.second)) }
    }

    @Test fun connectedToolsAreNamedByTheirRegisteredWordsAndNotByPartOfAnotherWord() {
        assertEquals(PreviewOperation.CALENDAR_ACCESS, tool("mcp__team__listCalendarEvents"))
        assertEquals(PreviewOperation.ISSUE_MANAGEMENT, tool("tracker__create_issue"))
        assertEquals(PreviewOperation.PLACE_SEARCH, tool("places_overpass__restrooms"))
        assertEquals(PreviewOperation.LOCATION_LOOKUP, tool("places_nominatim__geocode"))
        assertEquals(PreviewOperation.FILE_REMOVAL, tool("drive__delete_file"))
        assertEquals(PreviewOperation.DOCUMENTATION_READING, tool("ctx__resolve_library_docs"))
        // "download" contains "load" and "research" contains "search"; neither is a match.
        assertEquals(PreviewOperation.TOOL_USE, tool("quartz_download"))
        assertEquals(PreviewOperation.TOOL_USE, tool("zyx"))
    }

    @Test fun publicTextIsReadAsAnActionOnASubject() {
        val expected = mapOf(
            "Reading open issues" to PreviewOperation.ISSUE_INSPECTION,
            "Searching for issues" to PreviewOperation.ISSUE_INVENTORY,
            "Examining diagnostic reports" to PreviewOperation.ISSUE_INSPECTION,
            "Reading the job log" to PreviewOperation.CI_LOGS,
            "Searching the source code" to PreviewOperation.CODE_SEARCH,
            "Editing source code" to PreviewOperation.CODE_EDITING,
            "Comparing the branch with its base" to PreviewOperation.CHANGE_COMPARISON,
            "Connecting to GitHub" to PreviewOperation.GITHUB_OPERATION,
            "Creating a spreadsheet" to PreviewOperation.SPREADSHEET_GENERATION,
            "Waiting for the provider" to PreviewOperation.PROVIDER_WAIT,
            "Waiting for your choice" to PreviewOperation.USER_DECISION,
            "Reconnecting to Gateway" to PreviewOperation.CONNECTION_RESTORATION,
            "Restored 12 saved results" to PreviewOperation.CACHE_RETRIEVAL
        )
        expected.forEach { (text, operation) -> assertEquals(text, operation, PreviewOperationResolver.text(text)) }
    }

    @Test fun anUnknownStepUsesItsParentTaskBeforeAGenericIcon() {
        assertEquals(PreviewOperation.CI_LOGS, PreviewOperationResolver.tool("zyx", null, PreviewOperation.CI_LOGS))
        assertEquals(PreviewOperation.TOOL_USE, PreviewOperationResolver.tool("zyx", null, PreviewOperation.THINKING))
        assertEquals(PreviewOperation.WEB_READING, PreviewOperationResolver.text("Zyx", PreviewOperation.WEB_READING))
    }

    @Test fun malformedArgumentsNeverChooseAnAction() {
        val arguments = buildJsonObject { put("action", JsonPrimitive(7)) }
        assertEquals(PreviewOperation.PULL_REQUEST_INSPECTION, PreviewOperationResolver.tool("github_pr", arguments))
    }

    @Test fun everyOperationHasPlainWordsWithoutAnEllipsis() {
        assertTrue(PreviewOperation.entries.size >= 100)
        PreviewOperation.entries.forEach { operation ->
            assertTrue(operation.name, operation.active.isNotBlank() && operation.settled.isNotBlank())
            assertTrue(operation.name, !operation.active.endsWith(".") && !operation.active.endsWith("…"))
        }
    }
}
