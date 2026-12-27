package dev.chungjungsoo.gptmobile.data.rag

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.context.TextTokenEstimate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryDepthTest {
    private val now = 125000L
    private val settings = FactVaultSettings(maxRecall = 40, recallTokens = 8192)
    private fun fact(n: Int) = VaultFact(
        id = "fact-$n",
        fact = KnowledgeFact(
            KnowledgeEntity("lesson", "Texturing", "PROJECT"),
            KnowledgeRelation("lesson", "USES", "asset-$n"),
            KnowledgeEntity("asset-$n", "Material $n", "ASSET")
        )
    )

    @Test
    fun sixLevelsBoundWholeRecordsAndNeverWidenTheUserLimit() {
        val facts = (1..20).map(::fact)
        val limits = listOf(2 to 384, 3 to 512, 5 to 768, 7 to 1024, 10 to 1280, 12 to 1536)
        assertEquals(limits.size, IntelligenceEffort.entries.size)
        IntelligenceEffort.entries.zip(limits).forEach { (level, bounds) ->
            val depth = MemoryDepth.forEffort(level)
            assertEquals(bounds, depth.items to depth.tokens)
            val selected = MemoryRecallPolicy.select("Texturing materials", facts, settings, now = now, effort = level)
            assertTrue(level.title, selected.isNotEmpty() && selected.size <= bounds.first)
            assertTrue(level.title, TextTokenEstimate.estimate(FactRecall(selected).prefix()) <= bounds.second)
            val restricted = depth.constrain(settings.copy(maxRecall = 1, recallTokens = 160))
            assertEquals(1, restricted.maxRecall)
            assertEquals(160, restricted.recallTokens)
            assertTrue(MemoryRecallPolicy.select("Texturing", facts, restricted, effort = level).size <= 1)
        }
    }

    @Test
    fun noLevelRevivesHiddenRecordsOrUnrelatedPins() {
        val unavailable = listOf(
            fact(1).copy(awaitingReview = true),
            fact(2).copy(enabled = false),
            fact(3).copy(validUntilMillis = now),
            fact(4).copy(validFromMillis = now + 1),
            fact(5).copy(supersededBy = "revision")
        )
        for (level in IntelligenceEffort.entries) {
            assertTrue(MemoryRecallPolicy.select("Texturing", unavailable, settings, now = now, effort = level).isEmpty())
            assertTrue(MemoryRecallPolicy.select("Botanical gardens", listOf(fact(6).copy(pinned = true)), settings, effort = level).isEmpty())
            assertTrue(MemoryRecallPolicy.select("Texturing", listOf(fact(7)), settings.copy(recallEnabled = false), effort = level).isEmpty())
        }
    }

    @Test
    fun phoneOnlyNeverReachesGatewayOrRemoteEvenWithAllFeaturesEnabled() {
        val phone = fact(1).copy(localOnly = true)
        for (level in IntelligenceEffort.entries) {
            val policy = MemoryDepth.forEffort(level).constrain(settings)
            assertTrue(MemoryEligibility.accepts(phone, policy, 1, 1, true, true, now))
            assertFalse(MemoryEligibility.accepts(phone, policy, 1, 1, true, false, now))
            assertFalse(MemoryEligibility.accepts(phone, policy, 1, 1, false, false, now))
            assertFalse(MemoryEligibility.accepts(fact(2).copy(sourceChatId = 2), policy.copy(sameChatOnly = true), 1, 1, true, true, now))
        }
    }

    @Test
    fun advancedRecallRetiresOnlyTheLinkedVersionInTheSameScope() {
        val correction = fact(3).copy(meaning = MemoryMeaning("CORRECTION", correctsRecordIds = setOf("fact-1")))
        val facts = listOf(fact(1), fact(1).copy(scope = "course"), correction)
        for (level in listOf(IntelligenceEffort.PRO, IntelligenceEffort.ULTRA)) {
            val selected = MemoryRecallPolicy.select("Texturing", facts, settings, now = now, effort = level)
            assertFalse(selected.contains(fact(1)))
            assertTrue(selected.contains(correction))
            assertTrue(selected.any { it.scope == "course" })
        }
    }
}
