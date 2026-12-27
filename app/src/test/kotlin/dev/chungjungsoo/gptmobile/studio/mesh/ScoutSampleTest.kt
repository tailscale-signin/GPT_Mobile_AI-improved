package dev.chungjungsoo.gptmobile.studio.mesh

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ScoutSampleTest {
    @Test
    fun scoutHasIndependentStagingBuffersAndSixBoundedMaterialBatches() {
        val scene = ScoutSample.scene()
        val another = ScoutSample.scene()
        assertTrue(scene.images.isEmpty() && scene.textures.isEmpty())
        assertEquals(6, scene.parts.size)
        assertEquals(scene.parts.size, scene.info.materials)
        assertTrue(scene.parts.any { part -> part.surface.emissive.any { it > 1f } })
        assertTrue(scene.info.triangles in 1..30_000)
        assertEquals(scene.info.triangles, scene.parts.sumOf { it.indices.limit() / 3 })
        assertEquals(scene.info.vertices, scene.parts.sumOf { it.vertices.limit() / GLB_VERTEX_FLOATS })
        val first = another.parts.first().vertices
        assertNotSame(first, scene.parts.first().vertices)
        val before = first[1]
        scene.fitPreviewGeometry()
        assertEquals(before, first[1], 0f)
        for (part in scene.parts) {
            assertTrue(part.surface.maps.all { it == -1 })
            val positions = part.vertices
            assertEquals(0, positions.position())
            assertEquals(0, part.indices.position())
            val count = positions.limit() / GLB_VERTEX_FLOATS
            for (i in 0 until part.indices.limit()) assertTrue(part.indices[i] in 0 until count)
            for (i in 0 until positions.limit() step GLB_VERTEX_FLOATS) {
                for (axis in 0..2) assertTrue(abs(positions[i + axis]) <= 1f)
                var lengthSquared = 0f
                for (axis in 3..5) lengthSquared += positions[i + axis] * positions[i + axis]
                assertEquals(1f, lengthSquared, .0001f)
            }
        }
    }
}
