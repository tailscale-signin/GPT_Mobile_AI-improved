package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Saved extraction repairs use the same evidence journal as completed claim windows. */
class GitHubClaimCheckpointTest {
    private val complete = Json.parseToJsonElement("""{"claims":[{"kind":"not_measured","subject":"Observed bounded evidence"}],"requirement_claims":{"complete":[0]}}""").jsonObject
    private val request = GitHubClaimBatches.Request("""{"candidate":"Remaining answer","receipt_catalog":[]}""", setOf("remaining"))

    @Test fun completedBatchAndRepairReservationRoundTripThroughActualJournalAfterRestart() = runBlocking {
        val store = linkedMapOf<String, JsonObject>()
        fun book(authorization: String = "authorized") = GitHubEvidenceBook(
            "bound-task",
            "owner/repo",
            "feature",
            emptySet(),
            load = { store[it]?.let { value -> Json.parseToJsonElement(value.toString()).jsonObject } },
            save = { key, value -> store[key] = Json.parseToJsonElement(value.toString()).jsonObject },
            authorizationRevision = authorization
        )
        val repair = GitHubClaimRepair(request).checkpoint()
        val requirements = listOf(setOf("complete"), setOf("remaining"))
        book().retainClaimBatches("exact-context", "accepted-plan", "original draft", listOf(complete, null), requirements, true, batchRepairs = listOf(null, repair))
        val restored = requireNotNull(book().retainedClaimExtraction("exact-context"))
        assertEquals(JsonArray(listOf(complete, JsonNull)), restored["batches"])
        assertEquals(JsonArray(listOf(JsonNull, repair)), restored["batch_repairs"])
        assertEquals(JsonPrimitive("original draft"), restored["draft"])
        assertEquals(JsonPrimitive(2), restored["next_batch"])
        assertNull(book("changed-authorization").retainedClaimExtraction("exact-context"))
        assertNull(book().retainedClaimExtraction("other-context"))

        val before = store.toMap()
        assertTrue(
            runCatching {
                book().retainClaimBatches("exact-context", "accepted-plan", "original draft", listOf(complete, complete), requirements, false, batchRepairs = listOf(null, repair))
            }.isFailure
        )
        assertEquals(before, store)

        book().retainClaimBatches("exact-context", "accepted-plan", "original draft", listOf(complete, complete), requirements, false, batchRepairs = listOf(null, null))
        val finished = requireNotNull(book().retainedClaimExtraction("exact-context"))
        assertEquals(JsonArray(listOf(complete, complete)), finished["batches"])
        assertFalse(finished.containsKey("batch_repairs"))
        assertEquals(JsonPrimitive(false), finished["pending"])
    }

    @Test fun lostManifestSaveAcknowledgementKeepsTheAppliedRepairAcrossRestart() = runBlocking {
        val store = linkedMapOf<String, JsonObject>()
        val repair = GitHubClaimRepair(request).checkpoint()
        val interrupted = GitHubEvidenceBook(
            "bound-task",
            "owner/repo",
            "feature",
            emptySet(),
            load = { store[it] },
            save = { key, value ->
                store[key] = value
                if (key.startsWith("claim_extraction_current_")) error("simulated lost acknowledgement")
            }
        )
        assertTrue(
            runCatching {
                interrupted.retainClaimBatches("exact-context", "accepted-plan", "original draft", listOf(complete, null), listOf(setOf("complete"), setOf("remaining")), true, batchRepairs = listOf(null, repair))
            }.isFailure
        )
        val restarted = GitHubEvidenceBook("bound-task", "owner/repo", "feature", emptySet(), load = { store[it] })
        val restored = requireNotNull(restarted.retainedClaimExtraction("exact-context"))
        assertEquals(JsonArray(listOf(complete, JsonNull)), restored["batches"])
        assertEquals(JsonArray(listOf(JsonNull, repair)), restored["batch_repairs"])
    }
}
