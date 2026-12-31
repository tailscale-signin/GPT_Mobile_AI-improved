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
        val relevance = GitHubEvidenceRelevance(task)
        val scores = mutableMapOf<String, Int>()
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
            fun add(domain: GitHubSpecialistWork.Domain, pointer: String, value: String, resource: String = "") {
                if (pointer.length > 240) return
                val excerpt = GitHubPatchEvidence.utf8Prefix(value, 500)
                if (excerpt.isBlank()) return
                val source = runCatching { GitHubSpecialistWork.Source(id, hash, head, pointer, excerpt, domain, observed) }.getOrNull() ?: return
                // Replayed immutable source excerpts must not consume both slots of
                // the source specialist. Keep the newest exact receipt and reserve
                // the other slot for distinct evidence. Incident attempts and CI
                // observations remain separate even if their messages repeat.
                val duplicateSource = domain == GitHubSpecialistWork.Domain.SOURCE &&
                    sources.any { prior ->
                        prior.domain == domain &&
                            prior.revision == source.revision &&
                            prior.resultSha256 == source.resultSha256 &&
                            prior.pointer == source.pointer &&
                            prior.excerpt == source.excerpt
                    }
                if (duplicateSource || sources.any { it.id == source.id }) return
                val score = relevance.score(
                    receipt["arguments"] as? JsonObject,
                    JsonObject(mapOf("path" to JsonPrimitive(resource), "excerpt" to JsonPrimitive(excerpt)))
                )
                val sameDomain = sources.indices.filter { sources[it].domain == domain }
                if (sameDomain.size >= 2) {
                    // Retain the newest candidate on ties. A more relevant
                    // observation within the existing window can replace a
                    // routine read, but never widen the authorized source set.
                    val weakest = sameDomain.minWithOrNull(
                        compareBy<Int> { scores.getValue(sources[it].id) }.thenByDescending { it }
                    ) ?: return
                    if (score <= scores.getValue(sources[weakest].id)) return
                    scores.remove(sources.removeAt(weakest).id)
                }
                sources += source
                scores[source.id] = score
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
                    add(domain, pointer, row.text("value"), row.text("resource"))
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
        // The highest-relevance source within each domain is offered first,
        // even when context capacity admits only one excerpt per worker.
        val ranked = sources.groupBy { it.domain }.mapValues { (_, rows) ->
            ArrayDeque(rows.sortedByDescending { scores.getValue(it.id) })
        }
        val selected = sources.map { ranked.getValue(it.domain).removeFirst() }
        return GitHubSpecialistWork.Case(binding, repository, head, epoch, researchHash(task), GitHubPatchEvidence.utf8Prefix(task, 300), selected)
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull.orEmpty()
}
