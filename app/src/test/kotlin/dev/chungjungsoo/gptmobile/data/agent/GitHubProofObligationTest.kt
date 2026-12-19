package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubProofObligationTest {
    @Test fun evidenceRouteComesFromTheCompiledCriterionAndContainsNoRawTaskText() {
        val packet = GitHubProofObligation.from(
            buildJsonObject {
                put("id", "criterion-123")
                put("text", "private task detail")
                put(
                    "criterion_contract",
                    buildJsonObject {
                        put("evidence_producer", "VALIDATION_JOBS")
                        put("proof_route", buildJsonObject { put("predicate", "MODEL_SAYS_GREEN") })
                    }
                )
            },
            "TEST:source"
        )
        assertEquals(JsonPrimitive("EXECUTED_VALIDATION_AT_REVISION"), packet["verification_predicate"])
        assertEquals(JsonPrimitive("VALIDATION_TARGET"), packet["expected_subject"])
        assertEquals(JsonPrimitive(false), packet["completion_authority"])
        assertFalse(packet.toString().contains("private task detail"))
        assertFalse(packet.toString().contains("MODEL_SAYS_GREEN"))
    }

    @Test fun unknownProducersCannotBecomeVerifiedAndLargeDependencySetsStayExplicitlyIncomplete() {
        val packet = GitHubProofObligation.from(
            buildJsonObject {
                put("id", "criterion")
                put("criterion_contract", buildJsonObject { put("evidence_producer", "FAKE_READY") })
                put("pending_dependencies", JsonArray((1..80).map { JsonPrimitive("private-dependency-$it") }))
            },
            "PREREQUISITE"
        )
        assertEquals(JsonPrimitive(true), packet["interpretation_required"])
        assertEquals(JsonPrimitive(80), packet["pending_prerequisite_count"])
        assertEquals(64, packet.getValue("pending_prerequisite_digests").jsonArray.size)
        assertEquals(JsonPrimitive(true), packet["prerequisites_truncated"])
        assertTrue("verification_predicate" !in packet)
        assertFalse(packet.toString().contains("private-dependency"))
    }
}
