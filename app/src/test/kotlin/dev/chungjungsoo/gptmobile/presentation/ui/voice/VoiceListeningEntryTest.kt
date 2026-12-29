package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.voice.VoiceAdmissionStage
import dev.chungjungsoo.gptmobile.data.voice.VoiceAudio
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoiceSession
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import dev.chungjungsoo.gptmobile.data.voice.VoiceTurnAdmission
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceListeningEntryTest {
    @Test fun freshRoomWaitsForReadinessThenConsumesItsOpeningAcrossRecreation() {
        val entry = VoiceListeningEntry()
        repeat(3) { assertFalse(entry.take(false, true, VoiceState())) }
        assertFalse(entry.consumed)
        assertTrue(entry.take(true, true, VoiceState()))
        assertFalse(entry.take(true, true, VoiceState()))
        val restored = VoiceListeningEntry(entry.consumed)
        assertFalse(restored.take(true, true, VoiceState()))
    }

    @Test fun savedConversationAndExplicitCancellationCannotBecomeALaterAutomaticOpening() {
        val existing = VoiceListeningEntry()
        assertFalse(existing.take(true, false, VoiceState()))
        assertFalse(existing.take(true, true, VoiceState()))
        val cancelled = VoiceListeningEntry()
        assertFalse(cancelled.take(false, true, VoiceState()))
        cancelled.cancel()
        assertFalse(cancelled.take(true, true, VoiceState()))
    }

    @Test fun restoredDraftsRepliesMuteAndFailuresKeepTheirExistingOwner() {
        val occupied = listOf(
            VoiceState(phase = VoicePhase.STARTING),
            VoiceState(phase = VoicePhase.ERROR),
            VoiceState(muted = true),
            VoiceState(hasDraft = true),
            VoiceState(awaitingReply = true),
            VoiceState(submittedDraftRequestId = "request"),
            VoiceState(transcript = "Keep my words"),
            VoiceState(reply = "Saved answer"),
            VoiceState(notice = "Stopped"),
            VoiceState(retryAtMillis = 100)
        )
        for (state in occupied) {
            val entry = VoiceListeningEntry()
            assertFalse(entry.take(true, true, state))
            assertFalse(entry.take(true, true, VoiceState()))
        }
    }

    private class Audio : VoiceAudio {
        val spoken = mutableListOf<String>()
        val listeners = mutableListOf<VoiceAudio.Listener>()
        var complete: (() -> Unit)? = null

        override fun listen(listener: VoiceAudio.Listener) {
            listeners += listener
        }

        override fun speak(text: String, complete: () -> Unit, error: (String) -> Unit) {
            spoken += text
            this.complete = complete
        }

        override fun stop() = Unit
        override fun close() = Unit
    }

    @Test fun greetingCompletesBeforeTheNormalPermissionAwareMicrophoneAndNeverSends() {
        val audio = Audio()
        val session = VoiceSession(audio, { error("Greeting cannot submit") }, {})
        val entry = VoiceListeningEntry()
        session.access(true, false, true)
        assertFalse(entry.open(session, newConversation = true, "Good morning!", readAloud = true))
        assertTrue(session.playingAssistant)
        assertEquals("Good morning!", session.state.reply)
        assertEquals(listOf("Good morning!"), audio.spoken)
        assertFalse(entry.takeAfterGreeting(session))
        requireNotNull(audio.complete).invoke()
        assertTrue(entry.takeAfterGreeting(session))
        assertFalse(entry.takeAfterGreeting(session))
        assertFalse(entry.open(session, true, "Good evening!", true))
        session.listenForConversation()
        assertTrue(audio.listeners.isEmpty())
        session.access(true, true, true)
        session.listenForConversation()
        assertEquals(1, audio.listeners.size)
        session.close()
    }

    @Test fun interruptedGreetingAndExistingRoomsNeverReopenTheMicrophone() {
        for (action in listOf("cancel", "stop", "pause", "saved room", "rotate")) {
            val audio = Audio()
            val session = VoiceSession(audio, { error("Greeting cannot submit") }, {})
            session.access(true, true, true)
            var entry = VoiceListeningEntry()
            assertFalse(entry.open(session, action != "saved room", "Happy New Year!", true))
            when (action) {
                "cancel" -> entry.cancel()
                "stop" -> session.stopTurn()
                "pause" -> session.access(true, true, false)
                "rotate" -> entry = VoiceListeningEntry(entry.consumed)
            }
            requireNotNull(audio.complete).invoke()
            assertFalse(entry.takeAfterGreeting(session))
            assertTrue(audio.listeners.isEmpty())
            assertFalse(entry.open(session, true, "Good morning!", true))
            assertEquals(1, audio.spoken.size)
            session.close()
        }
    }

    @Test fun disabledTranslationAndTextOnlyOpeningsRemainSilent() {
        for (mode in listOf("disabled", "translation", "silent")) {
            val audio = Audio()
            val session = VoiceSession(audio, { error("Greeting cannot submit") }, {})
            session.access(true, true, true)
            session.translationOnly = mode == "translation"
            if (mode == "silent") session.speaker()
            val entry = VoiceListeningEntry()
            assertTrue(entry.open(session, true, "Good morning!".takeUnless { mode == "disabled" }, true))
            assertEquals(if (mode == "silent") "Good morning!" else "", session.state.reply)
            assertTrue(audio.spoken.isEmpty())
            assertFalse(entry.takeAfterGreeting(session))
            session.close()
        }
    }

    @Test fun finalReviewedCommandGetsOneOwnedSpokenAnswerAndResumesListening() {
        val audio = Audio()
        val submissions = mutableListOf<String>()
        val session = VoiceSession(audio, {
            submissions += it
            true
        }, {}, awaitsAdmission = true, submittedRequestId = { "local" })
        session.access(true, true, true)
        session.editBeforeSend = true
        session.listenForConversation()
        val listener = audio.listeners.single()
        val command = "Remind me in 30 mins to turn off the oven"
        listener.ready()
        listener.partial(command)
        listener.final(command)
        assertTrue(submissions.isEmpty())
        session.sendDraft()
        session.sendDraft()
        assertEquals(listOf(command), submissions)
        val admission = VoiceTurnAdmission("local", 1, "assistant", VoiceAdmissionStage.ACCEPTED)
        val answer = "I’ll remind you in 30 minutes."
        assertFalse(session.deliverAssistantAnswer(admission, "old", answer, true, true))
        assertFalse(session.deliverAssistantAnswer(admission.copy(userMessageId = 1), "local", answer, true, true))
        assertTrue(session.deliverAssistantAnswer(admission, "local", answer, true, true))
        assertFalse(session.deliverAssistantAnswer(admission, "local", answer, true, true))
        assertEquals(answer, session.state.reply)
        assertEquals(1, audio.spoken.size)
        assertTrue(session.playingAssistant)
        assertFalse(session.state.hasDraft)
        requireNotNull(audio.complete).invoke()
        assertEquals(2, audio.listeners.size)
        assertEquals(listOf(command), submissions)
        session.close()
    }

    @Test fun stoppingASpokenProposalDiscardsItWithoutStoppingAnOlderModelRun() {
        val audio = Audio()
        val session = VoiceSession(audio, { true }, {}, awaitsAdmission = true, submittedRequestId = { "local" })
        session.access(true, true, true)
        session.listenForConversation()
        audio.listeners.single().final("Remind me to open the material file before class.")
        val admission = VoiceTurnAdmission("local", 1, "assistant", VoiceAdmissionStage.ACCEPTED)
        assertTrue(session.deliverAssistantAnswer(admission, "local", "Would 8:45 AM work?", true, true))
        var pending = true
        val stopped = mutableListOf<String?>()
        session.stopVoiceOwner(false, "older", { pending = false }, stopped::add)
        session.stopTurn()
        requireNotNull(audio.complete).invoke()
        assertFalse(pending)
        assertTrue(stopped.isEmpty())
        assertEquals(1, audio.listeners.size)
        assertTrue(session.beginMessage("model"))
        session.stopVoiceOwner(false, "model", { error("Model owns this turn") }, stopped::add)
        assertEquals(listOf("model"), stopped)
        session.close()
    }

    @Test fun missingSpeechModelCanResumeTheActiveConversationButExplicitSilenceCannot() {
        for (mode in listOf("missing", "silent", "blocked", "stopped")) {
            val audio = Audio()
            val session = VoiceSession(audio, { true }, {}, awaitsAdmission = true, submittedRequestId = { "local" })
            session.access(true, true, true)
            session.listenForConversation()
            audio.listeners.single().final("Remind me in 30 minutes to turn off the oven")
            val admission = VoiceTurnAdmission("local", 1, "assistant", VoiceAdmissionStage.ACCEPTED)
            if (mode == "blocked") session.automaticListeningAvailable = { false }
            if (mode == "stopped") session.stopAutomaticListening()
            session.deliverAssistantAnswer(admission, "local", "Reminder saved.", true, readAloud = false, continueListeningAfterTextOnly = mode != "silent")
            assertEquals(mode, if (mode == "missing") 2 else 1, audio.listeners.size)
            assertTrue(audio.spoken.isEmpty())
            session.close()
        }
    }

    @Test fun stoppedRevokedAndMutedCommandsCannotStartAudioOrBlockTheNextTurn() {
        for (mode in listOf("stopped", "revoked", "silent", "translation", "background")) {
            val audio = Audio()
            val session = VoiceSession(audio, { true }, {}, awaitsAdmission = true, submittedRequestId = { "local" })
            session.access(true, true, true)
            session.listenForConversation()
            audio.listeners.single().final("Remind me in 30 minutes to turn off the oven")
            val admission = VoiceTurnAdmission("local", 1, "assistant", VoiceAdmissionStage.ACCEPTED)
            when (mode) {
                "stopped" -> session.stopTurn()
                "translation" -> session.translationOnly = true
                "background" -> {
                    session.access(true, true, false)
                    session.access(true, true, true)
                }
            }
            session.deliverAssistantAnswer(admission, "local", "Reminder saved.", mode != "revoked", mode != "silent")
            assertTrue(audio.spoken.isEmpty())
            assertFalse(session.state.awaitingReply)
            assertFalse(session.state.hasDraft)
            if (mode in setOf("silent", "background")) assertEquals("Reminder saved.", session.state.reply)
            session.close()
        }
    }
}
