package dev.chungjungsoo.gptmobile.studio.mesh

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MeshReviewedRoutingTest {
    private fun doc(value: String) = Json.parseToJsonElement(value).jsonObject
    private val empty = JsonObject(emptyMap())
    private val approved = doc("""{"data_collection":"deny","only":["approved"],"allow_fallbacks":false}""")
    private val cloud = MeshEngine("global", "account", "Cloud", true, listOf("generate"), textPrice = "1.4")
    private val row = MeshRecord(title = "A brass compass", engine = cloud, operation = "generate")

    @Test
    fun queuedCloudJobPreservesReviewedRulesAcrossRestart() {
        val queued = row.copy(engine = cloud.copy(reviewedRouting = approved))
        val restored = Json.decodeFromString<MeshRecord>(Json.encodeToString(MeshRecord.serializer(), queued))
        assertEquals(approved, restored.engine?.reviewedRouting)
        restored.confirmReviewedRouting(approved)
        assertEquals(approved, restored.payload(emptyList(), approved).obj("provider"))
    }

    @Test
    fun accountRuleChangesRequireFreshReviewBeforeDispatch() {
        val queued = row.copy(engine = cloud.copy(reviewedRouting = approved))
        for (current in listOf(empty, doc("""{"data_collection":"deny","only":["other"]}"""), doc("""{"data_collection":"deny","only":["approved"],"allow_fallbacks":true}"""))) {
            val error = assertThrows(MeshCloudBlocked::class.java) { queued.confirmReviewedRouting(current) }
            assertEquals(setOf(MeshCloudRestriction.CHANGED), error.reasons)
        }
    }

    @Test
    fun legacyUnreviewedJobsAreNotEquivalentToReviewedEmptyRules() {
        val legacy = Json.decodeFromString<MeshRecord>(Json.encodeToString(MeshRecord.serializer(), row))
        assertThrows(MeshCloudBlocked::class.java) { legacy.confirmReviewedRouting(empty) }
        row.copy(engine = cloud.copy(reviewedRouting = empty)).confirmReviewedRouting(empty)
    }

    @Test
    fun disablingBeforeUploadRetainsInputsWithoutPollingAnUnsubmittedId() {
        val sending = row.copy(phase = "sending", refs = 1)
        val pc = sending.copy(engine = cloud.copy(cloud = false), remote = row.id)
        for (request in listOf(sending, pc)) {
            val paused = request.disabledBeforeUpload()
            assertEquals("unsent", paused.phase)
            assertEquals("", paused.remote)
            assertEquals(1, paused.refs)
            assertEquals(true, paused.canResume)
        }
        assertThrows(IllegalStateException::class.java) { sending.copy(remote = "3d-accepted").disabledBeforeUpload() }
        assertThrows(IllegalStateException::class.java) { pc.copy(phase = "running").disabledBeforeUpload() }
    }

    @Test
    fun acceptedJobsAndLocalGatewayDoNotNeedNewCloudReviewForTracking() {
        for (phase in listOf("sending", "running", "downloading", "paused")) {
            row.copy(phase = phase, remote = "3d-existing").confirmReviewedRouting(empty)
        }
        row.copy(engine = cloud.copy(cloud = false)).confirmReviewedRouting(empty)
    }
}
