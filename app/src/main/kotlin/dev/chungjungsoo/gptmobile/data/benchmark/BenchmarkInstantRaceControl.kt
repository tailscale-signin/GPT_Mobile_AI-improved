package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.InstantParallelReader
import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.database.entity.containsLocalOnlyMemory
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveContent
import java.net.URI

enum class BenchmarkInstantVariant { SINGLE, DUAL }

/** Explicit, request-local replay control. Not a chat setting or a live search
 * receipt. Both variants receive the same fixture and selected provider route. */
class BenchmarkInstantRaceControl(
    val variant: BenchmarkInstantVariant,
    val task: String,
    evidence: Map<String, String>
) {
    private val records = evidence.toMap()

    internal fun validate(turns: List<ConversationTurn>, system: String) {
        require(InstantParallelReader.eligibleTask(task))
        require(records.isNotEmpty() && records.size <= 8 && records.values.sumOf { it.length.toLong() } <= 12_000L)
        val safeRecords = records.all { (url, record) ->
            val parsed = runCatching { URI(url) }.getOrNull()
            parsed != null &&
                parsed.scheme == "https" &&
                !parsed.host.isNullOrBlank() &&
                parsed.userInfo == null &&
                record.isNotBlank() &&
                record.contains(url)
        }
        require(safeRecords)
        val current = turns.singleOrNull { it.isCurrentTurn }
        require(
            turns.size == 1 &&
                current != null &&
                current.assistantMessage == null &&
                current.userMessage.effectiveContent().contains(task) &&
                current.userMessage.attachments.isEmpty() &&
                !current.userMessage.containsLocalOnlyMemory() &&
                current.sourceArtifactDigests.isEmpty() &&
                current.sourceArtifactTextDigest == null
        ) {
            "Instant replay requires one self-contained text fixture."
        }
        require(InstantParallelReader.containsSourceRecords(turns, system, records.values)) {
            "The accepted fixture does not contain every declared source record."
        }
    }

    /** Exact fixture identity for the private delivery gate, not live search telemetry. */
    internal fun fixtureDeliveryManifest(): dev.chungjungsoo.gptmobile.data.network.SearchEvidenceDispatch =
        dev.chungjungsoo.gptmobile.data.network.SearchEvidenceDispatch(
            records.entries.mapIndexed { index, (url, record) ->
                dev.chungjungsoo.gptmobile.data.network.SearchEvidenceSource.capture(
                    "fixture-${index + 1}",
                    url,
                    record,
                    record,
                    "FIXTURE_REPLAY",
                    true,
                    record
                )
            }
        )

    internal fun session(
        writer: AgentProviderSession,
        openReader: suspend () -> AgentProviderSession,
        report: (String) -> Unit = {}
    ): AgentProviderSession {
        require(!writer.handlesToolsInternally && !writer.allowsControlJsonText && !writer.isSourceTranslation)
        return if (variant == BenchmarkInstantVariant.SINGLE) writer else InstantParallelReader(writer, records.keys, openReader, report)
    }
}
