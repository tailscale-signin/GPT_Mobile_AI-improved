package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubSettledAnswerQuestionsTest {
    private val task = "Examine all issues, fix them all, and then start closing them. As long as there was action taken, it should be considered resolved. Base it off the latest PR branch if available. All new changes and implementations need to be on the latest branch if available."
    private val binding = "d".repeat(64)
    private val repository = "owner/repo"
    private val branch = "fix/gateway-sleep-aware-readiness-20261231"
    private val head = "15fe9876f11b2e7b55576406c7d95d96cdeb7fbc"
    private val base = "b".repeat(40)
    private val branchQuestion = "Should the fixes target PR 4432, PR 4398, or a newly published branch?"
    private val intakeQuestion = "Which observed open issue cohort should be used for closure verification?"
    private val questions = listOf(intakeQuestion, branchQuestion)

    @Test fun selectionFormsAreWholeQuestionsWithNoActionOrPermissionDecision() {
        assertEquals(GitHubSettledAnswerQuestions.Scope.TARGET, GitHubSettledAnswerQuestions.selectionScope(branchQuestion))
        assertEquals(GitHubSettledAnswerQuestions.Scope.TARGET, GitHubSettledAnswerQuestions.selectionScope("Which PR branch should I use for the fixes?"))
        assertEquals(GitHubSettledAnswerQuestions.Scope.COHORT, GitHubSettledAnswerQuestions.selectionScope(intakeQuestion))
        for (question in unresolvedQuestions()) {
            assertNull(question, GitHubSettledAnswerQuestions.selectionScope(question))
        }
    }

    @Test fun archivedTaskHasExplicitRepairAndLatestBranchScope() {
        assertEquals(GitHubIssueIntent.WorkKind.REPAIR_AND_CLOSE, GitHubIssueIntent.kind(task))
        assertTrue(GitHubIssueIntent.latestIssueBranch(task))
    }

    @Test fun diagnostic4432AndCompleteFrozenCohortDoNotBecomeQuestionsAgain() {
        val retained = receipts()
        val context = cohort(retained)
        val source = requireNotNull(GitHubReviewComparison.taskSourceBinding(task, retained, repository = repository, binding = binding))
        val target = requireNotNull(GitHubTaskTarget.project(contract(), source))
        assertEquals(JsonPrimitive(4432), target["pull_number"])
        assertEquals(JsonPrimitive(branch), target["branch"])
        assertEquals(JsonPrimitive(head), target["head_sha"])
        assertEquals(JsonPrimitive(false), target["execution_authority"])
        assertEquals(JsonPrimitive(false), GitHubSettledTargetTool.answer(target)?.get("authority_granted"))
        assertEquals(10, context.groups.size)
        assertEquals(emptyList<String>(), remaining(retained, context))
    }

    @Test fun otherQuestionsRemainAlongsideSettledTargetAndCohort() {
        val retained = receipts()
        val other = unresolvedQuestions()
        assertEquals(other, GitHubSettledAnswerQuestions.unresolved(questions + other, task, contract(), retained, cohort(retained)))
    }

    @Test fun absentOrUnboundContractCannotSuppressQuestions() {
        val retained = receipts()
        val accepted = contract()
        val invalid = listOf(
            null,
            JsonObject(accepted + ("binding" to JsonPrimitive("e".repeat(64)))),
            JsonObject(accepted + ("repository" to JsonPrimitive("other/repo"))),
            JsonObject(accepted + ("request_digest" to JsonPrimitive("0".repeat(64))))
        )
        for (candidate in invalid) {
            assertEquals(questions, GitHubSettledAnswerQuestions.unresolved(questions, task, candidate, retained, cohort(retained)))
        }
        assertEquals(questions, GitHubSettledAnswerQuestions.unresolved(questions, "Inspect another task", accepted, retained, cohort(retained)))
    }

    @Test fun incompleteAndAmbiguousPullSelectionsKeepEveryQuestion() {
        val retained = receipts()
        val context = cohort(retained)
        assertEquals(questions, remaining(retained - "pr-head", context))
        assertEquals(questions, remaining(retained - "pr-list", context))
        val ambiguous = retained.toMutableMap()
        val inventory = ambiguous.getValue("pr-list")
        val result = inventory.getValue("result").jsonObject
        val items = (result.getValue("items") as JsonArray).map { JsonObject(it.jsonObject + ("created_at" to JsonPrimitive("2026-12-31T10:00:00Z"))) }
        ambiguous["pr-list"] = JsonObject(inventory + ("result" to JsonObject(result + ("items" to JsonArray(items)))))
        assertNull(GitHubReviewComparison.taskSourceBinding(task, ambiguous, repository = repository, binding = binding))
        assertEquals(questions, remaining(ambiguous, context))
    }

    @Test fun changedHeadKeepsEveryQuestionUntilMetadataIsResolvedAgain() {
        val retained = receipts()
        val context = cohort(retained)
        retained["changed-head"] = receipt(
            "github_context",
            json("""{"action":"status","ref":"$branch","commit_sha":"$head","verify_live":true}"""),
            json("""{"branch":"$branch","commit_sha":"${"c".repeat(40)}"}""")
        )
        assertNull(GitHubReviewComparison.taskSourceBinding(task, retained, repository = repository, binding = binding))
        assertEquals(questions, remaining(retained, context))
    }

    @Test fun absentIncompleteOrChangedFrozenInventoryKeepsEveryQuestion() {
        val retained = receipts()
        val context = cohort(retained)
        assertEquals(questions, remaining(retained, null))
        assertEquals(questions, remaining(retained - "issue-list", context))
        val original = retained.getValue("issue-list")
        val result = original.getValue("result").jsonObject
        val partial = JsonObject(result + ("has_more" to JsonPrimitive(true)) + ("traversal_state" to JsonPrimitive("MORE")))
        assertEquals(questions, remaining(retained + ("issue-list" to JsonObject(original + ("result" to partial))), context))
        val changed = GitHubIssueRemediation.Context(JsonObject(context.cohort + ("groups" to JsonArray(context.groups.drop(1)))))
        assertEquals(questions, remaining(retained, changed))
        val untrusted = JsonObject(original + ("trusted" to JsonPrimitive(false)))
        assertEquals(questions, remaining(retained + ("issue-list" to untrusted), context))
    }

    @Test fun laterInventoryCannotExpandOrEraseTheFrozenSelection() {
        val retained = receipts()
        val context = cohort(retained)
        retained["later-issue-list"] = issueInventory(listOf(4464, 4465))
        assertEquals(emptyList<String>(), remaining(retained, context))
        assertEquals(10, context.groups.size)
    }

    @Test fun uncertainWriteAndPendingApprovalKeepEveryQuestion() {
        val retained = receipts()
        val context = cohort(retained)
        val unknown = JsonObject(
            receipt("github_commit", json("""{"message":"Repair"}"""), JsonObject(emptyMap())) +
                ("success" to JsonPrimitive(false)) + ("error_code" to JsonPrimitive("REMOTE_OUTCOME_UNKNOWN"))
        )
        assertEquals(GitHubExecutionLedger.ReceiptState.UNKNOWN_OUTCOME, GitHubExecutionLedger.receiptState(unknown))
        assertEquals(questions, remaining(retained + ("unknown-write" to unknown), context))
        val pending = receipt(
            "github_write",
            json("""{"path":"app/Repair.kt"}"""),
            json("""{"status":"AWAITING_APPROVAL","committed":false,"engineering_task_id":"repair-4432"}""")
        )
        assertEquals(GitHubExecutionLedger.ReceiptState.WAITING_FOR_APPROVAL, GitHubExecutionLedger.receiptState(pending))
        assertEquals(questions, remaining(retained + ("pending-write" to pending), context))
        val dispatched = JsonObject(
            receipt("github_commit", json("""{"message":"Repair"}"""), JsonObject(emptyMap())).filterKeys { it != "success" } +
                ("execution" to json("""{"phase":"DISPATCHED"}"""))
        )
        assertEquals(GitHubExecutionLedger.ReceiptState.DISPATCHED, GitHubExecutionLedger.receiptState(dispatched))
        assertEquals(questions, remaining(retained + ("dispatched-write" to dispatched), context))
    }

    @Test fun finalRendererOmitsOnlySettledQuestionsWithoutCompletingTheTask() {
        val retained = receipts()
        val permission = "May I publish the proposed changes?"
        val answer = buildJsonObject {
            put("claims", JsonArray(listOf(json("""{"kind":"fact","receipt_id":"pr-head","pointer":"/pull_request/head/ref","value":"$branch"}"""))))
            put("questions", JsonArray((questions + permission).map(::JsonPrimitive)))
        }
        assertNull(GitHubReviewComparison.plan(task, emptyList(), retained))
        val rendered = GitHubEvidencePolicy.render(answer, retained, 2000, 0, task, acceptedContract = contract(), issueWork = cohort(retained))
        assertFalse(rendered.first, rendered.first.contains(branchQuestion))
        assertFalse(rendered.first, rendered.first.contains(intakeQuestion))
        assertTrue(rendered.first, rendered.first.contains(permission))
        assertEquals(JsonPrimitive(false), rendered.second["completion_verified"])
        assertEquals(JsonPrimitive(true), rendered.second["partial"])
    }

    private fun unresolvedQuestions() = listOf(
        "May I publish the proposed changes?",
        "Which PR should I merge?",
        "Which issues should I close?",
        "Which issue cohort should be closed?",
        "Which additional repositories are in scope?",
        "Should the fixes target PR 4432 or PR 4398 and deploy to production?",
        "Should the fixes target PR 4432 or PR 4398? May I publish them?",
        "Which observed open issue cohort should be used for closure verification, and may I close it?",
        "Can I access the selected branch?",
        " ".repeat(512) + branchQuestion
    )

    private fun remaining(retained: Map<String, JsonObject>, context: GitHubIssueRemediation.Context?) =
        GitHubSettledAnswerQuestions.unresolved(questions, task, contract(), retained, context)

    private fun cohort(retained: Map<String, JsonObject>): GitHubIssueRemediation.Context {
        val frozen = GitHubIssueRemediation.freeze(task, binding, repository, retained)
        assertNotNull("Fixture must prove the complete original issue inventory", frozen)
        return GitHubIssueRemediation.Context(requireNotNull(frozen))
    }

    private fun contract() = buildJsonObject {
        put("schema", "github.task-contract.v1")
        put("binding", binding)
        put("repository", repository)
        put("requested_actions", task)
        put("request_digest", GitHubEvidenceBook.digest(task))
        put("accepted_branch", "main")
        put("accepted_head_sha", "a".repeat(40))
    }

    private fun receipts() = linkedMapOf(
        "pr-list" to receipt(
            "github_pr",
            json("""{"action":"list","state":"open","page":1,"per_page":100,"verify_live":true}"""),
            json("""{"items":[{"number":4432,"state":"open","created_at":"2026-12-31T10:00:00Z"},{"number":4398,"state":"open","created_at":"2026-12-30T10:00:00Z"}],"total_count":2,"has_more":false,"complete":true}""")
        ),
        "pr-head" to receipt(
            "github_pr",
            json("""{"action":"context","pull_number":4432,"include_files":false,"include_checks":false,"verify_live":true}"""),
            json("""{"pull_request":{"number":4432,"head":{"ref":"$branch","sha":"$head","repo":{"full_name":"$repository"}},"base":{"ref":"main","sha":"$base","repo":{"full_name":"$repository"}}}}""")
        ),
        "issue-list" to issueInventory((4454..4463).toList())
    )

    private fun issueInventory(numbers: List<Int>) = receipt(
        "github_issue",
        json("""{"action":"list","state":"open","page":1,"verify_live":true}"""),
        buildJsonObject {
            put("resource_type", "issue")
            put(
                "items",
                JsonArray(
                    numbers.map { number ->
                        buildJsonObject {
                            put("number", number)
                            put("title", "Issue $number")
                            put("state", "open")
                            put("updated_at", "2026-12-31T10:00:00Z")
                        }
                    }
                )
            )
            put("returned", numbers.size)
            put("page", 1)
            put("total_count", numbers.size)
            put("has_more", false)
            put("traversal_state", "COMPLETE")
        }
    )

    private fun receipt(tool: String, arguments: JsonObject, result: JsonObject) = buildJsonObject {
        put("binding", binding)
        put("repository", repository)
        put("trusted", true)
        put("success", true)
        put("verification_eligible", true)
        put("dispatched", true)
        put("evidence_origin", "LIVE")
        put("observed_at_ms", 1000)
        put("tool", tool)
        put("arguments", arguments)
        put("result", result)
    }

    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
}
