package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.tool.EngineeringFilePatch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** A native grant for the two displayed fixture revisions, never a branch/path based general approval. */
internal object GitHubFixturePatchConsent {
    const val POLICY = "EXACT_SYNTHETIC_CONTENT_V1"
    const val SOURCE = "EXACT_APPROVED_FIXTURE_PLAN"
    const val AUTOMATIC_SOURCE = "EXISTING_AUTOMATIC_FIXTURE_POLICY"
    const val PENDING_MESSAGE = "The approved fixture is being published. The saved task resumes after native verification."
    val sources = setOf(SOURCE, AUTOMATIC_SOURCE)

    data class Authority(
        val workspace: GitHubConversationContext,
        val chatId: Int,
        val sourceMessageId: Int,
        val conversationIdentity: String,
        val accountScope: String,
        val permissionRevision: String,
        val sourceRequestDigest: String
    ) {
        val executionScope: String get() = listOf(accountScope, workspace.connectionUid, chatId.toString(), "$chatId:$sourceMessageId").joinToString(":")
    }

    data class Patch(
        val taskId: String,
        val branch: String,
        val expectedHeadSha: String,
        val patchDigest: String,
        val defaultBranch: String,
        val message: String,
        val files: List<EngineeringFilePatch>
    )

    suspend fun capture(store: GitHubRepositoryStateStore, decisions: GitHubChatDecisions, authority: Authority, patch: Patch): JsonObject? {
        val revised = phase(authority, patch) ?: return null
        decisions.load()
        val approved = decisions.decisions.value.mapNotNull { decision ->
            val plan = decision.fixturePlan ?: return@mapNotNull null
            if (decision.chatId != authority.chatId ||
                decision.sourceMessageId != authority.sourceMessageId ||
                decision.profileUid != authority.workspace.mainProfileUid ||
                decision.workspace != GitHubChatDecisions.workspaceKey(authority.workspace) ||
                decision.conversationIdentity != authority.conversationIdentity ||
                !decision.persistent ||
                decision.cancelled ||
                decision.automatic ||
                decision.selectedOption != 0 ||
                decision.answer != "Approve this fixture plan" ||
                decision.answeredAtMillis == null ||
                !matchesPlan(plan, authority.workspace, patch.branch)
            ) {
                return@mapNotNull null
            }
            val planId = "fixture_plan_" + GitHubEvidenceBook.digest(plan.toString()).take(24)
            if (decision.id != GitHubFixtureApproval.decisionId(planId, authority.workspace, authority.chatId, authority.sourceMessageId, authority.conversationIdentity) ||
                decision.expectedHeadSha != plan.text("source_revision")
            ) {
                return@mapNotNull null
            }
            decision to planId
        }.singleOrNull() ?: return null
        val plan = requireNotNull(approved.first.fixturePlan)
        val owned = owned(store, authority, patch) ?: return null
        if (!matchesIntent(owned, authority.executionScope, plan, patch, revised)) return null
        return JsonObject(
            grant(authority, patch, revised, SOURCE, plan.text("source_revision")) + buildJsonObject {
                put("decision_id", approved.first.id)
                put("plan_id", approved.second)
                put("plan_sha256", GitHubEvidenceBook.digest(plan.toString()))
            }
        )
    }

    /** Called only under live AUTO_APPROVE; the grant still freezes the exact owned synthetic intent. */
    suspend fun captureAutomatic(store: GitHubRepositoryStateStore, decisions: GitHubChatDecisions, authority: Authority, patch: Patch, task: String): JsonObject? {
        if (GitHubIntegrationTestMode.selected(task) != GitHubIntegrationTestMode.FIXTURE || !GitHubTestChecklist.integration(task)) return null
        val revised = phase(authority, patch) ?: return null
        decisions.load()
        // A real prompt, including a declined or legacy choice, cannot be replaced by a preference.
        if (decisions.decisions.value.any { it.chatId == authority.chatId && it.sourceMessageId == authority.sourceMessageId && it.fixturePlan?.text("target_branch") == patch.branch }) return null
        val owned = owned(store, authority, patch) ?: return null
        val origin = owned.text("origin_head_sha").takeIf { it.matches(Regex("[a-f0-9]{40}")) } ?: return null
        val scope = buildJsonObject {
            put("source_branch", authority.workspace.ref)
            put("source_revision", origin)
            put("fixture_resources", owned["fixture_resources"] ?: JsonArray(emptyList()))
        }
        return grant(authority, patch, revised, AUTOMATIC_SOURCE, origin).takeIf { matchesIntent(owned, authority.executionScope, scope, patch, revised) }
    }

