package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Historical advice for an exact PR comparison. Only a directly linked, live read can corroborate a recovery. */
internal object GitHubReviewRecoveryMemory {
    private val revision = Regex("[a-f0-9]{40}")
    private val digest = Regex("[a-f0-9]{64}")
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull.orEmpty()
    private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull

    fun observation(receipt: JsonObject): JsonObject? {
        val tool = receipt.text("tool")
        if (receipt.text("schema") != "github.evidence.v1" ||
            receipt.text("repository_role") != "WRITE_DESTINATION" ||
            tool.githubOperationFamily() != "github_pr" ||
            receipt["remote_mutation"] != JsonPrimitive(false) ||
            receipt["dispatched"] != JsonPrimitive(true) ||
            receipt["shared_result"] != JsonPrimitive(false) ||
            receipt["trusted"] != JsonPrimitive(true) ||
            receipt["verification_eligible"] != JsonPrimitive(true) ||
            receipt.text("evidence_origin") != "LIVE"
        ) {
            return null
        }
        val args = receipt["arguments"] as? JsonObject ?: return null
        if (args.text("action") != "context" || args["review_inventory"] != JsonPrimitive(true)) return null
        val repository = receipt.text("repository")
        val base = args.text("expected_base_sha")
        val head = args.text("expected_head_sha")
        val pull = args.number("pull_number")?.takeIf { it > 0 } ?: return null
        val authority = receipt.text(GitHubPolicyReadRecovery.AUTHORITY)
        val run = receipt.text("source_run_id").takeIf { it.isNotBlank() } ?: return null
        val binding = receipt.text("binding").takeIf(digest::matches) ?: return null
        val observed = receipt.number("observed_at_ms")?.takeIf { it > 0 } ?: return null
        if (!revision.matches(base) ||
            !revision.matches(head) ||
            !digest.matches(authority) ||
            !repository.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) ||
            (("owner" in args || "repo" in args) && !repository.equals("${args.text("owner")}/${args.text("repo")}", true))
        ) {
            return null
        }
        val receiptId = receipt.text("receipt_id").takeIf { it.isNotBlank() } ?: return null
        val failed = receipt["success"] == JsonPrimitive(false) && receipt.text("error_code") == "READ_DEADLINE"
        val prior = if (failed) {
            null
        } else {
            if (receipt["success"] != JsonPrimitive(true)) return null
            val raw = receipt["result"] as? JsonObject ?: return null
            val result = raw["data"] as? JsonObject ?: raw
            if (result["file_inventory_complete"] != JsonPrimitive(true) || GitHubReviewInventory.verifiedTotal(args, result, repository) == null) return null
            val manifest = result["review_inventory"] as? JsonObject ?: return null
            val fetched = (manifest["pages_fetched_this_attempt"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return null
            if (fetched.toLong() !in 1L..(manifest.number("pages_verified") ?: 0L)) return null
            val previous = (receipt["previous_attempt_ids"] as? JsonArray)?.singleOrNull() as? JsonPrimitive ?: return null
            previous.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() && it != receiptId } ?: return null
        }
        return buildJsonObject {
            put("comparison", GitHubEvidenceBook.digest(JsonArray(listOf(tool, repository.lowercase(java.util.Locale.ROOT), pull.toString(), base, head, authority).map(::JsonPrimitive)).toString()))
            put("head", head)
            put("run", GitHubEvidenceBook.digest(run))
            put("binding", binding)
            put("observed_at_ms", observed)
            put("receipt", receiptId)
            put("phase", if (failed) "READ_DEADLINE" else "TERMINAL_INVENTORY")
            prior?.let { put("predecessor", it) }
        }
    }

    fun replayed(observations: Collection<JsonObject>): Map<String, JsonObject> {
        val unique = observations.groupBy { it.text("receipt") }.mapNotNull { (id, rows) -> rows.singleOrNull()?.let { id to it } }.toMap()
        val pairs = unique.values.filter { it.text("phase") == "TERMINAL_INVENTORY" }.mapNotNull { terminal ->
            val failure = unique[terminal.text("predecessor")] ?: return@mapNotNull null
            if (failure.text("phase") != "READ_DEADLINE" ||
                listOf("comparison", "run", "binding", "head").any { terminal.text(it).isBlank() || terminal[it] != failure[it] } ||
                (terminal.number("observed_at_ms") ?: 0) <= (failure.number("observed_at_ms") ?: Long.MAX_VALUE)
            ) {
                return@mapNotNull null
            }
            terminal
        }
        return pairs.groupBy { it.text("comparison") }.mapNotNull { (comparison, repeats) ->
            val runs = repeats.distinctBy { it.text("run") }
            if (runs.size < 2) return@mapNotNull null
            comparison to buildJsonObject {
                put("scope", "INDEPENDENT_HISTORICAL_READ_REPLAYS")
                put("candidate_action", "RESUME_PINNED_PR_FILE_INVENTORY")
                put("head_sha", runs.first().text("head"))
                put("independent_runs", runs.size)
                put("verification_receipts", JsonArray(runs.take(2).map { it.getValue("receipt") }))
            }
        }.toMap()
    }
}
