package dev.chungjungsoo.gptmobile.data.benchmark

/** Requested modes cannot pool runs whose adapters configured different provider contracts. */
internal fun benchmarkStructuredFormatCohort(run: BenchmarkRun): String {
    val samples = run.samples + run.readiness?.probes.orEmpty().mapNotNull { it.sample }
    val contracts = samples.mapNotNull { sample ->
        val fields = sample.adapterRequestSettings
        val schema = fields["responseSchemaDigest"] ?: return@mapNotNull null
        listOf(schema, fields["responseSchemaContract"], fields["responseFormatMode"], fields["responseFormatDigest"] ?: "none").joinToString(":")
    }.distinct().sorted()
    return contracts.joinToString(",").ifEmpty { "unobserved" }
}
