package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.app.Application
import android.util.AtomicFile
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioForm
import dev.chungjungsoo.gptmobile.studio.StudioDefaults
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioOperation
import dev.chungjungsoo.gptmobile.studio.StudioPreferences
import dev.chungjungsoo.gptmobile.studio.StudioQuality
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import dev.chungjungsoo.gptmobile.studio.mesh.MeshOptions
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34, 36])
class StudioPreferencesTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val model = StudioModel(StudioRoute.OPENROUTER, "model", "Images", profileUid = "profile", authority = "temporary-authority")
    private val draft = StudioDefaults(
        image = StudioForm(
            route = model.route, key = model.key, prompt = "one-use-instruction", localCaption = "one-use-lettering", operation = StudioOperation.INPAINT,
            references = listOf("image-path"), parent = "parent-id", mask = "brush-mask", quality = StudioQuality.PRO,
            style = "Cinematic", resolution = "2K", ratio = "4:5", count = 3, negative = "blur", seed = "123", steps = "32", guidance = "7"
        ),
        mesh = MeshOptions(faces = 50000, texture = 2048, seed = 777, pbr = false, device = "gpu", frames = 48, samples = 32),
        meshRoute = "OPENROUTER",
        meshProfileUid = "mesh-provider"
    )

    @Test
    fun persistedDefaultsRoundTripWithoutInputsOrTemporaryAuthority() {
        val file = AtomicFile(File(context.cacheDir, "studio-restart.json"))
        StudioPreferences.store(file, draft)
        val encoded = file.baseFile.readText()
        listOf("one-use-instruction", "one-use-lettering", "image-path", "parent-id", "brush-mask", "temporary-authority").forEach {
            assertFalse(encoded.contains(it))
        }
        val restored = StudioPreferences.load(file)
        assertEquals(draft.sanitized(), restored)
        assertTrue(restored.image.requireSupportedOptions)
        assertEquals(StudioOperation.CREATE, restored.image.operation)
        assertEquals(model.key, restored.image.key)
        assertEquals("mesh-provider", restored.meshProfileUid)
        assertNull(restored.copy(meshRoute = "TRIPO").sanitized().meshProfileUid)
    }

    @Test
    fun eitherStudioCanOptInWithoutOverwritingTheOtherStudiosSettings() {
        val latest = StudioDefaults()
        for (kind in listOf(StudioKind.IMAGE, StudioKind.MESH)) {
            val enabled = latest.edited(kind, draft, followOverride = true)
            assertTrue(enabled.followChatQuality)
            assertEquals(if (kind == StudioKind.IMAGE) draft.image else latest.image, enabled.image)
            assertEquals(if (kind == StudioKind.MESH) draft.mesh else latest.mesh, enabled.mesh)
            assertTrue(enabled.edited(kind, draft).followChatQuality)
            assertFalse(enabled.edited(kind, draft, followOverride = false).followChatQuality)
        }
    }

    @Test
    fun meshModelRequiresItsProfileAndAMatchingRoute() {
        val file = AtomicFile(File(context.cacheDir, "mesh-model.json"))
        val chosen = draft.copy(meshModelId = "example/sculpt")
        val merged = StudioDefaults().edited(StudioKind.MESH, chosen)
        StudioPreferences.store(file, merged)
        val restored = StudioPreferences.load(file)
        assertEquals("example/sculpt", restored.meshModelId)
        assertEquals(chosen.meshProfileUid, restored.meshProfileUid)
        assertEquals("example/sculpt", restored.edited(StudioKind.IMAGE, draft).meshModelId)
        assertNull(restored.copy(meshProfileUid = null).sanitized().meshModelId)
        assertTrue(runCatching { restored.copy(meshRoute = "GATEWAY").sanitized() }.isFailure)
        val gateway = restored.copy(meshRoute = "GATEWAY", meshModelId = "trellis_2_int8_convrot.safetensors")
        assertEquals(gateway.meshModelId, gateway.sanitized().meshModelId)
        assertNull(gateway.copy(meshProfileUid = null).sanitized().meshModelId)
        assertNull(restored.copy(meshRoute = "TRIPO").sanitized().meshModelId)
        assertTrue(runCatching { restored.copy(meshModelId = "https://example.invalid").sanitized() }.isFailure)
    }

    @Test
    fun pluginSearchFollowsLiveSwitchesAndStaleEditorsCannotReenableOtherStudio() {
        for (imageOn in listOf(false, true)) {
            for (meshOn in listOf(false, true)) {
                val current = draft.copy(imageEnabled = imageOn, meshEnabled = meshOn)
                val rows = studioPlugins(current, "", ToolkitFilter.ENABLED)
                assertEquals(imageOn, StudioKind.IMAGE in rows)
                assertEquals(meshOn, StudioKind.MESH in rows)
                assertTrue(studioPlugins(current, "", ToolkitFilter.MCP).isEmpty())
                for (kind in StudioKind.entries) {
                    assertEquals(listOf(kind), studioPlugins(current, kind.entry.title, ToolkitFilter.PLUGINS))
                    assertEquals(kind.entry, SettingsSearchRegistry.search(kind.entry.title).first())
                    assertEquals(current, current.edited(kind, draft))
                    assertEquals(current, kind.toggle(kind.toggle(current, false), kind.enabled(current)))
                }
            }
        }
    }

    @Test
    fun concurrentEditsComposeAndDisabledChoicesSurviveRestart() = runBlocking(Dispatchers.IO) {
        val prior = StudioPreferences.read(context)
        try {
            StudioPreferences.update(context) { draft }
            listOf(
                async { StudioPreferences.update(context) { it.copy(imageEnabled = false) } },
                async { StudioPreferences.update(context) { it.copy(meshEnabled = false) } }
            ).awaitAll()
            val current = StudioPreferences.read(context)
            assertEquals(draft.sanitized().copy(imageEnabled = false, meshEnabled = false), current)
            assertEquals(current, StudioPreferences.load(AtomicFile(File(context.noBackupFilesDir, "studio-defaults-v1.json"))))
        } finally {
            StudioPreferences.update(context) { prior }
        }
    }

    @Test
    fun corruptRecordFailsClosedAndCannotBeSilentlyWrittenOverWithAnInvalidRoute() {
        val file = AtomicFile(File(context.cacheDir, "studio-invalid.json"))
        file.baseFile.writeText("{")
        val disabled = StudioPreferences.load(file)
        assertFalse(disabled.imageEnabled)
        assertFalse(disabled.meshEnabled)
        assertTrue(runCatching { StudioPreferences.store(file, draft.copy(meshRoute = "unknown")) }.isFailure)
        assertEquals("{", file.baseFile.readText())
    }
}
