package dev.chungjungsoo.gptmobile.data.openrouter

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.ResearchContentScope
import dev.chungjungsoo.gptmobile.data.research.ResearchQuestion
import dev.chungjungsoo.gptmobile.data.research.ReviewedResearchQuestion
import kotlinx.serialization.Serializable

internal data class BatchResearchPlan(
    val objective: String,
    val tasks: List<ResearchQuestion>,
    val format: String,
    val scope: ResearchContentScope,
    val profileUid: String,
    val level: Int,
    val seconds: Int,
    val sourceLimit: Int,
    val selection: MultiSearchResearchSelection? = null,
    val config: ChatMcpToolConfig? = null
) {
    fun prompts(): String {
        require(tasks.size in 1..12 && tasks.distinctBy { it.id }.size == tasks.size)
        require(level in 0..5 && sourceLimit > 0 && seconds > 0 && objective.isNotBlank() && profileUid.isNotBlank())
        require(selection == null || selection.scope == scope)
        val subject = objective.batchSingleLine().replace(" | ", " · ")
        return tasks.joinToString("\n") { task ->
            require(task.id.matches(Regex("[A-Za-z0-9_-]{1,48}")) && task.text.isNotBlank() && task.text.length <= 500)
            "[Research ${task.id}] ${task.text.batchSingleLine().replace(" | ", " · ")} | Objective: $subject | Deliverable: ${format.batchSingleLine()}"
        }.also { require(it.length <= BATCH_MODE_MAX_CHARS) }
    }

    fun saved() = SavedBatchResearch(
        objective, tasks.map { ReviewedResearchQuestion(it.id, it.text) }, format, scope, profileUid, level,
        seconds, sourceLimit, selection, config?.copy(github = null, githubDraftRepair = null, combined = null, reviewedResearchPlan = null)
    )
}

// Inside the account's encrypted draft only. A snapshot never grants network or tool access.
@Serializable
internal data class SavedBatchResearch(
    val objective: String,
    val tasks: List<ReviewedResearchQuestion>,
    val format: String,
    val scope: ResearchContentScope,
    val profileUid: String,
    val level: Int,
    val seconds: Int,
    val sourceLimit: Int,
    val selection: MultiSearchResearchSelection?,
    val config: ChatMcpToolConfig?
) {
    fun restore() = BatchResearchPlan(
        objective, tasks.map { ResearchQuestion(it.id, it.text) }, format, scope, profileUid, level, seconds, sourceLimit, selection, config
    )
}

internal data class BatchResearchLimits(val queries: Int, val pages: Int, val workers: Int)

internal fun batchResearchLimits(level: Int): BatchResearchLimits = when (IntelligenceEffort.entries[level]) {
    IntelligenceEffort.INSTANT -> BatchResearchLimits(2, 5, 2)
    IntelligenceEffort.FAST -> BatchResearchLimits(4, 10, 3)
    IntelligenceEffort.MEDIUM, IntelligenceEffort.BALANCED -> BatchResearchLimits(8, 20, 4)
    IntelligenceEffort.DEEP -> BatchResearchLimits(15, 40, 6)
    IntelligenceEffort.PRO -> BatchResearchLimits(30, 75, 8)
    IntelligenceEffort.ULTRA -> BatchResearchLimits(50, 150, 12)
}

internal fun batchResearchLimits(level: Int, plan: BatchResearchPlan?): BatchResearchLimits {
    val caps = batchResearchLimits(level)
    val policy = plan?.selection?.intelligence
    return caps.copy(
        pages = minOf(caps.pages, policy?.pageAttemptLimit ?: caps.pages),
        workers = minOf(caps.workers, policy?.acquisitionWorkers ?: caps.workers)
    )
}

private val whitespace = Regex("""[\p{Z}\s\u0085]+""")
internal fun String.batchSingleLine(): String = replace(whitespace, " ").trim()
internal fun String.clipBatchText(length: Int): String = take(length.coerceAtLeast(0)).trimEnd { it.isHighSurrogate() }

internal enum class BatchRead { WEB, PAPERS, LINKS }

private val transform = Regex("""(?i)^(?:please\s+)?(?:translate|rewrite|rephrase|proofread|format|convert|transcribe|classify|extract|draft|write|edit|paraphrase)\b""")
private val noSearch = Regex("""(?i)\b(?:offline|no (?:web|search|internet)|(?:do not|don't|never|without)\s+(?:use (?:the )?)?(?:look up|search|browse|web|internet|crawl)|use only (?:this|these|the (?:provided|supplied)))\b""")
private val academic = Regex("""(?i)\b(?:academic papers?|peer[- ]reviewed|research papers?|scholarly|journal articles?|clinical studies|pubmed|arxiv)\b""")
private val current = Regex("""(?i)\b(?:latest|current(?:ly)?|today['’]?s?|yesterday|this (?:week|year|month)|real[- ]time|breaking news|up[- ]to[- ]date|recent (?:news|updates|releases))\b""")
private val search = Regex("""(?i)^(?:please\s+)?(?:search (?:for |the web|online)|web search|look up|research |fact[- ]check |find (?:sources|information|news|online|articles|reviews|websites|studies)|browse |crawl |verify online|compare (?:current |latest )?prices)""")
internal val batchLinks = Regex("""https://[^\s<>"\u2028]+""", RegexOption.IGNORE_CASE)

internal fun batchReadIntent(row: String): BatchRead? {
    val prompt = row.batchSingleLine()
    if (" | Sources: [" in prompt || prompt.isEmpty() || noSearch.containsMatchIn(prompt) || transform.containsMatchIn(prompt)) return null
    if (batchLinks.containsMatchIn(prompt)) return BatchRead.LINKS
    if (prompt.startsWith("Summarize ", true) || prompt.startsWith("Summarise ", true)) return null
    if (academic.containsMatchIn(prompt)) return BatchRead.PAPERS
    if (search.containsMatchIn(prompt) || current.containsMatchIn(prompt)) return BatchRead.WEB
    return null
}

private val sensitive = Regex(
    """(?i)(?:[\w.+-]+@[\w.-]+\.[a-z]{2,}|\b(?:bearer|password|passwd|api[-_ ]?key|authorization|secret|token|private key|social security|credit card|confidential)\b|(?:sk-|ghp_|github_pat_)[\w-]{8,}|\b\d[\d ().+-]{8,}\d\b|[A-Za-z0-9_=-]{36,})"""
)

internal fun safeBatchQuery(text: String): String? {
    if (text.length > 4096 || sensitive.containsMatchIn(text) || noSearch.containsMatchIn(text)) return null
    val publicTerms = batchLinks.replace(text, " ").batchSingleLine()
    return publicTerms.clipBatchText(240).takeIf { it.isNotBlank() }
}
