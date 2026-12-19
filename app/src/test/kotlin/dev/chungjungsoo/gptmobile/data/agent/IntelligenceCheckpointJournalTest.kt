package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IntelligenceCheckpointJournalTest {
    @Test
    fun immutableStorageRetainsStartedAndCompletedStagesAcrossSuccessorRuns() = runBlocking {
        val records = mutableMapOf<String, JsonObject>()
        fun journal() = IntelligenceCheckpointJournal({ records[it] }) { key, value ->
            if (key in records) {
                false
            } else {
                records[key] = value
                true
            }
        }
        val first = journal()
        assertEquals(null, first.load("accepted-work"))
        val started = buildJsonObject { put("stage", "STARTED") }
        val completed = buildJsonObject { put("stage", "COMPLETED") }
        first.save("accepted-work", started)
        first.save("accepted-work", completed)
        assertEquals(2, records.size)
        assertEquals(started, records["accepted-work:revision:0"])
        val successor = journal()
        assertEquals(completed, successor.load("accepted-work"))
        successor.save("accepted-work", completed)
        assertEquals(2, records.size)
        successor.save("accepted-work", buildJsonObject { put("stage", "NEXT_STARTED") })
        assertEquals(3, records.size)
        assertEquals(completed, records["accepted-work:revision:1"])
    }

    @Test
    fun identicalConcurrentReservationDoesNotGrantTwoDispatches() = runBlocking {
        val records = mutableMapOf<String, JsonObject>()
        fun journal() = IntelligenceCheckpointJournal({ records[it] }) { key, value ->
            if (key in records) {
                false
            } else {
                records[key] = value
                true
            }
        }
        val first = journal()
        val second = journal()
        first.load("work")
        second.load("work")
        val reservation = buildJsonObject { put("stage", "STARTED") }
        first.save("work", reservation)
        assertTrue(runCatching { second.save("work", reservation) }.isFailure)
        assertEquals(1, records.size)
        assertEquals(reservation, journal().load("work"))
    }

    @Test
    fun missingRetentionAndRevisionExhaustionStopOptionalWork() = runBlocking {
        val dropped = IntelligenceCheckpointJournal({ null }) { _, _ -> true }
        dropped.load("work")
        assertTrue(runCatching { dropped.save("work", buildJsonObject { put("stage", 1) }) }.isFailure)
        val records = mutableMapOf<String, JsonObject>()
        val bounded = IntelligenceCheckpointJournal({ records[it] }) { key, value ->
            records[key] = value
            true
        }
        bounded.load("work")
        repeat(16) { value -> bounded.save("work", buildJsonObject { put("stage", value) }) }
        assertTrue(runCatching { bounded.save("work", buildJsonObject { put("stage", 17) }) }.isFailure)
        assertEquals(16, records.size)
    }
}
