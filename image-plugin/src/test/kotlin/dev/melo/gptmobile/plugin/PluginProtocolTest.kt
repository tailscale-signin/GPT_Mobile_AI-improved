package dev.melo.gptmobile.plugin

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginProtocolTest {
    @Test
    fun acceptsOnlySupportedProtocol() {
        assertTrue(PluginProtocol.acceptsProtocol(PluginProtocol.VERSION))
        assertFalse(PluginProtocol.acceptsProtocol(0))
        assertFalse(PluginProtocol.acceptsProtocol(PluginProtocol.VERSION + 1))
    }

    @Test
    fun requiresKnownHostAndMatchingSignature() {
        assertTrue(PluginProtocol.acceptsCaller("dev.melo.gptmobile.improved", true))
        assertTrue(PluginProtocol.acceptsCaller("dev.melo.gptmobile.improved.geniex", true))
        assertFalse(PluginProtocol.acceptsCaller("dev.melo.gptmobile.improved", false))
        assertFalse(PluginProtocol.acceptsCaller("example.other", true))
    }
}
