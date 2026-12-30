package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.serialization.Serializable

@Serializable
data class AnswerOutputOwner(val origin: OutputOrigin, val invocationId: String? = null, val partDigest: String)

/** Scoped delivery observations. No field certifies execution success or a rendered UI frame. */
@Serializable
data class AnswerDeliveryReceipt(
    val version: Int = 1,
    val runId: String,
    /** Reserved for physical provider evidence; transformed pipeline completion cannot set it. */
    val providerCompleted: Boolean? = null,
    val streamCompleted: Boolean? = null,
    val observedTextBytes: Int? = null,
    val reasoningBytes: Int? = null,
    val filteredProgressBytes: Int? = null,
    val emittedTextBytes: Int? = null,
    val emittedAnswerBytes: Int? = null,
    val emittedReportBytes: Int? = null,
    val emittedRetainedBytes: Int? = null,
    val emittedUnattributedBytes: Int? = null,
    val bufferFlushed: Boolean? = null,
    val countsCapped: Boolean = false,
    val messageId: Int? = null,
    val ownershipFence: Long? = null,
    val persistedRevisionDigest: String? = null,
    val persistedOutcome: String? = null,
    val renderAcknowledged: Boolean? = null,
    val observedOutcome: kotlinx.serialization.json.JsonObject? = null,
    val outputOwners: List<AnswerOutputOwner> = emptyList(),
    val outputOwnersOmitted: Int = 0,
    val outputOwnersComplete: Boolean = false,
    /** Application-owned probe observations, separate from response delivery and task acceptance. */
    val sourceDiagnostics: kotlinx.serialization.json.JsonObject? = null,
    /** Additive projection. Older timelines retain their original delivery evidence. */
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val intelligence: kotlinx.serialization.json.JsonObject? = null
) {
    /** Only the app's ordinary-turn ledger may label this delivery as degraded.
     * This is not an independent verification verdict or authority to retry.
     */
    internal fun ordinaryIntelligenceGap(): String? {
        val record = intelligence ?: return null
        if (record["schema"] != kotlinx.serialization.json.JsonPrimitive("engine21.delivery.v1") ||
            record["owner"] != kotlinx.serialization.json.JsonPrimitive("ORDINARY") ||
            record["acceptance_authority"] != kotlinx.serialization.json.JsonPrimitive(false)
        ) {
            return null
        }
        return when (record["outcome"]) {
            kotlinx.serialization.json.JsonPrimitive("ANSWER_WITH_GAPS") -> "ANSWER_WITH_GAPS"
            kotlinx.serialization.json.JsonPrimitive("RECONCILIATION_REQUIRED") -> "RECONCILIATION_REQUIRED"
            else -> null
        }
    }

    internal fun matchesPersisted(message: MessageV2, expectedRunId: String, status: String): Boolean =
        version == 1 &&
            runId == expectedRunId &&
            message.currentRunId == expectedRunId &&
            messageId == message.id &&
            ownershipFence == message.ownershipFence &&
            persistedRevisionDigest == researchHash(message.content) &&
            persistedOutcome == status
}

/** Count observations without retaining or copying private provider text. */
internal class AnswerDeliveryObservation(private val runId: String) {
    private var provider = 0
    private var reasoning = 0
    private var progress = 0
    private var emitted = 0
    private var answer = 0
    private var report = 0
    private var retained = 0
    private var unattributed = 0
    private var capped = false

    fun providerText(text: CharSequence) {
        provider = add(provider, text)
    }
    fun reasoning(text: CharSequence) {
        reasoning = add(reasoning, text)
    }
    fun progress(text: CharSequence) {
        progress = add(progress, text)
    }
    fun emitted(text: CharSequence, origin: OutputOrigin = OutputOrigin.UNKNOWN) {
        emitted = add(emitted, text)
        when (origin) {
            OutputOrigin.MODEL_TEXT -> answer = add(answer, text)
            OutputOrigin.RETAINED_CONTENT -> retained = add(retained, text)
            OutputOrigin.APPLICATION_REPORT, OutputOrigin.SYSTEM_ERROR, OutputOrigin.PROGRESS_NOTICE -> report = add(report, text)
            OutputOrigin.UNKNOWN -> unattributed = add(unattributed, text)
        }
    }

