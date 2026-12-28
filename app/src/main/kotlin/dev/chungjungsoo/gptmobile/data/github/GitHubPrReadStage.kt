package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Substep observations stay with this one composite request, including a possible head-race retry. */
internal class GitHubPrReadStage private constructor(val observation: JsonObject) : Exception(null, null, false, false) {
    class Trace {
        private val completed = linkedSetOf<String>()
        fun completedStages() = JsonArray(completed.map(::JsonPrimitive))

        suspend fun <T> observe(stage: String, base: String = "", head: String = "", block: suspend () -> T): T = try {
            block().also { completed += stage }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            failure.addSuppressed(
                GitHubPrReadStage(
                    buildJsonObject {
                        put("pr_read_stage", stage)
                        put("pr_completed_stages", completedStages())
                        // The REST client checks the consumed JSON envelope before the local section decoder runs.
                        if (failure is GitHubApiContractFailure || failure.suppressedExceptions.any { it is DecodeFailure }) put("pr_failure_phase", "DECODE")
                        if (base.matches(revision) && head.matches(revision)) {
                            put("observed_pr_base_sha", base)
                            put("observed_pr_head_sha", head)
                        }
                    }
                )
            )
            throw failure
        }

        fun <T> decode(block: () -> T): T = try {
            block()
        } catch (failure: IllegalArgumentException) {
            failure.addSuppressed(DecodeFailure())
            throw failure
        }
    }

    private class DecodeFailure : Exception(null, null, false, false)
    companion object {
        val stages = setOf("METADATA", "FILES", "REVISION_RECHECK", "FILE_COVERAGE", "CHECKS", "HEALTH")
        suspend fun readContext(args: JsonObject, page: Int, read: suspend (Boolean) -> JsonObject): JsonObject = try {
            read(false)
        } catch (changed: GitHubPrReadFailure) {
            val pinned = listOf("expected_head", "expected_head_sha", "expected_base_sha").any { key -> key in args }
            // Both offsets must start at one to discard the entire superseded inventory.
            val firstPages = page == 1 && (args["check_page"] == null || (args["check_page"] as? JsonPrimitive)?.intOrNull == 1)
            if (pinned || !firstPages || changed.reason !in setOf(GitHubPrReadFailure.Reason.FILES_CHANGED, GitHubPrReadFailure.Reason.CONTEXT_CHANGED)) throw changed
            JsonObject(read(true) + ("pr_context_refresh_reason" to JsonPrimitive(if (changed.reason == GitHubPrReadFailure.Reason.FILES_CHANGED) "HEAD_CHANGED_DURING_FILES" else "HEAD_CHANGED_DURING_COLLECTION")))
        }

        /** Validate every successful metadata response, including both revision rechecks. */
        fun metadata(payload: JsonElement, expectedNumber: Int): JsonObject {
            val document = payload as? JsonObject ?: GitHubApiContract.invalidField("pull_request:object")
            if (expectedNumber <= 0 || document["number"] != JsonPrimitive(expectedNumber)) {
                GitHubApiContract.invalidField("number:requested_pull_request")
            }
            document["changed_files"]?.let { count ->
                if (count !is JsonPrimitive || count.isString || count.intOrNull?.let { it >= 0 } != true) {
                    GitHubApiContract.invalidField("changed_files:nonnegative_integer")
                }
            }
            for (field in listOf("head", "base")) {
                if (!revision.matches(revisionOf(document, field))) GitHubApiContract.invalidField("$field.sha:full_commit")
            }
            return document
        }

        fun revisionOf(document: JsonObject, field: String): String {
            val ref = document[field]
            if (field == "base" && (ref == null || ref == JsonNull)) return ""
            val sha = (ref as? JsonObject)?.get("sha") as? JsonPrimitive
            if (field == "base" && ref is JsonObject && "sha" !in ref) return ""
            return sha?.takeIf { it.isString && it.content.isNotBlank() }?.content
                ?: GitHubApiContract.invalidField("$field.sha:nonempty_string")
        }

        fun filePage(payload: JsonElement, includePatches: Boolean): JsonArray {
            val rows = payload as? JsonArray ?: GitHubApiContract.invalidField("files:array")
            for (entry in rows) {
                val row = entry as? JsonObject ?: GitHubApiContract.invalidField("files[]:object")
                if (includePatches) {
                    val patch = row["patch"]
                    if (patch != null && patch != JsonNull && (patch !is JsonPrimitive || !patch.isString)) {
                        GitHubApiContract.invalidField("files[].patch:string_or_null")
                    }
                }
            }
            return rows
        }

        private val revision = Regex("[a-fA-F0-9]{40}")
    }
}

/** A completed read may return HTTP 200 while its resource or revision is unusable. */
internal class GitHubPrReadFailure(val reason: Reason) : IllegalArgumentException(reason.explanation) {
    enum class Reason(val code: String, val explanation: String) {
        FILES_CHANGED("GITHUB_PR_HEAD_CHANGED", "Pull request head changed or its base changed while files were loading; restart the review at its new revision."),
        CONTEXT_CHANGED("GITHUB_PR_HEAD_CHANGED", "Pull request revisions changed while collecting checks or health; refresh the review."),
        HEAD_CHANGED("GITHUB_PR_HEAD_CHANGED", "Pull request head changed. Refresh the first page before continuing."),
        BASE_CHANGED("EVIDENCE_REVISION_MISMATCH", "Pull request base changed. Refresh the revision pair before continuing."),
        RESOURCE_UNAVAILABLE("GITHUB_NOT_FOUND_OR_INACCESSIBLE", "The selected repository or pull request is unavailable or inaccessible."),
        QUERY_INCOMPLETE("GITHUB_UNEXPECTED_RESPONSE", "GitHub returned an incomplete PR thread response. Inspect repository and pull request access before resuming."),
        CURSOR_STALLED("GITHUB_PAGINATION_STALLED", "GitHub did not advance the PR thread cursor.")
    }
}
