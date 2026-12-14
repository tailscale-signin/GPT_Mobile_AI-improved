package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GitHubEvidencePhaseTest {
    @Test fun recordedPhaseMeasuresActualWorkAndKeepsFailureDistinctFromCompletion() = runBlocking {
        var clock = 100L
        val observations = mutableListOf<JsonObject>()
        val phases = GitHubEvidencePhase({ clock }, observations::add)
        assertEquals(
            7,
            phases.measure(GitHubEvidencePhase.Kind.CHECKLIST_EVALUATION) {
                clock = 350
                7
            }
        )
        assertEquals(JsonPrimitive(250L), observations.single()["duration_ns"])
        assertEquals(JsonPrimitive(true), observations.single()["completed"])
        try {
            phases.measure(GitHubEvidencePhase.Kind.CHECKPOINT_PUBLICATION) {
                clock = 700
                error("publication failed")
            }
        } catch (_: IllegalStateException) { }
        assertEquals(JsonPrimitive(false), observations.last()["completed"])
        assertEquals(JsonPrimitive("OBSERVATION_ONLY"), observations.last()["authority"])
    }

    @Test fun projectionReuseRequiresTheEntireCurrentAuthorityReceiptAndBudgetKey() {
        val cache = GitHubEvidenceEpochCache(100)
        val key = buildJsonObject {
            put("receipts", "a")
            put("authorization", "owner")
            put("remaining", 3)
        }
        val value = buildJsonObject { put("state", "NOT_TESTED") }
        cache.retain(key, value)
        assertEquals(value, cache.get(key))
        for (field in listOf("receipts", "authorization", "remaining")) assertNull(cache.get(JsonObject(key + (field to JsonPrimitive("changed")))))
        cache.retain(key, buildJsonObject { put("oversize", "x".repeat(100)) })
        assertNull(cache.get(key))
    }
}
