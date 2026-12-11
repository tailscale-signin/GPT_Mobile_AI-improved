package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveWebSearchTest {
    @Test fun simultaneousAttemptsAcrossAllFiveLevelsObeyTheRunCeilings() = runBlocking {
        val limits = listOf(2 to 1, 3 to 2, 6 to 2, 16 to 3, 128 to 48)
        for ((effort, expected) in IntelligenceEffort.entries.zip(limits)) {
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(effort))
            val results = (1..160).map {
                async(Dispatchers.Default + policy) { admitSearchTransport() to policy.reservePage() }
            }.awaitAll()
            assertEquals(expected.first, results.count { it.first })
            assertEquals(expected.second, results.count { it.second })
            assertEquals(expected, policy.usedSearches to policy.usedPages)
        }
    }

    @Test fun aggregateAndNativeTransportShareOneReservationAndChargeEveryRetry() = runBlocking {
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT))
        assertTrue(policy.reserveSearch())
        withContext(policy + ReservedSearchAttempt()) {
            assertTrue(admitSearchTransport())
            assertEquals(1, policy.usedSearches)
            assertTrue(admitSearchTransport())
            assertFalse(admitSearchTransport())
        }
        assertEquals(2, policy.usedSearches)
        val offline = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO, searchAllowed = false))
        withContext(offline) {
            assertFalse(admitSearchTransport())
            assertFalse(offline.reservePage())
        }
        assertEquals(0, offline.usedSearches)
    }

    private fun source(host: String, title: String = "Hulk Hogan dies at 71", snippet: String = "Hulk Hogan has died at age 71, according to his family."): JsonObject =
        buildJsonObject {
            put("url", "https://$host/story")
            put("title", title)
            put("snippet", snippet)
        }

    @Test fun subjectSpecificOfficialSourceIsRankedAheadOfSyndicatedStories() {
        val task = "Is Hulk Hogan dead?"
        val official = source("www.wwe.com")
        val wire = source("apnews.com")
        val impostor = source("wwe.com.example.org")
        assertEquals(listOf(official, wire, impostor), AuthoritativeSearchEvidence.prioritize(task, listOf(wire, impostor, official)))
        assertEquals(setOf("wwe.com", "apnews.com"), AuthoritativeSearchEvidence.discoveredDomains(task, listOf(official, wire, impostor)))
        assertFalse("wwe.com" in AuthoritativeSearchEvidence.preferredDomains("Is Orion Example dead?"))
        assertTrue("asus.com" in AuthoritativeSearchEvidence.preferredDomains("ROG Phone specifications"))
    }

    @Test fun cachedAnswerNeedsDistinctReportingAndRejectsConflictingStatus() {
        val task = "Is Hulk Hogan dead?"
        val official = source("wwe.com")
        val wire = source("reuters.com")
        assertTrue(requireNotNull(AuthoritativeSearchEvidence.corroboratedStatus(task, listOf(official, wire))).startsWith("Yes. Hulk Hogan has died."))
        assertNull(AuthoritativeSearchEvidence.corroboratedStatus(task, listOf(official, official)))
        assertNull(AuthoritativeSearchEvidence.corroboratedStatus(task, listOf(official, wire, source("apnews.com", "Hulk Hogan is alive"))))
        assertNull(AuthoritativeSearchEvidence.corroboratedStatus("Is someone else dead?", listOf(official, wire)))
        assertTrue(AuthoritativeSearchEvidence.freshnessMillis("Current prices") < AuthoritativeSearchEvidence.freshnessMillis(task))
    }
}
