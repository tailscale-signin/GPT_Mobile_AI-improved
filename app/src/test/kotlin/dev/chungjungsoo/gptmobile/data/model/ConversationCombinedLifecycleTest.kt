package dev.chungjungsoo.gptmobile.data.model

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ResponseDetail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationCombinedLifecycleTest {
    private val original = AppFeatureSettings(conversationCombined = mapOf(4 to ConversationCombinedSettings(effort = 100, creativity = 0.7f)), conversationIdentities = mapOf(4 to "source"))

    @Test fun duplicateCopiesPolicyAndUsesANewStableIdentityIdempotently() {
        val copied = ConversationCombinedLifecycle.copy(original, 4, 5)
        assertEquals(original.conversationCombined[4], copied.conversationCombined[5])
        assertNotEquals(copied.conversationIdentities[4], copied.conversationIdentities[5])
        assertEquals(copied, ConversationCombinedLifecycle.copy(copied, 4, 5))
    }

    @Test fun adoptionChecksDraftIdentityAndCannotCopyAnotherUnsavedChat() {
        val draft = original.copy(conversationIdentities = mapOf(-20 to "draft-a", -21 to "draft-b"), conversationCombined = mapOf(-20 to ConversationCombinedSettings(effort = 75), -21 to ConversationCombinedSettings(effort = 0)))
        assertTrue(runCatching { ConversationCombinedLifecycle.adopt(draft, -20, 8, "draft-b") }.isFailure)
        val adopted = ConversationCombinedLifecycle.adopt(draft, -20, 8, "draft-a")
        assertEquals(75, adopted.conversationCombined.getValue(8).effort)
        assertEquals(0, adopted.conversationCombined.getValue(-21).effort)
        assertFalse(-20 in adopted.conversationCombined)
        assertEquals(adopted, ConversationCombinedLifecycle.adopt(adopted, -20, 8, "draft-a"))
    }

    @Test fun staleSaveDoesNotOverwriteNewerRevisionOrOtherFeatureChanges() {
        val saved = ConversationCombinedLifecycle.save(original.copy(edgeFades = false), 4, ConversationCombinedSettings(effort = 0), 0)
        assertEquals(1L, saved.conversationCombined.getValue(4).revision)
        assertFalse(saved.edgeFades)
        assertTrue(runCatching { ConversationCombinedLifecycle.save(saved, 4, ConversationCombinedSettings(effort = 75), 0) }.isFailure)
    }

    @Test fun interruptedDeletionFinishesOnlyForMissingIdentity() {
        val pending = ConversationCombinedLifecycle.prepareDeletion(original, 4)
        val canceled = ConversationCombinedLifecycle.recoverDeletions(pending, setOf(4))
        assertEquals(original, canceled)
        val deleted = ConversationCombinedLifecycle.recoverDeletions(pending, emptySet())
        assertTrue(deleted.conversationCombined.isEmpty())
        assertTrue(deleted.conversationIdentities.isEmpty())
        val reused = pending.copy(conversationIdentities = mapOf(4 to "new-room"))
        assertTrue(4 in ConversationCombinedLifecycle.delete(reused, 4).conversationCombined)
    }

    @Test fun composerEffortEditorCannotApplyToAnotherRoomOrDuringAdmission() {
        val saved = IntelligenceComposerOwner(4, "source", false)
        val draft = IntelligenceComposerOwner(0, "draft", false)
        val temporary = IntelligenceComposerOwner(0, "temporary", true)
        for (owner in listOf(saved, draft, temporary)) {
            assertTrue(owner.canApply(owner.copy(), ready = true, preparingSend = false))
            assertFalse(owner.canApply(owner, ready = false, preparingSend = false))
            assertFalse(owner.canApply(owner, ready = true, preparingSend = true))
            assertFalse(owner.canApply(owner.copy(identity = "replacement"), ready = true, preparingSend = false))
            assertFalse(owner.canApply(owner.copy(chatId = owner.chatId + 1), ready = true, preparingSend = false))
            assertFalse(owner.canApply(owner.copy(temporary = !owner.temporary), ready = true, preparingSend = false))
        }
        val unknown = saved.copy(identity = "")
        assertFalse(unknown.canApply(unknown, ready = true, preparingSend = false))
    }

    @Test fun effortSaveRejectsDeletedReusedAndPendingDeletionIdentities() {
        val saved = ConversationCombinedLifecycle.saveIntelligenceEffort(original, 4, "source", IntelligenceEffort.DEEP)
        assertEquals(IntelligenceEffort.DEEP, saved.conversationIntelligenceEffort[4])
        assertEquals(original, saved.copy(conversationIntelligenceEffort = emptyMap()))
        val pending = ConversationCombinedLifecycle.prepareDeletion(saved, 4)
        val deleted = ConversationCombinedLifecycle.delete(pending, 4)
        val reused = deleted.copy(conversationIdentities = mapOf(4 to "replacement"))
        for (state in listOf(pending, deleted, reused)) {
            assertTrue(runCatching { ConversationCombinedLifecycle.saveIntelligenceEffort(state, 4, "source", IntelligenceEffort.PRO) }.isFailure)
        }
        assertFalse(4 in deleted.conversationIntelligenceEffort)
        assertEquals(
            IntelligenceEffort.FAST,
            ConversationCombinedLifecycle.saveIntelligenceEffort(reused, 4, "replacement", IntelligenceEffort.FAST).conversationIntelligenceEffort[4]
        )
    }

    @Test fun composerAppliesLengthAndEffortTogetherAndCanRestoreTheProfileDefault() {
        val selected = ConversationCombinedLifecycle.saveComposerSettings(original, 4, "source", IntelligenceEffort.PRO, ResponseDetail.CONCISE)
        assertEquals(IntelligenceEffort.PRO, selected.conversationIntelligenceEffort[4])
        assertEquals(ResponseDetail.CONCISE, selected.conversationAnswerDetail[4])
        val reset = ConversationCombinedLifecycle.saveComposerSettings(selected, 4, "source", null, ResponseDetail.DETAILED)
        assertFalse(4 in reset.conversationIntelligenceEffort)
        assertEquals(ResponseDetail.DETAILED, reset.conversationAnswerDetail[4])
        assertEquals(null, ConversationCombinedLifecycle.restoreIntelligenceEffort(reset, 0, false, ConversationCombinedLifecycle.DRAFT_PROFILE_DEFAULT))
        assertTrue(runCatching { ConversationCombinedLifecycle.saveComposerSettings(selected, 4, "stale", null, ResponseDetail.NORMAL) }.isFailure)
        val deleting = ConversationCombinedLifecycle.prepareDeletion(selected, 4)
        assertTrue(runCatching { ConversationCombinedLifecycle.saveComposerSettings(deleting, 4, "source", null, ResponseDetail.NORMAL) }.isFailure)
    }

    @Test fun effortRestoreSeparatesSavedLegacyDraftAndTemporaryRooms() {
        for (effort in IntelligenceEffort.entries) {
            val state = original.copy(conversationIntelligenceEffort = mapOf(4 to effort))
            assertEquals(effort, ConversationCombinedLifecycle.restoreIntelligenceEffort(state, 4, false, "PRO"))
            assertEquals(effort, ConversationCombinedLifecycle.restoreIntelligenceEffort(state, 0, false, effort.name))
            assertEquals(null, ConversationCombinedLifecycle.restoreIntelligenceEffort(state, 5, false, effort.name))
            assertEquals(IntelligenceEffort.BALANCED, ConversationCombinedLifecycle.restoreIntelligenceEffort(state, 4, true, effort.name))
            assertEquals(IntelligenceEffort.BALANCED, ConversationCombinedLifecycle.restoreIntelligenceEffort(state, 0, true, effort.name))
        }
        assertEquals(IntelligenceEffort.BALANCED, ConversationCombinedLifecycle.restoreIntelligenceEffort(original, 0, false, "unknown"))
    }

    @Test fun automaticLengthResetSurvivesFeatureJsonMergeAndKeepsOtherRoomsExplicitChoices() {
        val raw = """{"conversationIdentities":{"4":"source","5":"other"},"conversationAnswerDetail":{"4":"CONCISE","5":"DETAILED"},"deferredConversationAnswerDetail":{"source":"DETAILED","other":"CONCISE"},"futureGlobal":{"keep":1}}"""
        val previous = FeatureSettingsJson.decode(raw)
        val reset = ConversationCombinedLifecycle.saveComposerSettings(previous, 4, "source", IntelligenceEffort.PRO, null)
        val merged = FeatureSettingsJson.merge(raw, previous, reset)
        val restored = FeatureSettingsJson.decode(merged)
        assertEquals(null, ConversationCombinedLifecycle.restoreAnswerDetail(restored, 4, false, "CONCISE"))
        assertEquals(ResponseDetail.DETAILED, ConversationCombinedLifecycle.restoreAnswerDetail(restored, 5, false, null))
        assertEquals(IntelligenceEffort.PRO, restored.conversationIntelligenceEffort[4])
        assertEquals(mapOf("other" to "CONCISE"), restored.deferredConversationAnswerDetail)
        assertTrue(merged.contains("\"futureGlobal\":{\"keep\":1}"))
    }

    @Test fun effortCopyInheritsEveryLevelForNewIdentityAndNeverOverwritesOnRetry() {
        for (effort in IntelligenceEffort.entries) {
            for (source in listOf(original, original.copy(conversationCombined = emptyMap()))) {
                val configured = source.copy(conversationIntelligenceEffort = mapOf(4 to effort))
                val copied = ConversationCombinedLifecycle.copy(configured, 4, 5)
                assertEquals(effort, copied.conversationIntelligenceEffort[4])
                assertEquals(effort, copied.conversationIntelligenceEffort[5])
                assertNotEquals(copied.conversationIdentities[4], copied.conversationIdentities[5])
                val changed = copied.copy(conversationIntelligenceEffort = mapOf(4 to effort, 5 to IntelligenceEffort.PRO))
                assertEquals(changed, ConversationCombinedLifecycle.copy(changed, 4, 5))
            }
        }
    }

    @Test fun effortCopyPreservesLegacyAndDoesNotInheritFromPendingDeletionOrIntoExistingIdentity() {
        val legacy = ConversationCombinedLifecycle.copy(original, 4, 5)
        assertFalse(5 in legacy.conversationIntelligenceEffort)
        val configured = original.copy(conversationIntelligenceEffort = mapOf(4 to IntelligenceEffort.DEEP))
        val deleting = ConversationCombinedLifecycle.prepareDeletion(configured, 4)
        assertFalse(5 in ConversationCombinedLifecycle.copy(deleting, 4, 5).conversationIntelligenceEffort)
        val targetDeleting = ConversationCombinedLifecycle.prepareDeletion(configured, 5)
        assertFalse(5 in ConversationCombinedLifecycle.copy(targetDeleting, 4, 5).conversationIntelligenceEffort)
        val existing = configured.copy(conversationIdentities = mapOf(4 to "source", 5 to "destination"))
        assertFalse(5 in ConversationCombinedLifecycle.copy(existing, 4, 5).conversationIntelligenceEffort)
        val selected = configured.copy(conversationIntelligenceEffort = mapOf(4 to IntelligenceEffort.DEEP, 5 to IntelligenceEffort.FAST))
        assertEquals(IntelligenceEffort.FAST, ConversationCombinedLifecycle.copy(selected, 4, 5).conversationIntelligenceEffort[5])
    }

    @Test fun invalidTemporaryAndDuplicateIdentitiesAreRejected() {
        assertTrue(runCatching { ConversationCombinedLifecycle.ensureIdentity(original, 0, "zero") }.isFailure)
        assertTrue(runCatching { ConversationCombinedLifecycle.ensureIdentity(original, 5, "source") }.isFailure)
    }

    @Test fun explicitEffortSelectionRetiresOnlyItsOwnDeferredChoice() {
        val pending = original.copy(deferredConversationIntelligenceEffort = mapOf("source" to "PRO", "unrelated" to "DEEP"))
        val saved = ConversationCombinedLifecycle.saveIntelligenceEffort(pending, 4, "source", IntelligenceEffort.FAST)
        assertEquals(mapOf(4 to IntelligenceEffort.FAST), saved.conversationIntelligenceEffort)
        assertEquals(mapOf("unrelated" to "DEEP"), saved.deferredConversationIntelligenceEffort)
    }

    @Test fun deletionRemovesDeferredEffortButAStaleDeletionCannotEraseTheNewOwner() {
        val configured = original.copy(
            conversationIntelligenceEffort = mapOf(4 to IntelligenceEffort.PRO),
            deferredConversationIntelligenceEffort = mapOf("source" to "PRO", "replacement" to "FAST")
        )
        val pending = ConversationCombinedLifecycle.prepareDeletion(configured, 4)
        val deleted = ConversationCombinedLifecycle.delete(pending, 4)
        assertTrue(deleted.conversationIntelligenceEffort.isEmpty())
        assertEquals(mapOf("replacement" to "FAST"), deleted.deferredConversationIntelligenceEffort)
        val reused = pending.copy(conversationIdentities = mapOf(4 to "replacement"), conversationIntelligenceEffort = mapOf(4 to IntelligenceEffort.FAST))
        val recovered = ConversationCombinedLifecycle.delete(reused, 4)
        assertEquals(reused.conversationIntelligenceEffort, recovered.conversationIntelligenceEffort)
        assertEquals(reused.deferredConversationIntelligenceEffort, recovered.deferredConversationIntelligenceEffort)
        assertTrue(recovered.combinedSettingsDeletions.isEmpty())
    }

    @Test fun deferredEffortRemovalSurvivesFeatureJsonMergeAndPreservesFutureFields() {
        val raw = """{"conversationIdentities":{"4":"source"},"deferredConversationIntelligenceEffort":{"source":"FUTURE_EFFORT","unrelated":"DEEP"},"futureGlobal":{"keep":1}}"""
        val previous = FeatureSettingsJson.decode(raw)
        val deleted = ConversationCombinedLifecycle.delete(ConversationCombinedLifecycle.prepareDeletion(previous, 4), 4)
        val merged = FeatureSettingsJson.merge(raw, previous, deleted)
        assertEquals(mapOf("unrelated" to "DEEP"), FeatureSettingsJson.decode(merged).deferredConversationIntelligenceEffort)
        assertTrue(merged.contains("\"futureGlobal\":{\"keep\":1}"))
    }

    @Test fun explicitDetailSelectionRetiresOnlyItsOwnDeferredChoice() {
        val pending = original.copy(deferredConversationAnswerDetail = mapOf("source" to "FUTURE_DETAIL", "other" to "DETAILED"))
        val saved = ConversationCombinedLifecycle.saveAnswerDetail(pending, 4, "source", ResponseDetail.CONCISE)
        assertEquals(mapOf(4 to ResponseDetail.CONCISE), saved.conversationAnswerDetail)
        assertEquals(mapOf("other" to "DETAILED"), saved.deferredConversationAnswerDetail)
        assertTrue(runCatching { ConversationCombinedLifecycle.saveAnswerDetail(pending, 4, "other", ResponseDetail.DETAILED) }.isFailure)
        val deleting = ConversationCombinedLifecycle.prepareDeletion(saved, 4)
        assertTrue(runCatching { ConversationCombinedLifecycle.saveAnswerDetail(deleting, 4, "source", ResponseDetail.DETAILED) }.isFailure)
    }

    @Test fun deletionCleansDeferredDetailWithoutErasingAReusedConversationsPreference() {
        val configured = original.copy(
            conversationAnswerDetail = mapOf(4 to ResponseDetail.DETAILED),
            deferredConversationAnswerDetail = mapOf("source" to "DETAILED", "replacement" to "CONCISE")
        )
        val pending = ConversationCombinedLifecycle.prepareDeletion(configured, 4)
        val deleted = ConversationCombinedLifecycle.delete(pending, 4)
        assertTrue(deleted.conversationAnswerDetail.isEmpty())
        assertEquals(mapOf("replacement" to "CONCISE"), deleted.deferredConversationAnswerDetail)
        val reused = pending.copy(conversationIdentities = mapOf(4 to "replacement"), conversationAnswerDetail = mapOf(4 to ResponseDetail.NORMAL))
        val recovered = ConversationCombinedLifecycle.delete(reused, 4)
        assertEquals(reused.conversationAnswerDetail, recovered.conversationAnswerDetail)
        assertEquals(reused.deferredConversationAnswerDetail, recovered.deferredConversationAnswerDetail)
        assertTrue(recovered.combinedSettingsDeletions.isEmpty())
    }

    @Test fun deferredDetailCleanupSurvivesFeatureJsonMergeAndPreservesUnrelatedFutureFields() {
        for (other in listOf("", ",\"other\":\"DETAILED\"")) {
            val raw = """{"conversationIdentities":{"4":"source"},"deferredConversationAnswerDetail":{"source":"FUTURE_DETAIL"$other},"futureGlobal":{"keep":1}}"""
            val previous = FeatureSettingsJson.decode(raw)
            val deleted = ConversationCombinedLifecycle.delete(ConversationCombinedLifecycle.prepareDeletion(previous, 4), 4)
            val merged = FeatureSettingsJson.merge(raw, previous, deleted)
            val expected = if (other.isEmpty()) emptyMap() else mapOf("other" to "DETAILED")
            assertEquals(expected, FeatureSettingsJson.decode(merged).deferredConversationAnswerDetail)
            assertTrue(merged.contains("\"futureGlobal\":{\"keep\":1}"))
        }
    }
}