    private suspend fun owned(store: GitHubRepositoryStateStore, authority: Authority, patch: Patch): JsonObject? {
        val root = "/repos/${GitHubWorkspaceClient.segment(authority.workspace.owner)}/${GitHubWorkspaceClient.segment(authority.workspace.repo)}"
        return GitHubOwnedFixtures(store, authority.executionScope).approvalIntent(root, patch.branch)
    }

    private fun phase(authority: Authority, patch: Patch): Boolean? {
        if (authority.chatId <= 0 ||
            authority.sourceMessageId <= 0 ||
            authority.conversationIdentity.isBlank() ||
            !authority.accountScope.matches(Regex("[a-f0-9]{64}")) ||
            !authority.permissionRevision.matches(Regex("[a-f0-9]{64}")) ||
            !authority.sourceRequestDigest.matches(Regex("[a-f0-9]{64}")) ||
            patch.taskId.isBlank() ||
            !patch.patchDigest.matches(Regex("[a-f0-9]{64}")) ||
            !patch.expectedHeadSha.matches(Regex("[a-f0-9]{40}")) ||
            !patch.branch.matches(Regex("codex-self-test/[a-f0-9]{20}")) ||
            patch.defaultBranch.isBlank() ||
            patch.branch == patch.defaultBranch
        ) {
            return null
        }
        val file = patch.files.singleOrNull()?.takeUnless { it.delete } ?: return null
        val revised = when {
            file.before.isEmpty() && file.after == GitHubOwnedFixtures.content(patch.branch, false) -> false
            file.before == GitHubOwnedFixtures.content(patch.branch, false) && file.after == GitHubOwnedFixtures.content(patch.branch, true) -> true
            else -> return null
        }
        if (file.path != GitHubOwnedFixtures.path(patch.branch) || patch.message != GitHubOwnedFixtures.message(patch.branch, revised)) return null
        return revised
    }

    private fun grant(authority: Authority, patch: Patch, revised: Boolean, source: String, originHeadSha: String): JsonObject = buildJsonObject {
        put("schema", "github.fixture-patch-consent.v1")
        put("approval_source", source)
        put("account_scope_sha256", GitHubRepositoryStateStore.digest(authority.accountScope))
        put("permission_revision", authority.permissionRevision)
        put("source_request_sha256", authority.sourceRequestDigest)
        put("workspace_head_sha", authority.workspace.commitSha)
        put("origin_head_sha", originHeadSha)
        put("owner_scope_sha256", GitHubRepositoryStateStore.digest(authority.executionScope))
        put("engineering_task_id", patch.taskId)
        put("branch", patch.branch)
        put("expected_head_sha", patch.expectedHeadSha)
        put("patch_digest", patch.patchDigest)
        put("phase", if (revised) "REVISE_SYNTHETIC_FILE" else "CREATE_SYNTHETIC_FILE")
    }

    suspend fun current(grant: JsonObject?, store: GitHubRepositoryStateStore, decisions: GitHubChatDecisions, authority: Authority, patch: Patch, task: String, automaticPolicyAllowed: Boolean): Boolean {
        if (grant == null) return false
        // Capture happens before the staging result is returned. Dispatch additionally requires
        // that the owned ledger acknowledged this exact native card, not a concurrent proposal.
        val pending = owned(store, authority, patch)?.get("pending_approval") as? JsonObject ?: return false
        val binding = GitHubApprovalBinding.dedupeKey(authority.chatId, "${authority.workspace.owner}/${authority.workspace.repo}", patch.branch, patch.expectedHeadSha, patch.patchDigest, patch.taskId)
        if (pending.text("engineering_task_id") != patch.taskId ||
            pending.text("patch_digest") != patch.patchDigest ||
            pending.text("branch") != patch.branch ||
            pending.text("expected_head_sha") != patch.expectedHeadSha ||
            pending.text("approval_binding_sha256") != binding ||
            pending.text("status") != "AWAITING_APPROVAL" ||
            pending["committed"] != JsonPrimitive(false)
        ) {
            return false
        }
        return when (grant.text("approval_source")) {
            SOURCE -> capture(store, decisions, authority, patch) == grant
            AUTOMATIC_SOURCE -> automaticPolicyAllowed && captureAutomatic(store, decisions, authority, patch, task) == grant
            else -> false
        }
    }

