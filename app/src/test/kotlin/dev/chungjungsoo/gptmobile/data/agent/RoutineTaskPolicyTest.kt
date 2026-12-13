package dev.chungjungsoo.gptmobile.data.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RoutineTaskPolicyTest {
    @Test fun narrowInlineTransformationsAndGreetingsCanUseLessAutomaticPreparation() {
        for (task in listOf("Hello!", "Thank you.", "Good morning")) assertEquals(task, RoutineTaskKind.GREETING, RoutineTaskPolicy.classify(task))
        for (task in listOf("Rewrite: Thank you for your help.", "Please reword this: The meeting is tomorrow.", "Fix the grammar: She go to school.", "Translate into French: Hello.")) {
            assertEquals(task, RoutineTaskKind.INLINE_TEXT_TRANSFORMATION, RoutineTaskPolicy.classify(task))
        }
    }

    @Test fun unknownComplexCurrentSensitiveAndExternalWorkNeverUsesTheRoutineShortcut() {
        for (task in listOf("Who is the president?", "Explain quantum mechanics", "Hello, what is the latest news?", "Rewrite: Is this medication safe?", "Rewrite: This is legal advice.", "Rewrite the attached document: please", "Rewrite: https://example.org/text", "Rewrite: Hello. Then send it to my colleague.", "Verify the grammar: It looks fine.", "Rewrite: " + "words ".repeat(60))) {
            assertNull(task, RoutineTaskPolicy.classify(task))
        }
    }

    @Test fun ambiguousCompoundTransformationsNeverUseTheRoutineShortcut() {
        val selected = listOf("a", "b", "c", "d")
        val tasks = listOf(
            "Rewrite: Hello. Send it to my colleague.",
            "Rewrite: Hello; please email Bob.",
            "Translate into French: Hello\nBook a flight.",
            "Proofread: I am ready and publish the result.",
            "Rewrite: Hello. What is the population of France?",
            "Rewrite: Hello. Could you check my calendar?",
            "Rewrite: Open my inbox.",
            "Rewrite: Hello.\nPlease search for flights."
        )
        for (task in tasks) {
            assertNull(task, RoutineTaskPolicy.classify(task))
            assertEquals(task, listOf("a", "b", "d"), CombinedRequestScope.participants(task, selected, "d", adaptive = true, research = false))
        }
        assertEquals(RoutineTaskKind.INLINE_TEXT_TRANSFORMATION, RoutineTaskPolicy.classify("Rewrite: I like apples and oranges."))
    }

    @Test fun punctuationAndListSeparatedRequestsRetainNormalPreparation() {
        val selected = listOf("a", "b", "c", "d")
        val tasks = listOf(
            "Rewrite: Hello, please send it to Bob.",
            "Rewrite: Hello — publish the result.",
            "Proofread: I am ready & email Bob.",
            "Rewrite: Hello.\n- Open my inbox.",
            "Translate into French: Hello\n1. Book a flight.",
            "Rewrite: Hello, could you check my calendar?",
            "Proofread: Hello… what is the population of France?"
        )
        for (task in tasks) {
            assertNull(task, RoutineTaskPolicy.classify(task))
            assertEquals(task, listOf("a", "b", "d"), CombinedRequestScope.participants(task, selected, "d", adaptive = true, research = false))
        }
        for (task in listOf("Rewrite: I like apples, oranges and pears.", "Proofread: The meeting — at noon — went well.")) {
            assertEquals(task, RoutineTaskKind.INLINE_TEXT_TRANSFORMATION, RoutineTaskPolicy.classify(task))
        }
    }

    @Test fun asciiSeparatorsAndOperationalFollowUpsRetainNormalPreparation() {
        val selected = listOf("a", "b", "c", "d")
        for (task in listOf(
            "Rewrite: Hello - send it to Bob.",
            "Proofread: Hello / open my inbox.",
            "Rewrite: Hello; test the result.",
            "Rewrite: Hello. Commit the changes.",
            "Proofread: Hello and merge the changes.",
            "Translate into French: Hello; restart the service.",
            "Rewrite: Hello - could you check my calendar?"
        )) {
            assertNull(task, RoutineTaskPolicy.classify(task))
            assertEquals(task, listOf("a", "b", "d"), CombinedRequestScope.participants(task, selected, "d", adaptive = true, research = false))
        }
        for (task in listOf("Rewrite: A well-known story.", "Proofread: Apples / oranges are available.")) {
            assertEquals(task, RoutineTaskKind.INLINE_TEXT_TRANSFORMATION, RoutineTaskPolicy.classify(task))
        }
    }

    @Test fun qualifiedAndIndirectFollowUpsRetainNormalPreparation() {
        val selected = listOf("a", "b", "c", "d")
        for (task in listOf(
            "Rewrite: Hello; now send it to Bob.",
            "Proofread: Hello. Please now open my inbox.",
            "Translate into French: Hello; tell me the population of France.",
            "Rewrite: Hello — give me the train schedule.",
            "Proofread: Hello; ask Claude for a second opinion.",
            "Rewrite: Hello, please could you check my calendar?",
            "Rewrite: Hello; now compare the results."
        )) {
            assertNull(task, RoutineTaskPolicy.classify(task))
            assertEquals(task, listOf("a", "b", "d"), CombinedRequestScope.participants(task, selected, "d", adaptive = true, research = false))
        }
        for (task in listOf("Rewrite: I am now ready.", "Proofread: Please take care.", "Rewrite: I can give you a hand.")) {
            assertEquals(task, RoutineTaskKind.INLINE_TEXT_TRANSFORMATION, RoutineTaskPolicy.classify(task))
        }
    }

    @Test fun explicitlySelectedCohortsInsideCompoundRequestsKeepEveryExistingParticipant() {
        val selected = listOf("a", "b", "c", "d")
        for (task in listOf(
            "Rewrite: Hello; use the selected models.",
            "Proofread: Hello; include the configured profiles.",
            "Rewrite: Hello; consult every one of my enabled assistants.",
            "Translate into French: Hello; ask all of my configured models.",
            "Rewrite: Hello; involve both our active reviewers.",
            "Rewrite: Hello; run each of the remaining providers.",
            "Rewrite: Hello; use our chosen AI contributors."
        )) {
            assertEquals(task, true, CombinedRequestScope.requestsExplicitParticipants(task))
            assertNull(task, RoutineTaskPolicy.classify(task))
            assertEquals(task, selected, CombinedRequestScope.participants(task, selected, "d", adaptive = true, research = false))
            assertEquals(task, emptyList<String>(), CombinedRequestScope.participants(task, emptyList(), "d", adaptive = true, research = false))
        }
        for (task in listOf("Rewrite: Our chosen models are here.", "Rewrite: I like apples and oranges.", "Proofread: The meeting went well.")) {
            assertEquals(task, false, CombinedRequestScope.requestsExplicitParticipants(task))
            assertEquals(task, RoutineTaskKind.INLINE_TEXT_TRANSFORMATION, RoutineTaskPolicy.classify(task))
            assertEquals(task, listOf("a", "d"), CombinedRequestScope.participants(task, selected, "d", adaptive = true, research = false))
        }
    }

    @Test fun quantifiedSelectedCohortsNeverSilentlyLoseParticipants() {
        val selected = listOf("a", "b", "c", "d", "e")
        for (task in listOf(
            "Rewrite: Hello; use all five of my enabled models.",
            "Proofread: Hello; have 4 of our configured assistants respond.",
            "Rewrite: Hello; include every single selected profile.",
            "Rewrite: Hello; ask each single one of my active reviewers.",
            "Translate into French: Hello; involve all 5 chosen AI contributors.",
            "Rewrite: Hello; consult the five configured models.",
            "Rewrite: Hello; consult every one of my enabled assistants.",
            "Proofread: Hello; include the configured profiles."
        )) {
            assertEquals(task, true, CombinedRequestScope.requestsExplicitParticipants(task))
            assertNull(task, RoutineTaskPolicy.classify(task))
            assertEquals(task, selected, CombinedRequestScope.participants(task, selected, "e", adaptive = true, research = false))
            assertEquals(task, emptyList<String>(), CombinedRequestScope.participants(task, emptyList(), "e", adaptive = true, research = false))
        }
        for (task in listOf("Rewrite: Our chosen models are here.", "Rewrite: I like five apples and oranges.", "Proofread: Every single apple was ripe.", "Rewrite: The meeting went well.")) {
            assertEquals(task, false, CombinedRequestScope.requestsExplicitParticipants(task))
            assertEquals(task, RoutineTaskKind.INLINE_TEXT_TRANSFORMATION, RoutineTaskPolicy.classify(task))
            assertEquals(task, listOf("a", "e"), CombinedRequestScope.participants(task, selected, "e", adaptive = true, research = false))
        }
    }

    @Test fun adaptiveRoutineParticipationKeepsThePrimaryAndOneOtherPerspective() {
        val selected = listOf("a", "b", "c", "d")
        assertEquals(listOf("a", "d"), CombinedRequestScope.participants("Rewrite: Thank you.", selected, "d", adaptive = true, research = false))
        assertEquals(listOf("a", "b"), CombinedRequestScope.participants("Hello!", selected, "not-selected", adaptive = true, research = false))
        assertEquals(listOf("a"), CombinedRequestScope.participants("Hello!", listOf("a"), "a", adaptive = true, research = false))
    }

    @Test fun explicitParticipantsResearchAndNonAdaptiveSelectionRemainAuthoritative() {
        val selected = listOf("a", "b", "c", "d")
        for (task in listOf("Ask Claude and Gemini to reword this: Hello.", "Compare all of the enabled AI profiles", "Have every model respond", "Use the selected models", "Ask both assistants", "Have 4 contributors respond")) {
            assertEquals(task, selected, CombinedRequestScope.participants(task, selected, "d", adaptive = true, research = false))
        }
        assertEquals(selected, CombinedRequestScope.participants("Hello!", selected, "d", adaptive = false, research = false))
        assertEquals(selected, CombinedRequestScope.participants("Hello!", selected, "d", adaptive = true, research = true))
    }

    @Test fun operationalFollowUpsNeverUseTheRoutineShortcut() {
        val selected = listOf("a", "b", "c", "d")
        for (task in listOf(
            "Rewrite: Hello; forward it to Bob.",
            "Proofread: Hello and export the conversation.",
            "Translate into French: Hello; grant access to Bob.",
            "Rewrite: Hello — revoke his access.",
            "Rewrite: Hello. Disable the firewall.",
            "Proofread: Hello; authorize the payment.",
            "Rewrite: Hello; sync my calendar.",
            "Rewrite: Hello; archive the thread.",
            "Proofread: Hello; resume the job.",
            "Rewrite: Hello; sign the agreement.",
            "Rewrite: Hello; transfer the funds.",
            "Rewrite: Hello; turn off the firewall."
        )) {
            assertNull(task, RoutineTaskPolicy.classify(task))
            assertEquals(task, listOf("a", "b", "d"), CombinedRequestScope.participants(task, selected, "d", adaptive = true, research = false))
            assertEquals(task, selected, CombinedRequestScope.participants(task, selected, "d", adaptive = false, research = false))
        }
        for (task in listOf("Hello!", "Rewrite: I like apples and oranges.", "Proofread: The meeting — at noon — went well.", "Rewrite: Please take care.", "Translate into French: The light is on.")) {
            assertEquals(task, true, RoutineTaskPolicy.classify(task) != null)
            assertEquals(task, listOf("a", "d"), CombinedRequestScope.participants(task, selected, "d", adaptive = true, research = false))
        }
    }

    @Test fun causativeAndPossessiveCohortDirectivesRetainSelectedParticipants() {
        val selected = listOf("a", "b", "c", "d", "e")
        for (task in listOf(
            "Rewrite: Hello; have the selected assistants respond.",
            "Proofread: Hello; let my configured profiles participate.",
            "Rewrite: Hello; get our enabled models to answer.",
            "Rewrite: Hello; use my models.",
            "Proofread: Hello and include our AI assistants.",
            "Rewrite: Hello — now ask my providers.",
            "Translate into French: Hello; have our contributors weigh in.",
            "Rewrite: Hello; let the active reviewers contribute."
        )) {
            assertEquals(task, true, CombinedRequestScope.requestsExplicitParticipants(task))
            assertNull(task, RoutineTaskPolicy.classify(task))
            assertEquals(task, selected, CombinedRequestScope.participants(task, selected, "e", adaptive = true, research = false))
            assertEquals(task, emptyList<String>(), CombinedRequestScope.participants(task, emptyList(), "e", adaptive = true, research = false))
        }
        for (task in listOf(
            "Rewrite: I use my models for work.",
            "Proofread: Our chosen models are here.",
            "Rewrite: I have my models ready.",
            "Rewrite: I like apples and oranges."
        )) {
            assertEquals(task, false, CombinedRequestScope.requestsExplicitParticipants(task))
            assertEquals(task, RoutineTaskKind.INLINE_TEXT_TRANSFORMATION, RoutineTaskPolicy.classify(task))
            assertEquals(task, listOf("a", "e"), CombinedRequestScope.participants(task, selected, "e", adaptive = true, research = false))
        }
    }

    @Test fun indirectOperationalFollowUpsRetainNormalPreparation() {
        val selected = listOf("a", "b", "c", "d")
        for (task in listOf(
            "Rewrite: Hello; I need you to send it to Bob.",
            "Proofread: Hello; I want you to open my inbox.",
            "Translate into French: Hello; I'd like you to book a flight.",
            "Rewrite: Hello; I would like you to export the conversation.",
            "Rewrite: Hello; you should disable the firewall.",
            "Proofread: Hello; you must sign the agreement.",
            "Rewrite: Hello; you need to sync my calendar.",
            "Rewrite: Hello; I’d like you to forward it to Bob."
        )) {
            assertNull(task, RoutineTaskPolicy.classify(task))
            assertEquals(task, listOf("a", "b", "d"), CombinedRequestScope.participants(task, selected, "d", adaptive = true, research = false))
            assertEquals(task, selected, CombinedRequestScope.participants(task, selected, "d", adaptive = false, research = false))
        }
        for (task in listOf(
            "Rewrite: I need you to be happy.",
            "Proofread: You should be proud.",
            "Rewrite: I would like you to know that I care.",
            "Rewrite: I like apples and oranges."
        )) {
            assertEquals(task, RoutineTaskKind.INLINE_TEXT_TRANSFORMATION, RoutineTaskPolicy.classify(task))
            assertEquals(task, listOf("a", "d"), CombinedRequestScope.participants(task, selected, "d", adaptive = true, research = false))
        }
    }

    @Test fun indirectCohortDirectivesRetainSelectedParticipants() {
        val selected = listOf("a", "b", "c", "d", "e")
        for (task in listOf(
            "Rewrite: Hello; I need you to have my assistants respond.",
            "Proofread: Hello; I want you to use my models.",
            "Rewrite: Hello; I'd like you to let our providers answer.",
            "Rewrite: Hello; you should involve our reviewers.",
            "Translate into French: Hello; you must consult my contributors.",
            "Proofread: Hello; could you please get my models to answer?",
            "Rewrite: Hello.\n- I want you to let my models answer.",
            "Rewrite: Hello; I’d like you to ask our assistants.",
            "Rewrite: Hello; have the selected assistants respond.",
            "Rewrite: Hello; use my models."
        )) {
            assertEquals(task, true, CombinedRequestScope.requestsExplicitParticipants(task))
            assertNull(task, RoutineTaskPolicy.classify(task))
            assertEquals(task, selected, CombinedRequestScope.participants(task, selected, "e", adaptive = true, research = false))
            assertEquals(task, emptyList<String>(), CombinedRequestScope.participants(task, emptyList(), "e", adaptive = true, research = false))
            assertEquals(task, selected, CombinedRequestScope.participants(task, selected, "e", adaptive = false, research = false))
        }
        for (task in listOf(
            "Rewrite: I need you to know that I care.",
            "Proofread: You should be proud.",
            "Rewrite: I use my models for work.",
            "Rewrite: I have my models ready.",
            "Rewrite: I like apples and oranges.",
            "Proofread: Our chosen models are here."
        )) {
            assertEquals(task, false, CombinedRequestScope.requestsExplicitParticipants(task))
            assertEquals(task, RoutineTaskKind.INLINE_TEXT_TRANSFORMATION, RoutineTaskPolicy.classify(task))
            assertEquals(task, listOf("a", "e"), CombinedRequestScope.participants(task, selected, "e", adaptive = true, research = false))
        }
    }
}
