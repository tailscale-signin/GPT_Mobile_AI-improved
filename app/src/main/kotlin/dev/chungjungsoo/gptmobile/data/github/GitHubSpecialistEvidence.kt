package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** The coordinator receives only bounded observations from the current protected evidence book. */
internal object GitHubSpecialistEvidence {
    fun prepare(binding: String, repository: String, head: String, epoch: Long, task: String, receipts: Map<String, JsonObject>): GitHubSpecialistWork.Case? {
        if (binding.isBlank() || !head.matches(Regex("[a-f0-9]{40}")) || epoch < 0) return null
        val sources = mutableListOf<GitHubSpecialistWork.Source>()
        // Preserve the previous last-64 insertion-order window without copying the entire evidence book.
        val recent = ArrayDeque<Map.Entry<String, JsonObject>>(64)
        for (entry in receipts.entries) {
            if (recent.size == 64) recent.removeFirst()
            recent.addLast(entry)
        }
        for ((id, receipt) in recent.asReversed()) {
            if (receipt["receipt_id"] != JsonPrimitive(id) ||
                receipt["binding"] != JsonPrimitive(binding) ||
                receipt["trusted"] != JsonPrimitive(true) ||
                receipt["verification_eligible"] != JsonPrimitive(true) ||
                receipt["source_head_sha"] != JsonPrimitive(head) ||
                receipt["epoch"] != JsonPrimitive(epoch) ||
                !receipt.text("repository").equals(repository, ignoreCase = true)
            ) {
                continue
            }
            val hash = receipt.text("source_result_sha256").takeIf { it.matches(Regex("[a-f0-9]{64}")) } ?: continue
            val observed = (receipt["observed_at_ms"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it > 0 } ?: continue
            fun add(domain: GitHubSpecialistWork.Domain, pointer: String, value: String) {
                if (sources.count { it.domain == domain } >= 2 || pointer.length > 240) return
                val excerpt = GitHubPatchEvidence.utf8Prefix(value, 500)
                if (excerpt.isBlank()) return
                val source = runCatching { GitHubSpecialistWork.Source(id, hash, head, pointer, excerpt, domain, observed) }.getOrNull() ?: return
                // Replayed immutable source excerpts must not consume both slots of
                // the source specialist. Keep the newest exact receipt and reserve
                // the other slot for distinct evidence. Incident attempts and CI
                // observations remain separate even if their messages repeat.
                val duplicateSource = domain == GitHubSpecialistWork.Domain.SOURCE &&
                    sources.any { prior ->
                        prior.domain == domain && prior.revision == source.revision &&
                            prior.resultSha256 == source.resultSha256 &&
                            prior.pointer == source.pointer && prior.excerpt == source.excerpt
                    }
                if (!duplicateSource && sources.none { it.id == source.id }) sources += source
            }
            if (receipt["success"] == JsonPrimitive(false) && receipt.text("error_code").isNotBlank()) {
                val metadata = JsonObject(receipt.filterKeys { it in setOf("tool", "error_code", "success", "dispatched", "remote_mutation", "observed_at_ms") })
                add(GitHubSpecialistWork.Domain.INCIDENT, "/@receipt", metadata.toString())
            }
            if (receipt["success"] == JsonPrimitive(true)) {
                GitHubEvidenceExcerpts.collect(receipt).forEach { (pointer, row) ->
                    if (row["revision"] != JsonPrimitive(head)) return@forEach
                    val domain = when (row.text("kind")) {
                        "log" -> GitHubSpecialistWork.Domain.INCIDENT
                        "source", "diff" -> GitHubSpecialistWork.Domain.SOURCE
                        else -> return@forEach
                    }
                    add(domain, pointer, row.text("value"))
                }
                val raw = receipt["result"] as? JsonObject
                val root = raw?.get("data") as? JsonObject ?: raw
                if (root?.get("head_sha") == JsonPrimitive(head) && root["conclusion"] is JsonPrimitive) {
                    val metadata = JsonObject(root.filterKeys { it in setOf("head_sha", "conclusion", "status", "run_attempt", "id") }.filterValues { it is JsonPrimitive })
                    add(GitHubSpecialistWork.Domain.VERIFICATION, if (raw?.get("data") is JsonObject) "/data" else "/", metadata.toString())
                }
            }
        }
        if (sources.none { it.domain != GitHubSpecialistWork.Domain.VERIFICATION }) return null
        return GitHubSpecialistWork.Case(binding, repository, head, epoch, researchHash(task), GitHubPatchEvidence.utf8Prefix(task, 300), sources.toList())
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull.orEmpty()
}
