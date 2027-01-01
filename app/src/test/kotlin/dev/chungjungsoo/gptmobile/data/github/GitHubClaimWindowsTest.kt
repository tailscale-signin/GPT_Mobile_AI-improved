package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubClaimWindowsTest {
    @Test fun retainedRequirementIndexRejectsAmbiguousAndEmptyKeys() {
        val indexes = GitHubClaimWindows.uniqueRequirementIndexes(
            listOf(setOf("a"), emptySet(), setOf("b", "c"), setOf("a"), setOf("a"))
        )
        org.junit.Assert.assertEquals(mapOf(setOf("b", "c") to 2), indexes)
    }

    @Test fun retainedBatchReuseRequiresMatchingIntentAndExactCriterionIdentity() {
        val first = buildJsonObject { put("extraction_intent", "intent-a") }
        val second = buildJsonObject { put("extraction_intent", "intent-b") }
        val ids = listOf(setOf("a"), setOf("b"))
        val indexes = GitHubClaimWindows.uniqueRequirementIndexes(ids)
        val batches = JsonArray(listOf(first, second))
        fun reuse(index: Int, criteria: Set<String>, intent: String, samePlan: Boolean) =
            GitHubClaimWindows.reusableBatch(index, criteria, intent, samePlan, ids, indexes, batches)

        assertEquals(first, reuse(0, setOf("a"), "intent-a", true))
        assertEquals(second, reuse(0, setOf("b"), "intent-b", false))
        assertNull(reuse(0, setOf("b"), "intent-b", true))
        assertNull(reuse(0, setOf("a"), "changed-intent", true))
        assertNull(reuse(1, setOf("a"), "changed-intent", false))
        assertNull(reuse(0, setOf("a", "b"), "intent-a", false))
        assertNull(reuse(0, emptySet(), "intent-a", true))

        val legacy = buildJsonObject { put("claims", JsonArray(emptyList())) }
        val old = JsonArray(listOf(legacy))
        assertEquals(legacy, GitHubClaimWindows.reusableBatch(0, setOf("a"), "intent-a", true, emptyList(), emptyMap(), old))
        assertNull(GitHubClaimWindows.reusableBatch(0, setOf("a"), "intent-a", false, ids, indexes, old))

        val ambiguous = listOf(setOf("a"), setOf("a"))
        assertNull(
            GitHubClaimWindows.reusableBatch(
                0,
                setOf("a"),
                "intent-a",
                false,
                ambiguous,
                GitHubClaimWindows.uniqueRequirementIndexes(ambiguous),
                batches
            )
        )
    }

    private val metadata = buildJsonObject {
        put("binding", "accepted-task")
        put("context", "receipt-snapshot")
        put("plan", "complete-plan")
        put("authorization", "accepted-policy")
        put("draft", "Saved candidate")
        put("pending", true)
    }

    @Test fun completedGapCanBeRetainedOnlyForAnIdenticalUnfinishedWorkResume() {
        val finished = JsonObject(metadata + ("pending" to JsonPrimitive(false)))
        val prior = buildJsonObject { put("extraction_intent", "intent") }
        val gap = buildJsonObject { put("kind", "not_measured") }
        val fact = buildJsonObject { put("kind", "fact") }
        fun keep(
            saved: JsonObject = finished,
            samePlan: Boolean = true,
            resume: Boolean = true,
            draft: String = "Saved candidate",
            intent: String = "intent",
            rows: List<JsonObject> = listOf(gap)
        ) = GitHubClaimWindows.retainUnmeasuredBatch(
            saved,
            samePlan,
            resume,
            draft,
            intent,
            prior,
            buildJsonObject { put("claims", JsonArray(rows)) }
        )
        assertTrue(keep())
        assertTrue(keep(metadata, resume = false))
        assertEquals(false, keep(resume = false))
        assertEquals(false, keep(saved = JsonObject(finished - "pending")))
        assertEquals(false, keep(samePlan = false))
        assertEquals(false, keep(draft = "Updated candidate"))
        assertEquals(false, keep(intent = "changed"))
        assertEquals(false, keep(rows = emptyList()))
        assertEquals(false, keep(rows = listOf(gap, fact)))
    }

    @Test fun pendingObservationRecoverySurvivesManifestRestoreWithoutCompletingItsSlot() = runBlocking {
        val requirements = (1..9).map { setOf("criterion-$it") }
        val intents = requirements.indices.map { "intent-$it" }
        val claim = buildJsonObject {
            put("kind", "fact")
            put("receipt_id", "source")
            put("pointer", "/sha")
            put("value", "pinned")
        }
        val candidate = buildJsonObject { put("claims", JsonArray(listOf(claim))) }
        val rows = GitHubClaimWindows.recoveryRows(mapOf(0 to candidate, 8 to candidate), requirements, intents)
        val batches = List<JsonObject?>(requirements.size) { if (it == 1) buildJsonObject { put("verified_batch", it) } else null }
        val records = mutableMapOf<String, JsonObject>()
        val manifest = GitHubClaimWindows.retain(JsonObject(metadata + ("recovery_observations" to rows)), batches, requirements) { id, window -> records[id] = window }
        val restored = requireNotNull(GitHubClaimWindows.restore(manifest) { records[it] })
        assertEquals(JsonPrimitive(1), restored["completed_batches"])
        assertEquals(JsonPrimitive(1), restored["next_batch"])
        assertEquals(candidate, GitHubClaimWindows.recoveryCandidate(restored, 8, requirements[8], intents[8]))
        assertEquals(candidate, GitHubClaimWindows.recoveryCandidate(restored, 0, requirements[0], intents[0]))
        assertNull(GitHubClaimWindows.recoveryCandidate(restored, 8, requirements[8], "changed"))
        assertNull(GitHubClaimWindows.recoveryCandidate(restored, 8, requirements[0], intents[8]))
        assertNull(GitHubClaimWindows.recoveryCandidate(restored, 1, requirements[1], intents[1]))
        assertNull(GitHubClaimWindows.recoveryCandidate(JsonObject(restored + ("pending" to JsonPrimitive(false))), 0, requirements[0], intents[0]))
        val duplicate = JsonArray(rows + rows.first())
        assertNull(GitHubClaimWindows.recoveryCandidate(JsonObject(restored + ("recovery_observations" to duplicate)), 0, requirements[0], intents[0]))
    }

    @Test fun observationRecoveryProjectionHasAnEncodedByteAndRowLimit() {
        val requirements = (1..60).map { setOf("criterion-$it") }
        val intents = requirements.indices.map { "intent-$it" }
        val oversized = buildJsonObject { put("claims", JsonArray(listOf(buildJsonObject { put("value", "界".repeat(30_000)) }))) }
        val small = buildJsonObject { put("claims", JsonArray(listOf(buildJsonObject { put("value", "small") }))) }
        val rows = GitHubClaimWindows.recoveryRows(requirements.indices.associateWith { if (it == 0) oversized else small }, requirements, intents)
        assertEquals(32, rows.size)
        assertTrue(rows.toString().encodeToByteArray().size <= 24_000)
        assertEquals(JsonPrimitive(2), (rows.first() as JsonObject)["batch"])
    }

    @Test fun oversizedObservationDoesNotEraseSmallerClaimsFromTheSameRecoveryBatch() {
        val large = buildJsonObject { put("value", "界".repeat(30_000)) }
        val small = buildJsonObject { put("value", "exact retained observation") }
        val candidate = buildJsonObject { put("claims", JsonArray(listOf(large, small))) }
        val requirements = listOf(setOf("criterion"))
        val intents = listOf("intent")
        val rows = GitHubClaimWindows.recoveryRows(mapOf(0 to candidate), requirements, intents)
        assertEquals(1, rows.size)
        val row = rows.single() as JsonObject
        assertEquals(JsonArray(listOf(small)), row["claims"])
        assertEquals(JsonPrimitive(1), row["batch"])
        assertTrue(rows.toString().encodeToByteArray().size <= 24_000)
    }

    @Test fun everyCriterionAndVerifiedBatchSurvivesBoundedWindowsAndRestart() = runBlocking {
        for (criteria in listOf(33, 64, 169)) {
            val requirements = (1..criteria).map { "criterion-$it" }.chunked(GitHubClaimBatches.REQUIREMENTS_PER_BATCH).map { it.toSet() }
            val completed = requirements.mapIndexed { index, _ -> if (index < 9) buildJsonObject { put("verified_batch", index) } else null }
            val saved = mutableMapOf<String, JsonObject>()
            val manifest = GitHubClaimWindows.retain(metadata, completed, requirements) { id, window -> saved[id] = window }
            assertEquals(JsonPrimitive("github.claim-extraction.v2"), manifest["schema"])
            assertTrue(saved.values.all { it.getValue("batches").jsonArray.size <= GitHubClaimBatches.MAX_BATCHES })
            assertEquals(criteria, manifest.getValue("batch_requirement_ids").jsonArray.sumOf { it.jsonArray.size })
            val restored = requireNotNull(GitHubClaimWindows.restore(manifest) { saved[it] })
            assertEquals(JsonArray(completed.map { it ?: JsonNull }), restored["batches"])
            assertEquals(JsonPrimitive(minOf(9, completed.size) + 1), restored["next_batch"])
            val final = completed.mapIndexed { index, batch -> batch ?: buildJsonObject { put("verified_batch", index) } }
            val finished = GitHubClaimWindows.retain(JsonObject(metadata + ("pending" to JsonPrimitive(false))), final, requirements) { id, window -> saved[id] = window }
            val restarted = requireNotNull(GitHubClaimWindows.restore(finished) { saved[it] })
            assertEquals(JsonPrimitive(requirements.size + 1), restarted["next_batch"])
            assertEquals(JsonPrimitive(false), restarted["pending"])
            assertEquals(JsonArray(final), restarted["batches"])
        }
    }

    @Test fun interruptionBeforeCursorCommitLeavesPreviousManifestReadable() = runBlocking {
        val requirements = (1..64).map { "criterion-$it" }.chunked(4).map { it.toSet() }
        val saved = mutableMapOf<String, JsonObject>()
        val original = GitHubClaimWindows.retain(metadata, List(requirements.size) { null }, requirements) { id, window -> saved[id] = window }
        var writes = 0
        val interrupted = runCatching {
            GitHubClaimWindows.retain(metadata, List(requirements.size) { buildJsonObject { put("verified_batch", it) } }, requirements) { id, window ->
                saved[id] = window
                if (++writes == 1) error("simulated process loss before manifest commit")
            }
        }
        assertTrue(interrupted.isFailure)
        val restored = requireNotNull(GitHubClaimWindows.restore(original) { saved[it] })
        assertEquals(JsonPrimitive(1), restored["next_batch"])
        assertTrue(restored.getValue("batches").jsonArray.all { it == JsonNull })
    }

    @Test fun corruptedMissingOrReboundWindowsCannotLendCompletedEvidence() = runBlocking {
        val requirements = (1..33).map { "criterion-$it" }.chunked(4).map { it.toSet() }
        val saved = mutableMapOf<String, JsonObject>()
        val manifest = GitHubClaimWindows.retain(metadata, List(requirements.size) { buildJsonObject { put("verified_batch", it) } }, requirements) { id, window -> saved[id] = window }
        assertNull(GitHubClaimWindows.restore(manifest) { null })
        assertNull(GitHubClaimWindows.restore(manifest) { id -> saved[id]?.let { JsonObject(it + ("binding" to JsonPrimitive("other-task"))) } })
        assertNull(GitHubClaimWindows.restore(JsonObject(manifest + ("context" to JsonPrimitive("changed-receipts")))) { saved[it] })
        assertNull(GitHubClaimWindows.restore(JsonObject(manifest + ("next_batch" to JsonPrimitive(1)))) { saved[it] })
        assertNull(GitHubClaimWindows.restore(JsonObject(manifest + ("authorization" to JsonPrimitive("changed-policy")))) { saved[it] })
        assertEquals(requirements.size + 1, (manifest["next_batch"] as JsonPrimitive).intOrNull)
    }

    @Test fun missingWindowPreservesOnlyIndependentlyVerifiedBatches() = runBlocking {
        val requirements = (1..100).map { "criterion-$it" }.chunked(4).map { it.toSet() }
        val batches = requirements.indices.map { buildJsonObject { put("verified_batch", it) } }
        val saved = mutableMapOf<String, JsonObject>()
        val manifest = GitHubClaimWindows.retain(JsonObject(metadata + ("pending" to JsonPrimitive(false))), batches, requirements) { id, window -> saved[id] = window }
        for (missing in saved.keys) {
            val restored = requireNotNull(GitHubClaimWindows.restore(manifest) { id -> saved[id]?.takeUnless { id == missing } })
            val values = restored.getValue("batches").jsonArray
            val first = (saved.getValue(missing)["first_batch"] as JsonPrimitive).intOrNull!! - 1
            val count = minOf(GitHubClaimBatches.MAX_BATCHES, batches.size - first)
            assertEquals(JsonPrimitive(first + 1), restored["next_batch"])
            assertEquals(JsonPrimitive(batches.size - count), restored["completed_batches"])
            assertEquals(JsonPrimitive(true), restored["pending"])
            values.forEachIndexed { index, value ->
                assertEquals(if (index in first until first + count) JsonNull else batches[index], value)
            }
        }
        assertNull(GitHubClaimWindows.restore(manifest) { null })
        val corrupt = saved.keys.first()
        assertNull(
            GitHubClaimWindows.restore(manifest) { id ->
                saved[id]?.let { if (id == corrupt) JsonObject(it + ("binding" to JsonPrimitive("other-task"))) else it }
            }
        )
    }

    @Test fun unchangedWindowsAreNotSerializedOrWrittenAgain() = runBlocking {
        val requirements = (1..80).map { "criterion-$it" }.chunked(4).map { it.toSet() }
        val batches = MutableList<JsonObject?>(requirements.size) { null }
        val cache = GitHubClaimWindows.WindowCache()
        val saved = mutableMapOf<String, JsonObject>()
        var writes = 0
        suspend fun retain() = GitHubClaimWindows.retain(metadata, batches, requirements, cache) { id, window ->
            writes++
            saved[id] = window
        }
        retain()
        assertEquals(3, writes)
        retain()
        assertEquals(3, writes)
        batches[9] = buildJsonObject { put("verified_batch", 9) }
        val manifest = retain()
        assertEquals(4, writes)
        assertEquals(batches[9], requireNotNull(GitHubClaimWindows.restore(manifest) { saved[it] }).getValue("batches").jsonArray[9])
        val rebound = GitHubClaimWindows.retain(JsonObject(metadata + ("authorization" to JsonPrimitive("other-policy"))), batches, requirements, cache) { id, window ->
            writes++
            saved[id] = window
        }
        assertEquals(7, writes)
        assertTrue(GitHubClaimWindows.restore(rebound) { saved[it] } != null)
    }
}
