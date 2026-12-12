package dev.chungjungsoo.gptmobile.data.voice

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketCaptionCompletionTest {
    @Test fun acceptedFinalSourceSupersedesQueuedPartialsWithoutRepeatingTheirNativeWork() {
        assertFinalSourcePriority(accepted = true)
    }

    @Test fun rejectedFinalSourceKeepsQueuedPartialsAvailableForAcousticFallback() {
        assertFinalSourcePriority(accepted = false)
    }

    @Test fun failedFinalSourceKeepsQueuedPartialsAfterNativeRetirement() {
        assertFinalSourcePriority(accepted = false, fails = true)
    }

    @Test fun emptyFinalResultCannotSupersedeQueuedPartialCaptions() {
        assertFinalSourcePriority(accepted = false, rejection = PocketCaptionStatus.ALIGNED)
    }

    private fun assertFinalSourcePriority(accepted: Boolean, fails: Boolean = false, rejection: PocketCaptionStatus = PocketCaptionStatus.ACOUSTIC_REJECTION) {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = CopyOnWriteArrayList<String>()
        val updates = LinkedBlockingQueue<VoiceCaptionUpdate>()
        val completed = CountDownLatch(if (accepted) 2 else 3)
        val copies = CopyOnWriteArrayList<FloatArray>()
        val retirements = AtomicInteger()
        val sourcePcm = listOf(FloatArray(30_000) { .25f }, FloatArray(24_000) { .5f }, FloatArray(24_000) { .75f })
        val played = ArrayList<Float>()
        val expected = listOf(cue(0, 3, 480, 23_000), cue(5, 8, 25_000, 47_000), cue(10, 15, 49_000, 71_000))
        val aligner = object : PocketCaptionAlignmentEngine {
            override fun align(text: String, samples: FloatArray, checkActive: () -> Unit): PocketCaptionAlignment = error("Typed source required")

            override fun alignNeighborhood(text: String, samples: FloatArray, languageTag: String?, neighborhood: PocketCaptionNeighborhood, checkActive: () -> Unit): PocketCaptionAlignment {
                val word = text.toByteArray().copyOfRange(neighborhood.targetStartByte, neighborhood.targetEndByte).decodeToString()
                calls.add(word)
                copies.add(samples)
                if (word == "One.") {
                    entered.countDown()
                    assertTrue(release.await(3, TimeUnit.SECONDS))
                }
                checkActive()
                return PocketCaptionAlignment(PocketCaptionStatus.ALIGNED, listOf(cue(neighborhood.targetStartByte, neighborhood.targetEndByte - 1, 480, 20_000)))
            }

            override fun alignWindow(text: String, samples: FloatArray, languageTag: String?, leadingContextFrames: Int, trailingContextFrames: Int, checkActive: () -> Unit): PocketCaptionAlignment {
                calls.add("complete")
                copies.add(samples)
                assertEquals("One. Two. Three.", text)
                assertEquals(0, leadingContextFrames)
                assertEquals(0, trailingContextFrames)
                assertArrayEquals(sourcePcm.flatMap { it.asList() }.toFloatArray(), samples, 0f)
                checkActive()
                if (fails) error("Controlled final native failure")
                return if (accepted) PocketCaptionAlignment(PocketCaptionStatus.ALIGNED, expected) else PocketCaptionAlignment(rejection)
            }

            override fun close() {
                retirements.incrementAndGet()
            }
        }
        val source = source { emit ->
            emit(VoicePcmChunk(sourcePcm[0], wordCues = listOf(VoiceWordCue(0, 4, 0, 24_000))))
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            emit(VoicePcmChunk(sourcePcm[1], wordCues = listOf(VoiceWordCue(5, 9, 24_000, 48_000))))
            emit(VoicePcmChunk(sourcePcm[2], wordCues = listOf(VoiceWordCue(10, 16, 48_000, 72_000))))
        }
        engine(source, aligner).use { engine ->
            try {
                engine.setCaptionAlignmentEnabled(true)
                engine.streamCaptioned("One. Two. Three.", 0, 1f, {
                    updates.add(it)
                    completed.countDown()
                }) { chunk ->
                    played.addAll(chunk.samples.asList())
                    true
                }
                assertEquals("Synthesis must finish while the running native request remains blocked", 1L, release.count)
                assertEquals(3, engine.captionWorkState.pendingWindows)
                release.countDown()
                assertTrue(completed.await(3, TimeUnit.SECONDS))
                await { engine.captionWorkState.pendingWindows == 0 && copies.all { pcm -> pcm.all { it == 0f } } }
                assertEquals(if (accepted) listOf("One.", "complete") else listOf("One.", "complete", "Two.", "Three."), calls.toList())
                if (accepted) {
                    assertEquals(expected, updates.last().wordCues)
                    assertEquals(PocketCaptionStatus.ALIGNED, engine.captionStatus)
                    assertEquals(3, engine.captionAlignmentEvidence?.alignedWords)
                } else {
                    assertEquals(listOf(0, 5, 10), updates.map { it.startByte })
                    assertTrue(updates.all { it.wordCues.isNotEmpty() })
                }
                assertTrue(copies.all { pcm -> pcm.all { it == 0f } })
                assertEquals(if (accepted) 108_000 else 180_000, copies.sumOf { it.size })
                assertEquals(if (fails) 1 else 0, retirements.get())
            } finally {
                release.countDown()
            }
        }
        assertArrayEquals(sourcePcm.flatMap { it.asList() }.toFloatArray(), played.toFloatArray(), 0f)
    }

    @Test fun sealedSourceRefinesAlreadySubmittedWordsOnceWithTheExactRetainedAudio() {
        val rolling = ArrayList<PocketCaptionWindow>()
        val complete = ArrayList<PocketCaptionWindow>()
        val capture = capture(rolling, complete)
        val first = FloatArray(30_000) { .25f }
        val second = FloatArray(24_000) { .5f }
        capture.appendText("One. Two.")
        capture.accept(VoicePcmChunk(first, wordCues = listOf(VoiceWordCue(0, 4, 0, 24_000))))
        capture.accept(VoicePcmChunk(second, wordCues = listOf(VoiceWordCue(5, 9, 24_000, 48_000))))
        assertEquals(2, rolling.size)
        capture.finish(sourceComplete = true)
        capture.finish(sourceComplete = true)
        val final = complete.single()
        assertEquals("One. Two.", final.text)
        assertEquals(0, final.startByte)
        assertEquals(0L, final.startFrame)
        assertEquals(54_000L, final.endFrame)
        assertEquals(0, final.leadingContextFrames)
        assertEquals(0, final.trailingContextFrames)
        assertNull(final.neighborhood)
        capture.close()
        capture.appendText(" Late.")
        capture.accept(VoicePcmChunk(first))
        capture.finish(sourceComplete = true)
        assertEquals(1, complete.size)
        assertArrayEquals(first + second, final.samples, 0f)
        assertArrayEquals(FloatArray(30_000) { .25f }, first, 0f)
        assertArrayEquals(FloatArray(24_000) { .5f }, second, 0f)
    }

    @Test fun anIdenticalWholeMandatoryWindowDoesNotRunAgainAtCompletion() {
        val rolling = ArrayList<PocketCaptionWindow>()
        val complete = ArrayList<PocketCaptionWindow>()
        capture(rolling, complete, wordTiming = false).use { capture ->
            capture.appendText("Whole source.")
            capture.accept(VoicePcmChunk(FloatArray(8_000) { .3f }))
            capture.finish(sourceComplete = true)
            assertEquals(1, rolling.size)
            assertEquals("Whole source.", rolling.single().text)
            assertEquals(0L, rolling.single().startFrame)
            assertEquals(0, rolling.single().leadingContextFrames)
            assertEquals(0, rolling.single().trailingContextFrames)
            assertNull(rolling.single().neighborhood)
            assertTrue(complete.isEmpty())
        }
    }

    @Test fun completionRequiresSealedUntruncatedTextAndAllAudioWithinTheOriginalCaps() {
        data class Case(val text: String, val frames: Int, val sealed: Boolean = true, val truncate: Boolean = false)
        val cases = listOf(
            Case("One. Two.", 54_000, sealed = false),
            Case("One. Two.", 54_000, truncate = true),
            Case("one two three four five six seven eight nine", 54_000),
            Case("a".repeat(PocketCaptionPolicy.MAX_PHRASE_CHARACTERS + 1), 54_000),
            Case("One. Two.", PocketCaptionPolicy.MAX_PHRASE_FRAMES + 1),
            Case("One. Two.", 0),
            Case("   ", 54_000)
        )
        for (case in cases) {
            val complete = ArrayList<PocketCaptionWindow>()
            capture(ArrayList(), complete).use { capture ->
                capture.appendText(case.text)
                if (case.truncate) capture.appendText("x".repeat(VoiceIncrementalStreamLimits.MAX_INPUT_BYTES + 1))
                capture.accept(VoicePcmChunk(FloatArray(case.frames), wordCues = listOf(VoiceWordCue(0, 4, 0, 24_000))))
                capture.finish(sourceComplete = case.sealed)
                assertTrue("A complete-source request must not escape the ${case.copy(text = "<source>")} boundary", complete.isEmpty())
            }
        }
    }

    @Test fun failedRollingTargetsCanBeReconciledAfterEosWithoutChangingPlayedPcm() {
        val updates = LinkedBlockingQueue<VoiceCaptionUpdate>()
        val firstPcm = FloatArray(30_000) { .25f }
        val secondPcm = FloatArray(30_000) { .5f }
        val played = ArrayList<Float>()
        val completeCalls = AtomicInteger()
        val ownedFinal = AtomicReference<FloatArray>()
        val source = source { emit ->
            emit(VoicePcmChunk(firstPcm, wordCues = listOf(VoiceWordCue(0, 4, 0, 24_000))))
            assertTrue(requireNotNull(updates.poll(3, TimeUnit.SECONDS)).wordCues.isEmpty())
            emit(VoicePcmChunk(secondPcm, wordCues = listOf(VoiceWordCue(5, 9, 24_000, 48_000))))
            assertTrue(requireNotNull(updates.poll(3, TimeUnit.SECONDS)).wordCues.isEmpty())
        }
        val aligned = listOf(cue(0, 3, 480, 20_000), cue(5, 8, 26_000, 49_000))
        val aligner = object : PocketCaptionAlignmentEngine {
            override fun align(text: String, samples: FloatArray, checkActive: () -> Unit): PocketCaptionAlignment = error("Typed window required")

            override fun alignNeighborhood(text: String, samples: FloatArray, languageTag: String?, neighborhood: PocketCaptionNeighborhood, checkActive: () -> Unit): PocketCaptionAlignment {
                checkActive()
                return PocketCaptionAlignment(PocketCaptionStatus.TEXT_MISMATCH)
            }

            override fun alignWindow(text: String, samples: FloatArray, languageTag: String?, leadingContextFrames: Int, trailingContextFrames: Int, checkActive: () -> Unit): PocketCaptionAlignment {
                checkActive()
                completeCalls.incrementAndGet()
                ownedFinal.set(samples)
                assertEquals("One. Two.", text)
                assertEquals(0, leadingContextFrames)
                assertEquals(0, trailingContextFrames)
                assertArrayEquals(firstPcm + secondPcm, samples, 0f)
                return PocketCaptionAlignment(PocketCaptionStatus.ALIGNED, aligned)
            }

            override fun close() = Unit
        }
        engine(source, aligner).use { engine ->
            engine.setCaptionAlignmentEnabled(true)
            engine.streamCaptioned("One. Two.", 0, 1f, updates::add) { chunk ->
                played.addAll(chunk.samples.asList())
                true
            }
            val final = requireNotNull(updates.poll(3, TimeUnit.SECONDS))
            assertEquals(0, final.startByte)
            assertEquals(9, final.endByte)
            assertEquals(aligned, final.wordCues)
            assertEquals(2, engine.captionAlignmentEvidence?.alignedWords)
            assertEquals(PocketCaptionStatus.ALIGNED, engine.captionStatus)
            assertEquals(1, completeCalls.get())
        }
        assertTrue(ownedFinal.get().all { it == 0f })
        assertArrayEquals(firstPcm + secondPcm, played.toFloatArray(), 0f)
    }

    @Test fun aRejectedFinalRefinementCannotPublishAnEmptyReplacementOverVerifiedPartialCues() {
        val updates = LinkedBlockingQueue<VoiceCaptionUpdate>()
        val partial = listOf(cue(0, 3, 480, 20_000), cue(5, 8, 12_000, 30_000))
        val fullEntered = CountDownLatch(1)
        val source = source { emit ->
            emit(VoicePcmChunk(FloatArray(30_000) { .25f }, wordCues = listOf(VoiceWordCue(0, 4, 0, 24_000))))
            assertEquals(listOf(partial[0]), requireNotNull(updates.poll(3, TimeUnit.SECONDS)).wordCues)
            emit(VoicePcmChunk(FloatArray(24_000) { .5f }, wordCues = listOf(VoiceWordCue(5, 9, 24_000, 48_000))))
            assertTrue(requireNotNull(updates.poll(3, TimeUnit.SECONDS)).wordCues.isNotEmpty())
        }
        val aligner = object : PocketCaptionAlignmentEngine {
            override fun align(text: String, samples: FloatArray, checkActive: () -> Unit): PocketCaptionAlignment = error("Typed window required")

            override fun alignNeighborhood(text: String, samples: FloatArray, languageTag: String?, neighborhood: PocketCaptionNeighborhood, checkActive: () -> Unit): PocketCaptionAlignment =
                PocketCaptionAlignment(PocketCaptionStatus.ALIGNED, listOf(partial[if (neighborhood.targetStartByte == 0) 0 else 1]))

            override fun alignWindow(text: String, samples: FloatArray, languageTag: String?, leadingContextFrames: Int, trailingContextFrames: Int, checkActive: () -> Unit): PocketCaptionAlignment {
                fullEntered.countDown()
                return PocketCaptionAlignment(PocketCaptionStatus.ACOUSTIC_REJECTION)
            }

            override fun close() = Unit
        }
        engine(source, aligner).use { engine ->
            engine.setCaptionAlignmentEnabled(true)
            engine.streamCaptioned("One. Two.", 0, 1f, updates::add) { true }
            assertTrue(fullEntered.await(3, TimeUnit.SECONDS))
            await { engine.captionStatus == PocketCaptionStatus.ACOUSTIC_REJECTION }
            assertEquals(PocketCaptionStatus.ACOUSTIC_REJECTION, engine.captionStatus)
            assertEquals(2, engine.captionAlignmentEvidence?.alignedWords)
        }
        assertTrue("A rejection must remain diagnostic-only", updates.isEmpty())
    }

    @Test fun aFinalAlignmentCannotPublishIntoANewerGenerationAndItsOwnedCopyIsErased() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val copied = AtomicReference<FloatArray>()
        val updates = LinkedBlockingQueue<VoiceCaptionUpdate>()
        val pcm = FloatArray(54_000) { .375f }
        val aligner = object : PocketCaptionAlignmentEngine {
            override fun align(text: String, samples: FloatArray, checkActive: () -> Unit): PocketCaptionAlignment = error("Typed window required")

            override fun alignNeighborhood(text: String, samples: FloatArray, languageTag: String?, neighborhood: PocketCaptionNeighborhood, checkActive: () -> Unit): PocketCaptionAlignment =
                PocketCaptionAlignment(PocketCaptionStatus.TEXT_MISMATCH)

            override fun alignWindow(text: String, samples: FloatArray, languageTag: String?, leadingContextFrames: Int, trailingContextFrames: Int, checkActive: () -> Unit): PocketCaptionAlignment {
                copied.set(samples)
                entered.countDown()
                assertTrue(release.await(3, TimeUnit.SECONDS))
                checkActive()
                return PocketCaptionAlignment(PocketCaptionStatus.ALIGNED, listOf(cue(0, 3, 480, 20_000), cue(5, 8, 26_000, 49_000)))
            }

            override fun close() = Unit
        }
        engine(
            source { emit ->
                emit(VoicePcmChunk(pcm, wordCues = listOf(VoiceWordCue(0, 4, 0, 24_000), VoiceWordCue(5, 9, 24_000, 48_000))))
            },
            aligner
        ).use { engine ->
            try {
                engine.setCaptionAlignmentEnabled(true)
                engine.streamCaptioned("One. Two.", 0, 1f, updates::add) { true }
                assertTrue(entered.await(3, TimeUnit.SECONDS))
                updates.clear()
                engine.resetCancellation()
                release.countDown()
                await { copied.get().all { it == 0f } }
            } finally {
                release.countDown()
            }
        }
        assertTrue(updates.isEmpty())
        assertTrue(copied.get().all { it == 0f })
        assertArrayEquals(FloatArray(54_000) { .375f }, pcm, 0f)
    }

    @Test fun incrementalCompletionNeedsAnObservedEndOfInputRatherThanOnlyADelegateReturn() {
        for (readsEnd in listOf(false, true)) {
            val calls = AtomicInteger()
            val consumed = AtomicInteger()
            val updates = LinkedBlockingQueue<VoiceCaptionUpdate>()
            val firstEntered = CountDownLatch(1)
            val releaseFirst = CountDownLatch(1)
            val order = CopyOnWriteArrayList<String>()
            val source = object : VoicePhraseEngine {
                override val supportsIncrementalInput = true
                override fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) = error("Incremental source expected")
                override fun streamInput(nextText: () -> String?, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
                    assertEquals("One. Two.", nextText())
                    emit(VoicePcmChunk(FloatArray(54_000), wordCues = listOf(VoiceWordCue(0, 4, 0, 24_000), VoiceWordCue(5, 9, 24_000, 48_000))))
                    assertTrue(firstEntered.await(3, TimeUnit.SECONDS))
                    if (readsEnd) assertNull(nextText())
                }
                override fun resetCancellation() = Unit
                override fun cancel() = Unit
                override fun close() = Unit
            }
            val aligner = object : PocketCaptionAlignmentEngine {
                override fun align(text: String, samples: FloatArray, checkActive: () -> Unit): PocketCaptionAlignment = error("Typed window required")
                override fun alignNeighborhood(text: String, samples: FloatArray, languageTag: String?, neighborhood: PocketCaptionNeighborhood, checkActive: () -> Unit): PocketCaptionAlignment {
                    order.add("partial")
                    if (neighborhood.targetStartByte == 0) {
                        firstEntered.countDown()
                        assertTrue(releaseFirst.await(3, TimeUnit.SECONDS))
                    }
                    checkActive()
                    return PocketCaptionAlignment(PocketCaptionStatus.TEXT_MISMATCH)
                }
                override fun alignWindow(text: String, samples: FloatArray, languageTag: String?, leadingContextFrames: Int, trailingContextFrames: Int, checkActive: () -> Unit): PocketCaptionAlignment {
                    assertEquals("Only an observed end of input permits final alignment", 2, consumed.get())
                    order.add("complete")
                    calls.incrementAndGet()
                    return PocketCaptionAlignment(PocketCaptionStatus.ACOUSTIC_REJECTION)
                }
                override fun close() = Unit
            }
            engine(source, aligner).use { engine ->
                try {
                    engine.setCaptionAlignmentEnabled(true)
                    engine.streamInputCaptioned({ if (consumed.getAndIncrement() == 0) "One. Two." else null }, 0, 1f, updates::add) { true }
                    assertEquals(if (readsEnd) 2 else 1, consumed.get())
                    releaseFirst.countDown()
                    // Rejected final work preserves queued partials, whose later
                    // diagnostics may replace its transient rejection status.
                    assertNotNull(updates.poll(3, TimeUnit.SECONDS))
                    assertNotNull(updates.poll(3, TimeUnit.SECONDS))
                    assertEquals(if (readsEnd) listOf("partial", "complete", "partial") else listOf("partial", "partial"), order.toList())
                    assertEquals(if (readsEnd) 1 else 0, calls.get())
                } finally {
                    releaseFirst.countDown()
                }
            }
        }
    }

    @Test fun acceptedCompleteSourceKeepsItsStatusAndUniqueWordCountAgainstLateOlderResults() {
        val attempt = PocketCaptionVoicePhraseEngine.CaptionAttempt(1, "en", true, PocketCaptionPolicy.IMPLEMENTATION_ID, "a".repeat(64))
        val first = cue(0, 3, 480, 20_000)
        val second = cue(5, 8, 26_000, 49_000)
        assertTrue(attempt.completed(PocketCaptionAlignment(PocketCaptionStatus.ALIGNED, listOf(first)), 5, completeSource = false))
        assertTrue(attempt.completed(PocketCaptionAlignment(PocketCaptionStatus.ALIGNED, listOf(first, second)), 7, completeSource = true))
        attempt.unavailable(PocketCaptionStatus.BACKLOG)
        assertFalse(attempt.completed(PocketCaptionAlignment(PocketCaptionStatus.TEXT_MISMATCH), 3, completeSource = false))
        assertFalse(attempt.completed(PocketCaptionAlignment(PocketCaptionStatus.ALIGNED, listOf(first)), 2, completeSource = false))
        assertEquals(PocketCaptionStatus.ALIGNED, attempt.status)
        assertEquals(2, attempt.alignedWords)
        assertEquals(17L, attempt.alignmentMs)
        assertNotNull(attempt.evidence())
        attempt.unavailable(PocketCaptionStatus.DISABLED)
        assertEquals(PocketCaptionStatus.DISABLED, attempt.status)
    }

    private fun capture(rolling: MutableList<PocketCaptionWindow>, complete: MutableList<PocketCaptionWindow>, wordTiming: Boolean = true) = PocketCaptionCapture(
        wordTiming,
        { _, _, _, _, _, _ -> error("Typed window required") },
        {},
        acousticContextFrames = 6_000,
        submitNeighborhood = rolling::add,
        submitCompleteSource = complete::add
    )

    private fun source(produce: ((VoicePcmChunk) -> Boolean) -> Unit) = object : VoicePhraseEngine {
        override fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) = produce(emit)
        override fun resetCancellation() = Unit
        override fun cancel() = Unit
        override fun close() = Unit
    }

    private fun engine(source: VoicePhraseEngine, aligner: PocketCaptionAlignmentEngine) = PocketCaptionVoicePhraseEngine(
        source,
        { aligner },
        captionImplementationId = PocketCaptionPolicy.IMPLEMENTATION_ID,
        captionModelSha256 = "a".repeat(64),
        sourceWordTiming = true,
        acousticContextFrames = 6_000,
        maxPendingCaptionWindows = 3
    )

    private fun cue(startByte: Int, endByte: Int, startFrame: Long, endFrame: Long) =
        VoiceWordCue(startByte, endByte, startFrame, endFrame, VoiceWordCueProvenance.FORCED_ALIGNMENT)

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (System.nanoTime() < deadline) {
            if (condition()) return
            Thread.sleep(1)
        }
        throw AssertionError("Caption worker did not finish its bounded fixture")
    }
}
