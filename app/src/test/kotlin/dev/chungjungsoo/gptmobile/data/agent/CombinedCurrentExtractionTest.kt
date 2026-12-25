package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.database.entity.CombinedModelResponse
import dev.chungjungsoo.gptmobile.data.model.ConversationCombinedSettings
import dev.chungjungsoo.gptmobile.presentation.ui.chat.combinedSynthesisPrompt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CombinedCurrentExtractionTest {
    private fun claims(text: String, version: Int = CombinedClaimSemantics.CURRENT_EXTRACTION) =
        CombinedClaimSemantics.records(listOf(CombinedModelResponse("a", "A", content = text, claimExtractionVersion = version)))

    @Test fun chartDataAndBookListsAreNotPointsOfTheReply() {
        val text = "# Velmora\n\nThe harbour opened in 1702.\n\n```gptmobile-visual\n{\"version\":1,\"type\":\"timeline\",\"rows\":[[\"1702\",\"Harbour opens in Velmora\"]]}\n```\n\n" +
            "The windmill followed in 1744.\n\n## Further reading\n\n- **Aldric, Pim**, *A Harbour Town* – a standard survey of the coast.\n\n## Trade\n\nThe port exported copper to Osterlund."
        val current = claims(text)
        assertEquals(listOf("harbour", "windmill", "port"), current.map { claim -> listOf("harbour", "windmill", "port").first { it in claim.proposition.lowercase() } })
        assertTrue(current.all { text.substring(requireNotNull(it.occurrences.single().sourceSpan).startUtf16, requireNotNull(it.occurrences.single().sourceSpan).endUtf16).contains(it.proposition.take(12)) })
        val saved = claims(text, version = 5)
        assertTrue("A saved turn keeps the points it was created with", saved.any { "gptmobile-visual" in it.proposition } && saved.any { "Aldric" in it.proposition })
    }

    @Test fun aMonthOrALimitedRightIsNotADoubt() {
        for (text in listOf(
            "Protests in May 1968 closed the universities.",
            "The strike of May\u202F1968 spread to the factories.",
            "The law of 13 May was repealed.",
            "The May–June strikes ended the government.",
            "The charter granted limited rights to merchants.",
            "A small garrison held the fort."
        )) {
            assertTrue(text, claims(text).single().qualifiers.uncertainty.isEmpty())
            assertFalse(text, CombinedClaimMatcher.fingerprint(text).hedged)
        }
        for (text in listOf(
            "The tonic may improve sleep.",
            "May cause drowsiness in some patients.",
            "Evidence for the tonic remains limited.",
            "Only small studies support the tonic."
        )) {
            assertFalse(text, claims(text).single().qualifiers.uncertainty.isEmpty())
        }
        assertFalse("Saved identities stay unchanged", claims("Protests in May 1968 closed the universities.", version = 5).single().qualifiers.uncertainty.isEmpty())
    }

    @Test fun aLargeMergeSendsEveryReplyOnceAndAGuideInsteadOfEveryPoint() {
        fun sources(version: Int) = listOf("a", "b").map { uid ->
            CombinedModelResponse(uid, uid, content = (1..120).joinToString("\n\n") { "Building $it of district $uid was finished in ${1500 + it} by guild number ${it * 7}." }, claimExtractionVersion = version)
        }
        val request = "Give a comprehensive history of the buildings in both districts with all relevant details"
        val requested = CombinedPolicyResolver.accept(ConversationCombinedSettings(), listOf("a", "b"), mapOf("a" to "m", "b" to "m"), request, singlePass = true)
        val context = CombinedExecutionContext(requested, CombinedPolicyResolver.resolve(requested), "guide-root")
        fun prompt(version: Int) = combinedSynthesisPrompt(request, sources(version), combined = context, deliveryProtocol = "PASSAGES_V3", targetRevisionId = "revision")
        val current = Json.parseToJsonElement(prompt(CombinedClaimSemantics.CURRENT_EXTRACTION)).jsonObject
        assertEquals(sources(6).map { it.content }, current.getValue("contributions").jsonArray.map { it.jsonObject.getValue("response").jsonPrimitive.content })
        assertTrue(CombinedClaimInventoryWire.decode(current).size in 1..144)
        assertEquals("240", current.getValue("candidate_inventory_total").jsonPrimitive.content)
        assertTrue(current.getValue("claim_inventory_scope").jsonPrimitive.content.startsWith("SELECTED_GUIDE"))
        val saved = Json.parseToJsonElement(prompt(5)).jsonObject
        assertEquals("A saved turn is rebuilt with its complete list", 240, CombinedClaimInventoryWire.decode(saved).size)
        assertNull(saved["claim_inventory_scope"])
    }
}
