package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Exact fixture consent uses the existing durable input queue; live tool and native patch checks still apply. */
internal object GitHubFixtureApproval {
    private fun options(plan: JsonObject) = listOf(
        GitHubDecisionOption(
            "Approve this fixture plan",
            if (plan["native_patch_approval"] == JsonPrimitive(GitHubFixturePatchConsent.POLICY)) {
                "Approve the displayed branch, two exact synthetic patches and selected owned resources through verified cleanup. Closed PR/issue and workflow audit records remain. Other patches require separate review."
            } else {
                "Create and clean up the displayed branch and selected owned resources. Closed PR/issue audit records remain; file patches keep their native approval cards."
            }
        ),
        GitHubDecisionOption("Keep this run read-only", "Retain completed reads and leave fixture-dependent checks unexecuted.")
    )

    fun canonical(plan: JsonObject): JsonObject = JsonObject(plan.filterKeys { it !in setOf("plan_id", "approval_state", "plan_only", "selection_is_approval") })

    fun valid(plan: JsonObject): Boolean = plan["schema"] == JsonPrimitive("github.fixture-approval-plan.v1") &&
        plan["plan_id"] == JsonPrimitive("fixture_plan_" + GitHubEvidenceBook.digest(canonical(plan).toString()).take(24)) &&
        plan["disposable"] == JsonPrimitive(true) &&
        plan["default_branch_write_planned"] == JsonPrimitive(false) &&
        plan["protected_resource_approval_included"] == JsonPrimitive(false) &&
        plan.text("binding").isNotBlank() &&
        plan.text("repository").isNotBlank() &&
        plan.text("source_revision").matches(Regex("[a-fA-F0-9]{40}")) &&
        plan.text("target_branch").matches(Regex("codex-self-test/[a-f0-9]{20}")) &&
        plan.toString().length <= 32_768

    suspend fun resolve(
        decisions: GitHubChatDecisions,
        plan: JsonObject,
        context: GitHubConversationContext,
        chatId: Int,
        sourceMessageId: Int,
        runId: String,
        conversationIdentity: String,
        request: Boolean,
        offered: suspend (GitHubChatDecision) -> Unit = {}
    ): JsonObject? {
        require(valid(plan)) { "The exact fixture approval plan is incomplete or changed." }
        require(plan.text("repository").equals("${context.owner}/${context.repo}", true)) { "The fixture approval belongs to another repository." }
        decisions.load()
        if (plan["native_patch_approval"] == JsonPrimitive(GitHubFixturePatchConsent.POLICY)) {
            val legacy = JsonObject(canonical(plan) - "native_patch_approval")
            val legacyId = "fixture_plan_" + GitHubEvidenceBook.digest(legacy.toString()).take(24)
            val legacyDecision = decisionId(legacyId, context, chatId, sourceMessageId, conversationIdentity)
            if (decisions.decisions.value.any { it.id == legacyDecision && it.fixturePlan == legacy }) {
                // A migration cannot enlarge a choice already shown to the user.
                return resolve(decisions, JsonObject(legacy + ("plan_id" to JsonPrimitive(legacyId))), context, chatId, sourceMessageId, runId, conversationIdentity, request, offered)
            }
        }
        val id = decisionId(plan.text("plan_id"), context, chatId, sourceMessageId, conversationIdentity)
        val options = options(plan)
        val existing = decisions.decisions.value.firstOrNull { it.id == id }
        if (existing == null && !request) return null
        val proposal = GitHubChatDecision(
            id = id,
            chatId = chatId,
            sourceMessageId = sourceMessageId,
            profileUid = context.mainProfileUid,
            workspace = GitHubChatDecisions.workspaceKey(context),
            question = "Approve this disposable GitHub fixture?",
            context = if (plan["native_patch_approval"] == JsonPrimitive(GitHubFixturePatchConsent.POLICY)) {
                "Review the complete plan below. This choice approves only this saved task, branch and the two displayed synthetic revisions. Native execution rechecks their exact frozen bytes, owned commit chain and current permissions. Other patches retain their review cards."
            } else {
                "Review the complete plan below. This choice applies only to this saved task and branch. Each file patch keeps its exact native review, and current repository permissions are checked before execution."
            },
            options = options,
            persistent = true,
            conversationIdentity = conversationIdentity,
            runId = runId,
            expectedHeadSha = plan.text("source_revision"),
            fixturePlan = canonical(plan)
        )
        val answer = decisions.request(proposal, useSuggestion = false, waitForAnswer = false, offered = offered)
        val state = when {
            answer.cancelled || answer.selectedOption == 1 -> "DECLINED"
            !answer.automatic && answer.selectedOption == 0 && answer.answer == options[0].label -> "APPROVED"
            answer.answer != null -> "DECLINED"
            else -> "PENDING"
        }
        if (state != "PENDING" && !answer.delivered) decisions.delivered(id)
        return buildJsonObject {
            put("schema", "github.fixture-consent.v1")
            put("state", state)
            put("choice_prompt_id", id)
            put("plan_id", plan.getValue("plan_id"))
            put("plan", canonical(plan))
            put("automatic", false)
            put("operation_permissions_granted", false)
            put("native_patch_approval_required", plan["native_patch_approval"] != JsonPrimitive(GitHubFixturePatchConsent.POLICY))
        }
    }

