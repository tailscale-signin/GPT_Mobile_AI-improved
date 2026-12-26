package dev.chungjungsoo.gptmobile.data.rag

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryRecallSafetyTest {
    private fun preference(id: String = "brief", text: String = "concise voice replies", relation: String = "PREFERS") = VaultFact(
        id,
        KnowledgeFact(KnowledgeEntity("user", "User", "PERSON"), KnowledgeRelation("user", relation, id), KnowledgeEntity(id, text, "PREFERENCE")),
        pinned = true,
        sourceMessageId = 4,
        source = "local_model_observation"
    )

    @Test fun detailedCurrentInstructionOverridesPinnedHighlySimilarConcisePreference() {
        val brief = preference()
        val detailed = preference("detail", "detailed explanations")
        val selected = MemoryRecallPolicy.select(
            "Could you give me a detailed explanation of this design?",
            listOf(brief, detailed),
            FactVaultSettings(),
            semanticScores = mapOf(brief.id to 1.0, detailed.id to 0.7)
        )
        assertEquals(listOf(detailed.id), selected.map { it.id })
        assertEquals(listOf(detailed), MemoryRecallPolicy.select("Give a detailed explanation of the previous design.", listOf(brief, detailed), FactVaultSettings(), semanticScores = mapOf(brief.id to 1.0, detailed.id to 1.0)))
        assertTrue(brief.enabled)
        assertEquals("concise voice replies", brief.fact.target.name)
    }

    @Test fun conciseCurrentInstructionOverridesDetailedDefaultButQuotedCommandsDoNot() {
        val detailed = preference("detail", "detailed explanations")
        assertTrue(MemoryRecallPolicy.select("Please respond briefly.", listOf(detailed), FactVaultSettings(), semanticScores = mapOf(detailed.id to 1.0)).isEmpty())
        val quoted = "Analyze this quote: \"Please respond briefly.\""
        assertEquals(listOf(detailed), MemoryRecallPolicy.select(quoted, listOf(detailed), FactVaultSettings(), semanticScores = mapOf(detailed.id to 1.0)))
        assertEquals(listOf(detailed), MemoryRecallPolicy.select("What was my previous preference for detailed explanations?", listOf(detailed), FactVaultSettings()))
    }

    @Test fun avoidanceAndNonStylePreferencesKeepTheirMeaning() {
        val avoidDetail = preference("avoid", "detailed answers", "AVOIDS")
        val unrelated = preference("books", "short novels")
        val selected = MemoryRecallPolicy.select("Give a detailed response.", listOf(avoidDetail, unrelated), FactVaultSettings(), semanticScores = mapOf(avoidDetail.id to 1.0, unrelated.id to 1.0))
        assertEquals(listOf(unrelated), selected)
    }

    @Test fun failedSimilarityStillRecallsAuthorizedLocalFactsAndCancellationPropagates() = runBlocking {
        val fact = preference()
        val scores = memorySimilarityOrEmpty { throw IllegalStateException("optional vector index offline") }
        assertEquals(listOf(fact), MemoryRecallPolicy.select("What is my preference for voice replies?", listOf(fact), FactVaultSettings(), semanticScores = scores))
        val cancelled = runCatching { memorySimilarityOrEmpty { throw CancellationException("request stopped") } }.exceptionOrNull()
        assertTrue(cancelled is CancellationException)
        assertEquals(mapOf("good" to 0.8), memorySimilarityOrEmpty { mapOf("good" to 0.8, "nan" to Double.NaN, "large" to 9.0) })
    }

    @Test fun recallAndSemanticSettingsAreEnforcedAtTheSelectionBoundary() {
        val lexical = preference("coffee", "coffee beans")
        val unrelated = preference("space", "astronomy")
        val facts = listOf(lexical, unrelated)
        val scores = mapOf(unrelated.id to 1.0)
        assertEquals(listOf(lexical), MemoryRecallPolicy.select("coffee", facts, FactVaultSettings(semanticRecall = false), semanticScores = scores))
        assertTrue(MemoryRecallPolicy.select("coffee", facts, FactVaultSettings(recallEnabled = false), semanticScores = scores).isEmpty())
        assertTrue(MemoryRecallPolicy.select("coffee", facts, FactVaultSettings(), semanticScores = scores).contains(unrelated))
    }

    @Test fun invalidSimilarityAndConfidenceCannotOverrideLexicalRecall() {
        val lexical = preference("coffee", "coffee beans").copy(confidence = Float.NaN)
        val unrelated = preference("space", "astronomy")
        val facts = listOf(lexical, unrelated)
        for (invalid in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -0.1, 1.1, 100.0)) {
            val scores = mapOf(unrelated.id to invalid)
            assertEquals(listOf(lexical), MemoryRecallPolicy.rank("coffee", facts, semanticScores = scores))
            assertEquals(listOf(lexical), MemoryRecallPolicy.select("coffee", facts, FactVaultSettings(), semanticScores = scores))
        }
    }

    @Test fun recallCarriesRevisionOriginAndValidityWithoutPromotingInferenceToInstruction() {
        val fact = preference().copy(revision = 3, savedAtMillis = 50, validFromMillis = 10, validUntilMillis = 100)
        val prefix = FactRecall(listOf(fact)).prefix()
        listOf("\"sourceRecordRevision\":3", "\"sourceMessageId\":4", "\"evidenceKind\":\"INFERRED_FROM_USER_EVIDENCE\"", "\"validUntilMillis\":100").forEach { assertTrue(it, prefix.contains(it)) }
        assertTrue(prefix.contains("Capture time is not current verification"))
        assertFalse(prefix.contains("\"evidenceKind\":\"USER_STATEMENT\""))
        assertTrue(MemoryRecallPolicy.select("my concise replies", listOf(fact), FactVaultSettings(), now = 101).isEmpty())
    }

    @Test fun practicalQuestionsRecallOnlyApplicablePersonalDefaults() {
        val price = preference("currency", "CAD", "PREFERS")
        val home = preference("home", "Toronto", "LOCATED_IN")
        val zone = preference("zone", "America/Toronto", "TIMEZONE")
        val avoid = preference("food", "coffee", "AVOIDS")
        val facts = listOf(price, home, zone, avoid)
        fun forQuery(text: String) = MemoryRecallPolicy.select(text, facts, FactVaultSettings(semanticRecall = false))
        assertEquals(listOf(price), forQuery("How much does it cost?"))
        assertEquals(listOf(home), forQuery("Find a library nearby"))
        assertEquals(listOf(zone), forQuery("Convert the meeting to my local time"))
        assertTrue(forQuery("Show the price in USD").isEmpty())
        assertTrue(forQuery("Explain camera lenses").isEmpty())
    }
}
