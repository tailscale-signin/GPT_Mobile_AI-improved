package dev.chungjungsoo.gptmobile.data.localruntime.ipc

import dev.chungjungsoo.gptmobile.data.localruntime.LocalEngineSpec
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class LocalArtifactTest {
    @Test
    fun companionOnlyReceivesEngineTuning() {
        val packet = RuntimeWire(
            "LOAD",
            "load",
            spec = LocalEngineSpec("installed", "cpu", 2048),
            settings = AppFeatureSettings(voiceProfileUid = "unrelated-profile", localCpuThreads = 1, localModelCache = false)
        )
        val outgoing = LocalArtifact.forCompanion(packet)
        assertNull(outgoing.settings)
        assertEquals(1, outgoing.spec?.cpuThreads)
        assertEquals(false, outgoing.spec?.cacheEnabled)
        assertFalse(Json.encodeToString(outgoing).contains("unrelated-profile"))
    }

    @Test
    fun rejectsHostSelectedNativeLibraries() {
        val packet = RuntimeWire(
            "LOAD",
            "unsafe",
            spec = LocalEngineSpec("installed", "cpu", 2048, litertDispatchLibDir = "/tmp")
        )
        assertThrows(IllegalArgumentException::class.java) { LocalArtifact.forCompanion(packet) }
    }

    @Test
    fun lockedEngineAndExactSessionArePreserved() {
        val packet = RuntimeWire(
            "LOAD",
            "load",
            sessionId = "session",
            generation = "generation",
            spec = LocalEngineSpec("model", "gpu", 1024, tuningLocked = true),
            settings = AppFeatureSettings(localModelCache = false)
        )
        assertEquals(packet.copy(settings = null), LocalArtifact.forCompanion(packet))
    }
}