    internal fun decisionId(planId: String, context: GitHubConversationContext, chatId: Int, sourceMessageId: Int, conversationIdentity: String): String =
        "fixture-approval-" + GitHubEvidenceBook.digest("$planId|$chatId|$sourceMessageId|${GitHubChatDecisions.workspaceKey(context)}|$conversationIdentity").take(32)

    /** Accepting old consent can only remove the new patch grant; no other plan byte may change. */
    fun retainedPlanMatches(plan: JsonObject, consent: JsonObject): Boolean {
        val retained = consent["plan"] as? JsonObject ?: return false
        val id = "fixture_plan_" + GitHubEvidenceBook.digest(retained.toString()).take(24)
        val current = canonical(plan)
        return consent["schema"] == JsonPrimitive("github.fixture-consent.v1") &&
            consent["plan_id"] == JsonPrimitive(id) &&
            valid(JsonObject(retained + ("plan_id" to JsonPrimitive(id)))) &&
            (current == retained || current["native_patch_approval"] == JsonPrimitive(GitHubFixturePatchConsent.POLICY) && JsonObject(current - "native_patch_approval") == retained)
    }

    fun preserveLegacyPlan(plan: JsonObject, consent: JsonObject?): JsonObject =
        if (consent != null && retainedPlanMatches(plan, consent)) requireNotNull(consent["plan"] as? JsonObject) else plan

    fun approved(plan: JsonObject, approval: JsonObject?): Boolean {
        val consent = approval?.get("exact_fixture_consent") as? JsonObject ?: return false
        return valid(plan) &&
            consent["schema"] == JsonPrimitive("github.fixture-consent.v1") &&
            consent["state"] == JsonPrimitive("APPROVED") &&
            consent["automatic"] == JsonPrimitive(false) &&
            consent["plan_id"] == plan["plan_id"] &&
            consent["plan"] == canonical(plan)
    }

    fun render(plan: JsonObject): String = buildString {
        append("Repository: ${plan.text("repository")}\n")
        append("Source branch: ${plan.text("source_branch")}\nSource commit: ${plan.text("source_revision")}\n")
        append("Disposable branch: ${plan.text("target_branch")}\n")
        append("Files: ${(plan["changed_files"] as? JsonArray).orEmpty().joinToString { (it as? JsonPrimitive)?.contentOrNull.orEmpty() }.ifBlank { "None" }}\n")
        append("Default or protected branch changes: excluded\n\nPlanned operations:\n")
        if (plan["native_patch_approval"] == JsonPrimitive(GitHubFixturePatchConsent.POLICY)) {
            append("This approval includes the two exact synthetic file revisions below. Native ownership, patch and permission checks still apply; no general patch approval is granted.\n\n")
        }
        (plan["operations"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().forEachIndexed { index, operation ->
            append("${index + 1}. ${operation.text("phase").lowercase().replace('_', ' ')}\n")
            operation.filterKeys { it != "phase" }.forEach { (key, value) -> append("$key: ${if (value is JsonPrimitive) value.content else value}\n") }
        }
        append("\nCleanup: ${plan.text("expected_cleanup")}\n")
        append("\nExpected side effects:\n")
        (plan["expected_side_effects"] as? JsonArray).orEmpty().forEach { append("• ${(it as? JsonPrimitive)?.contentOrNull.orEmpty()}\n") }
        append("\n${plan.text("unknown_outcome_policy")}")
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
