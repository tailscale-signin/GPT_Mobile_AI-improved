package dev.chungjungsoo.gptmobile.data.research

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchAssignmentLedgerTest {
    @Test fun simultaneousExactRequestsHaveOneOwnerAndShareItsEvidence() = runBlocking {
        val ledger = ResearchAssignmentLedger<String>()
        val request = buildJsonObject { put("query", "battery recycling") }
        val claims = coroutineScope { List(32) { async(Dispatchers.Default) { ledger.claim("engine", request, "primary evidence") } }.awaitAll() }
        val owner = claims.filterNotNull().single()
        val waiting = async { ledger.await("engine", request) }
        ledger.finish(owner, ResearchAssignmentLedger.State.COMPLETE, 3, 1, "source-bound packet")
        assertEquals("source-bound packet", withTimeout(1_000) { waiting.await() })
        assertEquals(1, ledger.observations().size)
        assertEquals(1, ledger.observations().single().pages)
    }

    @Test fun identityIncludesRouteFiltersAndLanguageButIgnoresObjectOrder() = runBlocking {
        val ledger = ResearchAssignmentLedger<String>()
        val request = buildJsonObject {
            put("query", "battery")
            put("language", "en")
        }
        val reordered = JsonObject(request.entries.reversed().associate { it.key to it.value })
        assertTrue(ledger.claim("engine", request, "one") != null)
        assertNull(ledger.claim("engine", reordered, "duplicate"))
        assertTrue(ledger.claim("other-engine", request, "different route") != null)
        assertTrue(ledger.claim("engine", JsonObject(request + ("language" to JsonPrimitive("fr"))), "different language") != null)
        assertTrue(ledger.claim("engine", JsonObject(request + ("recencyDays" to JsonPrimitive(7))), "different filter") != null)
        assertEquals(4, ledger.observations().size)
    }

    @Test fun cancellingAConsumerDoesNotCancelTheAcquisitionOwner() = runBlocking {
        val ledger = ResearchAssignmentLedger<String>()
        val request = buildJsonObject { put("query", "solar storage") }
        val owner = requireNotNull(ledger.claim("engine", request, "storage"))
        val consumer = async { ledger.await("engine", request) }
        consumer.cancelAndJoin()
        ledger.finish(owner, ResearchAssignmentLedger.State.COMPLETE, 1, 1, "retained")
        assertEquals("retained", withTimeout(1_000) { ledger.await("engine", request) })
    }

    @Test fun cancelledOwnerSettlesWaitersWithoutReplayOrFabricatedEvidence() = runBlocking {
        val ledger = ResearchAssignmentLedger<String>()
        val request = buildJsonObject { put("query", "primary evidence") }
        val owner = requireNotNull(ledger.claim("engine", request, "primary"))
        ledger.finish(owner, ResearchAssignmentLedger.State.CANCELLED)
        assertNull(withTimeout(1_000) { ledger.await("engine", request) })
        assertNull(ledger.claim("engine", request, "retry"))
        assertEquals(ResearchAssignmentLedger.State.CANCELLED, ledger.observations().single().state)
    }

    @Test fun pageOwnershipIsAtomicAndFinishedAssignmentsCannotAcquireMoreWork() = runBlocking {
        val ledger = ResearchAssignmentLedger<String>()
        val owners = (0..1).map { requireNotNull(ledger.claim("engine", buildJsonObject { put("query", "topic$it") }, "topic$it")) }
        val acquired = coroutineScope { owners.map { owner -> async(Dispatchers.Default) { ledger.claimPage(owner, "https://example.org/evidence") } }.awaitAll() }
        assertEquals(1, acquired.count { it })
        ledger.finish(owners.first(), ResearchAssignmentLedger.State.UNAVAILABLE)
        assertFalse(ledger.claimPage(owners.first(), "https://example.org/other"))
        assertTrue(ledger.claimPage(owners.last(), "https://other.example/evidence"))
    }

    @Test fun capacityAndCompletedCountsAreBounded() {
        val ledger = ResearchAssignmentLedger<String>(capacity = 1)
        val owner = requireNotNull(ledger.claim("engine", buildJsonObject { put("query", "one") }, "a".repeat(500)))
        assertNull(ledger.claim("engine", buildJsonObject { put("query", "two") }, "two"))
        assertEquals(160, owner.label.length)
        ledger.finish(owner, ResearchAssignmentLedger.State.COMPLETE, sources = 2, pages = 9)
        assertEquals(2, ledger.observations().single().pages)
        ledger.finish(owner, ResearchAssignmentLedger.State.CANCELLED)
        assertEquals(ResearchAssignmentLedger.State.COMPLETE, ledger.observations().single().state)
    }
}
