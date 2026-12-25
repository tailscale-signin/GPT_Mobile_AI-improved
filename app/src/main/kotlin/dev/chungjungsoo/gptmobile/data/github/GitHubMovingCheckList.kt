package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * The checks of a commit that is still being used. GitHub lists them newest first and puts every new one on top,
 * so each later page moves down while the list is read. Reading it again from the start moves it again.
 *
 * A page that begins with the last rows of the page before it proves that nothing between the two was skipped. The
 * same holds when the total stayed the same and no row repeats: rows leave the list only at its end, or one leaves
 * where another one arrives. When the total shrank and no row repeats, a gap is possible and nothing is proven.
 */
internal object GitHubMovingCheckList {
    /** The rows of one page in the order that GitHub sent them. */
    data class Page(val ids: List<Long>, val total: Int, val last: Boolean)

    data class Reading(
        /** Every page follows the page before it without a gap. The next page can be read. */
        val continuous: Boolean,
        /** The whole list was read without a gap. Checks that started meanwhile are known by number only. */
        val settled: Boolean,
        /** Checks that arrived on top while the list was read. */
        val arrived: Int
    )

    private val broken = Reading(continuous = false, settled = false, arrived = 0)

    fun page(checkDetails: JsonObject?, hasMore: Boolean): Page? {
        val rows = checkDetails?.get("check_runs") as? JsonArray ?: return null
        val total = (checkDetails["total_count"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it >= 0 } ?: return null
        val ids = rows.map { row -> ((row as? JsonObject)?.get("id") as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 } ?: return null }
        return Page(ids, total, !hasMore)
    }

    /** [pages] start with the first page of the list and have no missing number between them. */
    fun inspect(pages: List<Page?>): Reading {
        val read = pages.map { it ?: return broken }
        val first = read.firstOrNull() ?: return broken
        if (first.ids.isEmpty()) return broken
        if (read.dropLast(1).any { it.last || it.ids.size != first.ids.size } || read.last().ids.size > first.ids.size) return broken
        // Any other order would make a repeated row meaningless.
        if (read.any { page -> page.ids.zipWithNext().any { (newer, older) -> newer <= older } }) return broken
        var arrived = 0
        for ((before, after) in read.zipWithNext()) {
            val known = before.ids.toHashSet()
            val repeated = after.ids.count { it in known }
            if (after.ids.take(repeated) != before.ids.takeLast(repeated)) return broken
            // A page without any new row can also be the same page sent twice.
            if (repeated > 0 && repeated == after.ids.size) return broken
            if (repeated == 0 && (after.total != before.total || after.ids.isEmpty() || after.ids.first() >= before.ids.last())) return broken
            arrived += repeated
        }
        val end = read.last()
        val positions = (read.size - 1L) * first.ids.size + end.ids.size
        return Reading(continuous = true, settled = end.last && positions == end.total.toLong(), arrived = arrived)
    }
}
