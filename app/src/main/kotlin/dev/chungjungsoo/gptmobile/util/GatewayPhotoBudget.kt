package dev.chungjungsoo.gptmobile.util

/** Reserve every attachment a share, then redistribute the smaller photos’ unused space. */
internal object GatewayPhotoBudget {
    const val MAX_BYTES = 8 * 1024 * 1024

    fun shares(sizes: List<Long>): IntArray {
        require(sizes.size in 1..10)
        val budgets = IntArray(sizes.size)
        var remaining = MAX_BYTES
        val sorted = sizes.indices.sortedBy { sizes[it].takeIf { size -> size > 0 } ?: Long.MAX_VALUE }
        for ((rank, index) in sorted.withIndex()) {
            val share = remaining / (sizes.size - rank)
            val claimed = sizes[index].takeIf { it in 1L..share.toLong() }?.toInt() ?: share
            budgets[index] = claimed
            remaining -= claimed
        }
        return budgets
    }
}
