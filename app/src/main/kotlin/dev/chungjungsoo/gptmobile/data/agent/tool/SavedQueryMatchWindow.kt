package dev.chungjungsoo.gptmobile.data.agent.tool

/** Scan every captured row for an exact count, retaining only the requested match window. */
internal object SavedQueryMatchWindow {
    data class Result(val total: Int, val indexes: IntArray)

    fun scan(rowCount: Int, offset: Int, limit: Int, countOnly: Boolean, matches: (Int) -> Boolean): Result {
        require(rowCount in 0..100_000 && offset >= 0 && limit in 1..100)
        val indexes = IntArray(if (countOnly) 0 else minOf(limit, rowCount))
        var total = 0
        var retained = 0
        for (index in 0 until rowCount) {
            if (!matches(index)) continue
            if (total >= offset && retained < indexes.size) indexes[retained++] = index
            total++
        }
        return Result(total, indexes.copyOf(retained))
    }
}
