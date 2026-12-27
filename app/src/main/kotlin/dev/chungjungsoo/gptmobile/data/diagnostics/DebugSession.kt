package dev.chungjungsoo.gptmobile.data.diagnostics

import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext

/** Only fixed categories and counts. No messages, exception text, profile names or chat identifiers. */
internal object DebugSession {
    data class Counts(val observed: Long, val warnings: Long, val errors: Long)
    data class Snapshot(val areas: Map<ReportFeature, Counts>, val backups: List<BackupObservation>)

    private var generation = Any()
    private val observations = ArrayDeque<BackupObservation>()
    private val totals = Array(ReportFeature.entries.size) { LongArray(3) }

    private fun allowed() = LocalDiagnosticsPolicy.enabled &&
        !AppLogRecorder.privateSessionActive &&
        !IssueReportIncidents.privateSession.value &&
        ConversationPrivacyContext.capture()?.enabled != true

    @Synchronized fun capture(): Any? = if (allowed()) generation else null

    // Snapshot on demand in the visible UI. Never publish a recomposition per event.
    @Synchronized fun count(feature: ReportFeature, severity: Char) {
        if (!allowed()) return
        val counts = totals[feature.ordinal]
        counts[0]++
        if (severity == 'W') counts[1]++
        if (severity == 'E' || severity == 'F') counts[2]++
    }

    @Synchronized fun add(origin: Any, observation: BackupObservation) {
        if (origin !== generation || !allowed()) return
        if (observations.size == 32) observations.removeFirst()
        observations.addLast(observation)
    }

    @Synchronized fun snapshot(): Snapshot {
        if (!allowed()) return Snapshot(emptyMap(), emptyList())
        return Snapshot(
            ReportFeature.entries.associateWith { feature ->
                val values = totals[feature.ordinal]
                Counts(values[0], values[1], values[2])
            },
            observations.reversed()
        )
    }

    @Synchronized fun clear() {
        generation = Any()
        observations.clear()
        totals.forEach { it.fill(0L) }
    }
}
