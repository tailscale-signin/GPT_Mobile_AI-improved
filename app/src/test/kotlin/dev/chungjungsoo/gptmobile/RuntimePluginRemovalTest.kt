package dev.chungjungsoo.gptmobile

import org.junit.Assert.assertEquals
import org.junit.Test

class RuntimePluginRemovalTest {
    @Test fun removingVoiceRetainsDependenciesUsedByOtherPlugins() {
        val installed = setOf("voice", "local", "memory", "compute", "speech")
        assertEquals(setOf("voice"), RuntimePlugin.removableModules(RuntimePlugin.VOICE, installed))
        assertEquals(setOf("voice", "compute", "speech"), RuntimePlugin.removableModules(RuntimePlugin.VOICE, setOf("voice", "compute", "speech")))
    }

    @Test fun partialInstallOnlyRemovesInstalledModules() {
        assertEquals(setOf("local"), RuntimePlugin.removableModules(RuntimePlugin.LOCAL, setOf("local")))
    }
}
