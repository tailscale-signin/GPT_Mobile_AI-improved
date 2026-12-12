package dev.chungjungsoo.gptmobile.data.voice

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicePlaybackReceiptTest {
    @Test fun interruptedStreamingReceiptBindsTheExactObservedWrittenPrefix() {
        val receipt = requireNotNull(VoicePlaybackReceipt.create(observation("One two", complete = false)))
        assertTrue(receipt.matchesBody("One two three."))
        assertFalse(receipt.matchesBody("One new answer."))
        assertFalse(receipt.matchesBody("One"))
        assertEquals(VoicePlaybackOutcome.INTERRUPTED, receipt.outcome)
        assertFalse(receipt.presentation().contains("heard"))
        assertEquals(receipt, Json.decodeFromString<VoicePlaybackReceipt>(Json.encodeToString(receipt)))
    }

    @Test fun completeWrittenSourceRequiresTheSameBodyAndDoesNotImplyCompletedAudio() {
        val receipt = requireNotNull(VoicePlaybackReceipt.create(observation("One two", complete = true)))
        assertTrue(receipt.matchesBody("<!-- chat_subject: Example -->\nOne two"))
        assertFalse(receipt.matchesBody("One two three."))
        assertTrue(receipt.presentation().startsWith("Speech playback stopped"))
        assertNull(receipt.presentedPrefix)
    }

    @Test fun aBoundedPrefixCannotSplitUnicodeOrPretendToContainItsOmittedSuffix() {
        val projection = "a".repeat(1023) + "🙂" + " completed."
        val observation = observation(projection).copy(projection = projection, presentedPrefixEnd = projection.length, audioPlaybackId = "audio", rawPresentedFrame = 500, routeEpoch = 0, cueProvenance = "FORCED_ALIGNMENT")
        val receipt = requireNotNull(VoicePlaybackReceipt.create(observation))
        assertEquals(1023, receipt.presentedPrefix?.length)
        assertEquals(projection.length, receipt.presentedPrefixCharacters)
        assertTrue(receipt.prefixTruncated)
        assertTrue(receipt.valid())
    }

    @Test fun malformedOrUnsupportedCoverageCannotBecomeAValidReceipt() {
        val receipt = requireNotNull(VoicePlaybackReceipt.create(observation("One two")))
        assertFalse(receipt.copy(owner = receipt.owner.copy(chatId = 0)).valid())
        assertFalse(receipt.copy(sourceDigest = "wrong").valid())
        assertFalse(receipt.copy(presentedPrefix = "One", presentedPrefixCharacters = 3).valid())
        assertFalse(receipt.copy(reason = "retry any remote write").valid())
        assertFalse(receipt.copy(schema = "future").valid())
        assertNull(VoicePlaybackReceipt.create(observation("")))
    }

    private fun observation(text: String, complete: Boolean = true) = VoicePlaybackObservation(
        VoicePlaybackOwner(1, 3, "voice-run", -1, 7), "00000000-0000-0000-0000-000000000001", VoicePlaybackOutcome.INTERRUPTED,
        "user_stop_speaking", text, complete, null, null, null, null, null, null
    )
}
