package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubIntentAdmissionTest {
    @Test fun laterProhibitionCoversEachJoinedOperationUntilContrast() {
        val contract = GitHubTaskIntent.compile("Review it, but do not merge PR #7 or push.")
        assertEquals("TASK_INTENT_PROHIBITED", GitHubIntentAdmission.rejection(contract, "github", buildJsonObject { put("action", "create_branch") }))
        val noMerge = GitHubTaskIntent.compile("Fix the issue without merging or deploying.")
        assertEquals("TASK_INTENT_PROHIBITED", GitHubTaskIntent.rejection(noMerge, "MERGE"))
        assertEquals("TASK_INTENT_PROHIBITED", GitHubTaskIntent.rejection(noMerge, "DEPLOY"))
    }

    @Test fun legacyUpdateFileUsesItsNormalizedSingularPathAndActualPublicationEffects() {
        val contract = GitHubTaskIntent.compile("Do not edit locked.py.")
        fun update(path: String) = buildJsonObject {
            put("action", "update_file")
            put("path", path)
        }
        assertEquals("TASK_INTENT_PROHIBITED", GitHubIntentAdmission.rejection(contract, "github", update(" /locked.py ")))
        assertNull(GitHubIntentAdmission.rejection(contract, "github", update("other.py")))
        assertEquals("TASK_INTENT_PROHIBITED", GitHubIntentAdmission.rejection(GitHubTaskIntent.compile("Do not push."), "github", update("other.py")))
        assertEquals("TASK_INTENT_PROHIBITED", GitHubIntentAdmission.rejection(GitHubTaskIntent.compile("Do not modify code or push."), "github_commit", buildJsonObject { put("action", "branch") }))
    }

    @Test fun stageIdDefersOnlyNativePathChecksAndTheResolvedFilesGatePrecedesPublication() = runBlocking {
        val contract = GitHubTaskIntent.compile("Repair the feature. Do not edit locked.py. Do not delete old.py.")
        fun files(path: String, delete: Boolean = false) = buildJsonObject {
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
        val stage = buildJsonObject {
            put("action", "commit")
            put("stage_id", "retained")
            put("files", files("unrelated.py").getValue("files"))
        }
        assertEquals("TASK_INTENT_PROHIBITED", GitHubIntentAdmission.rejection(contract, "github_commit", stage))
        assertNull(GitHubIntentAdmission.rejection(contract, "github_commit", stage, deferRetainedTargets = true))
        assertEquals("TASK_INTENT_PROHIBITED", GitHubIntentAdmission.rejection(GitHubTaskIntent.compile("Never push."), "github_commit", stage, deferRetainedTargets = true))
        var publications = 0
        withContext(GitHubTaskIntentScope(contract)) {
            GitHubTaskIntentScope.requireCommit(files("unrelated.py"))
            publications++
            for (actual in listOf(files("locked.py"), files("old.py", true))) {
                val failure = runCatching {
                    GitHubTaskIntentScope.requireCommit(actual)
                    publications++
                }.exceptionOrNull()
                assertTrue(failure is GitHubReadValidation)
                assertEquals("TASK_INTENT_PROHIBITED", (failure as GitHubReadValidation).code)
                assertEquals(JsonPrimitive(false), failure.details["dispatched"])
            }
        }
        assertEquals(1, publications)
    }

    @Test fun nestedTaskScopeCannotRelaxTheParentAcceptedRestriction() = runBlocking {
        val parent = GitHubTaskIntentScope(GitHubTaskIntent.compile("Never push."))
        val child = GitHubTaskIntentScope(GitHubTaskIntent.compile("Push the change."), parent)
        withContext(child) {
            val failure = runCatching { GitHubTaskIntentScope.requireCommit(buildJsonObject {}) }.exceptionOrNull()
            assertTrue(failure is GitHubReadValidation)
            assertEquals("TASK_INTENT_PROHIBITED", (failure as GitHubReadValidation).code)
        }
    }

    @Test fun immediateStageCommitAndDelegatedRepairUseActualEffectsWithoutCallerPathClaims() {
        val noPush = GitHubTaskIntent.compile("Do not push.")
        assertEquals(
            "TASK_INTENT_PROHIBITED",
            GitHubIntentAdmission.rejection(
                noPush,
                "github_stage_patch",
                buildJsonObject {
                    put("commit_immediately", true)
                    put("target_file", "file.py")
                }
            )
        )
        for (action in listOf("agent_merge_enable", "agent_merge_update", "copilot_create_task")) {
            val args = buildJsonObject {
                put("action", action)
                put("files", JsonArray(listOf(buildJsonObject { put("path", "unrelated.py") })))
            }
            assertEquals(action, "TASK_INTENT_PROHIBITED", GitHubIntentAdmission.rejection(noPush, "github_pr", args))
            assertEquals(action, "TASK_INTENT_PROHIBITED", GitHubIntentAdmission.rejection(GitHubTaskIntent.compile("Do not edit locked.py."), "github_pr", args))
            assertEquals(action, "TASK_INTENT_PROHIBITED", GitHubIntentAdmission.rejection(GitHubTaskIntent.compile("Do not delete locked.py."), "github_pr", args))
            assertNull(action, GitHubIntentAdmission.rejection(GitHubTaskIntent.compile("Do not merge."), "github_pr", args))
        }
        val noPr = GitHubTaskIntent.compile("Do not create a PR.")
        assertEquals(
            "TASK_INTENT_PROHIBITED",
            GitHubIntentAdmission.rejection(
                noPr,
                "github_pr",
                buildJsonObject {
                    put("action", "copilot_create_task")
                    put("create_pull_request", true)
                }
            )
        )
        assertNull(
            GitHubIntentAdmission.rejection(
                noPr,
                "github_pr",
                buildJsonObject {
                    put("action", "copilot_create_task")
                    put("create_pull_request", false)
                }
            )
        )
    }

    @Test fun arbitraryWorkflowEffectsRemainUnknownUnderExplicitTaskRestrictions() {
        for (task in listOf("Never publish.", "Do not deploy.", "Do not edit locked.py.", "Merge after all CI passes.")) {
            val contract = GitHubTaskIntent.compile(task)
            for (action in listOf("dispatch", "rerun", "rerun_all")) assertEquals("TASK_INTENT_EFFECTS_UNVERIFIED", GitHubIntentAdmission.rejection(contract, "github_ci", buildJsonObject { put("action", action) }))
            assertNull(GitHubIntentAdmission.rejection(contract, "github_ci", buildJsonObject { put("action", "status") }))
        }
        assertNull(GitHubIntentAdmission.rejection(GitHubTaskIntent.compile("Run the validation."), "github_ci", buildJsonObject { put("action", "dispatch") }))
    }

    @Test fun metadataRemovalsAndMilestoneClosureKeepTheirResourceScope() {
        val mixed = GitHubTaskIntent.compile("Do not remove labels or issue dependencies.")
        for (action in listOf("remove_label", "remove_dependency")) assertEquals("TASK_INTENT_PROHIBITED", GitHubIntentAdmission.rejection(mixed, "github_issue", buildJsonObject { put("action", action) }))
        val milestone = GitHubTaskIntent.compile("Do not close milestone #7.")
        assertEquals(
            "TASK_INTENT_PROHIBITED",
            GitHubIntentAdmission.rejection(
                milestone,
                "github_issue",
                buildJsonObject {
                    put("action", "update_milestone")
                    put("state", "closed")
                    put("milestone_number", 7)
                }
            )
        )
        assertNull(
            GitHubIntentAdmission.rejection(
                milestone,
                "github_issue",
                buildJsonObject {
                    put("action", "update")
                    put("state", "closed")
                    put("issue_number", 7)
                }
            )
        )
        for ((request, action) in listOf("Do not remove issue dependencies." to "remove_dependency", "Do not remove labels." to "remove_label", "Do not remove assignees." to "remove_assignees", "Do not remove reactions." to "remove_reaction")) {
            assertEquals("TASK_INTENT_PROHIBITED", GitHubIntentAdmission.rejection(GitHubTaskIntent.compile(request), "github_issue", buildJsonObject { put("action", action) }))
        }
        assertNull(GitHubIntentAdmission.rejection(GitHubTaskIntent.compile("Do not delete locked.py."), "github_issue", buildJsonObject { put("action", "remove_label") }))
    }
}
