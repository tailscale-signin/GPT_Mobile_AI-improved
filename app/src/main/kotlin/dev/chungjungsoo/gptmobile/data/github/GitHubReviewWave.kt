package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Bounded acquisition leaves the next decision to the evidence reader, including after restore. */
internal object GitHubReviewWave {
    const val MAX_CALLS = 2
    const val CALL_PREFIX = "review-source-"
    const val SYNTHESIS_INSTRUCTION = "Review the last bounded source wave before requesting more evidence. State what the pinned observations establish, what remains a hypothesis and which accepted criterion needs the next narrow read. A completed file inventory, requested range or saved-source pointer does not establish a completed correctness review. Preserve exact pending continuations and the accepted base/head, authority and call ceiling."

    /** Time that stays free for the last wave, the written review and its check. */
    const val ANSWER_RESERVE_MILLIS = 240_000L
    const val NOTES_INSTRUCTION = " The app reads the next changed lines right after this step. Reply with short notes only: each finding with its file, line and reason, and each question that later source must answer. Do not write the report or repeat file lists yet."
    private const val REPORT_INSTRUCTION = " This is the last source wave of this attempt. Write the complete review now. Keep every earlier finding that still holds, with its file and line, and name the changed source that was not read."
    private const val MAX_NOTE_CHARACTERS = 4_000
    private const val MAX_NOTES_CHARACTERS = 16_000

    /**
     * Waves that follow without the person having to press Continue. A review of 42 files stopped after two
     * waves and two files, with 18 of its 20 minutes unused, because the model's interim summary was taken
     * for the finished review.
     */
    fun automaticWaves(effort: IntelligenceEffort?): Int = when (effort) {
        null, IntelligenceEffort.INSTANT, IntelligenceEffort.FAST -> 0
        IntelligenceEffort.MEDIUM, IntelligenceEffort.BALANCED -> 1
        IntelligenceEffort.DEEP -> 3
        IntelligenceEffort.PRO -> 6
        IntelligenceEffort.ULTRA -> 10
    }

    /** The next planned reads, or nothing when this wave has to end in the written review. */
    fun following(planned: List<ProviderEvent.ToolCall>, effort: IntelligenceEffort?, used: Int, remainingMillis: Long?): List<ProviderEvent.ToolCall> =
        planned.takeIf {
            used < automaticWaves(effort) &&
                (remainingMillis == null || remainingMillis > ANSWER_RESERVE_MILLIS) &&
                it.isNotEmpty() &&
                it.all { call -> call.callId.startsWith(CALL_PREFIX) && call.name.githubOperationFamily() == "github_read" }
        }.orEmpty()

    /** A settled, tool-free note can be deferred; never retry the provider request or waive a blocker. */
    fun settledNoteLimit(failure: ProviderEvent.Failed?): Boolean {
        if (failure == null ||
            failure.errorCode !in setOf("OUTPUT_LIMIT", "MAX_TOKENS") ||
            !failure.transportComplete ||
            failure.providerLimit != null ||
            failure.taskOutcome !in setOf(null, "PARTIAL")
        ) {
            return false
        }
        val details = failure.failureDetails.orEmpty()
        return details["resume_allowed"] != JsonPrimitive(false) &&
            listOf("requires_reconciliation", "user_input_required", "resume_requires_time_grant").none { details[it] == JsonPrimitive(true) }
    }

    const val DEFERRED_NOTE = "An intermediate source assessment reached its output limit. The source receipts are retained, but this wave has no completed interpretation; revisit its observations before asserting coverage."

    fun note(draft: String): String? {
        val text = draft.trim()
        return when {
            text.isEmpty() -> null
            text.length <= MAX_NOTE_CHARACTERS -> text
            else -> text.take(MAX_NOTE_CHARACTERS - 1).dropLastWhile(Char::isHighSurrogate) + "…"
        }
    }

