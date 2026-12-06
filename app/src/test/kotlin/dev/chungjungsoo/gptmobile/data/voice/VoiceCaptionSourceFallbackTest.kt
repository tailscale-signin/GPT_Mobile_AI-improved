package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCaptionSourceFallbackTest {
    @Test fun authorizedFallbackCanBindItsConcatenatedSourceBeforeTheFirstLocalCue() {
        assertFallbackMapping(mappedBeforeFallback = false)
    }

    @Test fun authorizedFallbackCanReplaceMappedSegmentsWithoutAcceptingRetiredRouteCues() {
        assertFallbackMapping(mappedBeforeFallback = true)
    }

    private fun assertFallbackMapping(mappedBeforeFallback: Boolean) {
        val first = "One two three. "
        val second = "Four five six."
        val full = first + second
        for (streaming in listOf(false, true)) {
            Fixture(streaming).use { fixture ->
                val session = fixture.session
                assertTrue(session.beginMessage("fallback", manual = true))
                if (streaming) session.streamReply("fallback", first) else session.reply("fallback", full)
                val local = fixture.output.operations.single()
                val nativeSource = if (streaming) first else full
                if (mappedBeforeFallback) {
                    local.started()
                    local.timed(0, nativeSource, 8..12, fixture.timing)
                    assertEquals(8..12, session.state.spokenRange)
                }
                local.failure(VoicePlaybackFailure("Controlled native fallback"), true)
                if (streaming) session.reply("fallback", full)
                val fallback = fixture.system.operations.single()
                assertEquals(full, fallback.text)
                assertNull(session.state.spokenRange)
                assertNull(session.captionCursors.value.timing)
                fallback.started()
                fallback.range(0, full, 0..2)
                assertEquals(0..2, session.state.spokenRange)

                val before = session.state
                val cursor = session.captionCursors.value
                local.started()
                local.range(0, nativeSource, 8..12)
                local.timed(0, nativeSource, 8..12, fixture.timing)
                assertEquals(before, session.state)
                assertEquals(cursor, session.captionCursors.value)
                fallback.range(0, "Foreign source.", 4..6)
                assertEquals(before, session.state)
                assertEquals(cursor, session.captionCursors.value)
                fallback.range(0, full, first.length..first.length + 3)
                assertEquals(first.length..first.length + 3, session.state.spokenRange)

                session.replay()
                val replay = fixture.output.operations.last()
                replay.started()
                replay.timed(0, full, 0..2, fixture.timing.copy(playbackId = "replay"))
                assertEquals(0..2, session.state.spokenRange)
                val replayState = session.state
                val replayCursor = session.captionCursors.value
                fallback.range(0, full, 8..12)
                local.failure(VoicePlaybackFailure("Retired producer cannot reset replay"), true)
                local.timed(0, nativeSource, 8..12, fixture.timing)
                assertEquals(replayState, session.state)
                assertEquals(replayCursor, session.captionCursors.value)
                assertEquals(1, fixture.system.operations.size)
            }
        }
    }

    @Test fun fallbackCaptionResetRequiresCurrentOutputApprovalAndPermittedSystemSpeech() {
        for (allowed in listOf(false, true)) {
            for (strict in listOf(false, true)) {
                Fixture(streaming = true).use { fixture ->
                    fixture.plugin.requireLocalOutput = strict
                    var resets = 0
                    fixture.plugin.bindCaptionSourceReset { resets++ }
                    fixture.plugin.bindPlaybackStarted {}
                    fixture.plugin.bindSpokenRange { _, _, _ -> }
                    fixture.plugin.bindTimedSpokenRange { _, _, _, _ -> }
                    val reply = requireNotNull(fixture.plugin.openReply({}, {}))
                    reply.enqueue("One two three.")
                    reply.finish()
                    val local = fixture.output.operations.single()
                    local.failure(VoicePlaybackFailure("Controlled permission decision"), allowed)
                    val expected = if (allowed && !strict) 1 else 0
                    assertEquals(expected, resets)
                    assertEquals(expected, fixture.system.operations.size)
                    fixture.plugin.stop()
                    local.failure(VoicePlaybackFailure("Retired output"), true)
                    assertEquals(expected, resets)
                }
            }
        }
    }

    @Test fun cancellationDuringCaptionResetCannotStartFallbackPlayback() {
        for (streaming in listOf(false, true)) {
            Fixture(streaming).use { fixture ->
                var resets = 0
                fixture.plugin.bindCaptionSourceReset {
                    resets++
                    fixture.plugin.stop()
                }
                fixture.plugin.bindPlaybackStarted {}
                fixture.plugin.bindSpokenRange { _, _, _ -> }
                fixture.plugin.bindTimedSpokenRange { _, _, _, _ -> }
                if (streaming) {
                    requireNotNull(fixture.plugin.openReply({}, {})).apply {
                        enqueue("One two three.")
                        finish()
                    }
                } else {
                    fixture.plugin.speak("One two three.", {}, {})
                }
                val local = fixture.output.operations.single()
                local.failure(VoicePlaybackFailure("Controlled native fallback"), true)
                assertEquals(1, resets)
                assertTrue(fixture.system.operations.isEmpty())
                local.failure(VoicePlaybackFailure("Retired native fallback"), true)
                assertEquals(1, resets)
                assertTrue(fixture.system.operations.isEmpty())
            }
        }
    }

    private class Fixture(streaming: Boolean) : AutoCloseable {
        val system = SystemAudio()
        val output = LocalOutput()
        val timing = VoiceCaptionTiming("native", 0, 1_000, 10, 1_000, 1, true)
        private val input = object : VoiceRecognitionInput {
            override var languageTag = "en-US"
            override fun listen(listener: VoiceAudio.Listener) = error("Playback cannot acquire microphone")
            override fun stop() = Unit
            override fun close() = Unit
        }
        val plugin = VoicePluginAudio(system, input, output, system::speakWithFailure) {}.apply { kokoroVoice = KokoroVoice.HEART }
        private val audio = if (streaming) {
            plugin
        } else {
            object : VoiceAudio by plugin {
                override val streamsReplies = false
            }
        }
        val session = VoiceSession(audio, { error("Playback cannot resubmit a prompt") }, {}).apply {
            access(true, false, true)
        }

        override fun close() = session.close()
    }

    private data class SystemOperation(val text: String, val started: () -> Unit, val range: SpokenRangeObserver)

    private class SystemAudio : VoiceAudio {
        override val reportsPlaybackStart = true
        private var started: (() -> Unit)? = null
        private var range: SpokenRangeObserver? = null
        val operations = mutableListOf<SystemOperation>()
        override fun bindPlaybackStarted(started: (() -> Unit)?) {
            this.started = started
        }
        override fun bindSpokenRange(spoken: SpokenRangeObserver?) {
            range = spoken
        }
        override fun listen(listener: VoiceAudio.Listener) = error("Playback cannot acquire microphone")
        override fun speak(text: String, complete: () -> Unit, error: (String) -> Unit) {
            operations += SystemOperation(text, requireNotNull(started), requireNotNull(range))
        }
        override fun stop() = Unit
        override fun close() = Unit
    }

    private data class LocalOperation(
        val started: () -> Unit,
        val range: SpokenRangeObserver,
        val timed: TimedSpokenRangeObserver,
        val failure: (VoicePlaybackFailure, Boolean) -> Unit
    )

    private class LocalOutput : KokoroOutput {
        override val reportsPlaybackStart = true
        private var started: (() -> Unit)? = null
        private var range: SpokenRangeObserver? = null
        private var timed: TimedSpokenRangeObserver? = null
        val operations = mutableListOf<LocalOperation>()
        override fun bindPlaybackStarted(started: (() -> Unit)?) {
            this.started = started
        }
        override fun bindSpokenRange(spoken: SpokenRangeObserver?) {
            range = spoken
        }
        override fun bindTimedSpokenRange(spoken: TimedSpokenRangeObserver?) {
            timed = spoken
        }
        override fun speak(text: String, voice: KokoroVoice, complete: () -> Unit, error: (String, Boolean) -> Unit) = kotlin.error("Typed source required")
        override fun speakProjectedWithFailure(text: String, voice: KokoroVoice, complete: () -> Unit, error: (VoicePlaybackFailure, Boolean) -> Unit) {
            begin(error)
        }
        override fun openReplyWithFailure(voice: KokoroVoice, complete: () -> Unit, error: (VoicePlaybackFailure, Boolean) -> Unit): VoiceReplyPlayback {
            begin(error)
            return object : VoiceReplyPlayback {
                override fun enqueue(text: String) = Unit
                override fun finish() = Unit
            }
        }
        private fun begin(error: (VoicePlaybackFailure, Boolean) -> Unit) {
            operations += LocalOperation(requireNotNull(started), requireNotNull(range), requireNotNull(timed), error)
        }
        override fun stop() = Unit
        override fun close() = Unit
    }
}
