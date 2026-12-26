package dev.chungjungsoo.gptmobile

import org.junit.Assert.assertEquals
import org.junit.Test

class RuntimePluginRemovalTest {
    @Test fun companionsAreIndependentOfOneAnotherAndOfSharedFeatureSplits() {
        val kinds = RuntimePlugin.entries.map { it.kind }
        assertEquals(6, kinds.map { it.packageName }.distinct().size)
        assertEquals(6, kinds.map { it.permission }.distinct().size)
        assertEquals(6, kinds.map { it.tagPrefix }.distinct().size)
        assertEquals(CompanionUpdates.Kind.entries.toSet(), kinds.toSet())
        assertEquals(false, RuntimePlugin.entries.any { it.kind.slug in PluginDownloads.required(it) })
    }

    @Test fun removingVoiceRetainsDependenciesUsedByOtherPlugins() {
        val installed = setOf("voice", "local", "memory", "compute", "speech")
        assertEquals(setOf("voice"), RuntimePlugin.removableModules(RuntimePlugin.VOICE, installed))
        assertEquals(setOf("voice", "compute", "speech"), RuntimePlugin.removableModules(RuntimePlugin.VOICE, setOf("voice", "compute", "speech")))
    }

    @Test fun partialInstallOnlyRemovesInstalledModules() {
        assertEquals(setOf("local"), RuntimePlugin.removableModules(RuntimePlugin.LOCAL, setOf("local")))
    }
}
