package dev.chungjungsoo.gptmobile.data.backup

import dev.chungjungsoo.gptmobile.data.conversation.ResponseHighlightStore
import dev.chungjungsoo.gptmobile.data.conversation.ResponseMark
import dev.chungjungsoo.gptmobile.data.privacy.PendingMediaDeletion
import dev.chungjungsoo.gptmobile.studio.StudioImage
import dev.chungjungsoo.gptmobile.studio.StudioJob
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioReceipt
import dev.chungjungsoo.gptmobile.studio.StudioRequest
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import dev.chungjungsoo.gptmobile.studio.StudioStage
import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PortableStudioFilesTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun mediaIsOptInRequiresEncryptionAndFollowsConversationSelection() {
        for (section in CompleteBackupSelection.MEDIA) {
            assertFalse(CompleteBackupSelection().includes(section))
            val selected = CompleteBackupSelection(setOf(section)).forExport()
            assertTrue(selected.requiresEncryption)
            assertTrue(selected.includes(CompleteBackupSection.CONVERSATIONS))
            assertFalse(selected.toggled(CompleteBackupSection.CONVERSATIONS, false).includes(section))
        }
    }

    @Test fun archiveRoundTripRebasesFinishedFilesWithoutResubmissionOrReferences() {
        val root = temp.newFolder("source")
        val request = StudioRequest(StudioModel(StudioRoute.GEMINI, "test", "Model"), "example", references = listOf("/private/input"))
        val job = StudioJob(roomId = 2, roomCreated = 10L, afterTurn = 1, request = request, remoteId = "private-id", stage = StudioStage.COMPLETE)
        val dir = File(root, "image-studio/library/${job.id}").apply { mkdirs() }
        val id = UUID.randomUUID().toString()
        val image = File(dir, "$id.png").apply { writeText("image") }
        val result = StudioImage(id, 2, image.path, request, StudioReceipt("test", "test"), 2, 2, image.length(), 1L, jobId = job.id)
        File(dir, "reference-0.png").writeText("not selected")
        File(dir, "job.json").writeText(Json.encodeToString(job.copy(images = listOf(result))))
        val mesh = MeshRecord(title = "test", phase = "done", file = "model.glb", tripoKeyBinding = "private-binding")
        val modelDir = File(root, "3d-studio/${mesh.id}").apply { mkdirs() }
        File(modelDir, mesh.file).writeText("model")
        File(modelDir, "asset.json").writeText(Json.encodeToString(mesh))
        val marks = listOf(ResponseMark("X".repeat(43), 0, 6))
        for (roomId in listOf(2, 3)) ResponseHighlightStore(root, roomId, "example").save(emptyList(), marks)
        val owners = mapOf(2 to 10L)
        val files = PortableStudioFiles.snapshot(root, temp.newFolder(), CompleteBackupSelection.ALL, owners)
        assertEquals(5, files.size)
        assertFalse(files.values.any { "private-" in it.readText() || "/private/input" in it.readText() })
        val archive = temp.newFile()
        CompleteBackupArchive.write(archive, CompleteBackupManifest(files = files.mapValues { it.value.length() }), files)
        val stage = temp.newFolder()
        val destination = temp.newFolder("destination")
        val paths = CompleteBackupArchive.read(archive, stage, 1_000_000L).files.keys
        assertEquals(setOf(job.id), PortableStudioFiles.restoredIds(paths, CompleteBackupSection.STUDIO_IMAGES))
        assertEquals(setOf(mesh.id), PortableStudioFiles.restoredIds(paths, CompleteBackupSection.STUDIO_MODELS))
        assertTrue(PortableStudioFiles.restoredIds(paths - files.keys.filter { it.endsWith(".json") }.toSet(), CompleteBackupSection.STUDIO_MODELS).isEmpty())
        PortableStudioFiles.prepare(stage, destination, paths, owners)
        paths.forEach { File(stage, it).copyTo(PortableStudioFiles.target(destination, it)) }
        PortableStudioFiles.refreshMirrors(destination, paths)
        val restored = Json.decodeFromString<StudioJob>(File(destination, "image-studio/library/${job.id}/job.json").readText())
        assertFalse(restored.active)
        assertEquals("image", File(restored.images.single().path).readText())
        assertEquals("model", File(destination, "3d-studio/${mesh.id}/model.glb").readText())
        assertEquals(marks, ResponseHighlightStore(destination, 2, "example").load())
        assertTrue(ResponseHighlightStore(destination, 3, "example").load().isEmpty())
        val record = File(destination, "3d-studio/${mesh.id}/asset.json")
        assertEquals(record.readText(), File(record.path + ".safe").readText())
        record.writeText(Json.encodeToString(mesh.copy(phase = "running", file = "")))
        assertThrows(IllegalArgumentException::class.java) { PortableStudioFiles.prepare(stage, destination, paths, owners) }
        record.delete()
        assertThrows(IllegalArgumentException::class.java) { PortableStudioFiles.prepare(stage, destination, paths, emptyMap()) }
    }

    @Test fun rejectsTraversalAndUnreferencedOrActiveMedia() {
        val folder = temp.newFolder()
        val dir = "${PortableStudioFiles.PREFIX}3d-studio/${UUID.randomUUID()}"
        for (name in listOf("ref-0", "asset.json.safe", "../model.glb", "model.glb/extra")) {
            assertThrows(IllegalStateException::class.java) { PortableStudioFiles.target(folder, "$dir/$name") }
        }
        assertThrows(IllegalArgumentException::class.java) {
            PortableStudioFiles.prepare(folder, folder, setOf("$dir/model.glb"), emptyMap())
        }
        val path = "$dir/asset.json"
        File(folder, path).apply {
            parentFile!!.mkdirs()
            writeText(Json.encodeToString(MeshRecord(id = dir.substringAfterLast('/'), title = "pending")))
        }
        assertThrows(IllegalArgumentException::class.java) { PortableStudioFiles.prepare(folder, folder, setOf(path), emptyMap()) }
    }

    @Test fun cleanupOnlyErasesConfirmedDeletionsAndRetriesFailuresAcrossRestart() = runBlocking {
        val root = temp.newFolder()
        val pending = PendingMediaDeletion(root)
        pending.prepare(1)
        pending.prepare(2)
        val attempts = mutableListOf<Int>()
        assertEquals(
            1,
            pending.drain({ it == 1 }, {
                attempts += it
                false
            })
        )
        assertEquals(listOf(2), attempts)
        assertEquals(
            0,
            PendingMediaDeletion(root).drain({ false }, {
                attempts += it
                true
            })
        )
        assertEquals(
            0,
            pending.drain({ false }, {
                attempts += it
                true
            })
        )
        assertEquals(listOf(2, 2), attempts)
    }

    @Test fun postCommitRecoveryReportsFailureWithoutAbsorbingCancellation() {
        runBlocking {
            assertEquals("", researchRecoveryNotice {})
            assertTrue(researchRecoveryNotice { error("bad task") }.contains("Chats were saved"))
        }
        assertThrows(CancellationException::class.java) { runBlocking { researchRecoveryNotice { throw CancellationException() } } }
    }
}
