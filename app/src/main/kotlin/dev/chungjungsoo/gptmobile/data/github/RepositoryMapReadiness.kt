package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Only a revision-bound observation can describe readiness; a setting alone proves nothing. */
internal object RepositoryMapReadiness {
    private val activeJobs = setOf("QUEUED", "RUNNING", "INDEXING", "WAITING", "WAITING_FOR_CAPACITY", "RETRY_WAIT")

    fun activeJob(result: JsonObject): Boolean {
        val job = result["index_job"] as? JsonObject ?: return false
        return !job.text("id").isNullOrBlank() && job.text("state") in activeJobs
    }

    fun project(result: JsonObject, expectedSha: String): JsonObject {
        val metadata = result["graph"] as? JsonObject ?: result
        val observed = metadata.text("commit_sha") ?: metadata.text("source_sha")
        val state = when {
            observed == null -> "DEFERRED"
            !observed.equals(expectedSha, ignoreCase = true) -> "STALE"
            activeJob(result) -> "BUILDING"
            result.text("status") == "NOT_INDEXED" -> "NOT_INDEXED"
            result["has_more"] == JsonPrimitive(false) && (result["graph"] is JsonObject || result.text("status") in setOf("READY", "INDEXED", "COMPLETE", "COMPLETED")) -> "READY"
            else -> "DEFERRED"
        }
        return buildJsonObject {
            put("state", state)
            // Index coverage and the ability to read an exact source range are
            // separate. The reader still owns authorization and source admission.
            put("index_required_for_targeted_read", false)
            put("targeted_read_recovery", "READ_AUTHORIZED_PINNED_SOURCE")
            put("expected_commit_sha", expectedSha)
            observed?.let { put("observed_commit_sha", it) }
            put(
                "next_action",
                when (state) {
                    "READY" -> "READ_PINNED_MAP"
                    "BUILDING" -> "CHECK_EXISTING_INDEX_JOB"
                    "STALE" -> "PREPARE_SELECTED_REVISION"
                    "NOT_INDEXED" -> "PREPARE_AUTHORIZED_INDEX"
                    else -> "INSPECT_OR_RESUME_SAVED_INDEX"
                }
            )
        }
    }

    private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull
}
