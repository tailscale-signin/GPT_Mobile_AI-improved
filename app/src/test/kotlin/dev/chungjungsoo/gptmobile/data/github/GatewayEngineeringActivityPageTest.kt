package dev.chungjungsoo.gptmobile.data.github

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayEngineeringActivityPageTest {
    private fun update(revision: Int) = GatewayEngineeringUpdate(revision, "READ", "Retained observation $revision", revision.toDouble())

    @Test fun extraRowEstablishesOlderDataWithoutLosingTheBoundaryRow() {
        val page = GatewayEngineeringActivityPage.fromDescending("original", null, (500 downTo 300).map(::update))
        assertEquals((301..500).toList(), page.updates.map { it.revision })
        assertEquals(301, page.nextBeforeRevision)
        assertTrue(page.hasMore)
        val older = GatewayEngineeringActivityPage.fromDescending("original", page.nextBeforeRevision, (300 downTo 100).map(::update))
        assertEquals((101..300).toList(), older.updates.map { it.revision })
        assertTrue(older.updates.none { old -> page.updates.any { it.revision == old.revision } })
    }

    @Test fun exactWindowAndEmptyHistoryDoNotInventContinuation() {
        val full = GatewayEngineeringActivityPage.fromDescending("saved", null, (199 downTo 0).map(::update))
        assertEquals(200, full.updates.size)
        assertFalse(full.hasMore)
        assertNull(full.nextBeforeRevision)
        val empty = GatewayEngineeringActivityPage.fromDescending("saved", 0, emptyList())
        assertTrue(empty.updates.isEmpty())
        assertFalse(empty.hasMore)
        assertNull(empty.nextBeforeRevision)
    }

    @Test fun invalidOrderingDuplicateRowsAndWrongCursorAreRejected() {
        assertTrue(runCatching { GatewayEngineeringActivityPage.fromDescending("saved", null, listOf(update(4), update(5))) }.isFailure)
        assertTrue(runCatching { GatewayEngineeringActivityPage.fromDescending("saved", null, listOf(update(4), update(4))) }.isFailure)
        assertTrue(runCatching { GatewayEngineeringActivityPage.fromDescending("saved", 4, listOf(update(4))) }.isFailure)
        assertTrue(runCatching { GatewayEngineeringActivityPage.fromDescending("saved", null, (202 downTo 0).map(::update)) }.isFailure)
    }
}
