package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Attach a bounded observation without changing transport, authorization or revision failure classification. */
internal class GitHubPrReadStage private constructor(val observation: JsonObject) : Exception(null, null, false, false) {
    companion object {
        val stages = setOf("METADATA", "FILES", "REVISION_RECHECK", "FILE_COVERAGE", "CHECKS", "HEALTH")

        suspend fun <T> observe(stage: String, base: String = "", head: String = "", block: suspend () -> T): T = try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            failure.addSuppressed(
                GitHubPrReadStage(
                    buildJsonObject {
                        put("pr_read_stage", stage)
                        if (base.matches(revision) && head.matches(revision)) {
                            put("observed_pr_base_sha", base)
                            put("observed_pr_head_sha", head)
                        }
                    }
                )
            )
            throw failure
        }

        private val revision = Regex("[a-f0-9]{40}")
    }
}
