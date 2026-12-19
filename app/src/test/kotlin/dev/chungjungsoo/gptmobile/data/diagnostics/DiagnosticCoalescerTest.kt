package dev.chungjungsoo.gptmobile.data.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticCoalescerTest {
    private fun metadata(scope: String = "a".repeat(64), value: String = "b".repeat(64)) = ParsedMetadataObservation(
        ParsedMetadataObservation.Source.LLAMA_PROPS,
        scope,
        ParsedMetadataObservation.Outcome.CAPACITY_VALIDATED,
        value,
        200
    )

    @Test fun parsedMetadataCoalescesOnlyConsecutiveIdenticalValidatedValues() {
        var now = 10L
        val coalescer = DiagnosticCoalescer { now }
        val original = metadata()
        assertEquals(1, coalescer.acceptMetadata(7, original).size)
        now = 20
        assertTrue(coalescer.acceptMetadata(7, original).isEmpty())
        now = 30
        assertTrue(coalescer.acceptMetadata(7, original).isEmpty())
        val changed = original.copy(valueHash = "c".repeat(64))
        val transition = coalescer.acceptMetadata(7, changed)
        assertEquals(2, transition.size)
        assertTrue(transition.first().second.contains("omittedDetailCount=2"))
        assertTrue(transition.first().second.contains("firstMonotonicMs=20"))
        assertTrue(transition.first().second.contains("lastMonotonicMs=30"))
        assertTrue(transition.last().second.contains("valueHash=${changed.valueHash}"))
        for (outcome in ParsedMetadataObservation.Outcome.entries.filter { it != ParsedMetadataObservation.Outcome.CAPACITY_VALIDATED }) {
            val uncertain = original.copy(outcome = outcome, valueHash = null)
            repeat(2) { assertEquals(1, coalescer.acceptMetadata(7, uncertain).size) }
        }
        assertEquals(1, coalescer.acceptMetadata(7, changed).size)
        assertTrue(coalescer.drain(7).isEmpty())
    }

    @Test fun metadataCountsFlushAtWindowExportAndIdleBoundaries() {
        var now = 0L
        val coalescer = DiagnosticCoalescer { now }
        val observation = metadata()
        coalescer.acceptMetadata(1, observation)
        now = 1
        assertTrue(coalescer.acceptMetadata(1, observation).isEmpty())
        now = 15_000
        assertTrue(coalescer.acceptMetadata(1, observation).single().second.contains("omittedDetailCount=2"))
        now = 15_001
        coalescer.acceptMetadata(1, observation)
        assertTrue(coalescer.drain(2).isEmpty())
        assertTrue(coalescer.drain(1).single().second.contains("omittedDetailCount=1"))
        assertTrue(coalescer.drain(1).isEmpty())
        now = 15_002
        coalescer.acceptMetadata(1, observation)
        now = 75_002
        val restarted = coalescer.acceptMetadata(1, observation)
        assertEquals(2, restarted.size)
        assertTrue(restarted.first().second.contains("omittedDetailCount=1"))
        assertTrue(restarted.last().second.startsWith("PARSED_METADATA_OBSERVATION"))
    }

    @Test fun metadataKeysAreBoundedAndEvictionRetainsOmittedCounts() {
        val coalescer = DiagnosticCoalescer { 0L }
        val records = mutableListOf<Triple<String, String, String>>()
        repeat(129) { index ->
            val observation = metadata(scope = index.toString(16).padStart(64, '0'))
            records += coalescer.acceptMetadata(1, observation)
            records += coalescer.acceptMetadata(1, observation)
        }
        assertEquals(1, records.count { it.second.startsWith("PARSED_METADATA_COALESCED") })
        val exported = coalescer.drain(1)
        assertEquals(128, exported.size)
        assertTrue(exported.all { it.second.contains("omittedDetailCount=1") })
        assertTrue(coalescer.drain(1).isEmpty())
    }

    @Test fun sourcesAndCaptureOwnersCannotShareOrRelabelMetadataCounts() {
        val coalescer = DiagnosticCoalescer { 0L }
        val observation = metadata()
        coalescer.acceptMetadata(1, observation)
        coalescer.acceptMetadata(1, observation)
        assertEquals(1, coalescer.acceptMetadata(1, observation.copy(source = ParsedMetadataObservation.Source.GATEWAY_SELECTED_MODEL)).size)
        assertEquals(1, coalescer.acceptMetadata(2, observation).size)
        coalescer.acceptMetadata(2, observation)
        assertTrue(coalescer.drain(1).isEmpty())
        assertTrue(coalescer.drain(2).single().second.contains("omittedDetailCount=1"))
        coalescer.clear()
        assertTrue(coalescer.drain().isEmpty())
        assertEquals(1, coalescer.acceptMetadata(2, observation).size)
    }

    @Test fun rawHttpSuccessAndFailedAttemptsNeverEnterParsedMetadataCoalescing() {
        val coalescer = DiagnosticCoalescer { 0L }
        for (message in listOf("http_exchange · httpStatus=200 · semanticOutcome=UNINTERPRETED", "http_exchange · outcome=FAILED", "CLIENT_EXCHANGE · http=200")) {
            repeat(4) { assertEquals(1, coalescer.accept(if (message.startsWith("CLIENT")) "Gateway" else "Network", message, "I").size) }
        }
        assertTrue(coalescer.drain().isEmpty())
    }

    @Test fun metadataIdentityRequiresSafeHashesAndNeverClaimsInference() {
        assertThrows(IllegalArgumentException::class.java) { metadata(scope = "http://private-host/model") }
        assertThrows(IllegalArgumentException::class.java) { metadata(value = "Bearer secret") }
        assertThrows(IllegalArgumentException::class.java) { metadata().copy(valueHash = null) }
        val message = metadata().message()
        assertTrue(message.contains("inference=UNOBSERVED"))
        assertFalse(message.contains("http://"))
    }

    @Test fun repeatedReplayCompactionsRetainCountsTimingAndWorstMeasurements() {
        var now = 100L
        val coalescer = DiagnosticCoalescer { now }
        fun line(raw: Int, replay: Int, micros: Int) = "PRIMARY_REPLAY_COMPACTED · rawTokens=$raw · replayTokens=$replay · compactionUs=$micros · tokenCounts=ESTIMATED"
        assertEquals(1, coalescer.accept("Agent", line(1000, 500, 100), "I").size)
        now = 200
        assertTrue(coalescer.accept("Agent", line(618994, 10849, 900), "I").isEmpty())
        now = 300
        assertTrue(coalescer.accept("Agent", line(610000, 10000, 100), "I").isEmpty())
        val summary = coalescer.drain().single().second
        assertTrue(summary.contains("count=2"))
        assertTrue(summary.contains("firstMonotonicMs=200"))
        assertTrue(summary.contains("lastMonotonicMs=300"))
        assertTrue(summary.contains("max_rawTokens=618994"))
        assertTrue(summary.contains("max_replayTokens=10849"))
        assertTrue(summary.contains("max_compactionUs=900"))
        assertTrue(coalescer.drain().isEmpty())
        repeat(3) { assertEquals(1, coalescer.accept("Agent", "PRIMARY_REPLAY_BUDGET_OVERRUN · replayTokens=11000", "W").size) }
    }

    @Test fun noisyPolicyDecisionsAreCountedAndErrorsRemainIndividual() {
        var now = 0L
        val coalescer = DiagnosticCoalescer { now }
        val line = "TOOL_AUTHORIZATION_HIDDEN PERSONAL_DATA_LOCAL_ONLY"
        assertEquals(1, coalescer.accept("ToolCatalog", line, "I").size)
        repeat(25) { assertTrue(coalescer.accept("ToolCatalog", line, "I").isEmpty()) }
        now = 15_000
        assertTrue(coalescer.accept("ToolCatalog", line, "I").single().second.contains("count=26"))
        repeat(3) { assertEquals(1, coalescer.accept("Voice", "recognition rejected", "E").size) }
        coalescer.accept("ToolCatalog", line, "I")
        assertTrue(coalescer.drain().single().second.contains("count=1"))
        assertTrue(coalescer.drain().isEmpty())
    }
}
