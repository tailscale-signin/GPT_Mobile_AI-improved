package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.database.entity.CombinedModelResponse
import dev.chungjungsoo.gptmobile.data.model.ConversationCombinedSettings
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** All replies and answers here are invented. */
class CombinedCoverageModelTest {
    private val places = listOf("harbour", "windmill", "granary", "aqueduct", "library", "foundry", "observatory", "lighthouse", "tannery", "monastery", "orchard", "quarry")
    private val materials = listOf("limestone", "cedar", "copper", "slate", "marble", "brick", "granite", "oak", "bronze", "sandstone", "clay", "basalt")

    // The pair of place and material repeats only after 144 buildings.
    private fun material(number: Int) = materials[(number + number / places.size) % materials.size]

    private fun reply(uid: String, from: Int, count: Int) = CombinedModelResponse(
        uid,
        uid.uppercase(),
        content = "## Buildings of $uid\n\n" + (from until from + count).joinToString("\n\n") {
            "The town of Velmora completed its ${places[it % places.size]} number $it with ${material(it)} in ${1500 + it}."
        },
        claimExtractionVersion = CombinedClaimSemantics.CURRENT_EXTRACTION
    )

    private fun rephrased(numbers: Iterable<Int>) = "# Velmora\n\n" + numbers.joinToString("\n\n") {
        "In ${1500 + it}, builders in Velmora finished ${places[it % places.size]} number $it, for which they chose ${material(it)}."
    }

    private fun assess(answer: String, sources: List<CombinedModelResponse>, words: Int? = null) =
        CombinedCoverageModel.assess(answer, CombinedClaimSemantics.records(sources), { CombinedClaimMatcher.fingerprint(it.proposition) }, answerWords = words)

    @Test fun aRephrasedMergeOfLongRepliesIsCoveredWithoutAnyLiteralSentence() {
        val sources = listOf(reply("a", 0, 40), reply("b", 40, 40))
        val answer = rephrased((0 until 80 step 3).toList())
        val result = assess(answer, sources)
        assertTrue("${result.summary}", result.summary.sufficient)
        assertTrue(result.summary.covered >= 20)
        assertTrue(result.summary.contributors.all { it.covered > 0 })
    }

    @Test fun anAnswerThatIgnoresTheRepliesOrOneContributorIsNotSufficient() {
        val sources = listOf(reply("a", 0, 40), reply("b", 40, 40))
        val unrelated = assess("# Bread\n\nFlour, water and yeast make dough. The oven turns the crust brown.", sources).summary
        assertFalse(unrelated.sufficient)
        assertEquals(0, unrelated.covered)
        val oneSided = assess(rephrased(0 until 40), sources).summary
        assertEquals("CONTRIBUTOR_NOT_COVERED", oneSided.reason)
        assertEquals(0, oneSided.contributors.single { it.profileUid == "b" }.covered)
        assertTrue(oneSided.omittedClaimIds.size <= 24 && oneSided.omitted == 40)
    }

    @Test fun theRequestedLengthLimitsHowManyPointsAreExpected() {
        val sources = listOf(reply("a", 0, 60))
        val short = rephrased(listOf(1, 2))
        assertFalse(assess(short, sources).summary.sufficient)
        assertTrue(assess(short, sources, words = 24).summary.sufficient)
    }

    @Test fun aDenialOrAReversedStatementIsNeverCoveredByItsOpposite() {
        fun covered(source: String, answer: String): Boolean {
            val reply = CombinedModelResponse("a", "A", content = source, claimExtractionVersion = CombinedClaimSemantics.CURRENT_EXTRACTION)
            return assess(answer, listOf(reply)).summary.covered > 0
        }
        for ((source, answer, expected) in listOf(
            Triple("The syrup did not reduce coughing in the Velmora trial.", "The syrup reduced coughing in the Velmora trial.", false),
            Triple("The syrup did not reduce coughing in the Velmora trial.", "In the Velmora trial, coughing was not reduced by the syrup.", true),
            Triple("Company Alpha acquired Company Beta in 1999.", "Company Beta acquired Company Alpha in 1999.", false),
            Triple("The bridge opened in 1911 after repairs.", "The bridge opened in 1954 after repairs.", false)
        )) {
            assertEquals("$source -> $answer", expected, covered(source, answer))
        }
    }

    /** The failure behind issues #4197 and #4205, rebuilt with invented text. */
    @Test fun aFinishedLongMergeIsDeliveredEvenWhenNoDeclaredPointKeepsItsWording() = runTest {
        val sources = listOf(reply("a", 0, 60), reply("b", 60, 60))
        val request = "Describe the buildings of Velmora"
        val requested = CombinedPolicyResolver.accept(ConversationCombinedSettings(), listOf("a", "b"), mapOf("a" to "m", "b" to "m"), request, singlePass = true)
        val context = CombinedExecutionContext(requested, CombinedPolicyResolver.resolve(requested), "coverage-root")
        val numbers = (0 until 120 step 4).toList()
        fun strings(vararg values: String) = JsonArray(values.map(::JsonPrimitive))
        val wire = numbers.mapIndexed { index, number ->
            buildJsonObject {
                put("type", "passage")
                put("seq", index + 1)
                put("id", "P${index + 1}")
                put("text", rephrased(listOf(number)).substringAfter("\n\n"))
                put("claims", strings(if (number < 60) "C1.${number + 1}" else "C2.${number - 59}", "C1.9999"))
                put("contributors", strings(if (number < 60) "C1" else "C2"))
                put("evidence", strings())
            }.toString()
        }.joinToString("\n") + "\n{\"type\":\"end\",\"seq\":${numbers.size + 1},\"id\":\"END\",\"lastSeq\":${numbers.size}}\n"
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(ProviderEvent.TextDelta(wire), ProviderEvent.Completed)
        }
        val session = CombinedDeliverySession(
            provider, sources, 100_000, validateAccess = {}, originalRequest = request, structured = true, recordProtocol = true,
            combined = context, retainUnfinishedDraft = true, revisionId = "revision"
        ) { _, _ -> error("One writer call is enough") }
        val events = session.streamRound(emptyList(), emptyList()).toList()
        val report = events.filterIsInstance<ProviderEvent.CombinedAnswer>().last().report
        assertEquals(ProviderEvent.Completed, events.last())
        assertTrue("${CombinedVerdict.gaps(report)} ${report.issues}", report.complete)
        assertFalse(report.correctionRequired)
        assertFalse("Covered is not the same as true", report.factualAccuracyVerified)
        assertTrue(CombinedVerdict.openPoints(report).isEmpty())
        assertTrue(report.checks.none { it.result == "FAIL" })
    }
}