    /** The notes are the model's own words. They guide the review and never count as evidence. */
    fun instruction(moreFollows: Boolean, notes: List<String>): String = buildString {
        if (moreFollows) append(NOTES_INSTRUCTION)
        if (notes.isEmpty()) return@buildString
        if (!moreFollows) append(REPORT_INSTRUCTION)
        val separator = "\n---\n"
        val deferred = notes.count { it == DEFERRED_NOTE }
        // Exact repetitions provide no new source coverage. Keep the newest
        // occurrence and reserve space for the incomplete-assessment notice.
        val distinct = notes.asReversed().filterNot { it == DEFERRED_NOTE }.mapNotNull(::note).distinct()
        val warning = if (deferred > 0) "$deferred intermediate assessment(s) were incomplete. $DEFERRED_NOTE" else ""
        val kept = ArrayDeque<String>()
        var characters = warning.length
        for (candidate in distinct) {
            val extra = candidate.length + if (characters > 0) separator.length else 0
            if (characters + extra > MAX_NOTES_CHARACTERS) continue
            characters += extra
            kept.addFirst(candidate)
        }
        append("\nYour unverified notes from earlier waves of this review:\n")
        if (warning.isNotEmpty()) append(warning)
        if (kept.isNotEmpty()) {
            if (warning.isNotEmpty()) append(separator)
            append(kept.joinToString(separator))
        }
        val omitted = distinct.size - kept.size
        if (omitted > 0) {
            append("\n").append(omitted).append(" distinct earlier note(s) omitted from this bounded context; original source receipts remain available.")
        }
    }

    private val issuedWave = Regex("review-source-([0-9]+)-[a-fA-F0-9]{8}")
    private data class SourceObservation(val callId: String, val successful: Boolean)

    /** This is an output-size heuristic; native paging and context admission remain authoritative. */
    fun rangesPerCall(inputTokens: Int): Int = when {
        inputTokens <= 8192 -> 1
        inputTokens <= 16384 -> 2
        else -> 4
    }

    fun boundedArguments(arguments: JsonObject, rangesPerCall: Int): JsonObject {
        val ranges = arguments["ranges"] as? JsonArray ?: return arguments
        return JsonObject(arguments + ("ranges" to JsonArray(ranges.take(rangesPerCall.coerceIn(1, 4)))))
    }

    /** All inputs have passed the current tool schema. Discovery and saved cursors are barriers. */
    fun independentReads(candidates: List<ProviderEvent.ToolCall>, base: String, head: String, maximumCalls: Int): List<ProviderEvent.ToolCall> {
        if (maximumCalls <= 0) return emptyList()
        val distinct = candidates.distinctBy { it.name to it.arguments }
        val first = distinct.firstOrNull() ?: return emptyList()
        fun pinned(call: ProviderEvent.ToolCall): Boolean =
            call.name.githubOperationFamily() == "github_read" &&
                call.name.githubReadFacadeMatches(first.name) &&
                call.arguments["commit_sha"] in setOf(JsonPrimitive(base), JsonPrimitive(head)) &&
                (call.arguments["ranges"] as? JsonArray)?.isNotEmpty() == true &&
                "view_cursor" !in call.arguments &&
                "evidence_id" !in call.arguments
        // The runner still derives the dependency graph and applies live authority,
        // concurrency, deadline and unknown-outcome guards to each admitted member.
        if (!base.matches(Regex("[a-fA-F0-9]{40}")) || !head.matches(Regex("[a-fA-F0-9]{40}")) || !pinned(first)) return listOf(first)
        return distinct.takeWhile(::pinned).take(maximumCalls.coerceAtMost(MAX_CALLS))
    }

    fun needsSynthesis(exchanges: List<AgentToolExchange>, receipts: Map<String, JsonObject>, comparison: JsonObject? = null): Boolean =
        sourceWave(exchanges, receipts, comparison, successfulSourceOnly = false)

    /** A wholly failed wave has no source to interpret before other independent reads. */
    fun hasSuccessfulSource(exchanges: List<AgentToolExchange>, receipts: Map<String, JsonObject>, comparison: JsonObject? = null): Boolean =
        sourceWave(exchanges, receipts, comparison, successfulSourceOnly = true)