    private fun matchesPlan(plan: JsonObject, workspace: GitHubConversationContext, branch: String): Boolean {
        val signed = JsonObject(plan + ("plan_id" to JsonPrimitive("fixture_plan_" + GitHubEvidenceBook.digest(plan.toString()).take(24))))
        if (!GitHubFixtureApproval.valid(signed) ||
            GitHubFixtureApproval.canonical(signed) != plan ||
            plan["native_patch_approval"] != JsonPrimitive(POLICY) ||
            !plan.text("repository").equals("${workspace.owner}/${workspace.repo}", true) ||
            plan.text("source_branch") != workspace.ref ||
            plan.text("target_branch") != branch ||
            plan["changed_files"] != JsonArray(listOf(JsonPrimitive(GitHubOwnedFixtures.path(branch))))
        ) {
            return false
        }
        val operations = (plan["operations"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val creation = operations.singleOrNull { it.text("phase") == "CREATE_DISPOSABLE_BRANCH" }?.get("arguments") as? JsonObject ?: return false
        val write = operations.singleOrNull { it.text("phase") == "CREATE_SYNTHETIC_FILE" } ?: return false
        val stage = operations.singleOrNull { it.text("phase") == "STAGE_SYNTHETIC_REVISION" } ?: return false
        val publish = operations.singleOrNull { it.text("phase") == "PUBLISH_EXACT_STAGED_REVISION" } ?: return false
        return creation.text("action") == "branch" &&
            creation.text("fixture_plan") == GitHubOwnedFixtures.PLAN &&
            creation.text("branch") == branch &&
            creation.text("from_branch") == workspace.ref &&
            creation.text("expected_head_sha") == plan.text("source_revision") &&
            creation["select_created_branch"] == JsonPrimitive(false) &&
            write.text("tool") == "github_write" &&
            write.text("action") == "commit" &&
            write.text("branch") == branch &&
            write.text("path") == GitHubOwnedFixtures.path(branch) &&
            write.text("content") == GitHubOwnedFixtures.content(branch, false) &&
            write.text("expected_head_sha") == plan.text("source_revision") &&
            stage.text("tool") == "github_stage_patch" &&
            stage.text("branch") == branch &&
            stage.text("path") == GitHubOwnedFixtures.path(branch) &&
            stage.text("old_text") == "phase: created" &&
            stage.text("new_text") == "phase: staged" &&
            publish.text("tool") == "github_commit" &&
            publish.text("action") == "commit_staged_patch" &&
            publish.text("branch") == branch
    }

    private fun matchesIntent(owned: JsonObject, scope: String, plan: JsonObject, patch: Patch, revised: Boolean): Boolean {
        val commits = owned["commits"] as? JsonArray ?: return false
        val pending = owned["pending_commit"] as? JsonObject ?: return false
        val file = (pending["files"] as? JsonArray)?.singleOrNull() as? JsonObject ?: return false
        if (owned["ownership_verified"] != JsonPrimitive(true) ||
            owned["cleanup_started"] == JsonPrimitive(true) ||
            owned.text("status") != "RUNNING" ||
            owned.text("owner_scope_sha256") != GitHubRepositoryStateStore.digest(scope) ||
            owned.text("branch") != patch.branch ||
            owned.text("source_branch") != plan.text("source_branch") ||
            owned.text("origin_head_sha") != plan.text("source_revision") ||
            (owned["fixture_resources"] ?: JsonArray(emptyList())) != (plan["fixture_resources"] ?: JsonArray(emptyList())) ||
            owned.text("head_sha") != patch.expectedHeadSha ||
            commits.size != (if (revised) 1 else 0) ||
            pending.text("branch") != patch.branch ||
            pending.text("expected_head_sha") != patch.expectedHeadSha ||
            pending.text("message") != patch.message ||
            file.text("path") != GitHubOwnedFixtures.path(patch.branch) ||
            file.text("content") != GitHubOwnedFixtures.content(patch.branch, revised) ||
            file["delete"] == JsonPrimitive(true)
        ) {
            return false
        }
        if (!revised) return patch.expectedHeadSha == plan.text("source_revision") && file["expected_blob_sha"] == null
        val first = commits.singleOrNull() as? JsonObject ?: return false
        val original = (first["files"] as? JsonArray)?.singleOrNull() as? JsonObject ?: return false
        return first.text("sha") == patch.expectedHeadSha &&
            first.text("expected_head_sha") == plan.text("source_revision") &&
            first.text("branch") == patch.branch &&
            first.text("message") == GitHubOwnedFixtures.message(patch.branch, false) &&
            first.text("tree_sha").matches(Regex("[a-f0-9]{40}")) &&
            original.text("path") == GitHubOwnedFixtures.path(patch.branch) &&
            original.text("content") == GitHubOwnedFixtures.content(patch.branch, false) &&
            original["delete"] != JsonPrimitive(true) &&
            original["expected_blob_sha"] == null &&
            file.text("expected_blob_sha") == GitHubCommitReconciliation.blobSha(GitHubOwnedFixtures.content(patch.branch, false))
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
