package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkMetricResult
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkRun
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkScoreRow
import dev.chungjungsoo.gptmobile.data.benchmark.DynamicScoreEngine
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkMetricResults

/** ViewModel-owned, bounded by run count, and invalidated by the immutable source value. */
internal class BenchmarkPresentationCache(private val capacity: Int = 128) {
    private data class Entry(val run: BenchmarkRun, val score: BenchmarkScoreRow?, val metrics: List<BenchmarkMetricResult>)
    private val entries = linkedMapOf<String, Entry>()
    internal var computations: Long = 0
        private set
    internal val retainedRuns: Int get() = entries.size

    init {
        require(capacity > 0)
    }

    private fun entry(run: BenchmarkRun): Entry {
        val cached = entries.remove(run.id)
        if (cached != null && (cached.run === run || cached.run.copy(bookkeeping = run.bookkeeping) == run)) {
            entries[run.id] = cached.copy(run = run)
            return cached
        }
        computations++
        val next = Entry(run, DynamicScoreEngine.snapshot(listOf(run), 0, run.startedAt).rows.singleOrNull(), benchmarkMetricResults(listOf(run)))
        entries[run.id] = next
        while (entries.size > capacity) entries.remove(entries.keys.first())
        return next
    }

    fun score(run: BenchmarkRun): BenchmarkScoreRow? = entry(run).score
    fun metrics(run: BenchmarkRun): List<BenchmarkMetricResult> = entry(run).metrics
}
