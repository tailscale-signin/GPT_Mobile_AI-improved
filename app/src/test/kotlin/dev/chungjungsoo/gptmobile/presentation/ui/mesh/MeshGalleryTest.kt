package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord
import dev.chungjungsoo.gptmobile.studio.mesh.OrbitSample
import dev.chungjungsoo.gptmobile.studio.mesh.readGlbScene
import java.io.File
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MeshGalleryTest {
    private val camera = MeshRecord(title = "camera", file = "model.glb", created = 3, phase = "done", collection = "Props")
    private val radio = MeshRecord(title = "Radio", file = "model.glb", created = 1, phase = "done", favourite = true)
    private val render = MeshRecord(title = "Blue studio", file = "model.png", created = 4, phase = "done", favourite = true, operation = "render")
    private val running = MeshRecord(title = "Fox", created = 2, phase = "running", operation = "generate")
    private val records = listOf(radio, camera, running, render)

    @Test
    fun lastOpenedSurvivesNewerDownloadsAndFallsBackOnlyToFinishedModels() {
        assertEquals(radio, records.galleryHero(radio.id))
        assertEquals(camera, records.galleryHero(null))
        assertEquals(camera, records.galleryHero(render.id))
        assertEquals(camera, records.minus(radio).galleryHero(radio.id))
        assertNull(listOf(render, running, camera.copy(phase = "failed")).galleryHero(camera.id))
    }

    @Test
    fun typeSearchAndFavouritesCombineWithoutLosingJobsOrRenamingRecords() {
        assertEquals(listOf(camera), GalleryFilter(query = "  PROPS ").matches(records))
        assertEquals(listOf(render, radio), GalleryFilter(favourites = true).matches(records))
        assertEquals(listOf(radio), GalleryFilter(favourites = true, query = "GlB").matches(records))
        assertEquals(listOf(render), GalleryFilter(MeshShelf.RENDERS, favourites = true).matches(records))
        val paused = MeshRecord(title = "Dog", created = 5, phase = "paused", remote = "job")
        val failed = MeshRecord(title = "Bear", created = 6, phase = "failed")
        assertEquals(listOf(failed, paused, running), GalleryFilter(MeshShelf.JOBS).matches(records + paused + failed))
        assertTrue(GalleryFilter(MeshShelf.EXPORTS).matches(records).isEmpty())
    }

    @Test
    fun sortAppliesToTheFilteredSubset() {
        assertEquals(listOf(render, camera, running, radio), GalleryFilter().matches(records))
        assertEquals(listOf(radio, camera), GalleryFilter(MeshShelf.MODELS, sort = GallerySort.OLDEST).matches(records))
        assertEquals(listOf(render, camera, running, radio), GalleryFilter(sort = GallerySort.NAME).matches(records))
    }

    @Test
    fun previewProjectsActualGeometryAndHonoursCancellation() {
        val file = File.createTempFile("gallery", ".glb")
        try {
            file.writeBytes(OrbitSample.glb())
            val scene = readGlbScene(file)
            assertThrows(CancellationException::class.java) {
                scene.galleryPixels { throw CancellationException() }
            }
            val pixels = scene.galleryPixels {}
            assertTrue(pixels.count { it != 0 } in 5_000..45_000)
            assertTrue(pixels.toSet().size > 20)
            assertEquals(0, pixels.first())
            assertTrue(file.readBytes().contentEquals(OrbitSample.glb()))
        } finally {
            file.delete()
        }
    }
}
