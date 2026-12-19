package dev.chungjungsoo.gptmobile.data.diagnostics

import dev.chungjungsoo.gptmobile.data.accounting.InvocationExecutionEvidence
import dev.chungjungsoo.gptmobile.data.accounting.ModelInvocation
import dev.chungjungsoo.gptmobile.data.agent.AnswerDeliveryReceipt
import kotlinx.serialization.json.JsonPrimitive

/** Joins retained physical generation, fenced publication and exact-byte draw evidence. It cannot retry anything. */
internal object AnswerDeliveryDiagnosis {
    data class Result(val stage: String, val lines: List<String>)

    fun inspect(runId: String, fence: Long, contentDigest: String, receipt: AnswerDeliveryReceipt?, invocations: List<ModelInvocation>, events: List<RunDiagnosticEvent>): Result {
        val owned = receipt?.takeIf { it.version == 1 && it.runId == runId && it.ownershipFence == fence && it.persistedRevisionDigest == contentDigest }
        val runEvents = events.filter { it.runId == runId && it.fence == fence }
        val linkedIds = owned?.outputOwners.orEmpty().filter { it.origin == OutputOrigin.MODEL_TEXT }.mapNotNull { it.invocationId }.toSet()
        val generations = invocations.filter { it.parentRunId == runId && it.id in linkedIds }.associateBy { it.id }
        val completed = linkedIds.count { id -> generations[id]?.let(InvocationExecutionEvidence::receipt)?.get("generationCompleted") == JsonPrimitive(true) }
        val commits = runEvents.filter {
            it.kind == RunDiagnosticKind.OUTPUT_CHECKPOINT &&
                it.outputBoundary == OutputTraceBoundary.COMMITTED &&
                it.outputFingerprint?.sha256 == contentDigest &&
                it.outputFingerprint.utf8Bytes > 0
        }
        val owners = owned?.outputOwners.orEmpty()
        val completeOwners = owned?.outputOwnersComplete == true &&
            owned.outputOwnersOmitted == 0 &&
            owners.none { it.origin == OutputOrigin.UNKNOWN || it.origin == OutputOrigin.MODEL_TEXT && it.invocationId == null }
        val drawn = completeOwners &&
            owners.isNotEmpty() &&
            commits.any { commit ->
                owners.all { part ->
                    runEvents.any { draw ->
                        draw.kind == RunDiagnosticKind.FIRST_VISIBLE_TEXT &&
                            draw.measured == true &&
                            draw.processSession == commit.processSession &&
                            draw.invocationId == part.invocationId &&
                            draw.outputOrigin == part.origin &&
                            draw.monotonicNanos != null &&
                            commit.monotonicNanos != null &&
                            draw.monotonicNanos >= commit.monotonicNanos &&
                            runEvents.any { input ->
                                input.kind == RunDiagnosticKind.OUTPUT_CHECKPOINT &&
                                    input.outputBoundary == OutputTraceBoundary.RENDER_INPUT &&
                                    input.outputPartId != null &&
                                    input.outputPartId == draw.outputPartId &&
                                    input.processSession == commit.processSession &&
                                    input.invocationId == part.invocationId &&
                                    input.outputOrigin == part.origin &&
                                    input.outputFingerprint?.sha256 == part.partDigest &&
                                    input.monotonicNanos != null &&
                                    input.monotonicNanos >= commit.monotonicNanos &&
                                    input.monotonicNanos <= draw.monotonicNanos
                            }
                    }
                }
            }
        val stage = when {
            receipt != null && owned == null -> "PUBLICATION_OWNER_UNVERIFIED"
            owned == null -> "PUBLICATION_NOT_OBSERVED"
            !completeOwners || linkedIds.isNotEmpty() && completed != linkedIds.size -> "GENERATION_LINEAGE_INCOMPLETE"
            !drawn -> "DRAW_NOT_OBSERVED"
            else -> "OWNED_ANSWER_DRAWN"
        }
        return Result(
            stage,
            buildList {
                add("Delivery evidence: $stage")
                if (owned == null) {
                    add("A matching committed answer receipt was not observed. This does not identify the provider as the cause.")
                } else {
                    add("Committed answer: run $runId · fence $fence · message ${owned.messageId ?: "unknown"} · ${owned.persistedOutcome ?: "unknown outcome"}")
                    add(if (linkedIds.isEmpty()) "No model invocation is attributed to these committed bytes." else "Linked completed model invocations: $completed of ${linkedIds.size}")
                    linkedIds.sorted().take(16).forEach { id ->
                        val generation = generations[id]
                        val proof = generation?.let(InvocationExecutionEvidence::receipt)
                        val reason = (proof?.get("reasonCode") as? JsonPrimitive)?.content?.takeUnless { it == "null" }
                        add("Generation $id: ${generation?.status ?: "receipt unavailable"}${reason?.let { ": $it" }.orEmpty()}")
                    }
                    add(if (drawn) "A measured draw matches the owned committed bytes. Display presentation is not measured." else "No matching draw was recorded. Missing diagnostics do not establish a rendering failure; the committed answer must not be regenerated solely for this reason.")
                }
            }
        )
    }
}
