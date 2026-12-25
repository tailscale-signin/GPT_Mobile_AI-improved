package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.context.ToolExecutionMode
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BenchmarkToolProtocolSerializationTest {
    @Test fun observedProtocolSurvivesSerializationWithoutChangingEvidenceFields() {
        for (mode in ToolExecutionMode.entries) {
            val observation = BenchmarkRoundSettingsObservation(12, mapOf("toolExecutionMode" to mode.name), mode)
            assertEquals(observation, Json.decodeFromString<BenchmarkRoundSettingsObservation>(Json.encodeToString(observation)))
        }
    }

    @Test fun historicalObservationWithNoProtocolRemainsUnknown() {
        val historical = Json.decodeFromString<BenchmarkRoundSettingsObservation>("""{"elapsedMs":12,"fields":{"advertisedToolCount":"1"}}""")
        assertNull(historical.toolExecutionMode)
        assertEquals(mapOf("advertisedToolCount" to "1"), historical.fields)
    }
}
