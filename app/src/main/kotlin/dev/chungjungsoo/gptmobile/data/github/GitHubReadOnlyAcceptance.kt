package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** Explicit predicates for the built-in inspection contract; none substitutes for mutation or device execution. */
internal object GitHubReadOnlyAcceptance {
    const val INSPECTION = "Inspect existing fixture evidence at its exact revision without performing mutations"
    const val SCOPE = "Report mutation capabilities OUT_OF_SCOPE and missing existing inputs BLOCKED or NOT_TESTED"
    const val PRESERVATION = "Preserve completed reads and exact continuations for a later separately authorized task"

    data class Assessment(val passed: Boolean, val reason: String, val receipts: List<JsonObject>, val blocker: GitHubCriterionBlocker? = null)

    fun assess(
        requirement: String,
        task: String,
        receipts: Map<String, JsonObject>,
        tools: List<AgentToolDefinition>,
        catalog: JsonObject,
        evaluatedCapabilities: JsonArray?
    ): Assessment? {
        if (!GitHubChecklistScope.readOnly(task) || requirement !in setOf(INSPECTION, SCOPE, PRESERVATION)) return null
        val eligible = receipts.values.filter { it["trusted"] == JsonPrimitive(true) && it["success"] == JsonPrimitive(true) && it["verification_eligible"] != JsonPrimitive(false) }
        val reads = eligible.filter { read(it) && GitHubConformanceSummary.executionObserved(it) }
        val mutations = observedMutations(receipts).isNotEmpty()
        val capabilities = evaluatedCapabilities ?: GitHubTestChecklist.rows(receipts, tools, task)
        val pages = GitHubTestChecklist.pendingPages(receipts)
        return when (requirement) {
            INSPECTION -> {
                val conformance = GitHubCapabilityConformance.snapshot(task, capabilities, receipts, GitHubSelfTestFixtures.checkpoint(receipts), catalog, JsonArray(pages))
                val complete = !mutations &&
                    conformance["completion_verified"] == JsonPrimitive(true) &&
                    GitHubTestChecklist.capabilitiesComplete(task, receipts, tools, evaluatedCapabilities = capabilities)
                Assessment(
                    complete,
                    if (complete && GitHubRepresentativeScope.operations(task) != null) {
                        "The representative operations declared before execution have qualifying revision-bound receipts and required bounded traversal. The full catalog remains a separate inventory; this does not establish complete conformance, CI execution or device health."
                    } else if (complete) {
                        "The required existing-resource reads are verified at the selected revision, their required traversal is complete, and no mutation was dispatched. This does not establish CI execution or current-device health."
                    } else {
                        "Existing-resource inspection is incomplete: every required read needs qualifying revision-bound receipts and completed required traversal. Missing identifiers remain prerequisites; no new fixture is required by this inspection criterion."
                    },
                    reads,
                    if (!complete && pages.isNotEmpty()) GitHubCriterionBlocker.CONTINUATION_REQUIRED else null
                )
            }
            SCOPE -> {
                val rows = capabilities.filterIsInstance<JsonObject>()
                val writes = rows.filter { it.text("fixture_state") != "NOT_APPLICABLE" }
                val excluded = writes.all { it["required"] == JsonPrimitive(false) && it.text("status") in setOf("NOT_REQUESTED", "OUT_OF_SCOPE") }
                val classified = rows.filter { it["required"] == JsonPrimitive(true) }.all { row ->
                    row.text("status") in setOf("PASSED", "RECOVERED") || row.text("blocker_code").isNotBlank()
                }
                Assessment(
                    reads.isNotEmpty() && catalog["complete"] == JsonPrimitive(true) && !mutations && rows.isNotEmpty() && excluded && classified,
                    "The retained matrix distinguishes excluded mutations from read observations and explicit prerequisites. This classification does not turn a blocked or failed read into a successful execution.",
                    eligible.filter { it.text("tool") == GitHubAuthorizedCatalog.TOOL } + reads
                )
            }
            else -> {
                val saved = reads.isNotEmpty() && reads.all { it.text("receipt_id").isNotBlank() }
                val resumable = pages.all { page ->
                    val arguments = page["arguments"] as? JsonObject
                    arguments != null &&
                        tools.any { it.modelVisible && it.name == page.text("tool") && GitHubSelfTestReads.valid(it, arguments) } &&
                        (page.text("tool") == GitHubAuthorizedCatalog.TOOL || GitHubAuthorizationBoundary.isReplayableRead(page.text("tool"), arguments))
                }
                Assessment(
                    saved && resumable && !mutations,
                    "Completed reads retain their receipt identities; ${pages.size} pending continuation recipes are ${if (resumable) "retained under their original schemas" else "not currently resumable"}. Preserving a recipe does not complete its traversal or authorize a write.",
                    reads,
                    if (!resumable) GitHubCriterionBlocker.CONTINUATION_REQUIRED else null
                )
            }
        }
    }

    /** A failed but physically dispatched write is still a read-only scope violation. */
    internal fun observedMutations(receipts: Map<String, JsonObject>): List<JsonObject> =
        receipts.values.filter {
            it["trusted"] == JsonPrimitive(true) &&
                it.text("tool") != GitHubAuthorizedCatalog.TOOL &&
                it.text("tool").githubOperationFamily().startsWith("github") &&
                GitHubConformanceSummary.executionObserved(it) &&
                (!read(it) || ((it["execution"] as? JsonObject)?.get("mutation_requests") as? JsonPrimitive)?.longOrNull?.let { count -> count > 0 } == true)
        }

    private fun read(receipt: JsonObject): Boolean = (receipt["arguments"] as? JsonObject)?.let {
        GitHubAuthorizationBoundary.isReplayableRead(receipt.text("tool"), it) || GitHubAuthorizationBoundary.isLocalGraphIndexing(receipt.text("tool"), it)
    } == true
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
