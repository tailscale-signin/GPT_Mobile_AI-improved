package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Bounded observations only. Slow and unsuccessful phases always retain their individual records. */
internal class DiagnosticPhaseAggregation(private val now: () -> Long) {
    private data class Group(val epoch: Long?, val tag: String, val phase: String, val cached: Boolean, var flushedAt: Long, var lastAt: Long) {
        var count = 0L
        var duration = 0L
        var minimum = Long.MAX_VALUE
        var maximum = 0L
        var firstStarted: Long? = null
        var lastStarted: Long? = null
        val histogram = LongArray(4)
        var coverage: DiagnosticIntervalCoverage? = null
    }
    private val groups = linkedMapOf<String, Group>()

    /** null means this record is outside the fixed phase schema and must pass through unchanged. */
    fun accept(epoch: Long?, tag: String, message: String, level: String): List<Triple<String, String, String>>? {
        if (tag !in setOf("GitHubEvidencePhase", "ProtectedCheckpointPhase") || message.length > 1024) return null
        val row = parseDiagnosticJson(message) as? JsonObject ?: return null
        if (row["schema"] != JsonPrimitive("github.evidence-phase.v1") || row["authority"] != JsonPrimitive("OBSERVATION_ONLY")) return null
        val phase = row.diagnosticText("phase")?.takeIf { it in phases } ?: return null
        val duration = (row["duration_ns"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it >= 0 } ?: return null
        val started = (row["started_monotonic_ns"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: return null
        val completed = (row["completed"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: return null
        val cached = (row["cache_hit"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: return null
        val at = now()
        val key = "$epoch:$tag:$phase:$cached"
        val output = mutableListOf<Triple<String, String, String>>()
        val iterator = groups.iterator()
        while (iterator.hasNext()) {
            val group = iterator.next().value
            if (group.epoch != epoch) {
                iterator.remove()
            } else if (at < group.lastAt || at - group.lastAt >= 60_000) {
                summary(group)?.let(output::add)
                iterator.remove()
            }
        }
        if (!completed || duration >= SLOW_PHASE_NANOS || level in setOf("W", "E", "F")) {
            groups.remove(key)?.let(::summary)?.let(output::add)
            output += Triple(tag, message, level)
            return output
        }
        val previous = groups[key]
        if (previous == null) {
            if (groups.size >= 32) groups.remove(groups.keys.first())?.let(::summary)?.let(output::add)
            groups[key] = Group(epoch, tag, phase, cached, at, at)
            output += Triple(tag, message, level)
            return output
        }
        previous.lastAt = at
        previous.count++
        previous.duration = if (Long.MAX_VALUE - previous.duration < duration) Long.MAX_VALUE else previous.duration + duration
        previous.minimum = minOf(previous.minimum, duration)
        previous.maximum = maxOf(previous.maximum, duration)
        if (previous.firstStarted == null) previous.firstStarted = started
        previous.lastStarted = started
        (previous.coverage ?: DiagnosticIntervalCoverage(started).also { previous.coverage = it }).observeDuration(started, duration)
        previous.histogram[
            when {
                duration <= 1_000_000 -> 0
                duration <= 5_000_000 -> 1
                duration <= 20_000_000 -> 2
                else -> 3
            }
        ]++
        if (at - previous.flushedAt >= 15_000) {
            previous.flushedAt = at
            summary(previous)?.let(output::add)
        }
        return output
    }

    fun drain(epoch: Long?): List<Triple<String, String, String>> = groups.values.filter { epoch == null || it.epoch == epoch }.mapNotNull(::summary)

    fun clear() = groups.clear()

    private fun summary(group: Group): Triple<String, String, String>? {
        if (group.count == 0L) return null
        val coverage = requireNotNull(group.coverage)
        val message = structuredDiagnosticEventMessage(
            "DIAGNOSTIC_PHASE_AGGREGATE",
            mapOf(
                "phase" to group.phase,
                "sourceTag" to group.tag,
                "cacheHit" to group.cached,
                "aggregatedOccurrences" to group.count,
                "durationTotalNs" to group.duration,
                "durationUnionNs" to coverage.observedNanos.takeIf { coverage.complete },
                "durationOverlapNs" to (group.duration - coverage.observedNanos).coerceAtLeast(0).takeIf { coverage.complete },
                "observedUnionLowerBoundNs" to coverage.observedNanos,
                "intervalCoverageComplete" to coverage.complete,
                "timingScope" to "SUPPRESSED_SAME_PHASE_INTERVALS_ONLY",
                "durationMinNs" to group.minimum,
                "durationMaxNs" to group.maximum,
                "firstStartedMonotonicNs" to group.firstStarted,
                "lastStartedMonotonicNs" to group.lastStarted,
                "durationHistogram" to buildJsonObject {
                    put("le1ms", group.histogram[0])
                    put("gt1le5ms", group.histogram[1])
                    put("gt5le20ms", group.histogram[2])
                    put("gt20lt100ms", group.histogram[3])
                },
                "slowPhaseThresholdNs" to SLOW_PHASE_NANOS,
                "countingUnit" to "SUPPRESSED_HEALTHY_PHASE_OBSERVATION",
                "authority" to "OBSERVATION_ONLY"
            )
        )
        group.count = 0
        group.duration = 0
        group.minimum = Long.MAX_VALUE
        group.maximum = 0
        group.firstStarted = null
        group.lastStarted = null
        group.histogram.fill(0)
        group.coverage = null
        return Triple("DiagnosticPhase", message, "I")
    }

    private companion object {
        const val SLOW_PHASE_NANOS = 100_000_000L
        val phases = setOf("RECEIPT_SNAPSHOT", "APPROVAL_RESOLUTION", "CHECKLIST_EVALUATION", "PROTECTED_LOAD", "QUALIFICATION", "LEDGER_PROJECTION", "CHECKPOINT_SERIALIZATION", "CHECKPOINT_VAULT_WRITE", "CHECKPOINT_PUBLICATION", "CHECKPOINT_PERSISTENCE", "CATALOG_PLANNING", "SCHEDULER_PLANNING", "GRAPH_PREPARATION")
    }
}
