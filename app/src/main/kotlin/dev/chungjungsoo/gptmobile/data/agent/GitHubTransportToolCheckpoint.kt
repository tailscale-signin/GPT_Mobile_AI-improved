package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.GitHubExecutionLedger
import dev.chungjungsoo.gptmobile.data.network.GitHubTransportCheckpoint
import dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary
import java.io.File
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Reopen the settled journal of an owned tool wait without renewing its task identity. */
internal object GitHubTransportToolCheckpoint {
    suspend fun resolve(
        directory: File,
        chatId: Int,
        scope: String,
        expected: GitHubTransportCheckpoint,
        checkpoint: JsonObject?,
        persistent: Boolean,
        nowMillis: Long = System.currentTimeMillis()
    ): GitHubProviderToolCheckpoint.Resolved {
        fun requireBoundary(valid: Boolean, reason: String, code: String = "PROVIDER_WAIT_CHECKPOINT_CHANGED") {
            if (!valid) {
                throw ProviderRecoveryFailure(
                    code,
                    original = checkpoint?.takeIf(expected::matches)?.let(ProviderRecoveryFailure::interruption),
                    correlation = buildJsonObject {
                        put("checkpoint_binding", expected.binding)
                        put("checkpoint_digest", expected.digest)
                        put("checkpoint_mismatch_reason", reason)
                    }
                )
            }
        }
        requireBoundary(persistent && scope.startsWith("$chatId:"), "TOOL_BINDING_CHANGED")
        requireBoundary(checkpoint != null && expected.matches(checkpoint), if (checkpoint == null) "MISSING_CHECKPOINT" else "DIGEST_CHANGED")
        requireBoundary(!expected.expired(nowMillis), "RESUME_DISALLOWED")
        val saved = requireNotNull(checkpoint)
        val binding = (saved["tool_checkpoint_binding"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        val digest = (saved["tool_journal_digest"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        requireBoundary(binding.startsWith("$scope:") && binding.length in (scope.length + 2)..4096, "TOOL_BINDING_CHANGED")
        requireBoundary(digest.matches(Regex("[a-f0-9]{64}")), "EVIDENCE_DIGEST_INVALID")
        val journal = ToolBatchCheckpoint.forTurn(directory, chatId, binding, persistent = true)
        // Every result must still be settled before accepting either the original
        // boundary or the single exact read that its claimed wake could complete.
        val receipts = journal.providerWaitReceipts()
        val observedDigest = GitHubProviderReplayEvidence.journalDigest(receipts)
        requireBoundary(observedDigest != null, "TOOL_JOURNAL_CHANGED")
        if (observedDigest != digest) {
            val wake = savedRead(saved)
            requireBoundary(wake != null, "TOOL_JOURNAL_CHANGED")
            val call = requireNotNull(wake)
            val retryAt = (saved["retry_not_before_ms"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
            requireBoundary(retryAt != null && retryAt > 0 && nowMillis >= retryAt, "RESUME_DISALLOWED")
            val appended = receipts.singleOrNull { it.callId == call.callId }
            requireBoundary(appended != null && !appended.requiresReconciliation && appended.invocationFingerprint == ToolHandoffReceipt.fingerprint(call), "TOOL_JOURNAL_CHANGED")
            requireBoundary(GitHubProviderReplayEvidence.journalDigest(receipts.filterNot { it.callId == call.callId }) == digest, "TOOL_JOURNAL_CHANGED")
            // Bind the current journal while hydrating its call. A changed
            // execution envelope cannot borrow an intact original fingerprint.
            val fenced = ToolBatchCheckpoint.forTurn(directory, chatId, binding, persistent = true, expectedProviderJournalDigest = observedDigest)
            val snapshot = fenced.recoverySnapshot()
            val completed = snapshot.completedExchanges.flatMap { it.calls }.singleOrNull { it.callId == call.callId }
            requireBoundary(completed != null && completed.name == call.name && completed.arguments == call.arguments && ToolHandoffReceipt.fingerprint(completed) == ToolHandoffReceipt.fingerprint(call), "TOOL_JOURNAL_CHANGED")
            val result = snapshot.completedExchanges.flatMap { it.results }.single { it.callId == call.callId }
            val state = GitHubExecutionLedger.receiptState(
                buildJsonObject {
                    put("success", !result.isError)
                    put("dispatched", result.dispatched)
                    result.errorCode?.let { put("error_code", it) }
                    result.executionReceipt?.let { put("execution", it) }
                }
            )
            requireBoundary(state in setOf(GitHubExecutionLedger.ReceiptState.COMPLETED, GitHubExecutionLedger.ReceiptState.FAILED, GitHubExecutionLedger.ReceiptState.PRECHECK_REJECTED) && result.executionReceipt?.get("phase") != JsonPrimitive("DISPATCHED"), "TOOL_OUTCOME_UNKNOWN", "PROVIDER_WAIT_OUTCOME_UNKNOWN")
        }
        // The runner must fence the accepted full journal, including the already
        // consumed read, so a restart neither replays it nor rejects its receipt.
        return GitHubProviderToolCheckpoint.Resolved(binding, null, requireNotNull(observedDigest))
    }

    private fun savedRead(checkpoint: JsonObject): ProviderEvent.ToolCall? {
        val row = checkpoint["call"] as? JsonObject ?: return null
        val id = (row["call_id"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        val name = (row["tool"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        val arguments = row["arguments"] as? JsonObject ?: return null
        if (!id.startsWith("transport-wake-") ||
            name.isBlank() ||
            "view_cursor" in arguments ||
            !GitHubAuthorizationBoundary.isReplayableRead(name, arguments) ||
            GitHubAuthorizationBoundary.isBranchSelection(name, arguments)
        ) {
            return null
        }
        return ProviderEvent.ToolCall(id, name, arguments)
    }
}
