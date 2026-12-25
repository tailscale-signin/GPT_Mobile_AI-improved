package dev.chungjungsoo.gptmobile.data.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResponseDetailTest {
    @Test fun theLatestExplicitCurrentInstructionWinsWithoutInventingAnOutputAllowance() {
        val policy = CombinedAnswerPolicy.from("Give a comprehensive explanation. Actually, keep it short, under 100 words.")
        assertEquals(ResponseDetail.CONCISE, policy.responseDetail)
        assertEquals(99, policy.maximumWords)
        assertEquals(ResponseDetail.DETAILED, CombinedAnswerPolicy.from("Be brief. Now explain it in detail.").responseDetail)
        assertTrue(CurrentRequestContract.from("Give a detailed explanation under 100 words.").instruction().contains("Explicit word limits"))
        assertFalse(CurrentRequestContract.from("What is this?").instruction().contains("asks for a detailed"))
    }

    @Test fun quotedStylesAndNegatedPreferencesDoNotBecomeInstructions() {
        for (request in listOf("Explain `give a comprehensive answer`.", "Analyze this quote: \"be concise\".", "Do not be brief.", "Avoid detailed explanations.", "Explain detailed balance in physics.", "What is comprehensive income?", "What is a legal brief?")) {
            assertEquals(request, ResponseDetail.NORMAL, ResponseDetail.from(request))
        }
        assertEquals(ResponseDetail.DETAILED, ResponseDetail.from("Responda em detalhes."))
        assertEquals(ResponseDetail.CONCISE, ResponseDetail.from("Je souhaite une réponse concise."))
    }
}
