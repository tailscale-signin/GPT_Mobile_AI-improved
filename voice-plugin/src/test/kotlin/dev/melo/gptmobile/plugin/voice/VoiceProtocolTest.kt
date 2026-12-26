package dev.melo.gptmobile.plugin.voice

import dev.melo.gptmobile.plugin.VoiceProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class VoiceProtocolTest {
    @Test fun extendedTimingPackPreservesExistingDescriptorOrder() {
        val basic = VoiceProtocol.listeningFiles(false)
        assertEquals(basic + "decoder_kv_with_attention.ort", VoiceProtocol.listeningFiles(true))
        assertEquals(8, basic.distinct().size)
    }

    @Test fun eachModelFileConsumesTheSharedByteAllowance() {
        val remaining = VoiceProtocol.validateSize(VoiceProtocol.MAX_MODEL_BYTES - 1, VoiceProtocol.MAX_MODEL_BYTES)
        assertEquals(1L, remaining)
        assertThrows(IllegalArgumentException::class.java) { VoiceProtocol.validateSize(2L, remaining) }
        assertThrows(IllegalArgumentException::class.java) { VoiceProtocol.validateSize(1L, VoiceProtocol.validateSize(1L, remaining)) }
    }

    @Test fun rejectsMalformedSpeechBeforeNativeExecution() {
        VoiceProtocol.validateSynthesis("Olá", 53, 0.5f)
        assertThrows(IllegalArgumentException::class.java) { VoiceProtocol.validateSynthesis("Olá", 54, 1f) }
        assertThrows(IllegalArgumentException::class.java) { VoiceProtocol.validateCapture(floatArrayOf(0f, Float.NaN)) }
        assertThrows(IllegalArgumentException::class.java) { VoiceProtocol.validatePhrase("é".repeat(65)) }
    }
}
