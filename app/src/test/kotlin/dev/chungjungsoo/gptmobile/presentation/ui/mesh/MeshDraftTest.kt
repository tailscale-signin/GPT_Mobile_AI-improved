package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import dev.chungjungsoo.gptmobile.studio.mesh.MeshEngine
import dev.chungjungsoo.gptmobile.studio.mesh.MeshInput
import dev.chungjungsoo.gptmobile.studio.mesh.MeshOptions
import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord
import dev.chungjungsoo.gptmobile.studio.mesh.meshOps
import dev.chungjungsoo.gptmobile.studio.mesh.payload
import dev.chungjungsoo.gptmobile.studio.mesh.str
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MeshDraftTest {
    private val pc = MeshEngine("desktop", "bound", "PC", false, meshOps.keys.toList())
    private val paid = MeshEngine("global", "account", "Cloud", true, listOf("generate"), "1.4", "1.3", true, true)
    private val model = MeshRecord(title = "Brass compass", phase = "done", file = "model.glb", collection = "Props")
    private val photo = MeshInput(path = "front.png")

    @Test
    fun everyLocalToolKeepsParentCollectionTurnAndOperation() {
        val tools = meshOps.keys - setOf("generate", "smoke")
        assertEquals(11, tools.size)
        for (operation in tools) {
            val form = MeshDraft(source = model, operation = operation)
            assertFalse(form.canSubmit(paid))
            assertFalse(form.copy(source = model.copy(phase = "paused")).canSubmit(pc))
            assertFalse(form.copy(source = model.copy(file = "model.zip")).canSubmit(pc))
            val row = form.proposal(pc, 47)
            assertEquals(model.id, row.parent)
            assertEquals(model.collection, row.collection)
            assertEquals(47, row.afterTurn)
            assertEquals(1, row.refs)
            assertEquals(operation, row.payload(listOf("Z2xi")).str("operation"))
        }
    }

    @Test
    fun disabledRoutesCannotCreateAJobEvenWithAnOldButtonCallback() {
        val title = MeshDraft(text = "A compass")
        val image = title.copy(photos = listOf(photo))
        assertTrue(title.canSubmit(paid))
        assertFalse(title.canSubmit(pc))
        assertFalse(title.copy(text = " ").canSubmit(paid))
        assertFalse(title.copy(text = "a".repeat(1025)).canSubmit(paid))
        assertTrue(image.canSubmit(pc))
        val unqualified = pc.copy(operations = pc.operations - "generate")
        assertFalse(image.canSubmit(unqualified))
        assertThrows(IllegalArgumentException::class.java) { image.proposal(unqualified, 0) }
        assertFalse(image.copy(operation = "smoke").canSubmit(pc))
        assertFalse(image.canSubmit(paid.copy(imagePrice = "")))
        val views = image.copy(photos = List(4) { MeshInput(path = "view-$it.png") })
        assertTrue(views.canSubmit(paid))
        assertFalse(views.canSubmit(paid.copy(multi = false)))
        assertFalse(views.canSubmit(pc))
        assertFalse(views.copy(photos = views.photos + photo).canSubmit(paid))
    }

    @Test
    fun customProviderRangesCannotLeaveTheFormWithoutASelectableFaceCount() {
        val narrow = paid.copy(minFaces = 13452, maxFaces = 15347)
        assertEquals(listOf(13452, 15347), narrow.faceChoices(20000))
        val draft = MeshDraft(text = "A mug", options = MeshOptions(faces = 15347))
        assertTrue(draft.canSubmit(narrow))
        assertEquals("15347", draft.proposal(narrow, 0).payload(emptyList()).str("face_count"))
        assertFalse(MeshDraft(text = "A mug").canSubmit(narrow))
    }

    @Test
    fun invalidRendererSettingsAreRejectedBeforeCreatingOrStagingAJob() {
        val generation = MeshDraft(photos = listOf(photo))
        val invalid = listOf(
            generation.copy(options = MeshOptions(texture = 123)),
            generation.copy(options = MeshOptions(seed = -1)),
            MeshDraft(source = model, operation = "render", options = MeshOptions(device = "unknown")),
            MeshDraft(source = model, operation = "render", options = MeshOptions(samples = 129)),
            MeshDraft(source = model, operation = "turntable", options = MeshOptions(samples = 33)),
            MeshDraft(source = model, operation = "turntable", options = MeshOptions(frames = 7)),
            MeshDraft(source = model, operation = "bake", options = MeshOptions(texture = 123))
        )
        for (form in invalid) {
            assertFalse(form.canSubmit(pc))
            assertThrows(IllegalArgumentException::class.java) { form.proposal(pc, 0) }
            // A corrupted or stale queued record must not serialize the same invalid settings.
            val row = MeshRecord(title = "Asset", engine = pc, operation = form.operation, refs = 1, options = form.options)
            assertThrows(IllegalArgumentException::class.java) { row.payload(listOf("bytes")) }
        }
        assertFalse(generation.canSubmit(pc.copy(limit = 0)))
    }

    @Test
    fun unrelatedSettingsDoNotDisableAValidExportOrRender() {
        val unused = MeshOptions(faces = 0, texture = 0, seed = -1, samples = 0, frames = 0, device = "unused")
        val export = MeshDraft(source = model, operation = "fbx", options = unused)
        assertTrue(export.canSubmit(pc))
        assertEquals("fbx", export.proposal(pc, 0).payload(listOf("bytes")).str("operation"))
        val render = MeshDraft(source = model, operation = "render", options = unused.copy(texture = 1024, samples = 16, device = "cpu"))
        assertTrue(render.canSubmit(pc))
        assertEquals("render", render.proposal(pc, 0).payload(listOf("bytes")).str("operation"))
    }
}
