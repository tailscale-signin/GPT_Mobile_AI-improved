package dev.chungjungsoo.gptmobile.data.voice

import dev.melo.gptmobile.plugin.VoiceProtocol
import dev.melo.kokoro.TimedKokoro
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCompanionContractTest {
    @Test fun everyMoonshinePackHasExactlyTheDescriptorsExpectedByTheService() {
        VoiceRecognitionModel.entries.filter { it.engine == VoiceRecognitionEngine.MOONSHINE }.forEach { model ->
            val pack = checkNotNull(VoiceRecognitionModelCatalog.pack(model))
            val files = VoiceProtocol.listeningFiles(model.timingCapability == VoiceRecognitionTimingCapability.WORD)
            assertEquals(pack.assets.map { it.name }.sorted(), files.sorted())
            assertTrue(files.none { '/' in it || ".." in it })
            assertTrue(pack.downloadBytes in 1..VoiceProtocol.MAX_MODEL_BYTES)
        }
    }

    @Test fun frontendAndCpuVoiceDoNotTransferUnrelatedFiles() {
        assertEquals(listOf("tokens.txt", "lexicon.txt"), VoiceProtocol.frontendFiles)
        assertEquals(listOf("model.onnx", "voices.bin") + VoiceProtocol.frontendFiles, VoiceProtocol.speechFiles)
        KokoroModelVariant.entries.forEach { assertTrue(it.modelBytes + 36_000_000 < VoiceProtocol.MAX_MODEL_BYTES) }
        KokoroVoice.entries.forEach { VoiceProtocol.validateSynthesis("Good morning", it.speakerId, 1f) }
        VoiceProtocol.validatePhrase("a".repeat(TimedKokoro.MAX_INPUT_BYTES))
        assertThrows(IllegalArgumentException::class.java) { VoiceProtocol.validatePhrase("é".repeat(TimedKokoro.MAX_INPUT_BYTES / 2 + 1)) }
        assertThrows(IllegalArgumentException::class.java) { VoiceProtocol.validatePhrase("hi\u0000hidden") }
        assertThrows(IllegalArgumentException::class.java) { VoiceProtocol.validateSynthesis("hello", -1, 1f) }
        assertThrows(IllegalArgumentException::class.java) { VoiceProtocol.validateSynthesis("hello", 1, Float.NaN) }
    }

    @Test fun unboundedDescriptorsAndMalformedPacketsAreRejectedBeforeNativeCalls() {
        assertEquals(4L, VoiceProtocol.validateSize(6, 10))
        for (value in listOf(-1L, 0L, 11L, Long.MAX_VALUE)) {
            assertThrows(IllegalArgumentException::class.java) { VoiceProtocol.validateSize(value, 10) }
        }
        VoiceProtocol.validateCapture(FloatArray(VoiceProtocol.MAX_PACKET))
        for (invalid in listOf(floatArrayOf(), floatArrayOf(Float.NaN), floatArrayOf(Float.POSITIVE_INFINITY), FloatArray(VoiceProtocol.MAX_PACKET + 1))) {
            assertThrows(IllegalArgumentException::class.java) { VoiceProtocol.validateCapture(invalid) }
        }
    }
}
