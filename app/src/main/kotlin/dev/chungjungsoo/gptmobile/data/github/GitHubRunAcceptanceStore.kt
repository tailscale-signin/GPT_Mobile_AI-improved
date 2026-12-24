package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.database.dao.AgentPersistenceDao
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.workspace.WorkspaceRepository
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Keeps the protected receipt of one run and message fence, never the latest resumed task. */
internal class GitHubRunAcceptanceStore(
    private val persistence: AgentPersistenceDao,
    private val workspace: WorkspaceRepository?
) {
    private val temporary = linkedMapOf<String, JsonObject>()
    private val expected = ConcurrentHashMap.newKeySet<String>()

    suspend fun expect(runId: String) {
        expected.add(runId)
        val run = checkNotNull(persistence.recoveryRun(runId)) { "GITHUB_ACCEPTANCE_OWNER_CHANGED: The task run is unavailable." }
        val room = checkNotNull(persistence.getChatRoom(run.chatId)) { "GITHUB_ACCEPTANCE_OWNER_CHANGED: The task conversation is unavailable." }
        val key = GitHubRunAcceptance.key(runId, run.ownershipFence)
        val expectation = buildJsonObject {
            put("schema", "github.run-acceptance.expected.v1")
            put("run_id", runId)
            put("ownership_fence", run.ownershipFence)
        }
        if (room.isTemporary) {
            synchronized(temporary) {
                check(key in temporary || temporary.size < 128) { "GITHUB_EVIDENCE_RETENTION_INCOMPLETE: Temporary acceptance storage is full." }
                temporary.putIfAbsent(key, expectation)
            }
        } else {
            val store = checkNotNull(workspace) { "GITHUB_EVIDENCE_RETENTION_INCOMPLETE: Durable acceptance storage is unavailable." }
            if (store.protectedSynthesisCheckpoint(key) == null) store.saveProtectedSynthesisCheckpoint(key, run.chatId, runId, expectation)
            check(store.protectedSynthesisCheckpoint(key) != null) { "GITHUB_EVIDENCE_RETENTION_INCOMPLETE: The task acceptance boundary could not be saved." }
        }
    }

    suspend fun retain(runId: String, report: JsonObject) {
        // Every verified publication passes this callback. Keep the expectation
        // even if storage subsequently fails, so commit cannot fall back to chat semantics.
        expected.add(runId)
        val run = checkNotNull(persistence.recoveryRun(runId)) { "GITHUB_ACCEPTANCE_OWNER_CHANGED: The verified run no longer exists." }
        val owner = checkNotNull(persistence.recoveryMessage(run.assistantMessageId)) { "GITHUB_ACCEPTANCE_OWNER_CHANGED: The verified message no longer exists." }
        check(owner.currentRunId == runId && owner.ownershipFence == run.ownershipFence && owner.chatId == run.chatId) {
            "GITHUB_ACCEPTANCE_OWNER_CHANGED: The verified response no longer owns this message."
        }
        val designRequest = persistence.recoveryMessage(run.userMessageId)
            ?.takeIf { it.chatId == run.chatId }?.content
            ?.takeIf { it.startsWith("Implement the selected GitHub design features") }
        val value = withContext(Dispatchers.Default) {
            GitHubRunAcceptance.capture(report, runId, run.ownershipFence, run.chatId, run.assistantMessageId, designRequest)
        }
        val key = GitHubRunAcceptance.key(runId, run.ownershipFence)
        val room = checkNotNull(persistence.getChatRoom(run.chatId)) { "GITHUB_ACCEPTANCE_OWNER_CHANGED: The verified conversation no longer exists." }
        if (room.isTemporary) {
            synchronized(temporary) {
                check(key in temporary || temporary.size < 128) { "GITHUB_EVIDENCE_RETENTION_INCOMPLETE: Temporary run acceptance storage is full." }
                temporary[key] = value
            }
            return
        }
        val store = checkNotNull(workspace) { "GITHUB_EVIDENCE_RETENTION_INCOMPLETE: Durable run acceptance storage is unavailable." }
        store.saveProtectedSynthesisCheckpoint(key, run.chatId, runId, value)
        check(store.protectedSynthesisCheckpoint(key) == value) {
            "GITHUB_EVIDENCE_RETENTION_INCOMPLETE: The run acceptance receipt could not be retained."
        }
    }

    suspend fun readForCommit(runId: String, message: MessageV2, completing: Boolean): GitHubRunAcceptance.CommitEvidence = try {
        val key = GitHubRunAcceptance.key(runId, message.ownershipFence)
        withContext(Dispatchers.Default) {
            GitHubRunAcceptance.readForCommit(
                runId,
                message.ownershipFence,
                message.chatId,
                message.id,
                message.content,
                expectedInMemory = runId in expected,
                recordExists = { workspace?.dao?.get(key) != null },
                load = {
                    synchronized(temporary) { temporary[key] }
                        ?: workspace?.protectedSynthesisCheckpoint(key)
                }
            )
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        AppLogRecorder.record("Agent", "RUN_ACCEPTANCE_UNAVAILABLE · runId=$runId · reason=${failure.javaClass.simpleName}", "W")
        if (completing) throw IllegalStateException("GITHUB_EVIDENCE_RETENTION_INCOMPLETE: The run acceptance identity or payload could not be read before completion.", failure)
        GitHubRunAcceptance.CommitEvidence(runId in expected, null)
    }

    /** The run committed; its in-memory receipt has no further reader. */
    fun settle(runId: String, ownershipFence: Long) {
        expected.remove(runId)
        synchronized(temporary) { temporary.remove(GitHubRunAcceptance.key(runId, ownershipFence)) }
    }
}
