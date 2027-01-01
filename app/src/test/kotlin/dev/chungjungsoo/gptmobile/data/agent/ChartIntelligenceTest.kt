package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.model.AnswerDatasetProjection
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatResponseActionParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartIntelligenceTest {
    private val saved = """
        ```gptmobile-visual
        {"version":2,"type":"grouped-bar","title":"Android phones v6 July 2024","columns":["Phone","Score"],"rows":[["Device A","10081"],["Device B","9946"]],"valueUnit":"points","dataStatus":"observed","sources":[{"title":"Monthly","url":"https://example.org/data"}],"rowSources":[[0],[0]]}
        ```
    """.trimIndent()
    private val expanded = saved.replace("""["Device B","9946"]""", """["Device B","9946"],["Device C","9922"]""").replace("[[0],[0]]", "[[0],[0],[0]]")
    private val evidence = "https://example.org/data Android phones v6 July 2024 Device A 10,081 Device B 9,946 Device C 9,922"
    private val request = "Give me the top 3 phones"

    @Test fun displayOnlyConvertsSelectedDataWithoutInventingOrDroppingSources() {
        val result = requireNotNull(ChartIntelligence.display("Use charts", "Other prose\n$saved\n$saved"))
        assertEquals(1, AnswerDatasetProjection.visualRanges(result).size)
        assertTrue("10081" in result && "9946" in result && "https://example.org/data" in result)
        assertTrue("Other prose" !in result && "rowSources" in result && "observed" in result)
        assertNull(ChartIntelligence.display("Use charts for today", saved))
        assertNull(ChartIntelligence.display("use charts", saved.replace("10081", "not a score")))
        assertNull(ChartIntelligence.display("use charts", saved.dropLast(1)))
    }

    @Test fun continuePreservesScoresWhenTheSourceOrScopeChanges() {
        val scope = requireNotNull(ChartIntelligence.ranking("Continue", request, saved))
        assertEquals(2, scope.known)
        assertEquals(3, scope.count)
        assertNull(ChartIntelligence.ranking("Top 3 laptops", "", saved))
        assertNull(ChartIntelligence.ranking("Top 3 phones this month", "", saved))
        assertNull(ChartIntelligence.ranking("Top 3 phones", "", expanded))
        assertNull(scope.preserve(expanded, sequenceOf(evidence), 4096))
        for (bad in listOf(expanded.replace("observed", "estimated"), expanded.replace("v6", "v5"), expanded.replace("July", "May"), expanded.replace("10081", "10000"), expanded.replace("points", "%"), "Estimated scores follow.")) {
            val partial = requireNotNull(scope.preserve(bad, sequenceOf(evidence), 4096))
            assertTrue("2 of 3" in partial && "10081" in partial && "9946" in partial)
            assertFalse("9922" in partial)
        }
        assertNotNull(scope.preserve(expanded, emptySequence(), 4096))
        assertNotNull(scope.preserve(expanded, sequenceOf(evidence.replace("Device C", "Device F")), 4096))
        assertTrue(requireNotNull(scope.preserve(expanded, emptySequence(), 48)).length <= 48)
    }

    @Test fun evidenceMustMatchVersionRowAndSourceAndSupportContinuation() {
        val scope = requireNotNull(ChartIntelligence.ranking(request, "", saved))
        for (bad in listOf(evidence.replace("v6", "v5"), evidence.replace("Device C", "Device C Device D Device B"), evidence.replace("/data", "/data-other"))) {
            val partial = requireNotNull(scope.preserve(expanded, sequenceOf(bad), 4096))
            val options = ChatResponseActionParser.choices(partial, request, completed = false, canContinue = true, canSuggest = true)
            val action = requireNotNull(ChatResponseActionParser.answerRequest(options.actions.first().actionPrompt))
            assertEquals(3, ChartIntelligence.ranking(action, "Continue", partial)?.count)
            assertFalse(options.showContinue)
        }
        for (claim in listOf(""""caption":"Projected outcome"""", """"notes":["Estimated",""]""", """"rowStatus":["observed","estimated"]""")) {
            val mixed = saved.replace(""""dataStatus":"observed"""", claim)
            assertNull(ChartIntelligence.ranking(request, "", mixed))
            assertNotNull(claim, ChartIntelligence.display("Use charts", mixed))
        }
    }

    @Test fun allEffortsRetainScopeAndOfferSafeQuestions() {
        val scope = requireNotNull(ChartIntelligence.ranking(request, "", saved))
        val guidance = IntelligenceEffort.entries.take(6).map { effort ->
            val questions = ChatResponseActionParser.suggestedReplies(saved, request, effort)
            assertTrue(questions.size in 1..ReplyPolicy.forEffort(effort).limit)
            assertEquals("Try another source", questions.first().label)
            questions.forEach { assertNotNull(ChatResponseActionParser.answerRequest(it.actionPrompt)) }
            ChartIntelligence.instruction(request, effort, 8192, scope)
        }
        assertEquals(6, guidance.distinct().size)
        assertTrue(guidance.all { "missing ranks up to 3" in it && "includeLinks=true" in it && "extractDocument=true" in it })
        assertEquals("", ChartIntelligence.instruction("Write code only", null, 8192))
        assertEquals("", ChartIntelligence.instruction("Top 3 phones, no charts", null, 8192))
        assertEquals("Compare #2 and #3", ChatResponseActionParser.suggestedReplies(expanded, request).first().label)
    }
}
