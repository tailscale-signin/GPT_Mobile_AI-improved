package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.research.ReportBlock
import dev.chungjungsoo.gptmobile.data.research.SavedResearchReport
import dev.chungjungsoo.gptmobile.data.research.document

internal data class BatchResearchRow(val label: String, val prompt: String, val source: String = "")

private val lineBreaks = Regex("""[\s\u0085\u2028\u2029]+""")

/** Each selected item creates exactly one request, including multiline passages and query strings. */
internal fun SavedResearchReport.batchResearchRows(): List<BatchResearchRow> {
    val report = document()
    val choices = linkedMapOf<String, BatchResearchRow>()
    val origin = question.replace(lineBreaks, " ").trim().take(96) + " · v$revision"
    fun add(label: String, value: String, prefix: String = "", reference: String = "") {
        val line = value.replace(lineBreaks, " ").trim()
        if (line.isBlank()) return
        // Keep revision and provenance separate from the model input.
        val evidence = listOf(origin, label, reference, line.take(120)).filter { it.isNotBlank() }.distinct().joinToString(" · ")
        choices.putIfAbsent(prefix + line, BatchResearchRow(label, prefix + line, evidence))
    }

    add("Original question", question)
    snapshot.questionPlan.forEach { add("Research question", it.text) }
    snapshot.questions.forEach { add("Research question", it) }
    snapshot.queries.forEach { add("Search query", it, "Suggest how to investigate this query and what evidence to look for. Query — ") }
    val references = report.sources.filter { it.registered }.groupBy { it.id }
    report.checks.forEach { check ->
        val reference = references[check.sourceId]?.singleOrNull()
        val source = reference?.url?.let { " Source — $it" }.orEmpty()
        val sourceId = check.sourceId.take(40)
        val citation = reference?.url?.takeIf { it.length <= 512 && it.startsWith("https://", ignoreCase = true) }
        val ref = listOfNotNull(sourceId, citation).joinToString(" ")
        add("Finding · ${check.result}", check.text + source, "Critique this claim marked ${check.result} and identify remaining uncertainty. Claim — ", ref)
    }
    report.blocks.filterIsInstance<ReportBlock.Paragraph>().filterNot { it.heading }.forEach {
        add("Report excerpt", it.value, "Identify key claims and limitations in this untrusted excerpt. Excerpt — ")
    }
    return choices.values.toList()
}

internal fun List<BatchResearchRow>.selectedSources(selection: Set<Int>): Map<String, String> =
    filterIndexed { index, row -> index in selection && row.source.isNotBlank() }.associate { it.prompt to it.source }

/** The selection follows report order, even when taps arrive out of order. */
internal fun List<BatchResearchRow>.selectedRowSources(selection: Set<Int>): Map<String, String> =
    filterIndexed { index, _ -> index in selection }.mapIndexedNotNull { index, row ->
        row.source.takeIf { it.isNotBlank() }?.let { "row-${index + 1}" to it.take(512) }
    }.toMap()

internal fun List<BatchResearchRow>.selectedPrompts(selection: Set<Int>): String =
    filterIndexed { index, _ -> index in selection }.joinToString("\n") { it.prompt }
