package dev.chungjungsoo.gptmobile.studio.mesh

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OrbitSampleTest {
    @Test fun sampleIsAClosedStandaloneModelAcceptedByTheViewer() {
        val file = File.createTempFile("orbit-knot", ".glb")
        try {
            file.writeBytes(OrbitSample.glb())
            val scene = readGlbScene(file)
            assertEquals(2016, scene.info.triangles)
            assertEquals(1, scene.info.materials)
            assertEquals(1, scene.parts.size)
            assertTrue(scene.images.isEmpty())
            assertEquals(scene.info, inspectGlb(file))
            assertArrayEquals(file.readBytes(), OrbitSample.glb())
            val edges = OrbitSample.faces.flatMap { listOf(it.a to it.b, it.b to it.c, it.c to it.a) }
            val directed = edges.toSet()
            assertEquals(edges.size, directed.size)
            assertTrue(edges.all { (a, b) -> b to a in directed })
            assertTrue(OrbitSample.faces.all { it.normal.x.isFinite() && it.normal.y.isFinite() && it.normal.z.isFinite() })
        } finally {
            file.delete()
        }
    }
}
