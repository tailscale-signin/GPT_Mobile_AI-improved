package dev.chungjungsoo.gptmobile.data.network.gateway

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayProgressWireTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val vectors = requireNotNull(javaClass.getResourceAsStream("/gateway-progress-v2.json")).bufferedReader().use {
        json.parseToJsonElement(it.readText()).jsonObject
    }
    private val replacement = json.decodeFromString<GatewayProgress>(vectors.getValue("restartAfterCursorNine").toString())
    private val prior = GatewayProgress(jobId = "saved-job", generation = "old", sequence = 9)

    @Test fun fullGatewayFrameRoundTripsEveryGeneratedMember() {
        val sample = vectors.getValue("allFields")
        val progress = json.decodeFromString<GatewayProgress>(sample.toString())
        assertEquals(sample, json.parseToJsonElement(json.encodeToString(progress)))
    }

    @Test fun restartSnapshotRebindsLiveCursorAndAcceptsTerminalAtTheSameSequence() {
        for (encoded in vectors.getValue("terminals").jsonArray) {
            val cursor = GatewayReplayCursor("saved-job", 8, "old", true)
            assertTrue(cursor.accept(prior))
            assertTrue(cursor.accept(replacement))
            assertFalse(cursor.accept(GatewayProgress(jobId = "saved-job", generation = "new", sequence = 2)))
            assertTrue(cursor.accept(json.decodeFromString<GatewayProgress>(encoded.toString())))
            assertTrue(cursor.accept(GatewayProgress(jobId = "saved-job", generation = "new", sequence = 3)))
        }
    }

    @Test fun malformedResetsCannotMoveTheCursorOrReplaceItsJob() {
        val cursor = GatewayReplayCursor("saved-job", 8, "old", true)
        assertTrue(cursor.accept(prior))
        val invalid = listOf(
            replacement.copy(jobId = "another"), replacement.copy(jobId = null), replacement.copy(generation = null),
            replacement.copy(previousGeneration = "stale"), replacement.copy(previousGeneration = null),
            replacement.copy(sequence = null), replacement.copy(sequence = -1), replacement.copy(generation = "old"),
            replacement.copy(event = "tool_progress"), replacement.copy(replayGap = false),
            replacement.copy(recovery = null), replacement.copy(generationChanged = false),
            prior.copy(sequence = 20), prior.copy(sequence = 20, replayGap = true)
        )
        invalid.forEach { frame -> assertThrows(GatewayEventReplayException::class.java) { cursor.accept(frame) } }
        assertTrue(cursor.accept(prior.copy(sequence = 10)))
    }

    @Test fun initialLegacyResetAndUnboundStreamRaceRecoverWithoutWeakeningLaterValidation() {
        val legacy = GatewayReplayCursor("saved-job", 8, "old", false)
        assertTrue(legacy.accept(replacement.copy(previousGeneration = null, event = null, recovery = null, replayGap = null)))
        val fresh = GatewayReplayCursor("saved-job", 0, null, true)
        assertTrue(fresh.accept(replacement))
        val duplicate = GatewayReplayCursor("saved-job", 9, "old", true)
        assertFalse(duplicate.accept(prior))
        assertThrows(GatewayEventReplayException::class.java) { duplicate.accept(replacement.copy(previousGeneration = null)) }
        assertTrue(duplicate.accept(replacement))
    }
}
