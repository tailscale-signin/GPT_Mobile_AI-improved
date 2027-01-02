package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.context.TextTokenEstimate
import dev.chungjungsoo.gptmobile.data.rag.FactRecall
import dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot
import dev.chungjungsoo.gptmobile.data.rag.KnowledgeEntity
import dev.chungjungsoo.gptmobile.data.rag.KnowledgeFact
import dev.chungjungsoo.gptmobile.data.rag.KnowledgeRelation
import dev.chungjungsoo.gptmobile.data.rag.MemoryDepth
import dev.chungjungsoo.gptmobile.data.rag.VaultFact
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistMemoryAccessTest {
    private val now = 200000000L
    private val item = VaultFact(
        "fact",
        KnowledgeFact(
            KnowledgeEntity("lesson", "Texturing", "PROJECT"),
            KnowledgeRelation("lesson", "USES", "granite"),
            KnowledgeEntity("granite", "Granite material", "ASSET")
        )
    )
    private val current = FactVaultSnapshot(enabled = true, facts = listOf(item))
    private val question = "Texturing materials"

    @Test fun missingProfilesAndSharingControlsGiveAnActionableState() {
        val cloudOff = current.copy(settings = current.settings.copy(allowCloudRecall = false))
        assertEquals(AssistMemoryAccess.DISCONNECTED, AssistMemoryAccess.resolve(current.copy(enabled = false), true, true, true))
        assertEquals(AssistMemoryAccess.NO_PROFILE, AssistMemoryAccess.resolve(current, false, true, true))
        assertEquals(AssistMemoryAccess.NO_GRANT, AssistMemoryAccess.resolve(current, true, false, false))
        assertEquals(AssistMemoryAccess.ON_DEVICE, AssistMemoryAccess.resolve(cloudOff, true, false, true))
        assertEquals(AssistMemoryAccess.PHONE, AssistMemoryAccess.resolve(cloudOff, true, true, true))
        assertEquals(AssistMemoryAccess.SHARED, AssistMemoryAccess.resolve(current, true, false, true))
        val chatOnly = AssistMemoryAccess.resolve(current.copy(settings = current.settings.copy(sameChatOnly = true)), true, false, true)
        assertEquals(AssistMemoryAccess.THIS_CHAT, chatOnly)
        assertTrue(chatOnly.canRecall)
        assertFalse(chatOnly.canPreview)
    }

    @Test fun previewCountsOnlyAuthorizedWholeRecordsAtEveryLevel() = runTest {
        val vault = current.copy(
            facts = listOf(
                item,
                item.copy(id = "local", localOnly = true),
                item.copy(id = "project", scope = "project:2"),
                item.copy(id = "pending", awaitingReview = true),
                item.copy(id = "replaced", supersededBy = "fact")
            )
        )
        for (level in IntelligenceEffort.entries.take(6)) {
            for (access in AssistMemoryAccess.entries) {
                val result = access.preview(vault, question, level, now)
                val ids = result.matches.map { it.id }.toSet()
                if (access.canPreview) {
                    assertTrue("Missing match at $level", "fact" in ids)
                    assertTrue(ids.all { it == "fact" || access == AssistMemoryAccess.PHONE && it == "local" })
                    assertEquals(TextTokenEstimate.estimate(FactRecall(result.matches).prefix()), result.estimatedTokens)
                    assertTrue(result.estimatedTokens <= MemoryDepth.forEffort(level).tokens)
                } else {
                    assertEquals(AssistPreview(), result)
                }
            }
            assertEquals(AssistPreview(), AssistMemoryAccess.SHARED.preview(vault.copy(settings = vault.settings.copy(allowCloudRecall = false)), question, level, now))
            val phone = AssistMemoryAccess.PHONE.preview(current.copy(facts = listOf(item.copy(localOnly = true))), question, level, now)
            assertEquals(listOf("fact"), phone.matches.map { it.id })
        }
    }

    @Test fun openPreviewRechecksScheduledChangesAndRetentionWithoutAnotherKeystroke() = runTest {
        val access = AssistMemoryAccess.SHARED
        val level = IntelligenceEffort.BALANCED
        val changed = current.copy(facts = listOf(item.copy(validUntilMillis = now + 50), item.copy(id = "new", validFromMillis = now + 50)))
        val early = access.preview(changed, question, level, now)
        assertEquals(now + 50, early.refreshAt)
        assertEquals("fact", early.matches.single().id)
        val due = access.preview(changed, question, level, now + 50)
        assertEquals("new", due.matches.single().id)
        assertNull(due.refreshAt)
        val aging = current.copy(settings = current.settings.copy(retentionDays = 1), facts = listOf(item.copy(savedAtMillis = now - 86400000L)))
        assertEquals(now + 1, access.preview(aging, question, level, now).refreshAt)
        assertEquals(AssistPreview(), access.preview(aging, question, level, now + 1))
    }
}
