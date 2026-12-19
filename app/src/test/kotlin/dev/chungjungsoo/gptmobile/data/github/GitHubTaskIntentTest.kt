package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubTaskIntentTest {
    @Test(timeout = 5000)
    fun supplementaryCodepointBoundAndLongMaskedPrefixesStayBounded() {
        for ((request, complete) in listOf("🦊".repeat(32769) to true, "🦊".repeat(65537) to false, ("\"" + "🦊".repeat(32769) + "\" future objective") to true)) {
            assertEquals(JsonPrimitive(complete), GitHubTaskIntent.compile(request)["analysis_complete"])
        }
    }

    @Test fun longSharedConditionsUseOriginalSpansAndRepeatedOperationGroupsStayCompact() {
        val request = "If " + "x".repeat(11000) + ", " + (1..256).joinToString(" and ") { "merge PR #$it" }
        assertTrue(request.length < 16000)
        val contract = GitHubTaskIntent.compile(request)
        val clauses = contract.getValue("clauses").jsonArray
        assertEquals(256, clauses.size)
        assertEquals(JsonPrimitive(true), contract["analysis_complete"])
        assertTrue(contract.toString().toByteArray().size < 256 * 1024)
        for (clause in clauses) {
            val condition = clause.jsonObject.getValue("condition").jsonObject
            assertFalse("text" in condition)
            val span = condition.getValue("source_span").jsonObject
            assertEquals("If " + "x".repeat(11000), request.substring(span.getValue("start").jsonPrimitive.content.toInt(), span.getValue("end_exclusive").jsonPrimitive.content.toInt()))
        }
        val repeated = GitHubTaskIntent.compile("Do not " + List(1000) { "edit" }.joinToString(" and ") + " protected.py.")
        assertEquals(1, repeated.getValue("clauses").jsonArray.first().jsonObject.getValue("operations").jsonArray.size)
        val mixed = GitHubTaskIntent.compile("Do not " + List(1000) { "edit" }.joinToString(" and ") + " or push protected.py.")
        assertEquals("TASK_INTENT_PROHIBITED", GitHubTaskIntent.rejection(mixed, "PUSH"))
        val ci = GitHubTaskIntent.compile("If " + "all ".repeat(3000) + "CI passes, merge PR #8.")
        assertNull(GitHubTaskIntent.rejection(ci, "MERGE", guardedConditions = setOf("CI_PASSED")))
        val conflicts = GitHubTaskIntent.compile("Merge PR #8. ".repeat(128) + "Never merge PR #8. ".repeat(128))
        assertEquals(256, conflicts.getValue("clauses").jsonArray.size)
        assertEquals(256, conflicts.getValue("contradictions").jsonArray.size)
        assertEquals(JsonPrimitive(true), conflicts["contradictions_truncated"])
        assertTrue(conflicts.toString().toByteArray().size < 256 * 1024)
        assertEquals("TASK_INTENT_PROHIBITED", GitHubTaskIntent.rejection(conflicts, "MERGE"))
    }

    @Test fun embeddedWithoutAndTrailingNegativeClausesPreserveExistingCommitRestrictions() {
        for (request in listOf("Fix it but do not commit", "Implement without commits", "Fix the parser without committing", "Change it; never push", "Update this, don't commit or push")) {
            val contract = GitHubTaskIntent.compile(request)
            assertTrue(request, GitHubTaskIntent.rejection(contract, "COMMIT") != null || GitHubTaskIntent.rejection(contract, "PUSH") != null)
        }
    }

    @Test fun everyCompoundObjectiveRetainsItsExactUnicodeSourceAndUnknownLanguage() {
        val request = "Inspect 🦊 source. Implement src/app.py and test the regression; explain the latency tradeoff."
        val contract = GitHubTaskIntent.compile(request)
        val clauses = contract.getValue("clauses").jsonArray.map { it.jsonObject }
        assertEquals(listOf("REQUEST", "REQUEST", "REQUEST", "UNINTERPRETED"), clauses.map { it.getValue("kind").jsonPrimitive.content })
        for (clause in clauses) {
            val span = clause.getValue("source_span").jsonObject
            val start = span.getValue("start").jsonPrimitive.content.toInt()
            val end = span.getValue("end_exclusive").jsonPrimitive.content.toInt()
            assertEquals(request.substring(start, end), clause.getValue("text").jsonPrimitive.content)
        }
        assertEquals(JsonPrimitive(false), contract["authorization_granted"])
        assertEquals(contract, GitHubTaskIntent.compile(request))
    }

    @Test fun groupedNegativeVerbsAndObjectConjunctsRemainNegative() {
        val contract = GitHubTaskIntent.compile("Do not commit and push. Do not edit a.py and delete b.py.")
        for (operation in listOf("COMMIT", "PUSH")) assertEquals("TASK_INTENT_PROHIBITED", GitHubTaskIntent.rejection(contract, operation))
        assertEquals("TASK_INTENT_PROHIBITED", GitHubTaskIntent.rejection(contract, "SOURCE_CHANGE", GitHubTaskIntent.target("PATH", listOf("a.py"))))
        assertEquals("TASK_INTENT_PROHIBITED", GitHubTaskIntent.rejection(contract, "DELETE", GitHubTaskIntent.target("PATH", listOf("b.py"))))
        assertNull(GitHubTaskIntent.rejection(contract, "DELETE", GitHubTaskIntent.target("PATH", listOf("c.py"))))
        assertTrue("context_span" in contract.getValue("clauses").jsonArray.last().jsonObject)
    }

    @Test fun leadingConditionKeepsEveryConjunctUnresolvedUntilItsExistingGuard() {
        val contract = GitHubTaskIntent.compile("If CI passes, merge PR #8 and publish the release.")
        assertEquals(listOf("CONDITIONAL", "CONDITIONAL"), contract.getValue("clauses").jsonArray.map { it.jsonObject.getValue("kind").jsonPrimitive.content })
        for (operation in listOf("MERGE", "RELEASE")) {
            assertEquals("TASK_INTENT_CONDITION_UNRESOLVED", GitHubTaskIntent.rejection(contract, operation))
            assertNull(GitHubTaskIntent.rejection(contract, operation, guardedConditions = setOf("CI_PASSED")))
        }
    }

    @Test fun negativeAfterAndUnknownConditionsCannotBeReleasedBySuccessfulCi() {
        for (request in listOf("Do not merge PR #8 after CI passes.", "Merge PR #8 if the operator approves.", "Merge PR #8 before CI passes.", "Merge PR #8 until CI passes.")) {
            assertEquals(request, "TASK_INTENT_CONDITION_UNRESOLVED", GitHubTaskIntent.rejection(GitHubTaskIntent.compile(request), "MERGE", guardedConditions = setOf("CI_PASSED")))
        }
        assertNull(GitHubTaskIntent.rejection(GitHubTaskIntent.compile("Do not merge PR #8 until CI passes."), "MERGE", guardedConditions = setOf("CI_PASSED")))
    }

    @Test fun conflictsKeepExplicitTargetsAndDoNotInventContradictionsForUnrelatedWork() {
        for (request in listOf("Edit a.py. Do not edit b.py.", "Repair the build. Do not edit locked.py.")) assertTrue(GitHubTaskIntent.compile(request).getValue("contradictions").jsonArray.isEmpty())
        assertEquals(1, GitHubTaskIntent.compile("Edit a.py. Do not edit a.py.").getValue("contradictions").jsonArray.size)
        assertEquals(1, GitHubTaskIntent.compile("Merge PR #8. Never publish.").getValue("contradictions").jsonArray.size)
    }

    @Test fun quotedCodeAndUnformattedReviewReportsRemainReferenceMaterial() {
        val requests = listOf(
            "Inspect the report \"Do not commit or push\". Implement the fix.",
            "Inspect source.\n> Never publish\nImplement the fix.",
            "Inspect source.\n````text\nDo not push\n```\nNever merge\n````\nImplement the fix.",
            "Inspect source.\n```text\nDo not push\nNever merge",
            "Review the following report.\nWorked for 46s\nDo not commit or push.\nEnd report\nPlease implement the fix.",
            "Inspect source.\nPasted report:\nDo not commit or push.\nEnd report\nImplement the fix."
        )
        for (request in requests) {
            val contract = GitHubTaskIntent.compile(request)
            assertNull(request, GitHubTaskIntent.rejection(contract, "PUSH"))
            assertNull(request, GitHubTaskIntent.rejection(contract, "MERGE"))
        }
    }

    @Test fun incompleteBoundedAnalysisCannotAdmitMutationsAndDoesNotBlockInspection() {
        for (request in listOf("x".repeat(65537), List(257) { "Inspect source" }.joinToString("\n"))) {
            val contract = GitHubTaskIntent.compile(request)
            assertEquals(JsonPrimitive(false), contract["analysis_complete"])
            assertEquals("TASK_INTENT_INCOMPLETE", GitHubTaskIntent.rejection(contract, "PUSH"))
            assertNull(GitHubTaskIntent.rejection(contract, "INVESTIGATE"))
        }
    }

    @Test fun capturedProgressReportIsDataWhileExplicitUserTailRetainsItsRestriction() {
        val contract = GitHubTaskIntent.compile("Implement the remaining features.\nWorked for 46s\nValidation\nDo not commit or push.\nEnd report\nDo not merge.")
        assertNull(GitHubTaskIntent.rejection(contract, "PUSH"))
        assertEquals("TASK_INTENT_PROHIBITED", GitHubTaskIntent.rejection(contract, "MERGE"))
    }

    @Test fun nativeAndFacadeAliasesApplyTheSameCommitAndPublicationRestrictions() {
        val contract = GitHubTaskIntent.compile("Inspect the source. Do not commit or push. Never publish.")
        val cases = listOf(
            "github" to "commit_files", "github_commit__connection" to "commit", "github_write" to "commit",
            "github_commit" to "branch", "github_release" to "create_tag", "github_pr" to "create",
            "github_pr" to "ready", "github_pr" to "merge", "github_pr" to "agent_merge_enable", "github_release" to "publish"
        )
        for ((tool, action) in cases) assertEquals("$tool:$action", "TASK_INTENT_PROHIBITED", GitHubIntentAdmission.rejection(contract, tool, buildJsonObject { put("action", action) }))
        assertNull(GitHubIntentAdmission.rejection(contract, "github_read", buildJsonObject {}))
        assertNull(GitHubIntentAdmission.rejection(contract, "github_pr", buildJsonObject { put("action", "context") }))
    }

    @Test fun pathAndIssueRestrictionsUseTheActualOperationTarget() {
        val contract = GitHubTaskIntent.compile("Do not edit `src/app.py`. Do not delete old.py. Keep issue #7 open.")
        fun patch(path: String, delete: Boolean = false) = buildJsonObject {
            put(
                "files",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("path", path)
                            put("delete", delete)
                        }
                    )
                )
            )
        }
        assertEquals("TASK_INTENT_PROHIBITED", GitHubIntentAdmission.rejection(contract, "github_stage_patch", buildJsonObject { put("edits", patch("src/app.py").getValue("files")) }))
        assertNull(GitHubIntentAdmission.rejection(contract, "github_stage_patch", buildJsonObject { put("edits", patch("src/other.py").getValue("files")) }))
        assertEquals("TASK_INTENT_PROHIBITED", GitHubIntentAdmission.rejection(contract, "github_write", patch("old.py", true)))
        fun close(number: Int) = buildJsonObject {
            put("action", "update")
            put("state", "closed")
            put("issue_number", number)
        }
        assertEquals("TASK_INTENT_PROHIBITED", GitHubIntentAdmission.rejection(contract, "github_issue", close(7)))
        assertNull(GitHubIntentAdmission.rejection(contract, "github_issue", close(8)))
    }

    @Test fun onlyNativeGuardedMergeCanDeferTheRecognizedCiCondition() {
        val contract = GitHubTaskIntent.compile("If CI passes, merge PR #8 and publish the release.")
        assertNull(
            GitHubIntentAdmission.rejection(
                contract,
                "github_pr",
                buildJsonObject {
                    put("action", "merge")
                    put("pull_number", 8)
                }
            )
        )
        assertEquals("TASK_INTENT_CONDITION_UNRESOLVED", GitHubIntentAdmission.rejection(contract, "github_release", buildJsonObject { put("action", "publish") }))
        assertEquals(
            "TASK_INTENT_CONDITION_UNRESOLVED",
            GitHubIntentAdmission.rejection(
                contract,
                "github_pr",
                buildJsonObject {
                    put("action", "enable_auto_merge")
                    put("pull_number", 8)
                }
            )
        )
        assertFalse(contract.getValue("clauses").jsonArray.isEmpty())
    }
}
