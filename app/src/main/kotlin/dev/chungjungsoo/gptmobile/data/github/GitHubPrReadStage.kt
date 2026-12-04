package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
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
        private val revision = Regex("[a-f0-9]{40}")
    }
}