    private fun sourceWave(exchanges: List<AgentToolExchange>, receipts: Map<String, JsonObject>, comparison: JsonObject?, successfulSourceOnly: Boolean): Boolean {
        fun eligible(row: JsonObject) = row["trusted"] == JsonPrimitive(true) && row["verification_eligible"] != JsonPrimitive(false) && row["repository_role"] != JsonPrimitive("READ_SOURCE")
        fun reservedProof(id: String?, tool: String?) = id?.startsWith("verification-reserve-") == true && tool?.githubOperationFamily() == "github_ci"
        fun scoped(row: JsonObject): Boolean {
            if (comparison == null) return true
            if (comparison["binding"] != null && comparison["binding"] != row["binding"]) return false
            val repository = (comparison["repository"] as? JsonPrimitive)?.content ?: return false
            if (!(row["repository"] as? JsonPrimitive)?.content.equals(repository, true)) return false
            val args = row["arguments"] as? JsonObject ?: return false
            return args["commit_sha"] != null && args["commit_sha"] in setOf(comparison["base_sha"], comparison["head_sha"])
        }
        fun transportSource(row: JsonObject): String? {
            val id = (row["call_id"] as? JsonPrimitive)?.content ?: return null
            if (!id.startsWith("transport-wake-")) return null
            val binding = (row["binding"] as? JsonPrimitive)?.takeIf { it.isString && it.content.matches(Regex("[a-f0-9]{64}")) }?.content ?: return null
            val arguments = row["arguments"] as? JsonObject ?: return null
            return receipts.entries.singleOrNull { (key, source) ->
                if (!eligible(source) ||
                    source["binding"] != row["binding"] ||
                    source["repository"] != row["repository"] ||
                    source["tool"] != row["tool"] ||
                    source["arguments"] != arguments
                ) {
                    return@singleOrNull false
                }
                val original = (source["call_id"] as? JsonPrimitive)?.content ?: return@singleOrNull false
                val expectedKey = "ev_" + GitHubEvidenceBook.digest(binding + "|" + original).take(24)
                val prefix = "transport-wake-" + GitHubEvidenceBook.digest(binding + "|" + key).take(24) + "-"
                val attempt = id.removePrefix(prefix).toIntOrNull()
                key == expectedKey &&
                    attempt in 1..GitHubTransportWait.MAX_WAKE_ATTEMPTS &&
                    id == prefix + attempt
            }?.key
        }
        fun automaticSource(row: JsonObject): SourceObservation? {
            var current = row
            var successful = false
            val visited = mutableSetOf<String>()
            repeat(32) {
                if (!eligible(current) || current["binding"] != row["binding"] || current["repository"] != row["repository"]) return null
                successful = successful || current["success"] == JsonPrimitive(true)
                val callId = (current["call_id"] as? JsonPrimitive)?.content.orEmpty()
                if (callId.startsWith(CALL_PREFIX) &&
                    (current["tool"] as? JsonPrimitive)?.content?.githubOperationFamily() == "github_read" &&
                    scoped(current)
                ) {
                    return SourceObservation(callId, successful)
                }
                // An owned transport wake is another observation of its source
                // read. It cannot stand in for the intervening model decision.
                val source = (current["source_observation_receipt_id"] as? JsonPrimitive)?.content ?: transportSource(current) ?: return null
                if (!visited.add(source)) return null
                current = receipts[source] ?: return null
            }
            return null
        }
        // Model-generated calls break an automatic wave. Never count receipts,
        // cursor movement or tool success as proof that reasoning has happened.
        exchanges.lastOrNull { it.calls.isNotEmpty() && !it.calls.all { call -> reservedProof(call.callId, call.name) } }?.let { exchange ->
            return exchange.calls.any { call ->
                val automatic = call.callId.startsWith(CALL_PREFIX) && call.name.githubOperationFamily() == "github_read"
                !successfulSourceOnly &&
                    automatic &&
                    comparison == null ||
                    (automatic || "view_cursor" in call.arguments || call.callId.startsWith("transport-wake-")) &&
                    receipts.values.singleOrNull { it["call_id"] == JsonPrimitive(call.callId) }?.let(::automaticSource)?.let { !successfulSourceOnly || it.successful } == true
            }
        }
        // A resumed run may have compacted exchanges. The application-issued call
        // ID and saved-page ancestry survive without granting any new execution.
        val latest = receipts.values.lastOrNull { eligible(it) && !reservedProof((it["call_id"] as? JsonPrimitive)?.content, (it["tool"] as? JsonPrimitive)?.content) } ?: return false
        val source = automaticSource(latest) ?: return false
        if (!successfulSourceOnly || source.successful) return true
        // Paired reads share the planner's retained receipt count. Restore the
        // same wave's successful sibling, never success from an earlier wave.
        val wave = issuedWave.matchEntire(source.callId)?.groupValues?.get(1) ?: return false
        return receipts.values.any { row ->
            row["binding"] == latest["binding"] &&
                row["repository"] == latest["repository"] &&
                automaticSource(row)?.let { it.successful && issuedWave.matchEntire(it.callId)?.groupValues?.get(1) == wave } == true
        }
    }
}
