package dev.chungjungsoo.gptmobile.data.diagnostics

/** Count repetitive noise without dropping original incidents or logging raw credentials. */
internal class DiagnosticCoalescer(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private data class Group(
        val tag: String,
        val sample: String,
        val level: String,
        var at: Long,
        var suppressed: Long = 0,
        var firstSuppressedAt: Long? = null,
        var lastSuppressedAt: Long? = null,
        val maxima: MutableMap<String, Long> = mutableMapOf(),
        val metadata: ParsedMetadataObservation? = null,
        val captureEpoch: Long? = null,
        var lastObservedAt: Long = at
    )
    private val groups = linkedMapOf<String, Group>()
    private val phases = DiagnosticPhaseAggregation(now)
    private val replayMetrics = Regex("(?:^|[ ·])(?<metric>rawTokens|replayTokens|compactionUs)=(?<value>[0-9]+)")

    @Synchronized fun accept(tag: String, message: String, level: String, epoch: Long? = null): List<Triple<String, String, String>> {
        phases.accept(epoch, tag, message, level)?.let { return it }
        val key = when {
            level in setOf("E", "F") -> null
            tag == "ToolCatalog" && "PERSONAL_DATA_LOCAL_ONLY" in message -> "privacy-local-only"
            tag == "Agent" && level == "I" && message.startsWith("PRIMARY_REPLAY_COMPACTED ·") -> "primary-replay-compacted"
            tag == "Android" && listOf("OpenGLRenderer", "libEGL", "BufferQueue", "Feedback manager requires a model with a single signature").any(message::contains) -> message.take(240)
            else -> null
        } ?: return listOf(Triple(tag, message, level))
        val at = now()
        val previous = groups[key]
        if (previous == null) {
            val overflow = if (groups.size >= 128) groups.remove(groups.keys.first())?.let(::summary) else null
            val sample = if (message.length > 512) message.take(512) + " · coalescedSampleTruncated=true" else message
            groups[key] = Group(tag, sample, level, at)
            return listOfNotNull(overflow, Triple(tag, message, level))
        }
        previous.suppressed++
        if (previous.firstSuppressedAt == null) previous.firstSuppressedAt = at
        previous.lastSuppressedAt = at
        if (key == "primary-replay-compacted") {
            replayMetrics.findAll(message).forEach { match ->
                val name = match.groups["metric"]?.value ?: return@forEach
                val value = match.groups["value"]?.value?.toLongOrNull() ?: return@forEach
                previous.maxima[name] = maxOf(previous.maxima[name] ?: 0, value)
            }
        }
        if (at - previous.at < 15_000) return emptyList()
        previous.at = at
        return listOfNotNull(summary(previous))
    }

    /** Only an application-validated value can join this path; raw HTTP records use accept unchanged. */
    @Synchronized fun acceptMetadata(epoch: Long, observation: ParsedMetadataObservation): List<Triple<String, String, String>> {
        val at = now()
        val result = mutableListOf<Triple<String, String, String>>()
        val iterator = groups.iterator()
        while (iterator.hasNext()) {
            val group = iterator.next().value
            if (group.metadata != null && group.captureEpoch != epoch) {
                iterator.remove()
                continue
            }
            if (group.metadata != null && (at < group.lastObservedAt || at - group.lastObservedAt >= 60_000)) {
                summary(group)?.let(result::add)
                iterator.remove()
            }
        }
        val key = "parsed:$epoch:${observation.source.name}:${observation.scopeHash}"
        val previous = groups[key]
        if (observation.outcome != ParsedMetadataObservation.Outcome.CAPACITY_VALIDATED || previous == null || previous.metadata != observation) {
            groups.remove(key)?.let(::summary)?.let(result::add)
            if (observation.outcome == ParsedMetadataObservation.Outcome.CAPACITY_VALIDATED) {
                if (groups.size >= 128) groups.remove(groups.keys.first())?.let(::summary)?.let(result::add)
                groups[key] = Group("Metadata", observation.message(), "I", at, metadata = observation, captureEpoch = epoch)
            }
            result += Triple("Metadata", observation.message(), "I")
            return result
        }
        previous.lastObservedAt = at
        previous.suppressed++
        if (previous.firstSuppressedAt == null) previous.firstSuppressedAt = at
        previous.lastSuppressedAt = at
        if (at - previous.at >= 15_000) {
            previous.at = at
            summary(previous)?.let(result::add)
        }
        return result
    }

    private fun summary(group: Group): Triple<String, String, String>? {
        if (group.suppressed == 0L) return null
        val peaks = group.maxima.entries.joinToString("") { (name, value) -> " · max_$name=$value" }
        val line = group.metadata?.message(group.suppressed, group.firstSuppressedAt, group.lastSuppressedAt)
            ?: "Repeated diagnostic count=${group.suppressed} · firstMonotonicMs=${group.firstSuppressedAt} · lastMonotonicMs=${group.lastSuppressedAt}$peaks · sample=${group.sample}"
        group.suppressed = 0
        group.firstSuppressedAt = null
        group.lastSuppressedAt = null
        group.maxima.clear()
        return Triple(group.tag, line, group.level)
    }

    /** An export racing a capture change cannot consume the successor's metadata counts. */
    @Synchronized fun drain(epoch: Long? = null): List<Triple<String, String, String>> =
        groups.values.filter { epoch == null || it.captureEpoch == null || it.captureEpoch == epoch }.mapNotNull(::summary) + phases.drain(epoch)

    @Synchronized fun clear() {
        groups.clear()
        phases.clear()
    }
}
