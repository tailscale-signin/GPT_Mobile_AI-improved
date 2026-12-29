package dev.chungjungsoo.gptmobile.data.chat

import dev.chungjungsoo.gptmobile.data.accounting.InvocationLedger
import dev.chungjungsoo.gptmobile.data.accounting.ModelInvocation
import dev.chungjungsoo.gptmobile.data.accounting.RunTokenUsage
import dev.chungjungsoo.gptmobile.data.agent.AnswerSegmentChain
import dev.chungjungsoo.gptmobile.data.agent.CombinedAcceptedTurn
import dev.chungjungsoo.gptmobile.data.agent.CombinedBudgetSnapshot
import dev.chungjungsoo.gptmobile.data.agent.CombinedTurnBudgetStore
import dev.chungjungsoo.gptmobile.data.database.dao.AgentPersistenceDao
import dev.chungjungsoo.gptmobile.data.database.dao.AgentRunDao
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AnswerSegment
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnostics
import dev.chungjungsoo.gptmobile.data.diagnostics.RunJournalSnapshot
import dev.chungjungsoo.gptmobile.data.diagnostics.correlatedDiagnosticRecords
import dev.chungjungsoo.gptmobile.data.queue.PendingPrompt
import dev.chungjungsoo.gptmobile.data.queue.PendingPromptDao
import dev.chungjungsoo.gptmobile.data.repository.ToolEventRecorder
import dev.chungjungsoo.gptmobile.data.workspace.ContextReceipt
import dev.chungjungsoo.gptmobile.data.workspace.WorkspaceRecord
import dev.chungjungsoo.gptmobile.data.workspace.WorkspaceRepository
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Collects what the user can export about one conversation. It changes nothing. */
internal class ConversationDebugRecords(
    private val persistence: AgentPersistenceDao,
    private val runDao: AgentRunDao,
    private val toolEvents: ToolEventRecorder,
    private val workspace: WorkspaceRepository?,
    private val ledger: InvocationLedger?,
    private val budgets: CombinedTurnBudgetStore,
    private val pendingPrompts: PendingPromptDao?
) {
    suspend fun read(chatId: Int): JsonObject = withContext(Dispatchers.IO) {
        val json = Json { encodeDefaults = true }
        val receipts = workspace?.dao?.forChat(chatId).orEmpty().map { entry ->
            if (entry.kind == "context") {
                try {
                    entry.copy(payload = json.encodeToString(ContextReceipt.serializer(), workspace!!.readReceipt(entry)))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    entry.copy(title = entry.title + " · protected context unavailable")
                }
            } else if (entry.kind in setOf("github_evidence", "synthesis_checkpoint") &&
                (entry.id.startsWith("github-evidence:") || entry.id.startsWith("github-review:") || entry.id.startsWith("github-active-task:"))
            ) {
                try {
                    val payload = workspace?.protectedSynthesisCheckpoint(entry.id)
                    entry.copy(payload = payload?.toString() ?: "{\"availability\":\"Protected GitHub evidence unavailable\"}")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    entry.copy(payload = "{\"availability\":\"Protected GitHub evidence could not be read\"}")
                }
            } else {
                entry
            }
        }
        val runs = runDao.getReadableByChatId(chatId)
        val runIds = runs.map { it.runId }.toSet()
        val events = toolEvents.observeChat(chatId).first()
        val savedInvocations = ledger?.dao?.forChat(chatId).orEmpty()
        val liveInvocations = ledger?.active?.value?.values.orEmpty().filter { it.parentRunId in runIds }
        val invocations = (savedInvocations.associateBy { it.id } + liveInvocations.associateBy { it.id }).values.sortedBy { it.startedAt }
        val identifiers = (runIds + invocations.map { it.id } + events.map { it.callId }).filter { it.length >= 8 }
        val logs = if (identifiers.isEmpty()) {
            emptyList()
        } else {
            try {
                AppLogRecorder.export(structured = true)?.let { export ->
                    correlatedDiagnosticRecords({ consume -> export.bufferedReader().useLines(consume) }, identifiers, json)
                }.orEmpty()
            } catch (_: IOException) {
                emptyList()
            }
        }
        val journal = RunDiagnostics.journal?.snapshot(runIds)
        val segments = persistence.answerSegmentsForChat(chatId)
        val combinedBudgetSnapshots = runs.mapNotNull {
            CombinedAcceptedTurn.context(it.synthesisSnapshot)?.rootBudgetId
        }.distinct().mapNotNull { budgets.snapshot(it) }
        buildJsonObject {
            put("combinedBudgets", json.encodeToJsonElement(ListSerializer(CombinedBudgetSnapshot.serializer()), combinedBudgetSnapshots))
            put("answerSegments", json.encodeToJsonElement(ListSerializer(AnswerSegment.serializer()), segments))
            put(
                "segmentSourceIntegrity",
                JsonArray(
                    segments.groupBy { it.runId }.map { (runId, rows) ->
                        buildJsonObject {
                            put("runId", JsonPrimitive(runId))
                            put("verified", JsonPrimitive(runCatching { AnswerSegmentChain.text(rows, runId, rows.first().fence) }.isSuccess))
                        }
                    }
                )
            )
            journal?.let { put("runJournal", json.encodeToJsonElement(RunJournalSnapshot.serializer(), it)) }
            put(
                "runUsageReconciliation",
                JsonArray(
                    runs.map { run ->
                        val records = invocations.filter { it.parentRunId == run.runId }
                        val usage = RunTokenUsage.from(records)
                        buildJsonObject {
                            put("runId", run.runId)
                            put("scope", "cumulative_unique_invocations_including_private_passes")
                            put("measuredInputSubtotal", usage.inputTokens?.let { JsonPrimitive(it) } ?: JsonNull)
                            put("measuredOutputSubtotal", usage.outputTokens?.let { JsonPrimitive(it) } ?: JsonNull)
                            put("totalTokens", usage.totalTokens?.let { JsonPrimitive(it) } ?: JsonNull)
                            put("unmeasuredInvocations", usage.unmeasuredInvocations)
                            val estimates = records.distinctBy { it.id }.filter { it.estimated }
                            put("estimatedInvocationCount", estimates.size)
                            put("estimatedInputSubtotal", estimates.sumOf { it.inputTokens.toLong() })
                            put("estimatedOutputSubtotal", estimates.sumOf { it.outputTokens.toLong() })
                            put("estimatedUsageIncludedInMeasuredTotal", false)
                            put(
                                "advisors",
                                JsonArray(
                                    records.distinctBy { it.id }.filter { it.kind.startsWith("ultra-advisor-") }.map { advisor ->
                                        buildJsonObject {
                                            put("id", advisor.id)
                                            put("role", advisor.kind)
                                            put("outcome", advisor.status.toString())
                                        }
                                    }
                                )
                            )
                            put("invocationCount", records.map { it.id }.distinct().size)
                            put("source", "observed invocation ledger; estimated/reserved tokens excluded")
                            put("rawRunTotalsMayBeLegacy", true)
                        }
                    }
                )
            )
            put("runs", json.encodeToJsonElement(ListSerializer(AgentRun.serializer()), runs))
            put("toolEvents", json.encodeToJsonElement(ListSerializer(ToolEvent.serializer()), events))
            put("invocations", json.encodeToJsonElement(ListSerializer(ModelInvocation.serializer()), invocations))
            put("diagnosticEvents", JsonArray(logs))
            put("workspace", json.encodeToJsonElement(ListSerializer(WorkspaceRecord.serializer()), receipts))
            put("queuedPrompts", json.encodeToJsonElement(ListSerializer(PendingPrompt.serializer()), pendingPrompts?.pendingForChat(chatId).orEmpty()))
        }
    }
}
