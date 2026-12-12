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
    private const val PROOF_SCHEMA = "github.inventory-recovery-proof.v3"
    internal const val MAXIMUM_AGE_MILLIS = 7 * 24 * 60 * 60 * 1000L
    private val revision = Regex("[a-f0-9]{40}")
    private val digest = Regex("[a-f0-9]{64}")
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull.orEmpty()
    private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull

    fun observation(receipt: JsonObject, memoryAuthoritySha256: String? = null): JsonObject? {
        if (memoryAuthoritySha256?.let(digest::matches) != true) return null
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
        val schema = receipt.text("tool_schema_sha256").takeIf(digest::matches) ?: return null
        val route = receipt.text("provider_route_sha256").takeIf(digest::matches) ?: return null
        val apiVersion = receipt.text("api_version").takeIf { it.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")) } ?: return null
        val runtime = receipt["runtime_identity"] as? JsonObject ?: return null
        val appSource = runtime.text("app_source_sha").takeIf(revision::matches) ?: return null
        if (runtime.text("identity_source") != "RUNNING_PROCESS_BUILD_CONFIG") return null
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
        val compatibility = buildJsonObject {
            put("proof_schema", PROOF_SCHEMA)
            put("tool", tool)
            put("tool_schema_sha256", schema)
            put("provider_route_sha256", route)
            put("memory_authority_sha256", memoryAuthoritySha256)
            put("api_version", apiVersion)
            put("app_source_sha", appSource)
            put(GitHubPolicyReadRecovery.AUTHORITY, authority)
            // A continuation may advance its cursor; other request-shape changes require new corroboration.
            put("request_shape_sha256", GitHubEvidenceBook.digest(JsonObject((args - setOf("inventory_after_page", "view_cursor")).toSortedMap()).toString()))
        }
        return buildJsonObject {
            put("comparison", GitHubEvidenceBook.digest(JsonArray(listOf(tool, repository.lowercase(java.util.Locale.ROOT), pull.toString(), base, head, compatibility.toString()).map(::JsonPrimitive)).toString()))
            put("compatibility", compatibility)
            put("head", head)
            put("run", GitHubEvidenceBook.digest(run))
            put("binding", binding)
            put("observed_at_ms", observed)
            put("receipt", receiptId)
            put("phase", if (failed) "READ_DEADLINE" else "TERMINAL_INVENTORY")
            prior?.let { put("predecessor", it) }
        }
    }

    fun replayed(
        observations: Collection<JsonObject>,
        currentToolSchemas: Map<String, String>,
        currentApiVersion: String,
        currentAppSourceSha: String,
        currentAuthorizationSha256: String?,
        currentProviderRouteSha256: String? = null,
        currentMemoryAuthoritySha256: String? = null,
        nowMillis: Long = System.currentTimeMillis()
    ): Map<String, JsonObject> {
        if (!revision.matches(currentAppSourceSha) || currentAuthorizationSha256?.let(digest::matches) != true || currentProviderRouteSha256?.let(digest::matches) != true || currentMemoryAuthoritySha256?.let(digest::matches) != true || nowMillis !in 1..Long.MAX_VALUE - MAXIMUM_AGE_MILLIS) return emptyMap()
        val compatible = observations.filter { observation ->
            val identity = observation["compatibility"] as? JsonObject ?: return@filter false
            val observed = observation.number("observed_at_ms") ?: return@filter false
            observed > 0 &&
                observed <= nowMillis &&
                nowMillis - observed < MAXIMUM_AGE_MILLIS &&
                identity.text("proof_schema") == PROOF_SCHEMA &&
                identity.text("provider_route_sha256") == currentProviderRouteSha256 &&
                identity.text("memory_authority_sha256") == currentMemoryAuthoritySha256 &&
                identity.text("api_version") == currentApiVersion &&
                identity.text("app_source_sha") == currentAppSourceSha &&
                identity.text(GitHubPolicyReadRecovery.AUTHORITY) == currentAuthorizationSha256 &&
                digest.matches(identity.text("tool_schema_sha256")) &&
                identity.text("tool_schema_sha256") == currentToolSchemas[identity.text("tool")] &&
                digest.matches(identity.text("request_shape_sha256"))
        }
        val unique = compatible.groupBy { it.text("receipt") }.mapNotNull { (id, rows) -> rows.singleOrNull()?.let { id to it } }.toMap()
        val pairs = unique.values.filter { it.text("phase") == "TERMINAL_INVENTORY" }.mapNotNull { terminal ->
            val failure = unique[terminal.text("predecessor")] ?: return@mapNotNull null
            if (failure.text("phase") != "READ_DEADLINE" ||
                listOf("comparison", "run", "binding", "head").any { terminal.text(it).isBlank() || terminal[it] != failure[it] } ||
                terminal["compatibility"] != failure["compatibility"] ||
                (terminal.number("observed_at_ms") ?: 0) <= (failure.number("observed_at_ms") ?: Long.MAX_VALUE)
            ) {
                return@mapNotNull null
            }
            terminal
        }
        return pairs.groupBy { it.text("comparison") }.mapNotNull { (comparison, repeats) ->
            val runs = repeats.distinctBy { it.text("run") }
            if (runs.size < 2) return@mapNotNull null
            val lastQualified = runs.maxOf { it.number("observed_at_ms") ?: 0L }
            // A subsequent unresolved failure revokes this recipe's historical qualification.
            // Another directly linked successful replay can qualify it again; old successes
            // alone cannot outweigh contrary evidence from the same compatible environment.
            if (unique.values.any {
                    it.text("comparison") == comparison &&
                        it.text("phase") == "READ_DEADLINE" &&
                        (it.number("observed_at_ms") ?: 0L) >= lastQualified
                }
            ) {
                return@mapNotNull null
            }
            comparison to buildJsonObject {
                put("scope", "INDEPENDENT_HISTORICAL_READ_REPLAYS")
                put("candidate_action", "RESUME_PINNED_PR_FILE_INVENTORY")
                put("compatibility", runs.first().getValue("compatibility"))
                put("head_sha", runs.first().text("head"))
                put("independent_runs", runs.size)
                put("qualification_state", "COMPATIBLE_REPLAY_CONFIRMED")
                put("last_qualified_at_ms", lastQualified)
                put("execution_authority", false)
                put("expires_at_ms", runs.minOf { requireNotNull(unique[it.text("predecessor")]?.number("observed_at_ms")) } + MAXIMUM_AGE_MILLIS)
                put("verification_receipts", JsonArray(runs.take(2).map { it.getValue("receipt") }))
            }
        }.toMap()
    }
}
