package dev.chungjungsoo.gptmobile.presentation.ui.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceHighlightRouteTest {
    @Test
    fun onlyExplicitPlayWithBothCurrentAndCapturedConsentCanReachGateway() {
        for (flags in 0..31) {
            val gateway = flags and 1 != 0
            val warming = flags and 2 != 0
            val callerAllows = flags and 4 != 0
            val currentGrant = flags and 8 != 0
            val localOnly = flags and 16 != 0
            val result = VoiceHighlightRoute.choose(gateway, warming, callerAllows, currentGrant, localOnly)
            assertEquals("mask $flags", flags == 13, result == VoiceHighlightRoute.GATEWAY)
            if (!gateway) assertEquals(VoiceHighlightRoute.DEVICE, result)
            if (gateway && (warming || localOnly)) assertEquals(VoiceHighlightRoute.NONE, result)
            if (gateway && !warming && !localOnly && (!currentGrant || !callerAllows)) assertEquals(VoiceHighlightRoute.OFFLINE_ANDROID, result)
        }
    }
}
