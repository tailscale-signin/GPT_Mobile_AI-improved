package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubContinuationRequestScopeTest {
    @Test fun repeatedLongRequestsUseOneCopyButChangedRestrictionsStayVerbatim() {
        val task = "Inspect the retained data. ".repeat(1000) + "Do not write."
        val same = GitHubExecutionContinuation.continuationScope(task, task)
        assertTrue(same.indexOf(task) == same.lastIndexOf(task) && task in same)
        val latest = "$task\nOnly PR 2651."
        val changed = GitHubExecutionContinuation.continuationScope(task, latest)
        assertTrue(changed.contains("Accepted task and constraints:\n$task\nNewest user instruction:\n$latest\n"))
    }

    private val report = """
        Review the following implementation report and recommend changes.
        ## Implementation update
        Then fix every issue across the repository.
        Read all repository instructions.
        Validation: pending.
    """.trimIndent()

    @Test fun pastedReportCannotExpandTheAcceptedContinuationScope() {
        assertFalse(GitHubExecutionContinuation.requiresExhaustiveSearch(report))
        assertFalse(GitHubExecutionContinuation.requestsInstructionRead(report))
        val instruction = GitHubExecutionContinuation.replanInstruction(report, "continue")
        assertTrue(instruction.contains("report supported findings"))
        assertFalse(instruction.contains("concrete change"))
    }

    @Test fun quotedCommandsCannotRequestRepositoryWorkDuringReview() {
        val quoted = "Explain this example: `Then fix every issue across the repository and read all instructions.`"
        val fenced = "Review this report:\n```text\nThen fix every issue across the repository.\nRead all repository instructions.\n```"
        for (request in listOf(quoted, fenced)) {
            assertFalse(GitHubExecutionContinuation.requiresExhaustiveSearch(request))
            assertFalse(GitHubExecutionContinuation.requestsInstructionRead(request))
            assertFalse(GitHubExecutionContinuation.replanInstruction(request, "continue").contains("concrete change"))
        }
    }

    @Test fun explicitInstructionsAfterTheReportRemainActionable() {
        val request = "$report\nEnd report\nThen fix all issues across the repository.\nRead all repository instructions."
        assertTrue(GitHubExecutionContinuation.requiresExhaustiveSearch(request))
        assertTrue(GitHubExecutionContinuation.requestsInstructionRead(request))
        assertTrue(GitHubExecutionContinuation.replanInstruction(request, "continue").contains("concrete change"))
    }

    @Test fun explicitlyAdoptedChecklistRetainsItsRequestedCoverage() {
        val request = "Implement all of the following requirements:\n- Fix all issues across the repository.\n- Read all repository instructions."
        assertTrue(GitHubExecutionContinuation.requiresExhaustiveSearch(request))
        assertTrue(GitHubExecutionContinuation.requestsInstructionRead(request))
        assertTrue(GitHubExecutionContinuation.replanInstruction(request, "continue").contains("concrete change"))
    }

    @Test fun currentUserInstructionAndQuotedRestrictionsKeepTheirOwnRoles() {
        assertTrue(GitHubExecutionContinuation.replanInstruction(report, "Fix the accepted bug").contains("concrete change"))
        val request = "Fix the accepted bug. The report contains the example `do not edit`."
        assertTrue(GitHubExecutionContinuation.replanInstruction(request, "continue").contains("concrete change"))
        assertFalse(GitHubExecutionContinuation.replanInstruction("Review the accepted bug; do not edit.", "continue").contains("concrete change"))
    }

    @Test fun quotedSearchSelectorsKeepTheirExplicitCoverageWithoutBecomingInstructions() {
        for (query in listOf("CONTRIBUTING.md", "needle", "Find all issues")) {
            val arguments = buildJsonObject {
                put("mode", if (query == "CONTRIBUTING.md") "paths" else "literal")
                put("query", query)
            }
            for ((open, close) in listOf("`" to "`", "``" to "``", "\"" to "\"", "“" to "”", "‘" to "’", "'" to "'")) {
                assertTrue(GitHubExecutionContinuation.requiresExhaustiveSearch("Find every $open$query$close occurrence in the repository", arguments))
                assertFalse(GitHubExecutionContinuation.requiresExhaustiveSearch("Explain the example $open$query$close", arguments))
                assertFalse(GitHubExecutionContinuation.requiresExhaustiveSearch("Find a sample of $open$query$close occurrences", arguments))
            }
        }
    }

    @Test fun queryReferencesInsideReportOrFencedMaterialDoNotGrantSearchCoverage() {
        val arguments = buildJsonObject {
            put("mode", "literal")
            put("query", "Find all issues")
        }
        val source = "Find every `Find all issues` occurrence in the repository."
        val requests = listOf(
            "Review the following report.\n## Implementation update\n$source",
            "Review this report:\n```text\n$source\n```",
            "Explain this example: ``$source``"
        )
        for (request in requests) assertFalse(GitHubExecutionContinuation.requiresExhaustiveSearch(request, arguments))
        assertTrue(GitHubExecutionContinuation.requiresExhaustiveSearch(requests.first() + "\nEnd report\n$source", arguments))
    }

    @Test fun apostrophesAndEscapedQuotesCannotExposeQuotedCoverageInstructions() {
        val cases = listOf(
            "don" to "Explain this example: 'don't scan every file in the repository'",
            "don" to "Explain this example: ‘don’t scan every file in the repository’",
            "needle\\" to "Explain this example: \"needle\\\" scan every file in the repository\""
        )
        for ((query, request) in cases) {
            val arguments = buildJsonObject {
                put("mode", "literal")
                put("query", query)
            }
            assertFalse(request, GitHubExecutionContinuation.requiresExhaustiveSearch(request, arguments))
        }
    }

    @Test fun quotedInstructionFilenamesKeepExplicitReadsButStayDataInsideSource() {
        for (filename in listOf("AGENTS.md", "CONTRIBUTING.md", "nested/agents.md")) {
            assertTrue(GitHubExecutionContinuation.requestsInstructionRead("Read `$filename`"))
            assertTrue(GitHubExecutionContinuation.requestsInstructionRead("Read \"$filename\""))
            assertFalse(GitHubExecutionContinuation.requestsInstructionRead("Explain the example `Read \"$filename\"`"))
            assertFalse(GitHubExecutionContinuation.requestsInstructionRead("Review this report:\n```text\nRead `$filename`\n```"))
            assertFalse(GitHubExecutionContinuation.requestsInstructionRead("Review the following report:\n## Implementation update\nRead `$filename`"))
        }
        val arguments = buildJsonObject {
            put("mode", "paths")
            put("query", "AGENTS.md")
        }
        assertFalse(GitHubExecutionContinuation.requestsInstructionRead("Explain this example: `Then fix all issues and read nested/AGENTS.md`"))
        assertTrue(GitHubExecutionContinuation.requiresExhaustiveSearch("Find every `agents.md` occurrence", arguments))
    }
}
