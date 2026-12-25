package dev.chungjungsoo.gptmobile.data.voice

import dev.chungjungsoo.gptmobile.data.database.entity.AssistantRevision
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedManifestReference
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.rebuildAssistantTimelineForEdit
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicePlaybackReceiptsTest {
    @Test fun playbackIsAnAdditiveNoticeAndOldTimelineSerializationIsUnchanged() {
        val original = message()
        val receipt = receipt(original)
        val next = requireNotNull(VoicePlaybackReceipts.append(original, receipt))
        assertEquals(original.content, next.content)
        assertEquals(receipt, next.timeline.single().voicePlayback)
        assertTrue(next.timeline.single().content.startsWith("Speech playback stopped"))
        assertFalse(Json { encodeDefaults = true }.encodeToString(AssistantTimelineItem(AssistantTimelineItemType.TEXT, "old")).contains("voicePlayback"))
        assertEquals(next, VoicePlaybackReceipts.append(next, receipt))
        assertNull(VoicePlaybackReceipts.append(next, receipt.copy(outcome = VoicePlaybackOutcome.COMPLETED)))
    }

    @Test fun staleChatRunFenceBodyAndRevisionAreRejectedWithoutChangingTheWrittenAnswer() {
        val source = message()
        val receipt = receipt(source)
        for (other in listOf(source.copy(chatId = 2), source.copy(id = 9), source.copy(currentRunId = "new"), source.copy(ownershipFence = 8), source.copy(content = "Changed answer."), source.copy(platformType = null))) {
            assertNull(VoicePlaybackReceipts.append(other, receipt))
        }
        assertNull(VoicePlaybackReceipts.append(source, receipt.copy(owner = receipt.owner.copy(revision = 0))))
        assertNull(VoicePlaybackReceipts.owner(source, VoiceMessageIdentity(3, "foreign")))
    }

    @Test fun anOlderStreamingCheckpointCannotEraseAValidTerminalPlaybackObservation() {
        val source = message()
        val receipt = receipt(source, complete = false)
        val saved = requireNotNull(VoicePlaybackReceipts.append(source, receipt))
        val checkpoint = source.copy(content = source.content + " More generated words.")
        val merged = VoicePlaybackReceipts.preserve(saved, checkpoint)
        assertEquals(checkpoint.content, merged.content)
        assertEquals(listOf(receipt), merged.timeline.mapNotNull { it.voicePlayback })
        assertTrue(VoicePlaybackReceipts.sameExceptPlayback(source, saved))
        assertFalse(VoicePlaybackReceipts.sameExceptPlayback(source, saved.copy(thoughts = "A concurrent edit")))
        assertFalse(VoicePlaybackReceipts.sameExceptPlayback(source, saved.copy(content = "Different body")))
        val hybrid = saved.copy(timeline = listOf(saved.timeline.single().copy(progressCheckpoint = true)))
        assertFalse(VoicePlaybackReceipts.sameExceptPlayback(source, hybrid))
        assertTrue(VoicePlaybackReceipts.preserve(saved, source.copy(content = "Replaced answer.")).timeline.isEmpty())
    }

    @Test fun historicalPlaybackBindsItsExplicitRevisionAndNeverFindsALateCallbackANewHome() {
        val source = message()
        val current = source.copy(currentRunId = "new-run", ownershipFence = 8, content = "New answer.", revisions = listOf(AssistantRevision(source.content, createdAt = 1, runId = "voice-run")))
        assertNull(VoicePlaybackReceipts.append(current, receipt(source)))
        val identity = VoiceMessageIdentity(3, "voice-run", 0)
        val owner = requireNotNull(VoicePlaybackReceipts.owner(current, identity))
        val historical = receipt(source).copy(owner = owner)
        val saved = requireNotNull(VoicePlaybackReceipts.append(current, historical))
        assertTrue(saved.timeline.isEmpty())
        assertEquals(historical, saved.revisions.single().timeline.single().voicePlayback)
        assertNull(VoicePlaybackReceipts.contextSummary(saved))
        assertTrue(requireNotNull(VoicePlaybackReceipts.contextSummary(saved.copy(activeRevisionIndex = 0))).contains("stopped before completion"))
        assertNull(VoicePlaybackReceipts.append(current.copy(revisions = listOf(current.revisions.single().copy(content = "Edited history"))), historical))
    }

    @Test fun compactProjectionAndManifestRestorationKeepOnlyBoundDeliveryMetadata() {
        val original = message().copy(content = "A long written answer. ".repeat(100))
        val materialized = requireNotNull(VoicePlaybackReceipts.append(original, receipt(original)))
        val manifest = CombinedManifestReference("manifest", "voice-run", "revision", original.content.length, 1, VoicePlaybackReceipt.digest(original.content))
        val compact = original.copy(content = original.content.take(256), combinedManifest = manifest)
        val stored = VoicePlaybackReceipts.ontoStored(materialized, compact)
        assertEquals(compact.content, stored.content)
        assertEquals(manifest, stored.combinedManifest)
        val restored = VoicePlaybackReceipts.preserve(stored, original.copy(combinedManifest = manifest.copy(materialized = true)))
        assertEquals(original.content, restored.content)
        assertEquals(materialized.timeline, restored.timeline)
        assertTrue(VoicePlaybackReceipts.preserve(stored, original.copy(currentRunId = "foreign")).timeline.isEmpty())
    }

    @Test fun editingTheAnswerCannotRetainAnUnmatchedPlaybackClaim() {
        val source = message()
        val saved = requireNotNull(VoicePlaybackReceipts.append(source, receipt(source)))
        assertTrue(rebuildAssistantTimelineForEdit(saved.timeline, "Edited answer.", "").none { it.voicePlayback != null })
        assertTrue(rebuildAssistantTimelineForEdit(saved.timeline, source.content, "").any { it.voicePlayback != null })
    }

    @Test fun identicalHistoricalBodiesCannotCopyAReceiptIntoAnotherSelectedRevision() {
        val original = message()
        val duplicate = AssistantRevision(original.content, createdAt = 1, runId = original.currentRunId)
        val source = original.copy(currentRunId = "new", content = "New answer", revisions = listOf(duplicate, duplicate))
        val owner = requireNotNull(VoicePlaybackReceipts.owner(source, VoiceMessageIdentity(3, "voice-run", 0)))
        val observed = receipt(original).copy(owner = owner)
        val saved = requireNotNull(VoicePlaybackReceipts.append(source, observed))
        val replaced = VoicePlaybackReceipts.preserve(saved, source)
        assertEquals(observed, replaced.revisions[0].timeline.single().voicePlayback)
        assertTrue(replaced.revisions[1].timeline.isEmpty())
        assertNull(VoicePlaybackReceipts.contextSummary(replaced.copy(activeRevisionIndex = 1)))
        val copied = source.copy(revisions = listOf(duplicate, duplicate.copy(timeline = saved.revisions[0].timeline)))
        assertTrue(VoicePlaybackReceipts.preserve(source, copied).revisions[1].timeline.isEmpty())
        assertNull(VoicePlaybackReceipts.append(source.copy(revisions = listOf(duplicate) + source.revisions), observed))
    }

    @Test fun anExplicitArchivePrependRebindsOnlyTheProvenPriorLocations() {
        val old = message().copy(revisions = listOf(AssistantRevision("Earlier answer.", createdAt = 1, runId = "earlier")))
        val earlierOwner = requireNotNull(VoicePlaybackReceipts.owner(old, VoiceMessageIdentity(3, "earlier", 0)))
        val earlier = receipt(old.copy(content = "Earlier answer.")).copy(owner = earlierOwner)
        val withEarlier = requireNotNull(VoicePlaybackReceipts.append(old, earlier))
        val saved = requireNotNull(VoicePlaybackReceipts.append(withEarlier, receipt(old).copy(attemptId = "00000000-0000-0000-0000-000000000002")))
        val next = old.copy(currentRunId = "new", ownershipFence = 8, content = "New answer.", revisions = listOf(AssistantRevision(old.content, createdAt = 2, runId = "voice-run")) + old.revisions)
        val retained = VoicePlaybackReceipts.preserve(saved, next)
        assertTrue(retained.timeline.isEmpty())
        assertEquals(0, retained.revisions[0].timeline.single().voicePlayback?.owner?.revision)
        assertEquals(1, retained.revisions[1].timeline.single().voicePlayback?.owner?.revision)
        assertEquals(2, retained.revisions[1].timeline.single().voicePlayback?.owner?.revisionCount)
        assertTrue(requireNotNull(VoicePlaybackReceipts.contextSummary(retained.copy(activeRevisionIndex = 1))).contains("stopped before completion"))
    }

    @Test fun ambiguousDuplicateInsertionRequiresTheCanonicalOperationsActualDirection() {
        val original = message()
        val duplicate = AssistantRevision(original.content, createdAt = 1, runId = original.currentRunId)
        val source = original.copy(currentRunId = "new", content = "New answer", revisions = listOf(duplicate))
        val owner = requireNotNull(VoicePlaybackReceipts.owner(source, VoiceMessageIdentity(3, "voice-run", 0)))
        val observed = receipt(original).copy(owner = owner)
        val saved = requireNotNull(VoicePlaybackReceipts.append(source, observed))
        val next = source.copy(revisions = listOf(duplicate, duplicate))
        assertTrue(VoicePlaybackReceipts.preserve(saved, next).revisions.all { it.timeline.isEmpty() })
        val appended = VoicePlaybackReceipts.preserve(saved, next, VoiceRevisionInsertion.APPEND)
        assertEquals(0, appended.revisions[0].timeline.single().voicePlayback?.owner?.revision)
        assertTrue(appended.revisions[1].timeline.isEmpty())
        val prepended = VoicePlaybackReceipts.preserve(saved, next, VoiceRevisionInsertion.PREPEND)
        assertTrue(prepended.revisions[0].timeline.isEmpty())
        assertEquals(1, prepended.revisions[1].timeline.single().voicePlayback?.owner?.revision)
    }

    @Test fun contextPrefixExcerptCannotSplitASupplementaryCharacter() {
        val text = "a".repeat(383) + "🙂" + " completed."
        val source = message().copy(content = text)
        val observed = requireNotNull(
            VoicePlaybackReceipt.create(
                VoicePlaybackObservation(
                    requireNotNull(VoicePlaybackReceipts.owner(source, VoiceMessageIdentity(3, "voice-run"))),
                    "00000000-0000-0000-0000-000000000001", VoicePlaybackOutcome.INTERRUPTED, "user_stop_speaking", text, true,
                    text, text.length, "audio", 1000, 0, "FORCED_ALIGNMENT"
                )
            )
        )
        val saved = requireNotNull(VoicePlaybackReceipts.append(source, observed))
        val summary = requireNotNull(VoicePlaybackReceipts.contextSummary(saved))
        assertFalse(summary.any { it.isSurrogate() })
        assertTrue(summary.contains("(excerpt)"))
    }

    private fun message() = MessageV2(id = 3, chatId = 1, content = "One two three.", platformType = "p", currentRunId = "voice-run", ownershipFence = 7)
    private fun receipt(message: MessageV2, complete: Boolean = true) = requireNotNull(
        VoicePlaybackReceipt.create(
            VoicePlaybackObservation(
                requireNotNull(VoicePlaybackReceipts.owner(message, VoiceMessageIdentity(message.id, requireNotNull(message.currentRunId)))),
                "00000000-0000-0000-0000-000000000001", VoicePlaybackOutcome.INTERRUPTED, "user_stop_speaking", message.content, complete, null, null, null, null, null, null
            )
        )
    )
}
