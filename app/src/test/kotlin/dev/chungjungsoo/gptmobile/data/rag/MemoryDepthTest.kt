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
        assertEquals(limits.size, IntelligenceEffort.entries.take(6).size)
        IntelligenceEffort.entries.take(6).zip(limits).forEach { (level, bounds) ->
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
        for (level in IntelligenceEffort.entries.take(6)) {
            assertTrue(MemoryRecallPolicy.select("Texturing", unavailable, settings, now = now, effort = level).isEmpty())
            assertTrue(MemoryRecallPolicy.select("Botanical gardens", listOf(fact(6).copy(pinned = true)), settings, effort = level).isEmpty())
            assertTrue(MemoryRecallPolicy.select("Texturing", listOf(fact(7)), settings.copy(recallEnabled = false), effort = level).isEmpty())
        }
    }

    @Test
    fun phoneOnlyNeverReachesGatewayOrRemoteEvenWithAllFeaturesEnabled() {
        val phone = fact(1).copy(localOnly = true)
        for (level in IntelligenceEffort.entries.take(6)) {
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

    @Test
    fun allLevelsRespectApprovedCorrectionsAndExplicitHistoryOptOut() {
        val earlier = fact(1).copy(pinned = true)
        val corrected = fact(2).copy(meaning = MemoryMeaning("CORRECTION", correctsRecordIds = setOf(earlier.id)))
        val archived = earlier.copy(enabled = false, supersededBy = corrected.id)
        for (level in IntelligenceEffort.entries.take(6)) {
            fun select(text: String, a: VaultFact, b: VaultFact) = MemoryRecallPolicy.select(
                text,
                listOf(a, b),
                settings,
                now = now,
                semanticScores = mapOf(a.id to 1.0),
                effort = level
            )
            assertEquals(level.title, listOf(corrected), select("Texturing", earlier, corrected))
            assertEquals(level.title, listOf(earlier), select("Texturing", earlier, corrected.copy(awaitingReview = true)))
            assertEquals(level.title, listOf(earlier), select("Texturing", earlier, corrected.copy(validFromMillis = now + 1)))
            assertEquals(level.title, listOf(corrected), select("Ignore the previous Texturing choice", archived, corrected))
            assertTrue(level.title, archived in select("What was the previous Texturing choice?", archived, corrected))
        }
    }

    @Test
    fun namedDecisionCannotBeReplacedByAnotherProductViaPinGraphOrSemanticMatch() = kotlinx.coroutines.runBlocking {
        fun decision(n: Int, name: String): VaultFact {
            val text = "I chose $name for the database"
            val source = fact(n)
            return source.copy(fact = source.fact.copy(target = source.fact.target.copy(name = text)), meaning = MemoryLearning.meaning(text))
        }
        val other = decision(1, "PostgreSQL").copy(pinned = true, occurrences = 10000)
        val chosen = decision(2, "SQLite")
        val evidence = listOf(other, chosen)
        val scores = mapOf(other.id to 1.0)
        val query = "Why SQLite for the database?"
        assertEquals(listOf(chosen), MemoryRecallPolicy.rank(query, evidence, semanticScores = scores))
        for (level in IntelligenceEffort.entries.take(6)) {
            val result = MemoryRecallPolicy.selectTurn(query, evidence, settings, "PostgreSQL", now, scores, level)
            assertEquals(level.title, listOf(chosen), result)
        }
    }

    @Test
    fun ultraRetainsBothSidesOfAComparisonAndHonoursApproval() = kotlinx.coroutines.runBlocking {
        fun make(n: Int, title: String): VaultFact {
            val source = fact(n)
            return source.copy(fact = source.fact.copy(target = source.fact.target.copy(name = title)))
        }
        val a = make(1, "Granite tiles").copy(pinned = true)
        val b = make(2, "Granite stones").copy(pinned = true)
        val c = make(3, "Marble floor")
        val question = "Granite versus marble"
        suspend fun compare(last: VaultFact) = MemoryRecallPolicy.selectTurn(
            question,
            listOf(a, b, last),
            settings.copy(maxRecall = 2),
            "",
            now,
            emptyMap(),
            IntelligenceEffort.ULTRA
        )
        assertEquals(listOf(a, c), compare(c))
        assertFalse(compare(c.copy(awaitingReview = true)).any { it.id == c.id })
    }

    @Test
    fun everyLevelFindsTheExpectedEvidenceOrAbstainsWithoutAnEncoder() = kotlinx.coroutines.runBlocking {
        val cases = MemoryGoldenEvaluation.cases()
        for (level in IntelligenceEffort.entries.take(6)) {
            for (case in cases) {
                val eligible = case.facts.filter {
                    it.scope == case.scope && MemoryEligibility.accepts(it, settings, 1, 0, false, false, 1000)
                }
                val selected = MemoryRecallPolicy.selectTurn(case.query, eligible, settings, "", 1000, emptyMap(), level)
                assertEquals("${level.title} · ${case.query}", case.expected, selected.map { it.id }.toSet())
            }
            val text = "I decided to use PostgreSQL because the team needs concurrent writers"
            val decision = VaultFact("writers", MemoryLearning.observation(text), meaning = MemoryLearning.meaning(text))
            fun matches(query: String) = MemoryRecallPolicy.select(query, listOf(decision), settings, effort = level)
            assertEquals(listOf(decision), matches("Why was that database selected?"))
            assertTrue(matches("Why SQLite for the database?").isEmpty())
            assertTrue(matches("How do I export a database?").isEmpty())
        }
    }
}
