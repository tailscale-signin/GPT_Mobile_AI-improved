package dev.chungjungsoo.gptmobile.data.retrieval

import dev.chungjungsoo.gptmobile.data.model.RetrievalIntelligenceSettings
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RetrievalPageAdmissionTest {
    @Test fun directAcquisitionSharesTheTurnLedgerAndReportsItsOwnReservations() = runBlocking {
        val shared = RetrievalBudget(pageLimit = 3)
        fun runtime() = RetrievalRuntime(RetrievalIntelligenceSettings(), RetrievalLimits(1, 10, 8, 1, 2), { true }, { _, _, _ -> null }, budget = shared)
        val crawler = runtime()
        val reader = runtime()
        val direct = withContext(crawler.pageAdmission()) { (0 until 10).map { async { RetrievalPageAdmission.reserve() } }.awaitAll() }
        assertEquals(3, direct.count { it })
        assertEquals(3, shared.snapshot().pagesReserved)
        assertEquals(JsonPrimitive(3), crawler.receipt("COMPLETE")["acquiredPages"])
        assertEquals(JsonPrimitive("RESERVED_ATTEMPTS"), crawler.receipt("COMPLETE")["pageCountBasis"])
        withContext(reader.pageAdmission()) { assertFalse(RetrievalPageAdmission.reserve()) }
        assertEquals(JsonPrimitive(0), reader.receipt("COMPLETE")["acquiredPages"])
        assertTrue(RetrievalPageAdmission.reserve())
    }
}
