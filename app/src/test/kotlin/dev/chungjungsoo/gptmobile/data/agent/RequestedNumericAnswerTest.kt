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

    @Test fun explicitQuantityInstructionsDistinguishOptionalAndRequiredUnits() {
        val optional = "How far? Return the value optionally with unit km."
        assertNull(RequestedNumericAnswer.failure(optional, "2"))
        assertNull(RequestedNumericAnswer.failure(optional, "2 km"))
        assertEquals("EXPECTED_NUMBER_WITH_REQUESTED_UNIT", RequestedNumericAnswer.failure(optional, "2 kg"))
        val required = "How heavy? Return the number with unit g."
        assertNull(RequestedNumericAnswer.failure(required, "12 g"))
        assertEquals("EXPECTED_NUMBER_WITH_REQUESTED_UNIT", RequestedNumericAnswer.failure(required, "12"))
    }

    @Test fun arithmeticCheckingRequiresAnUnambiguousWholeRequest() {
        assertEquals("INCORRECT_ARITHMETIC_VALUE", RequestedNumericAnswer.failure("What is 6 + 6? Reply with only the integer.", "11"))
        assertNull(RequestedNumericAnswer.failure("Calculate 1.25 × 4. Return only the number.", "5"))
        assertNull(RequestedNumericAnswer.failure("Explain the example '6 + 6'.", "It equals twelve."))
    }

    @Test fun replyOnlyWithKeepsTheSameStandaloneNumericContract() {
        assertEquals("INCORRECT_ARITHMETIC_VALUE", RequestedNumericAnswer.failure("What is 9 + 4? Reply only with the integer.", "12"))
        assertNull(RequestedNumericAnswer.failure("What is 9 + 4? Reply only with the integer.", "13"))
        assertEquals("EXPECTED_NUMBER_WITHOUT_UNITS", RequestedNumericAnswer.failure("How many? Reply only with the number.", "13 items"))
        assertNull(RequestedNumericAnswer.failure("Explain this example: 'Reply only with the number.'", "The quoted instruction asks for a number."))
        assertNull(RequestedNumericAnswer.failure("Do not reply only with the number; explain the result.", "There are 13 items."))
        assertNull(RequestedNumericAnswer.failure("If known, reply only with the number. Otherwise explain.", "The value is unavailable."))
    }

    @Test fun verifiesTheRequestedProjectionOfBothEquations() {
        for ((sum, correct, wrong) in listOf(Triple(29, "12", "7"), Triple(19, "8", "5"))) {
            val request = "Solve 2*x + 3*y = $sum and x - y = 2. Give x+y. Return a whole number in digits, without a unit or other text."
            assertEquals("INCORRECT_ARITHMETIC_VALUE", RequestedNumericAnswer.failure(request, wrong))
            assertNull(RequestedNumericAnswer.failure(request, correct))
        }
        val shifted = "Solve 3b = a + 4; a + b = 8. Find 2a - b + 1. Return only the integer."
        assertNull(RequestedNumericAnswer.failure(shifted, "8"))
        assertEquals("INCORRECT_ARITHMETIC_VALUE", RequestedNumericAnswer.failure(shifted, "5"))
        for (problem in listOf("Solve a+b=2 and 2a+2b=4. Give a+b", "Solve a*b=9 and a-b=0. Find b", "Explain why a+b=8", "Solve 1 2a+b=8 and a-b=1. Give a")) {
            assertNull(RequestedNumericAnswer.failure("$problem. Return only the integer.", "99"))
        }
    }
}
