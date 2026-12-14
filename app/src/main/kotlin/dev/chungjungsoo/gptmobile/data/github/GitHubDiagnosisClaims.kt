package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Tool-free, source-bound next steps remain useful even when no model extraction can finish. */
internal object GitHubDiagnosisClaims {
    fun partial(task: String, receipts: Map<String, JsonObject>, now: Long, epoch: Long): List<JsonObject> {
        if (!GitHubCiObservationReport.matches(task)) return emptyList()
        val claims = mutableListOf<JsonObject>()
        for ((id, row) in receipts.entries.toList().asReversed()) {
            if (row["trusted"] != JsonPrimitive(true) || row["success"] != JsonPrimitive(true)) continue
            val family = (row["tool"] as? JsonPrimitive)?.contentOrNull.orEmpty().githubOperationFamily()
            if (family != "github_ci") continue
            val facts = GitHubEvidencePolicy.facts(row["result"] ?: JsonNull)
            val failures = facts.filter { (pointer, value) -> pointer.endsWith("/conclusion") && value.content in setOf("failure", "timed_out", "startup_failure", "action_required") }
            for ((pointer, value) in failures.entries.take(2)) {
                val source = buildJsonObject {
                    put("receipt_id", id)
                    put("pointer", pointer)
                    put("value", value)
                }
                if (GitHubEvidencePolicy.verify(source, receipts, now, epoch)["status"] != JsonPrimitive("VERIFIED")) continue
                claims += JsonObject(source + ("kind" to JsonPrimitive("ci_observation")))
                val parent = pointer.substringBeforeLast('/')
                facts["$parent/name"]?.let { name ->
                    claims += buildJsonObject {
                        put("kind", "fact")
                        put("receipt_id", id)
                        put("pointer", "$parent/name")
                        put("value", name)
                    }
                }
                claims += buildJsonObject {
                    put("kind", "recommendation")
                    put("text", "Inspect the failed job's error window at this same run attempt and commit. Compare its error with the captured source before choosing an infrastructure or code repair.")
                    put("sources", JsonArray(listOf(source)))
                }
                if (claims.size >= 6) return claims
            }
        }
        return claims
    }
}