    fun receipt(completed: Boolean, bufferFlushed: Boolean) = AnswerDeliveryReceipt(
        runId = runId,
        streamCompleted = completed,
        observedTextBytes = provider,
        reasoningBytes = reasoning,
        filteredProgressBytes = progress,
        emittedTextBytes = emitted,
        emittedAnswerBytes = answer,
        emittedReportBytes = report,
        emittedRetainedBytes = retained,
        emittedUnattributedBytes = unattributed,
        bufferFlushed = bufferFlushed,
        countsCapped = capped
    )

    private fun add(start: Int, text: CharSequence): Int {
        var bytes = start
        var index = 0
        while (index < text.length) {
            val char = text[index++]
            val width = when {
                char.code <= 0x7f -> 1
                char.code <= 0x7ff -> 2
                Character.isHighSurrogate(char) && index < text.length && Character.isLowSurrogate(text[index]) -> {
                    index++
                    4
                }
                Character.isSurrogate(char) -> 1
                else -> 3
            }
            if (width > MAX_BYTES - bytes) {
                capped = true
                return MAX_BYTES
            }
            bytes += width
        }
        return bytes
    }

    companion object {
        const val MAX_BYTES = 16_000_000
    }
}

/** Called only for a fenced atomic terminal publication; aborted writes publish no receipt. */
internal fun MessageV2.withPersistedAnswerDelivery(runId: String, status: String): MessageV2 {
    val previous = timeline.asReversed().firstNotNullOfOrNull { it.answerDelivery?.takeIf { receipt -> receipt.runId == runId } }
    // A newer parsed record is not replaced or interpreted by this reader.
    if (previous != null && previous.version != 1) return this
    if (previous?.matchesPersisted(this, runId, status) == true) return this
    val observed = previous?.observedOutcome?.let(ObservedExecutionOutcome::fromJson) ?: ObservedExecutionOutcome()
    val projection = if (observed.supported) {
        observed.copy(
            delivery = if (status == "COMPLETED" && content.isNotBlank()) ObservedExecutionOutcome.Delivery.PERSISTED else ObservedExecutionOutcome.Delivery.STATUS_PERSISTED,
            completion = if (status != "COMPLETED" ||
                previous?.ordinaryIntelligenceGap() != null &&
                observed.completion != ObservedExecutionOutcome.Completion.VERIFIED
            ) {
                ObservedExecutionOutcome.Completion.INCOMPLETE
            } else {
                observed.completion
            },
            observedStage = "DELIVERY_COMMIT",
            owner = "AGENT_RUN"
        ).toJson()
    } else {
        observed.toJson()
    }
    val owners = linkedSetOf<AnswerOutputOwner>()
    var omittedOwners = 0
    val ownedBytes = dev.chungjungsoo.gptmobile.data.diagnostics.OutputFingerprintAccumulator()
    timeline.asSequence().filter { it.type == AssistantTimelineItemType.TEXT && it.content.isNotEmpty() }.forEach { part ->
        ownedBytes.append(part.content)
        val lineage = part.outputLineage
        val owner = AnswerOutputOwner(lineage?.origin ?: OutputOrigin.UNKNOWN, lineage?.invocationId, researchHash(part.content))
        if (owner !in owners) {
            if (owners.size < 64) owners += owner else omittedOwners++
        }
    }
    val revision = researchHash(content)
    val receipt = (previous ?: AnswerDeliveryReceipt(runId = runId)).copy(
        outputOwners = owners.toList(),
        outputOwnersOmitted = omittedOwners,
        outputOwnersComplete = omittedOwners == 0 && ownedBytes.snapshot()?.sha256 == revision,
        messageId = id,
        ownershipFence = ownershipFence,
        persistedRevisionDigest = revision,
        persistedOutcome = status,
        renderAcknowledged = null,
        observedOutcome = projection
    )
    return copy(timeline = timeline.filterNot { it.answerDelivery?.runId == runId } + AssistantTimelineItem(AssistantTimelineItemType.NOTICE, answerDelivery = receipt))
}
