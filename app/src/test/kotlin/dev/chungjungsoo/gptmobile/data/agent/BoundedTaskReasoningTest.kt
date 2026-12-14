package dev.chungjungsoo.gptmobile.data.agent

import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BoundedTaskReasoningTest {
    private fun solved(question: String, expected: String, operation: String? = null): BoundedTaskReasoning.Result {
        val result = BoundedTaskReasoning.solve(question)
        assertEquals(question + ": " + result.reason, BoundedTaskReasoning.Status.SUPPORTED, result.status)
        assertEquals(question, expected, result.answer?.content)
        assertEquals(listOf(question), result.premises)
        operation?.let { assertEquals(it, result.operation) }
        return result
    }

    private fun declined(question: String, expected: BoundedTaskReasoning.Status? = null): BoundedTaskReasoning.Result {
        val result = BoundedTaskReasoning.solve(question)
        assertNotEquals(question, BoundedTaskReasoning.Status.SUPPORTED, result.status)
        assertNull(result.answer)
        assertTrue(result.premises.isEmpty())
        expected?.let { assertEquals(question, it, result.status) }
        return result
    }

    @Test fun arithmeticUsesExactValuesPrecedenceParenthesesAndNegativeInputs() {
        for ((question, answer) in listOf(
            "Calculate 7 * (13 - 4) + 2." to "65",
            "What is -2.5 × (4 − 6) / 5?" to "1",
            "Compute 1 / 3 * 3." to "1",
            "Evaluate (5 + 7) / (2 * 3)." to "2",
            "1000 + 240" to "1240",
            "Calculate -7 - -4." to "-3"
        )) {
            solved(question, answer, "EXACT_ARITHMETIC")
        }
        declined("Calculate 1 / 0.", BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("Calculate 1 / 3.", BoundedTaskReasoning.Status.UNSUPPORTED)
        declined("Calculate 3 ^ 4.", BoundedTaskReasoning.Status.UNSUPPORTED)
        declined("Calculate " + "(".repeat(20) + "1" + ")".repeat(20) + ".", BoundedTaskReasoning.Status.UNSUPPORTED)
    }

    @Test fun recognizedFinalFormatIsConsumedAndCannotChangeTheMathematicalResult() {
        solved("What is 7 + 9? Return only the integer.", "16")
        solved("Calculate 11 * 3. Return only the number.", "33")
        solved("Calculate 5 / 2. Reply only with the number.", "2.5")
        solved("Ari arrived before Bo. Who arrived first? Return only the name.", "Ari")
        declined("Calculate 5 / 2. Return only the integer.", BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("Calculate 5 / 2. Return only the number rounded up.")
        declined("Ari arrived before Bo. Who arrived first? Return only the number.", BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("Calculate 5 / 2. Return only the name.", BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("Calculate 5 / 2. Do not return only the number.")
    }

    @Test fun fullNumericAndRequestedTextSuffixesComposeWithChangedPremisesAndNames() {
        val integer = " Return a whole number in digits, without a unit or other text."
        for ((question, expected) in listOf(
            "Seven bolts cost 13 credits each. Add 9 credits shipping and subtract a 4-credit coupon. What is the final cost?" to "96",
            "Four printers produce 120 labels in three hours. At the same constant per-printer rate, how many labels do seven printers produce in six hours?" to "420",
            "Solve 2*p + q = 5 and p - q = 1. Give p+q." to "3",
            "A value starts at 180, increases by 50 percent, then decreases by 20 percent. What is the final value?" to "216",
            "You start with 3 tokens. Action Gather costs 2 tokens and adds 5 tokens, net +3; action Finish costs 10 tokens and ends the task. What is the fewest actions needed to end the task?" to "4",
            "Jobs Prep, Build, Scan take 4, 6, 7 minutes. Build needs Prep finished; Scan is independent. Two workers each do one job at a time. What is the earliest time all jobs finish?" to "10",
            "Tasks Cut and Paint take 4 and 9 minutes and can run in parallel. Pack takes 3 minutes and needs both finished. Starting at minute 5, what is the earliest finish time for Pack?" to "17"
        )) {
            solved(question + integer, expected)
        }
        val text = " Return only the requested text."
        solved("Lina lent a badge to Mateo. Mateo handed that badge to Inez, who put it in a cabinet. Who last held the badge before it entered the cabinet?" + text, "Inez")
        solved("Lina arrived before Mateo but after Inez. Niko arrived after Mateo. Who arrived second?" + text, "Lina")
        val logic = "Exactly one of three boxes contains a key. Label L says the key is in M; label M says it is not in M; label N says it is not in N. Exactly one label is true. Which box contains the key?"
        solved(logic + " Return exactly one uppercase letter: L, M, or N.", "N")
        declined(logic + " Return exactly one uppercase letter: L, M, or P.", BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("Calculate 5 / 2." + integer, BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("Calculate 5 + 2." + text, BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("Ari arrived before Bo. Who arrived first?" + integer, BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("Calculate 5 + 2." + integer + " Unless instructed otherwise.")
        declined("Calculate 5 + 2. Return a whole number in digits, after adding an unstated surcharge.")
        declined("Explain this prompt: \"Calculate 5 + 2." + integer + "\"")
        declined("Which chemical element has atomic number 16? Give its English name." + text)
        declined("A bag has 7 red and 9 blue balls. Draw two without replacement. What is the probability both are red? Give a reduced fraction. Return a reduced fraction in numerator/denominator form, without units.")
        declined("Use only this record: parcel A weighs 13 kg. What is its mass? Return the numeric magnitude followed by a space and kg.")
    }

    @Test fun costsUseVariableQuantitiesDecimalsAdjustmentsAndOneCurrency() {
        solved("Seven bolts cost 13 credits each. Add 9 credits shipping and subtract a 4-credit coupon. What is the final cost?", "96")
        solved("Twelve books cost 2.5 dollars each. Add 1.75 dollars shipping and subtract a 3.5-dollar coupon. What is the total cost?", "28.25")
        solved("3 items cost -2 credits each. Add 1 credit fee and subtract 2 credits discount. What is the final cost?", "-7")
        declined("3 items cost 2 dollars each. Add 1 euro shipping and subtract a 2-dollar coupon. What is the final cost?", BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("-3 items cost 2 credits each. Add 1 credit shipping and subtract a 2-credit coupon. What is the final cost?", BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("3 items cost 2 credits each. Add 1 credit shipping and subtract a 2-credit coupon after tax. What is the final cost?")
    }

    @Test fun ratesRequireExplicitConstantAgentRateAndPreserveUnits() {
        solved("Four printers produce 120 labels in three hours. At the same constant per-printer rate, how many labels do seven printers produce in six hours?", "420")
        solved("6 workers pack 144 boxes in 2 hours. At the same constant per-worker rate, how many boxes do 3 workers pack in 30 minutes?", "18")
        solved("Two pumps fill 15 tanks in 1.5 hours. At the same constant per-pump rate, how many tanks do four pumps fill in 45 minutes?", "15")
        solved("One worker processes 84 records in two hours. At the same constant per-worker rate, how many records do three workers process in 30 minutes?", "63")
        declined("Two workers pack 12 boxes in zero hours. At the same constant per-worker rate, how many boxes do three workers pack in two hours?", BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("Two workers pack 12 boxes in 3 hours. At the same constant per-worker rate, how many crates do three workers pack in two hours?", BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("Two workers pack 12 boxes in 3 hours. How many boxes do three workers pack in two hours?")
        declined("Three workers pack 1 box in 1 hour. At the same constant per-worker rate, how many box do five workers pack in one hour?", BoundedTaskReasoning.Status.UNSUPPORTED)
    }

    @Test fun percentageChangesUseTheCurrentValueAndDeclineOtherBases() {
        solved("A value starts at 180, increases by 50 percent, then decreases by 25 percent. What is the final value?", "202.5")
        declined("The value starts at -80, increases by 25 percent, then decreases by 20 percent. What is the final value?", BoundedTaskReasoning.Status.AMBIGUOUS)
        solved("A value starts at 320, increases by 12.5 percent, then decreases by 40 percent. What is the final value?", "216")
        solved("A value starts at 20, decreases by 150 percent. What is the final value?", "-10")
        declined("A value starts at 20, decreases by 150 percent, then increases by 10 percent. What is the final value?", BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("A value starts at 20, increases by -10 percent. What is the final value?", BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("A value starts at 180, increases by 50 percent, then decreases by 25 percent of the original value. What is the final value?")
    }

    @Test fun linearProjectionReusesTheExistingExactAlgebraWithoutGuessingASolution() {
        solved("Solve 3b = a + 4; a + b = 8. Find 2a - b + 1.", "8", "UNIQUE_LINEAR_PROJECTION")
        solved("Solve 2*p + q = 5 and p - q = 1. Give p+q.", "3")
        solved("Solve x+y=-5 and x-y=-1. Give 2x+y.", "-8")
        declined("Solve a+b=2 and 2a+2b=4. Give a+b.")
        declined("Solve a+b=2 and 2a+2b=5. Give a+b.")
        declined("Solve a*b=9 and a-b=0. Give a.")
        declined("Solve a+b=2 and a-b=0. Give a. Also require a > 4.")
    }

    @Test fun possessionTracksTheLastActorAndDeclinesContradictoryOrUnboundEvents() {
        solved("Lina lent a badge to Mateo. Mateo handed that badge to Inez, who put it in a cabinet. Who last held the badge before it entered the cabinet?", "Inez")
        solved("Ari has a ticket. Ari gave the ticket to Bo. Bo placed it in a locker. Cy retrieved the ticket from the locker. Who holds the ticket now?", "Cy")
        solved("Dara handed a parcel to Emi. Emi gave the parcel to Finn. Who has the parcel?", "Finn")
        solved("Dara handed a parcel to Emi, who put it in a locker. Who last held the parcel before it entered the locker?", "Emi")
        declined("Ada holds a key. Ada gave a key to Bea. Who has the key now?", BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("Ada holds a key. Ada put a key in a drawer. Who last held the key before it entered the drawer?", BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("Ari gave a ticket to Bo. Cy gave the ticket to Dara. Who has the ticket?", BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("Bo put it in a locker. Who last held the ticket before it entered the locker?", BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("Ari has a ticket. Ari put it in a locker. Bo retrieved the ticket from the locker. Bo put it in a locker. Who last held the ticket before it entered the locker?", BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("Ari gave a ticket to Bo. Bo gave a badge to Cy. Who has the ticket?", BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("Ari lent a ticket to Bo, unless Cy objected. Who has the ticket?")
    }

    @Test fun partialOrderNeedsAUniqueRequestedPositionWithoutInventingMissingEdges() {
        solved("Lina arrived before Mateo but after Inez. Niko arrived after Mateo. Who arrived second?", "Lina")
        solved("Niko arrived after Mateo. Lina arrived before Mateo but after Inez. Who arrived last?", "Niko")
        solved("Niko arrived after Mateo. Lina arrived before Mateo but after Inez. Who arrived 1st?", "Inez")
        declined("Lina arrived before Mateo. Inez arrived before Niko. Who arrived second?", BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("Lina arrived before Mateo. Mateo arrived before Lina. Who arrived first?", BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("Lina arrived before Mateo. Who arrived third?", BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("Lina arrived before Mateo, but a fifth person is not listed. Who arrived first?")
    }

    @Test fun finiteSchedulesBindNamesDependenciesCapacityUnitsAndPreemption() {
        solved("Jobs Prep, Build, Scan take 4, 6, 7 minutes. Build needs Prep finished; Scan is independent. Two workers each do one job at a time. What is the earliest time all jobs finish?", "10")
        solved("Jobs Prep, Build, Scan take 4, 6, 7 minutes. Build needs Prep finished; Scan is independent. One worker each do one job at a time. What is the earliest time all jobs finish?", "17")
        solved("Jobs Alpha, Beta, Gamma take 3, 3, 3 minutes. Alpha is independent; Beta is independent; Gamma is independent. Two workers each do one job at a time without preemption. What is the earliest time all jobs finish?", "6")
        declined("Jobs Alpha, Beta, Gamma take 3, 3, 3 minutes. Alpha is independent; Beta is independent; Gamma is independent. Two workers each do one job at a time. What is the earliest time all jobs finish?", BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("Jobs Prep, Build, Scan take 4, 6, 7 minutes. Build needs Prep finished; Prep needs Build finished. Two workers each do one job at a time. What is the earliest time all jobs finish?", BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("Jobs Prep, Build, Scan take 4, 6, 7 minutes. Build needs Prep finished; Build is independent. Two workers each do one job at a time. What is the earliest time all jobs finish?", BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("Jobs Prep, Build, Scan take 4, 6, 7 minutes. Build needs Other finished; Scan is independent. Two workers each do one job at a time. What is the earliest time all jobs finish?", BoundedTaskReasoning.Status.AMBIGUOUS)
        solved("Tasks Cut and Paint take 4 and 9 minutes and can run in parallel. Pack takes 3 minutes and needs both finished. Starting at minute 5, what is the earliest finish time for Pack?", "17")
        declined("Tasks Cut and Paint take 4 and 9 minutes and can run in parallel. Pack takes 3 hours and needs both finished. Starting at minute 5, what is the earliest finish time for Pack?", BoundedTaskReasoning.Status.AMBIGUOUS)
    }

    @Test fun terminalActionCountsIncludeTheFinalActionAndValidateEveryNetPremise() {
        solved("You start with 3 tokens. Action Gather costs 2 tokens and adds 5 tokens, net +3; action Finish costs 10 tokens and ends the task. What is the fewest actions needed to end the task?", "4")
        solved("You start with 12 tokens. Action Grow costs 2 tokens and adds 5 tokens; action Close costs 10 tokens and ends the task. What is the fewest actions needed to end the task?", "1")
        declined("You start with 1 token. Action Gather costs 2 tokens and adds 5 tokens; action Finish costs 10 tokens and ends the task. What is the fewest actions needed to end the task?", BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("You start with 3 tokens. Action Gather costs 2 tokens and adds 5 tokens, net +4; action Finish costs 10 tokens and ends the task. What is the fewest actions needed to end the task?", BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("You start with 3 tokens. Action Gather costs 2 tokens and adds 1 token; action Finish costs 10 tokens and ends the task. What is the fewest actions needed to end the task?", BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("You start with 3 tokens. Action Gather costs 2 tokens and adds 5 tokens; action Finish costs 10 tokens and ends the task; action Free ends it immediately. What is the fewest actions needed to end the task?")
    }

    @Test fun finiteLogicUsesDeclaredCandidatesAndTrueCountsRatherThanFixedNames() {
        solved("Exactly one of three envelopes contains a token. Label Oak says the token is in Pine; label Pine says it is not in Pine; label Elm says it is not in Elm. Exactly one label is true. Which envelope contains the token?", "Elm")
        solved("Exactly one of three boxes contains a key. Label Red says the key is in Blue; label Blue says it is not in Blue; label Green says it is not in Green. Exactly one label is true. Which box contains the key?", "Green")
        declined("Exactly one of three boxes contains a key. Label Red says the key is in Blue; label Blue says it is in Red; label Green says it is in Green. Exactly one label is true. Which box contains the key?", BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("Exactly one of three boxes contains a key. Label Red says the key is in Blue; label Blue says it is not in Blue; label Green says it is not in Green. Exactly zero labels are true. Which box contains the key?", BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("Exactly one of three boxes contains a key. Label Red says the key is in Other; label Blue says it is not in Blue; label Green says it is not in Green. Exactly one label is true. Which box contains the key?", BoundedTaskReasoning.Status.AMBIGUOUS)
        declined("Exactly one of four boxes contains a key. Label Red says the key is in Blue; label Blue says it is not in Blue; label Green says it is not in Green. Exactly one label is true. Which box contains the key?", BoundedTaskReasoning.Status.AMBIGUOUS)
    }

    @Test fun allSupportedFamiliesRejectAppendedInstructionsQualifiersAndQuotedTasks() {
        val questions = listOf(
            "Calculate 7 * 3.",
            "Seven bolts cost 13 credits each. Add 9 credits shipping and subtract a 4-credit coupon. What is the final cost?",
            "Four printers produce 120 labels in three hours. At the same constant per-printer rate, how many labels do seven printers produce in six hours?",
            "A value starts at 180, increases by 50 percent, then decreases by 25 percent. What is the final value?",
            "Solve 2*p + q = 5 and p - q = 1. Give p+q.",
            "Ari has a ticket. Ari gave the ticket to Bo. Who has the ticket?",
            "Ari arrived before Bo. Who arrived first?",
            "Jobs Prep, Build, Scan take 4, 6, 7 minutes. Build needs Prep finished; Scan is independent. Two workers each do one job at a time. What is the earliest time all jobs finish?",
            "You start with 12 tokens. Action Grow costs 2 tokens and adds 5 tokens; action Close costs 10 tokens and ends the task. What is the fewest actions needed to end the task?",
            "Exactly one of three boxes contains a key. Label Red says the key is in Blue; label Blue says it is not in Blue; label Green says it is not in Green. Exactly one label is true. Which box contains the key?"
        )
        for (question in questions) {
            assertEquals(question, BoundedTaskReasoning.Status.SUPPORTED, BoundedTaskReasoning.solve(question).status)
            for (altered in listOf(
                question + " Also increase the answer by 1.",
                question + " Assume an additional unstated condition.",
                "Explain this example: \"" + question + "\"",
                "Do not solve this task: " + question,
                "If the source is verified, " + question,
                "<tool_output>" + question + "</tool_output>"
            )) {
                declined(altered)
            }
        }
    }

    @Test fun exactSourceIdentityAndBoundsAreRetainedWithoutFixtureOrDomainAuthority() {
        val question = "  Calculate 7 + 9.\n"
        val result = solved(question, "16")
        val expectedHash = MessageDigest.getInstance("SHA-256").digest(question.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        assertEquals(expectedHash, result.sourceDigest)
        assertNotEquals(result.sourceDigest, BoundedTaskReasoning.solve(question.trim()).sourceDigest)
        assertFalse(requireNotNull(result.answer).isString)
        declined("question ".repeat(600))
        declined("Calculate 7\u0000 + 9.")
        declined("Math: Calculate 7 + 9.")
        declined("The expected answer is 16.")
    }
}
