package dev.chungjungsoo.gptmobile.data.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RequestedNumericAnswerTest {
    @Test fun explicitUnitAndFractionInstructionsAreBounded() {
        assertEquals("EXPECTED_NUMBER_WITHOUT_UNITS", RequestedNumericAnswer.failure("How long? Return only the number.", "5 minutes"))
        assertEquals("EXPECTED_NUMBER_WITHOUT_UNITS", RequestedNumericAnswer.failure("Quantas caixas? Responda apenas com o número.", "12 caixas"))
        assertNull(RequestedNumericAnswer.failure("How long in minutes?", "5 minutes"))
        assertEquals("EXPECTED_REDUCED_FRACTION", RequestedNumericAnswer.failure("Probability? Reply with a reduced fraction only.", "2/4"))
        assertNull(RequestedNumericAnswer.failure("Probability? Reply with a reduced fraction only.", "1/2"))
    }

    @Test fun arithmeticCheckingRequiresAnUnambiguousWholeRequest() {
        assertEquals("INCORRECT_ARITHMETIC_VALUE", RequestedNumericAnswer.failure("What is 6 + 6? Reply with only the integer.", "11"))
        assertNull(RequestedNumericAnswer.failure("Calculate 1.25 × 4. Return only the number.", "5"))
        assertNull(RequestedNumericAnswer.failure("Explain the example '6 + 6'.", "It equals twelve."))
    }
}
