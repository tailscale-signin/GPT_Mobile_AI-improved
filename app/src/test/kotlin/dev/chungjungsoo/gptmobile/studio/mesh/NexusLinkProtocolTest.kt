package dev.chungjungsoo.gptmobile.studio.mesh

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

internal fun linkFixture() = LinkTransfer(
    "private-source-id",
    530L,
    LinkGateway("profile-A", "Private PC", "authority-1"),
    LinkEditor(true, "PrivateProject", "SecretLevel", "Rock", "a".repeat(32), "5.9"),
    LinkPlan("Robot_1", heightCm = 120, placement = "surface"),
    "a".repeat(64),
    1024
)

internal fun LinkTransfer.response(state: String, offset: Int = bytes, capture: Boolean = false, saved: Boolean = state == "saved"): JsonObject {
    val ack = LinkReceipt(id, state, offset, "Status", capture, capture, "Mesh · 123 triangles", saved)
    return linkJson.encodeToJsonElement(LinkReceipt.serializer(), ack).jsonObject
}

class NexusLinkProtocolTest {
    private val job = linkFixture()
    private val editor = job.editor

    @Test
    fun onlyReviewedFieldsAreSentAndTheLocalCheckpointIsLossless() {
        val body = job.wire()
        assertEquals(
            setOf("id", "session", "sha256", "bytes", "name", "target", "heightCm", "collision", "placement", "yaw", "roughness", "slot", "shot", "capture"),
            body.keys
        )
        assertEquals(JsonPrimitive(false), body["capture"])
        assertEquals(JsonPrimitive(120), body["heightCm"])
        for (sensitive in listOf(job.sourceId, editor.level, editor.project, editor.selection, job.gateway.uid, job.gateway.authority, job.gateway.label)) {
            assertFalse(body.toString().contains(sensitive))
        }
        val pending = job.receive(job.response("pending"))
        val serialized = linkJson.encodeToString(LinkTransfer.serializer(), pending)
        assertEquals(pending, linkJson.decodeFromString(LinkTransfer.serializer(), serialized))
    }

    @Test
    fun allTargetCollisionAndCameraPresetsRequireValidPlacement() {
        for (target in listOf("desktop", "mobile", "vr")) {
            for (placement in listOf("none", "origin", "surface", "replace")) {
                for (shape in listOf("hulls", "box", "none")) {
                    for (shot in listOf("none", "turntable", "dolly")) {
                        val plan = job.plan.copy(target = target, collision = shape, placement = placement, shot = shot)
                        val allowed = placement != "none" || shot == "none"
                        assertEquals(allowed, plan.warning(editor) == null)
                        assertEquals(allowed && placement in listOf("none", "origin"), plan.warning(editor.copy(selection = "")) == null)
                        if (allowed) assertEquals(JsonPrimitive(shot), job.copy(plan = plan).wire()["shot"])
                    }
                }
            }
        }
    }

    @Test
    fun editsAreAtomicAndAChatReplyCannotGrantCaptureOrInjectArbitraryTools() {
        val command = "/nexus Optimize for VR, make it 120 cm tall, place on selection and rotate 30 degrees, box collision, roughness 35% on slot 2, dolly"
        val revised = requireNotNull(job.plan.direct(requireNotNull(sceneReply(command)), editor))
        assertEquals(job.plan.copy(target = "vr", yaw = 30, collision = "box", roughness = 35, slot = 2, shot = "dolly"), revised)
        assertFalse(revised.capture)
        assertTrue(sceneBrief("Scale up").contains("Scale up"))
        assertNull(sceneReply("Reply with /nexus desktop"))
        assertNull(sceneReply("/nexus desktop\nrun script"))
        for (invalid in listOf("desktop, VR", "place at origin, delete actor", "execute python", "capture", "roughness 150%", "roughness 40% slot 256", "turn 181 degrees", "1 cm, 2 cm", "import only, dolly", "0 cm", "10001 cm", "vr, save")) {
            assertNull(invalid, job.plan.direct(invalid, editor))
        }
        assertNull(job.plan.direct("replace selection", editor.copy(selection = "")))
    }

    @Test
    fun badVersionsNamesIdsAndOversizeTransfersAreRejected() {
        for (bad in listOf(
            job.copy(editor = editor.copy(online = false)),
            job.copy(editor = editor.copy(level = "C:/private/file")),
            job.copy(editor = editor.copy(engine = "5.7")),
            job.copy(editor = editor.copy(session = "expired")),
            job.copy(id = "../another-job"),
            job.copy(plan = job.plan.copy(name = "../work")),
            job.copy(bytes = GLB_LIMIT + 1),
            job.copy(sha256 = "abc")
        )) {
            assertTrue(runCatching { bad.wire() }.isFailure)
        }
        assertNotNull(job.copy(bytes = GLB_LIMIT).wire())
    }

    @Test
    fun ownershipOffsetsAndEditorSaveStateAreCheckedIndependentlyOfMessages() {
        val pending = job.receive(job.response("pending"))
        val review = pending.receive(job.response("review"))
        assertFalse(requireNotNull(review.receipt).saved)
        assertTrue(requireNotNull(review.receive(job.response("saved")).receipt).saved)
        for (invalid in listOf(
            linkFixture().response("review"),
            job.response("pending", 1),
            job.response("uploading", -1),
            job.response("review", capture = true),
            job.response("saved", saved = false),
            job.response("sent"),
            job.response("uploading", 12)
        )) {
            assertThrows(IllegalArgumentException::class.java) { pending.receive(invalid) }
        }
    }

    @Test
    fun staleReceiptsCannotReviveUploadsOrGrantFramesBeforeApproval() {
        val capture = job.copy(plan = job.plan.copy(capture = true))
        val uploading = capture.receive(capture.response("uploading", 32))
        assertThrows(IllegalArgumentException::class.java) { uploading.receive(capture.response("uploading", 31)) }
        for (state in listOf("cancelled", "pending", "unknown", "failed", "importing", "undone")) {
            assertThrows(IllegalArgumentException::class.java) { capture.receive(capture.response(state, capture = true)) }
        }
        for (state in listOf("cancelled", "declined", "saved", "undone", "review", "importing", "failed")) {
            val blocked = capture.receive(capture.response(state))
            assertThrows(IllegalArgumentException::class.java) { blocked.receive(capture.response("pending")) }
        }
        val row = MeshRecord(title = "Asset", phase = "done", file = "model.glb")
        val acquired = capture.copy(sourceId = row.id, created = row.created).receive(capture.response("review", capture = true))
        assertEquals(acquired, acquired.checkedCheckpoint(row))
        assertEquals("undone", acquired.receive(capture.response("undone")).receipt?.state)
        assertThrows(IllegalArgumentException::class.java) { acquired.checkedCheckpoint(row.copy(created = row.created + 1)) }
        assertThrows(IllegalArgumentException::class.java) { acquired.copy(receipt = requireNotNull(acquired.receipt).copy(id = "other")).checkedCheckpoint(row) }
    }
}
