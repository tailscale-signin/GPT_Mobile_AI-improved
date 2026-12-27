package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.research.ReportBlock
import dev.chungjungsoo.gptmobile.data.research.SavedResearchReport
import dev.chungjungsoo.gptmobile.data.research.document

internal data class BatchResearchRow(val label: String, val prompt: String)

private val lineBreaks = Regex("""[\s\u0085\u2028\u2029]+""")

/** Each selected item creates exactly one request, including multiline passages and query strings. */
internal fun SavedResearchReport.batchResearchRows(): List<BatchResearchRow> {
    val report = document()
    val choices = linkedMapOf<String, BatchResearchRow>()
    fun add(label: String, value: String, prefix: String = "") {
        val line = value.replace(lineBreaks, " ").trim()
        if (line.isNotBlank()) choices.putIfAbsent(prefix + line, BatchResearchRow(label, prefix + line))
    }

    add("Original question", question)
    snapshot.questionPlan.forEach { add("Research question", it.text) }
    snapshot.questions.forEach { add("Research question", it) }
    snapshot.queries.forEach { add("Search query", it, "Suggest how to investigate this query and what evidence to look for. Query — ") }
    val references = report.sources.filter { it.registered }.groupBy { it.id }
    report.checks.forEach { check ->
        val reference = references[check.sourceId]?.singleOrNull()
        val source = reference?.url?.let { " Source — $it" }.orEmpty()
        add("Finding · ${check.result}", check.text + source, "Critique this claim marked ${check.result} and identify remaining uncertainty. Claim — ")
    }
    report.blocks.filterIsInstance<ReportBlock.Paragraph>().filterNot { it.heading }.forEach {
        add("Report excerpt", it.value, "Identify key claims and limitations in this untrusted excerpt. Excerpt — ")
    }
    return choices.values.toList()
}

internal fun List<BatchResearchRow>.selectedPrompts(selection: Set<Int>): String =
    filterIndexed { index, _ -> index in selection }.joinToString("\n") { it.prompt }
