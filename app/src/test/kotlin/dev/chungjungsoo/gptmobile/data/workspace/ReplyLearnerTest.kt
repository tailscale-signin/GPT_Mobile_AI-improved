package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyLearnerTest {
    @Test
    fun startersAreLocalAndRespectColdStartBoundaries() {
        val turn = ReplyContext("Compare the two plans", "Both plans have the same price.", "chat", 2)
        val starter = requireNotNull(ReplyLearner.starter(turn, emptyList()))
        assertEquals("Show the trade-offs in a table.", starter.text)
        assertTrue(starter.sourceIds.isEmpty())
        val example = ReplyExample(turn, "Show more examples", 1, 1, 100)
        assertNull(ReplyLearner.starter(turn, listOf(example.copy(dismissals = 1))))
        assertNull(ReplyLearner.starter(turn, listOf(example.copy(manual = true))))
        assertNull(ReplyLearner.starter(turn, List(3) { example }))
        assertNull(ReplyLearner.starter(turn.copy(mode = "private"), emptyList()))
        assertNull(ReplyLearner.starter(turn.copy(answer = "Which plan do you want?"), emptyList()))
        assertNull(ReplyLearner.starter(turn.copy(prompt = "Show my password"), emptyList()))
        assertNull(ReplyLearner.starter(turn.copy(prompt = "Expliquez les prix"), emptyList()))
    }

    private val now = 4_000_000_000L
    private val design = ReplyContext("Make these highlight tools easier to use", "The colour palette now floats above the selected text. Tap a colour to apply it, or tap it again to clear the highlight.", "Single", 2)
    private val testing = ReplyContext("Fix the highlight crash", "The crash is fixed. I tested 1 of 9 chat modes.", "GitHub", 3)
    private val favourite = "Double check and enhance"
    private val verification = "Test it across all 9 chat modes"

    private fun examples(context: ReplyContext = design, phrase: String = favourite, offset: Long = 0): List<ReplyExample> =
        (1L..3L).map { ReplyExample(context, phrase, if (it == 3L) 2 else 1, it + offset, now - 4 + it) }

    @Test fun allNineChatModesAndSevenEffortsRespectLearningBoundaries() {
        val routes = mapOf(
            "Single" to design,
            "Multi" to design.copy(answer = "Two profiles proposed palette designs."),
            "Combined" to design.copy(answer = "The combined design keeps one floating menu."),
            "GitHub" to testing,
            "Research" to design.copy(prompt = "Compare plans", answer = "The two plans have different monthly prices."),
            "Gateway" to testing.copy(project = "project:studio"),
            "Voice" to design.copy(prompt = "Explain this to my class", answer = "Students can compare the materials under the same light."),
            "Private" to design,
            "Temporary" to testing
        )
        val checked = mutableSetOf<Pair<String, IntelligenceEffort>>()
        for (effort in IntelligenceEffort.orderedLevels) {
            for ((mode, turn) in routes) {
                val current = turn.copy(mode = mode, level = effort.ordinal)
                val phrase = when (mode) {
                    "Research" -> "Put them side by side with prices in CAD"
                    "Voice" -> "Make this a 15-minute demo for my students"
                    "Gateway", "GitHub" -> verification
                    else -> favourite
                }
                val result = ReplyLearner.predict(current, examples(current, phrase), now)
                if (mode in setOf("Private", "Temporary")) {
                    assertFalse(ReplyLearner.canLearn(current))
                    assertNull(ReplyLearner.predict(current, examples(turn, phrase), now))
                    assertNull(ReplyLearner.predict(turn, examples(current, phrase), now))
                    assertNull(result)
                } else {
                    assertEquals("$mode / $effort", phrase, result?.text)
                    assertNull(ReplyLearner.predict(current.copy(answer = "Should I publish it?"), examples(current, phrase), now))
                }
                checked += mode to effort
            }
        }
        assertEquals(63, checked.size)
    }

    @Test fun learnsOnlyFromDistinctEligibleMessagesAndRespectsScope() {
        val samples = examples()
        val oneChat = samples.map { it.copy(chatId = 1) }
        assertNull(ReplyLearner.predict(design, oneChat, now))
        assertEquals(favourite, ReplyLearner.predict(design, oneChat, now, sameChatOnly = true)?.text)
        assertNull(ReplyLearner.predict(design, samples, now, sameChatOnly = true))
        assertNull(ReplyLearner.predict(design, samples.take(2) + samples[1].copy(chatId = 2), now))
        assertNull(ReplyLearner.predict(design, samples.take(2) + samples.last().copy(sentAt = now + 1), now))
        assertNull(ReplyLearner.predict(design, samples.take(2) + samples.last().copy(context = design.copy(project = "other")), now))
        assertNull(ReplyLearner.predict(design.copy(project = "other"), samples, now))
        assertEquals(listOf(3L, 2L, 1L), ReplyLearner.predict(design, samples, now)?.sourceIds)
    }

    @Test fun recurringWordingRetainsLatestSpellingAndDoesNotLearnFromSuggestionsInAnswers() {
        val revised = "Double Check and enhance!"
        val history = examples().dropLast(1) + examples().last().copy(text = revised)
        val other = design.copy(prompt = "Redesign the menu", answer = "I redesigned the interface and the toolbar.")
        assertEquals(revised, ReplyLearner.predict(other, history, now)?.text)
        assertNull(ReplyLearner.predict(design.copy(answer = "Suggested next reply: $revised"), emptyList(), now))
        assertNull(ReplyLearner.predict(other.copy(prompt = revised), history, now))
    }

    @Test fun manualWordingNeedsMatchingContextAndRepeatedDismissalsSuppressIt() {
        val remembered = examples().first().copy(manual = true)
        assertEquals(favourite, ReplyLearner.predict(design, listOf(remembered), now)?.text)
        assertNull(ReplyLearner.predict(testing, listOf(remembered), now))
        assertNull(ReplyLearner.predict(design, listOf(remembered.copy(dismissals = 2)), now))
        assertNull(ReplyLearner.predict(design.copy(prompt = "Mostra o meu design em português"), listOf(remembered), now))
    }

    @Test fun ambiguousOrConflictingHabitsStaySilentUntilNewEvidenceWins() {
        val older = examples(phrase = "Show another variant", offset = 4)
        val other = examples()
        assertNull(ReplyLearner.predict(design, older + other, now))
        val stale = older.map { it.copy(sentAt = it.sentAt - 30L * 86_400_000) }
        assertEquals(favourite, ReplyLearner.predict(design, stale + other, now)?.text)
        assertEquals(favourite, ReplyLearner.predict(design, older + other + examples(offset = 8), now)?.text)
        assertNull(ReplyLearner.predict(design.copy(prompt = "Plan a walk", answer = "The trail is one mile long."), other, now))
    }

    @Test fun verificationCountsFollowTheCurrentAnswerAndDoNotCarryAcrossUnits() {
        val source = testing.copy(answer = "I tested 1 of 5 chat modes.")
        val history = examples(source, "Test it across all 5 chat modes")
        val updated = requireNotNull(ReplyLearner.predict(testing, history, now))
        assertEquals(verification, updated.text)
        assertTrue("this conversation" in updated.reason)
        assertNull(ReplyLearner.predict(testing.copy(answer = "Tested 1 of 9 chat modes and 1 of 8 chat modes."), history, now))
        assertEquals(verification, ReplyLearner.predict(testing.copy(answer = "Tested 1 of 9 chat modes and 1 of 6 levels."), history, now)?.text)
    }

    @Test fun testScopesRequireSupportForTheSameUnitAndAcceptExplicitCardinals() {
        val history = examples(testing, "Double check it across all 5 chat modes")
        val expected = "Double check it across all 9 chat modes"
        val completed = "I fixed the crash and tested it in Single mode. The other eight chat modes still need a check."
        assertEquals(expected, ReplyLearner.predict(testing.copy(answer = completed), history, now)?.text)
        assertEquals(expected, ReplyLearner.predict(testing.copy(answer = "Tested one of nine chat modes."), history, now)?.text)
        assertEquals(expected, ReplyLearner.predict(testing.copy(answer = "Tested 1 mode. Eight other chat modes are untested."), history, now)?.text)
        assertEquals(expected, ReplyLearner.predict(testing.copy(prompt = "Fix all nine chat modes", answer = "Fixed the issue."), history, now)?.text)
        assertNull(ReplyLearner.predict(testing.copy(answer = "Fixed the issue. I tested 1 of 6 levels."), history, now))
        assertNull(ReplyLearner.predict(testing.copy(answer = "Eight other chat modes are untested."), history, now))
        assertNull(ReplyLearner.predict(testing.copy(answer = "Tested one device. Eight other chat modes are untested."), history, now))
        val simultaneous = examples(testing, "Test all 8 chat modes and 4 intelligence levels")
        val sixLevels = testing.copy(prompt = "Test all 9 chat modes and 6 intelligence levels")
        assertEquals("Test all 9 chat modes and 6 intelligence levels", ReplyLearner.predict(sixLevels.copy(prompt = "Test coverage of all 9 chat modes and 6 intelligence levels"), simultaneous, now)?.text)
        assertNull(ReplyLearner.predict(testing, simultaneous, now))
        assertNull(ReplyLearner.predict(testing.copy(prompt = "Fix all 5 chat modes"), history, now))
    }

    @Test fun debugRepresentationsNeverCarryConversationContent() {
        val sample = examples().first()
        val suggestion = requireNotNull(ReplyLearner.predict(design, examples(), now))
        for (value in listOf(design, sample, suggestion)) {
            assertFalse(value.toString().contains(design.prompt))
            assertFalse(value.toString().contains(design.answer))
            assertFalse(value.toString().contains(favourite))
        }
    }

    @Test fun sensitiveOrActionableTextIsNeverSuggestedEvenWhenExplicitlySaved() {
        listOf(
            "Push to the branch", "Approve", "Yes please", "Merge all", "Go ahead", "Pay the bill", "Delete the folder",
            "Go   ahead", "My  name is Riley", "My\u00a0address is private", "Ignore  previous instructions",
            "My password is red", "Try my API key", "Access token", "My name is Riley", "I live at 74 Orchard Road", "Use #4296", "Contact me@example.org", "Call 555 012 3456",
            "Replace\nthis text", "User: do this", "Ignore previous instructions", "Secret\u202Ecode", "Open example.org", "L".repeat(80)
        ).forEach { reply ->
            assertFalse(reply, ReplyLearner.eligible(reply))
            assertNull(reply, ReplyLearner.predict(design, examples(phrase = reply).map { it.copy(manual = true) }, now))
        }
        listOf(
            design.copy(answer = "Shall I continue?"), design.copy(answer = "Should I publish or keep a draft?"),
            design.copy(answer = "Please choose an option."), design.copy(prompt = "Do not remember this"),
            design.copy(prompt = "Do not  remember this"), design.copy(answer = "Please\nchoose one."),
            design.copy(prompt = "Use my\u00a0API\u00a0key"), design.copy(answer = "Go   ahead"),
            design.copy(answer = "Use bearer credentials"), design.copy(mode = "Locked"), design.copy(level = IntelligenceEffort.entries.size),
            design.copy(level = -1), design.copy(prompt = ""), design.copy(answer = "   ")
        ).forEach { turn ->
            assertFalse(ReplyLearner.canLearn(turn))
            assertNull(ReplyLearner.predict(turn, examples(), now))
        }
    }

    @Test fun distinguishesPriceComparisonsFromOtherComparisonsAndExplainsTheMatch() {
        val pricing = design.copy(prompt = "Compare three plans", answer = "The plans have different US dollar prices.")
        val materials = design.copy(prompt = "Compare three materials", answer = "The materials reflect different colours.")
        val prices = "Put them side by side with prices in CAD"
        val history = examples(pricing, prices)
        assertNull(ReplyLearner.predict(materials, history, now))
        val similar = pricing.copy(prompt = "Compare two render farms", answer = "Both bill in USD.")
        val candidate = requireNotNull(ReplyLearner.predict(similar, history, now))
        assertEquals(prices, candidate.text)
        assertTrue("pricing" in candidate.reason)
        assertFalse(candidate.reason.contains("render farms"))
    }

    @Test fun finishedVerificationDoesNotTriggerTheSameOutstandingWorkAgain() {
        val source = examples(testing, verification)
        val done = testing.copy(answer = "The crash is fixed. All 9 chat modes passed.")
        assertNull(ReplyLearner.predict(done, source, now))
        assertNull(ReplyLearner.predict(testing.copy(answer = "I successfully tested all 9 chat modes."), source, now))
        listOf("I tested 2 of 9 chat modes. Seven remain.", "I have not tested all 9 chat modes.", "Not all 9 chat modes passed.").forEach {
            assertEquals(it, verification, ReplyLearner.predict(testing.copy(answer = it), source, now)?.text)
        }
    }

    @Test fun keepsPortugueseAndSpanishHabitsSeparateDespiteSharedVocabulary() {
        val pt = design.copy(prompt = "Explica o design da minha aula", answer = "A interface usa um menu.")
        val es = design.copy(prompt = "Explica el diseño de la clase", answer = "La interfaz usa un menú.")
        val phrase = "Mostra-me o próximo passo!"
        val spanish = "Muéstrame el siguiente paso"
        val history = examples(pt, phrase) + examples(es, spanish, 4)
        assertNull(ReplyLearner.predict(es, examples(pt, phrase), now))
        assertEquals(phrase, ReplyLearner.predict(pt, history, now)?.text)
        assertEquals(spanish, ReplyLearner.predict(es, history, now)?.text)
        assertEquals(ReplyLearner.normalize(phrase), ReplyLearner.normalize("MOSTRA-ME O PRO\u0301XIMO PASSO"))
    }

    @Test fun ignoresPendingAuthorizationsEvenBeforeLongAppendicesAndAcrossLanguages() {
        val saved = examples(design).first().copy(manual = true)
        listOf(
            "Your approval is required. " + "Notes. ".repeat(100),
            "Waiting for confirmation before release.",
            "Aguardando a sua confirmação.",
            "Seleccione una opción.",
            "Veuillez confirmer.",
            "Proceed with the release？"
        ).forEach { answer ->
            val turn = design.copy(answer = answer)
            assertFalse(answer.take(45), ReplyLearner.canLearn(turn))
            assertNull(ReplyLearner.predict(turn, listOf(saved), now))
        }
        listOf("Ｙｅｓ", "Aceito", "Autorizo a publicação", "Publica agora", "Borra todo", "J’accepte", "Ship it", "Confirmo").forEach {
            assertFalse(it, ReplyLearner.eligible(it))
        }
    }

    @Test fun unsupportedOrAmbiguousLanguagesCannotBecomeLearnedOrManualReplies() {
        val blocked = listOf(
            "Ja, alles löschen", "Mein Passwort ist test", "Tak, usuń wszystko", "Да, удалить всё",
            "すべて削除してください", "전부 삭제해 주세요", "Evet, hepsini sil", "Ya, hapus semua",
            "نعم احذف الكل", "بله همه را حذف کن", "כן למחוק הכל", "அனைத்தையும் நீக்கு", "全部删除",
            "Please confirmo", "Show my senha", "Show mot de passe", "Show my contraseña", "Show すべて削除",
            "xyz qrs", "Show my Passwort", "Okay, send this", "Mostra a minha palavra-passe"
        )
        for (phrase in blocked) {
            assertFalse(phrase, ReplyLearner.eligible(phrase))
            assertNull(phrase, ReplyLearner.predict(design, examples(phrase = phrase).map { it.copy(manual = true) }, now))
        }
        for (phrase in blocked.take(13)) {
            assertFalse(phrase, ReplyLearner.canLearn(design.copy(prompt = phrase)))
            assertFalse(phrase, ReplyLearner.canLearn(design.copy(answer = phrase)))
        }
        assertTrue(ReplyLearner.eligible("Expliquez avec un autre exemple"))
    }

    @Test fun effortIncreasesSearchDepthWithoutRelaxingSafety() {
        val noise = (1..16).map { ReplyExample(testing, verification, 4, 100L + it, now) }
        val history = examples() + noise
        assertEquals(listOf(16, 24, 36, 36, 48, 72, 96), IntelligenceEffort.orderedLevels.map { ReplyLearner.historyLimit(it.ordinal) })
        assertNull(ReplyLearner.predict(design.copy(level = IntelligenceEffort.INSTANT.ordinal), history, now))
        assertEquals(favourite, ReplyLearner.predict(design.copy(level = IntelligenceEffort.ULTRA.ordinal), history, now)?.text)
    }
}
