package dev.chungjungsoo.gptmobile.data.database.dao

import android.app.Application
import androidx.room.Room
import dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantRevision
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.voice.VoiceMessageIdentity
import dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackObservation
import dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackOutcome
import dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackReceipt
import dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackReceipts
import dev.chungjungsoo.gptmobile.data.voice.VoiceRevisionInsertion
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VoicePlaybackReceiptPersistenceTest {
    @Test fun receiptAppendedAfterCheckpointReadSurvivesStreamingAndTerminalPublication() = runBlocking {
        withDatabase { db ->
            val run = seed(db)
            val dao = db.agentPersistenceDao()
            val before = requireNotNull(dao.rawRecoveryMessage(3))
            val interrupted = receipt(before, complete = false)
            assertTrue(dao.recordVoicePlayback(interrupted))
            val streamed = before.copy(content = before.content + " More written words.")
            assertTrue(dao.commitRunningMessageCheckpoint(streamed, before, null))
            val saved = requireNotNull(dao.rawRecoveryMessage(3))
            assertEquals(streamed.content, saved.content)
            assertEquals(interrupted, saved.timeline.single().voicePlayback)
            val next = receipt(saved, attempt = "00000000-0000-0000-0000-000000000002")
            assertTrue(dao.recordVoicePlayback(next))
            assertTrue(dao.commitFinishedMessage(saved.copy(timeline = emptyList()), run.runId, AgentRunStatus.COMPLETED, 10, null, saved, null))
            val final = requireNotNull(dao.rawRecoveryMessage(3))
            assertEquals(streamed.content, final.content)
            assertEquals(listOf(interrupted, next), final.timeline.mapNotNull { it.voicePlayback })
            assertEquals(AgentRunStatus.COMPLETED, dao.recoveryRun(run.runId)?.status)
        }
    }

    @Test fun concurrentBodyOrOtherMetadataChangesStillRejectTheStaleCheckpoint() = runBlocking {
        withDatabase { db ->
            seed(db)
            val dao = db.agentPersistenceDao()
            val before = requireNotNull(dao.rawRecoveryMessage(3))
            assertTrue(dao.recordVoicePlayback(receipt(before)))
            val edited = requireNotNull(dao.rawRecoveryMessage(3)).copy(thoughts = "Concurrent metadata")
            db.messageDao().editMessages(edited)
            assertFalse(dao.commitRunningMessageCheckpoint(before.copy(content = "Late answer"), before, null))
            assertEquals(edited, dao.rawRecoveryMessage(3))
        }
    }

    @Test fun staleRevisionAndRunCannotRebindALatePlaybackCallback() = runBlocking {
        withDatabase { db ->
            seed(db)
            val dao = db.agentPersistenceDao()
            val before = requireNotNull(dao.rawRecoveryMessage(3))
            val delayed = receipt(before)
            val replaced = before.copy(content = "New answer.", currentRunId = "new-run", ownershipFence = 8, revisions = listOf(AssistantRevision(before.content, createdAt = 1, runId = before.currentRunId)))
            db.messageDao().editMessages(replaced)
            assertFalse(dao.recordVoicePlayback(delayed))
            val owner = requireNotNull(VoicePlaybackReceipts.owner(replaced, VoiceMessageIdentity(3, "voice-run", 0)))
            assertTrue(dao.recordVoicePlayback(delayed.copy(owner = owner)))
            val saved = requireNotNull(dao.rawRecoveryMessage(3))
            assertTrue(saved.timeline.isEmpty())
            assertEquals(before.content, saved.revisions.single().content)
            assertEquals(owner, saved.revisions.single().timeline.single().voicePlayback?.owner)
            db.messageDao().editMessages(saved.copy(revisions = listOf(saved.revisions.single().copy(content = "Edited historical answer"))))
            assertFalse(dao.recordVoicePlayback(delayed.copy(owner = owner, attemptId = "00000000-0000-0000-0000-000000000002")))
        }
    }

    @Test fun compactCombinedManifestKeepsItsImmutableBodyWhenDeliveryMetadataArrivesLater() = runBlocking {
        withDatabase { db ->
            val run = seed(db)
            val dao = db.agentPersistenceDao()
            val before = requireNotNull(dao.rawRecoveryMessage(3))
            val full = before.copy(content = "A long written answer with preserved details. ".repeat(100))
            val staged = requireNotNull(CombinedDocuments.stage(dao, full, run, "WRITING", force = true))
            assertTrue(dao.commitRunningMessageCheckpoint(full, before, staged))
            val compact = requireNotNull(dao.rawRecoveryMessage(3))
            val manifest = requireNotNull(compact.combinedManifest)
            val observed = receipt(full)
            assertTrue(dao.recordVoicePlayback(observed))
            val retained = requireNotNull(dao.rawRecoveryMessage(3))
            assertEquals(compact.content, retained.content)
            assertEquals(manifest, retained.combinedManifest)
            assertEquals(staged.manifest.bodyDigest, dao.combinedFinalManifest(manifest.id)?.bodyDigest)
            val materialized = CombinedDocuments.resolve(dao, retained)
            assertEquals(full.content, materialized.content)
            assertEquals(listOf(observed), materialized.timeline.mapNotNull { it.voicePlayback })
            assertFalse(dao.recordVoicePlayback(observed.copy(owner = observed.owner.copy(runId = "foreign"))))
        }
    }

    @Test fun temporaryPrivateConversationOwnsTheReceiptAndDeletionCannotRecreateIt() = runBlocking {
        withDatabase { db ->
            seed(db, temporary = true)
            val dao = db.agentPersistenceDao()
            val message = requireNotNull(dao.rawRecoveryMessage(3))
            val observed = receipt(message)
            assertTrue(dao.recordVoicePlayback(observed))
            assertTrue(requireNotNull(dao.getChatRoom(1)).isTemporary)
            assertTrue(requireNotNull(dao.getChatRoom(1)).privacyModeLocked)
            dao.deleteMessages(listOf(requireNotNull(dao.rawRecoveryMessage(3))))
            assertFalse(dao.recordVoicePlayback(observed))
        }
    }

    @Test fun anOrdinaryCurrentReplyRetainsLateMetadataForItsHistoricalCombinedDocument() = runBlocking {
        withDatabase { db ->
            val run = seed(db)
            val dao = db.agentPersistenceDao()
            val before = requireNotNull(dao.rawRecoveryMessage(3))
            val full = before.copy(content = "Historical written detail. ".repeat(100))
            val staged = requireNotNull(CombinedDocuments.stage(dao, full, run, "WRITING", force = true))
            assertTrue(dao.commitRunningMessageCheckpoint(full, before, staged))
            val compact = requireNotNull(dao.rawRecoveryMessage(3))
            val current = compact.copy(
                content = "Current short answer.",
                currentRunId = "new-run",
                ownershipFence = 8,
                combinedManifest = null,
                timeline = emptyList(),
                revisions = listOf(AssistantRevision(compact.content, createdAt = 1, runId = run.runId, timeline = compact.timeline, combinedManifest = compact.combinedManifest))
            )
            db.messageDao().editMessages(current)
            val owner = requireNotNull(VoicePlaybackReceipts.owner(current, VoiceMessageIdentity(3, run.runId, 0)))
            val observation = receipt(full).copy(owner = owner)
            assertTrue(dao.recordVoicePlayback(observation))
            val raw = requireNotNull(dao.rawRecoveryMessage(3))
            assertEquals(current.content, raw.content)
            assertEquals(compact.content, raw.revisions.single().content)
            val restored = CombinedDocuments.resolve(dao, raw)
            assertEquals(full.content, restored.revisions.single().content)
            assertEquals(listOf(observation), restored.revisions.single().timeline.mapNotNull { it.voicePlayback })
            assertTrue(requireNotNull(VoicePlaybackReceipts.contextSummary(restored.copy(activeRevisionIndex = 0))).contains("stopped before completion"))
        }
    }

    @Test fun regeneratingACompactDocumentPreservesItsFullBodyReceiptWithoutRestoringTheClearedCurrentAnswer() = runBlocking {
        withDatabase { db ->
            val run = seed(db)
            val dao = db.agentPersistenceDao()
            val before = requireNotNull(dao.rawRecoveryMessage(3))
            val full = before.copy(content = "Long answer retained before regeneration. ".repeat(100))
            val staged = requireNotNull(CombinedDocuments.stage(dao, full, run, "WRITING", force = true))
            assertTrue(dao.commitRunningMessageCheckpoint(full, before, staged))
            assertTrue(dao.recordVoicePlayback(receipt(full)))
            val compact = requireNotNull(dao.rawRecoveryMessage(3))
            val next = compact.copy(
                content = "",
                thoughts = "",
                timeline = emptyList(),
                currentRunId = null,
                ownershipFence = 8,
                revisions = listOf(AssistantRevision(compact.content, createdAt = 2, runId = run.runId, timeline = compact.timeline, combinedManifest = compact.combinedManifest))
            )
            dao.updateMessage(next, VoiceRevisionInsertion.PREPEND)
            val raw = requireNotNull(dao.rawRecoveryMessage(3))
            assertEquals("", raw.content)
            assertEquals(null, raw.combinedManifest)
            assertEquals(compact.content, raw.revisions.single().content)
            val restored = CombinedDocuments.resolve(dao, raw)
            assertEquals(full.content, restored.revisions.single().content)
            val retained = requireNotNull(restored.revisions.single().timeline.single { it.voicePlayback != null }.voicePlayback)
            assertEquals(0, retained.owner.revision)
            assertEquals(1, retained.owner.revisionCount)
            assertEquals(receipt(full).sourceDigest, retained.sourceDigest)
        }
    }

    private fun database() = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDatabaseV2::class.java).build()
    private inline fun <T> withDatabase(action: (ChatDatabaseV2) -> T): T {
        val db = database()
        return try {
            action(db)
        } finally {
            db.close()
        }
    }
    private suspend fun seed(db: ChatDatabaseV2, temporary: Boolean = false): AgentRun {
        db.chatRoomDao().addChatRoom(ChatRoomV2(id = 1, title = "Voice", enabledPlatform = listOf("p"), activePlatform = listOf("p"), isTemporary = temporary, privacyModeLocked = temporary))
        db.messageDao().addMessages(
            MessageV2(id = 2, chatId = 1, content = "Prompt", platformType = null),
            MessageV2(id = 3, chatId = 1, content = "One two three.", platformType = "p", linkedMessageId = 2, currentRunId = "voice-run", ownershipFence = 7)
        )
        return AgentRun("voice-run", 1, 2, 3, "p", "CUSTOM", "model", AgentRunStatus.RUNNING, ownershipFence = 7).also { db.agentRunDao().upsert(it) }
    }

    private fun receipt(message: MessageV2, complete: Boolean = true, attempt: String = "00000000-0000-0000-0000-000000000001") = requireNotNull(
        VoicePlaybackReceipt.create(
            VoicePlaybackObservation(
                requireNotNull(VoicePlaybackReceipts.owner(message, VoiceMessageIdentity(message.id, requireNotNull(message.currentRunId)))), attempt,
                VoicePlaybackOutcome.INTERRUPTED, "user_stop_speaking", message.content, complete, null, null, null, null, null, null
            )
        )
    )
}
