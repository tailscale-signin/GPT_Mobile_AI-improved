package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import dev.chungjungsoo.gptmobile.studio.mesh.MeshEngine
import dev.chungjungsoo.gptmobile.studio.mesh.MeshInput
import dev.chungjungsoo.gptmobile.studio.mesh.arr
import dev.chungjungsoo.gptmobile.studio.mesh.meshViews
import dev.chungjungsoo.gptmobile.studio.mesh.payload
import dev.chungjungsoo.gptmobile.studio.mesh.str
import dev.chungjungsoo.gptmobile.studio.mesh.tripoBody
import dev.chungjungsoo.gptmobile.studio.mesh.tripoEngine
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class MeshGuidedTest {
    private val prompt = MeshDraft(text = "Original prompt", photoName = "Local label")
    private val front = MeshInput("front.png")
    private val back = MeshInput("back.png")
    private val right = MeshInput("right.png")

    @Test
    fun sparseSlotsAndReplacementStayPairedThroughTripoSubmission() {
        val one = requireNotNull(prompt.withGuidedPhoto("Front", front, true))
        val two = requireNotNull(one.withGuidedPhoto("Right", right, true))
        val three = requireNotNull(two.withGuidedPhoto("Back", back, true))
        val updated = requireNotNull(three.withGuidedPhoto("Right", MeshInput("replacement.png"), true))
        assertEquals(listOf(front, MeshInput("replacement.png"), back), updated.photos)
        val row = updated.proposal(tripoEngine("fixture"), 3)
        assertEquals(listOf("Front", "Right", "Back"), row.tripoViews)
        val body = row.tripoBody(listOf("front", "replacement", "back"))
        assertEquals("replacement", body.arr("inputs")[1].jsonObject.str("right"))
        assertEquals("back", body.arr("inputs")[2].jsonObject.str("back"))
        assertFalse("prompt" in body)
        assertFalse(body.toString().contains("Local label"))
        val again = updated.removePhoto(1)
        assertEquals(listOf("Front", "Back"), again.viewOrder.take(2))
        assertEquals(prompt, again.removePhoto(0).removePhoto(0))
    }

    @Test
    fun fixedOrderProviderRejectsSparseSlotsAndAlwaysSendsTheAdvertisedViews() {
        val one = requireNotNull(prompt.withGuidedPhoto("Front", front, false))
        assertNull(one.withGuidedPhoto("Right", right, false))
        assertNull(one.withGuidedPhoto("Left", right, false))
        val two = requireNotNull(one.withGuidedPhoto("Back", back, false))
        val three = requireNotNull(two.withGuidedPhoto("Left", MeshInput("left.png"), false))
        val all = requireNotNull(three.withGuidedPhoto("Right", right, false))
        val fixed = MeshEngine("profile", "account", "OpenRouter", true, listOf("generate"), "1", "1", true, true)
        val body = all.proposal(fixed, 0).payload(listOf("front", "back", "left", "right"))
        assertEquals(listOf("back_view", "left_view", "right_view"), body.arr("images").map { it.jsonObject.str("role") })
        assertEquals(meshViews, all.viewOrder)
        assertFalse(all.canSubmit(fixed.copy(multi = false)))
    }

    @Test
    fun invalidSelectionsLeaveTheOriginalDraftUntouched() {
        for (tripo in listOf(false, true)) {
            assertNull(prompt.withGuidedPhoto("Back", back, tripo))
            assertNull(prompt.withGuidedPhoto("Front", MeshInput(), tripo))
            assertNull(prompt.copy(operation = "render").withGuidedPhoto("Front", front, tripo))
            val one = requireNotNull(prompt.withGuidedPhoto("Front", front, tripo))
            assertNull(one.withGuidedPhoto("Back", front, tripo))
            assertNull(one.withGuidedPhoto("Side", back, tripo))
            val two = requireNotNull(one.withGuidedPhoto("Back", back, tripo))
            assertNull(two.withGuidedPhoto("Front", back, tripo))
            assertEquals(listOf(front, back), two.photos)
            assertEquals("Original prompt", two.text)
            assertEquals("Local label", two.photoName)
        }
        assertNull(prompt.copy(viewOrder = listOf("Front", "Front")).withGuidedPhoto("Front", front, true))
    }
}
