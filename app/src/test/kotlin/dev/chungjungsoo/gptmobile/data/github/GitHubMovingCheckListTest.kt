package dev.chungjungsoo.gptmobile.data.github

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubMovingCheckListTest {
    /** The list as GitHub keeps it: newest first, with at most [limit] rows. */
    private class Checks(start: Int, private val limit: Int = Int.MAX_VALUE) {
        private var next = 1L
        val rows = ArrayDeque<Long>()

        init {
            repeat(start) { arrive() }
        }

        fun arrive() {
            rows.addFirst(next++)
            if (rows.size > limit) rows.removeLast()
        }

        fun page(number: Int, size: Int): GitHubMovingCheckList.Page {
            val from = (number - 1) * size
            return GitHubMovingCheckList.Page(rows.drop(from).take(size), rows.size, from + size >= rows.size)
        }
    }

    private fun read(checks: Checks, size: Int, between: (Int) -> Unit): List<GitHubMovingCheckList.Page> {
        val pages = mutableListOf<GitHubMovingCheckList.Page>()
        do {
            pages += checks.page(pages.size + 1, size)
            between(pages.size)
        } while (!pages.last().last && pages.size < 200)
        return pages
    }

    /** The recorded status: 999 checks, one arrived between page three and four, and two left at the end. */
    @Test fun oneNewCheckNoLongerStopsAListOfNineHundredNinetyNine() {
        val checks = Checks(999)
        val pages = read(checks, 100) { done ->
            if (done == 3) {
                checks.arrive()
                checks.rows.removeLast()
                checks.rows.removeLast()
            }
        }
        assertEquals(listOf(999, 999, 999, 998), pages.take(4).map { it.total })
        assertTrue(GitHubMovingCheckList.inspect(pages.take(4)).continuous)
        assertFalse(GitHubMovingCheckList.inspect(pages.take(4)).settled)
        val reading = GitHubMovingCheckList.inspect(pages)
        assertTrue(reading.settled)
        assertEquals(1, reading.arrived)
        assertEquals(997, pages.flatMap { it.ids }.toSet().size)
    }

    @Test fun anUnchangedListIsSettledWithoutArrivals() {
        val pages = read(Checks(250), 100) {}
        assertEquals(GitHubMovingCheckList.Reading(continuous = true, settled = true, arrived = 0), GitHubMovingCheckList.inspect(pages))
    }

    /** Whatever happens to the list, a connected reading has never skipped a check that was there all the time. */
    @Test fun aConnectedReadingNeverHidesASkippedCheck() {
        var connected = 0
        var refused = 0
        repeat(4_000) { seed ->
            val random = Random(seed)
            val size = random.nextInt(1, 6)
            val checks = Checks(random.nextInt(1, 60), if (random.nextBoolean()) random.nextInt(20, 60) else Int.MAX_VALUE)
            val before = checks.rows.toSet()
            val removes = random.nextInt(3) == 0
            val pages = read(checks, size) {
                repeat(random.nextInt(0, 3)) { checks.arrive() }
                if (removes && checks.rows.size > 1 && random.nextInt(3) == 0) checks.rows.removeAt(random.nextInt(checks.rows.size))
            }
            val reading = GitHubMovingCheckList.inspect(pages)
            if (!reading.continuous) {
                refused++
                return@repeat
            }
            connected++
            val seen = pages.flatMap { it.ids }.toSet()
            val last = pages.last().ids.lastOrNull() ?: Long.MAX_VALUE
            val skipped = checks.rows.filter { it in before && it >= last && it !in seen }
            assertTrue("Seed $seed skipped $skipped", skipped.isEmpty())
            if (reading.settled) assertTrue("Seed $seed", checks.rows.filter { it in before }.all { it in seen })
        }
        assertTrue("Only $connected readings were connected", connected > 1_500)
        assertTrue("Removals must be able to break a reading", refused > 100)
    }

    @Test fun gapsAndForeignOrdersAreRefused() {
        fun page(ids: List<Long>, total: Int, last: Boolean = false) = GitHubMovingCheckList.Page(ids, total, last)
        val first = page(listOf(9, 8, 7), 9)
        // Two checks disappeared and no row repeats. Checks may lie between the pages.
        assertFalse(GitHubMovingCheckList.inspect(listOf(first, page(listOf(4, 3, 2), 7))).continuous)
        // A new check without a repeated row does not fit the order of the list.
        assertFalse(GitHubMovingCheckList.inspect(listOf(first, page(listOf(6, 5, 4), 10))).continuous)
        // The repeated row must be the last one of the page before and the first one of this page.
        assertFalse(GitHubMovingCheckList.inspect(listOf(first, page(listOf(8, 6, 5), 10))).continuous)
        assertFalse(GitHubMovingCheckList.inspect(listOf(first, page(listOf(6, 7, 5), 10))).continuous)
        assertFalse(GitHubMovingCheckList.inspect(listOf(page(listOf(7, 8, 9), 9), page(listOf(6, 5, 4), 9))).continuous)
        assertFalse(GitHubMovingCheckList.inspect(listOf(page(listOf(9, 8), 9), page(listOf(7, 6, 5), 9))).continuous)
        assertFalse(GitHubMovingCheckList.inspect(listOf(first, null)).continuous)
        assertFalse(GitHubMovingCheckList.inspect(emptyList()).continuous)
        // The end must match the number that GitHub reports.
        assertFalse(GitHubMovingCheckList.inspect(listOf(first, page(listOf(6, 5), 9, last = true))).settled)
        assertTrue(GitHubMovingCheckList.inspect(listOf(first, page(listOf(6, 5), 5, last = true))).let { !it.continuous })
        assertTrue(GitHubMovingCheckList.inspect(listOf(first, page(listOf(7, 6, 5), 10), page(listOf(4, 3, 2), 10), page(listOf(1), 10, last = true))).settled)
    }
}
