package dev.chungjungsoo.gptmobile.data.research.delivery

import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import dev.chungjungsoo.gptmobile.data.model.AnswerDatasetProjection
import dev.chungjungsoo.gptmobile.data.model.NumericalClaimCheck
import dev.chungjungsoo.gptmobile.data.model.ResearchReportDetail
import dev.chungjungsoo.gptmobile.data.research.ResearchClaim
import dev.chungjungsoo.gptmobile.data.research.ResearchSource
import dev.chungjungsoo.gptmobile.data.research.ResearchSubject
import dev.chungjungsoo.gptmobile.data.research.assessResearchCoverage
import dev.chungjungsoo.gptmobile.data.research.researchClaimMatchesCapture
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Deterministic delivery checks. This is not an entailment model or scientific truth score. */
internal object ResearchDeliveryValidator {
    data class Result(
        val issues: List<String>,
        val citedIds: Set<String>,
        val blocks: List<ResearchReportBlock> = emptyList(),
        val repairHints: List<String> = emptyList(),
        val semanticCoverageVerified: Boolean = false,
        val coveredClaimCount: Int = 0,
        val eligibleClaimCount: Int = 0
    ) {
        val accepted: Boolean get() = issues.isEmpty()
    }
    private val citations = Regex("\\[(S[0-9a-f]+)\\]")
    private val numbers = Regex("(?<![\\p{L}\\p{N}])[-+]?\\d+(?:[.,]\\d+)*(?:%)?")
    private val decimal = Regex("""[-+]?(?:\d{1,3}(?:,\d{3})++|\d+)(?:\.\d+)?%?""")

    /** Compare exact decimal values without equating signs, percentages or ambiguous punctuation. */
    private fun measurementKey(token: String): String {
        if (!decimal.matches(token)) return token
        val value = token.removeSuffix("%").replace(",", "")
        val normalized = if ('.' in value) value.trimEnd('0').removeSuffix(".") else value
        return if (token.endsWith('%')) "$normalized%" else normalized
    }

    private val heading = Regex("^ {0,3}#{1,6}\\s+")
    private val scientificLanguage = Regex("(?i)trial|participants|patients|randomi[sz]|significant|associated|improv|reduc|increase|efficacy|adverse|observed|researchers|study|studies")
    private val headingFinding = Regex("(?i)enrolled|significant|associated|improved|improves|reduced|reduces|increased|increases|observed|reported|effective|caused|cured")
    private val claimWords = Regex("[\\p{L}\\p{N}]{4,}")
    private val claimStopWords = setOf("about", "after", "against", "among", "also", "been", "before", "being", "between", "both", "could", "does", "each", "from", "have", "into", "more", "most", "other", "over", "same", "some", "such", "than", "that", "their", "them", "then", "there", "these", "they", "this", "those", "through", "under", "using", "very", "were", "what", "when", "where", "which", "while", "with", "within", "without")

    private val factual = Regex("""(?iu)\b(?:costs?|priced?|supports?|requires?|available in|released|compatible|measured|enables?|lasts?|provides?|cuesta|admite|requiere|custa|suporta|requer|coûte|nécessite)\b""")
    private val direction = Regex("""(?iu)\b(?:no|not|never|without|cannot|unable|unsupported|incompatible|unavailable|não|nao|nunca|sem|sin|ne|pas|aucun)\b|n['’]t\b""")
    private val increase = Regex("""(?iu)\b(?:increas\w*|rose|higher|gained|raised|more|aument\w*|maior)\b""")
    private val decrease = Regex("""(?iu)\b(?:decreas\w*|reduc\w*|fell|lower|lost|less|dimin\w*|menor)\b""")
    private val relation = Regex("""(?iu)\b(?:support\w*|unsupported|compatible|incompatible|available|unavailable|requires?|improv\w*|caus\w*|effective|associated|permit\w*)\b""")
    private val sentenceBreak = Regex("""(?<=[.!?;])\s+|\n+""")
    private val link = Regex("""https?://[^\s)<>]+""")
    private val whitespace = Regex("""\s+""")
    private val contentWord = Regex("""[\p{L}\p{N}]+""")
    private fun normalizedSentence(value: String): String =
        value.replace(link, "").replace(citations, "").replace("()", "").trim().trimEnd('.', '!', '?').replace(whitespace, " ").lowercase(java.util.Locale.ROOT)

    private fun terms(value: String) = claimWords.findAll(value.lowercase(java.util.Locale.ROOT)).map { it.value }
        .filterNot(claimStopWords::contains).toSet()

    /** Veto high-overlap inversions only. An absence of lexical contradictions is not proof. */
    private fun reversed(expected: String, actual: String): Boolean {
        if (expected == actual) return false
        val samePredicate = relation.containsMatchIn(expected) && relation.containsMatchIn(actual)
        val opposed = increase.containsMatchIn(expected) &&
            decrease.containsMatchIn(actual) ||
            decrease.containsMatchIn(expected) &&
            increase.containsMatchIn(actual)
        val normalized = { text: String ->
            contentWord.findAll(text).map { it.value }.filterNot {
                it in claimStopWords ||
                    direction.matches(it) ||
                    increase.matches(it) ||
                    decrease.matches(it) ||
                    relation.matches(it) ||
                    it in setOf("a", "an", "the", "is", "are", "was", "be", "did", "do", "has", "had", "it")
            }.toSet()
        }
        if (!opposed && direction.containsMatchIn(expected) == direction.containsMatchIn(actual)) return false
        val keys = normalized(expected)
        if (keys.isEmpty() || !normalized(actual).containsAll(keys)) return false
        return opposed || samePredicate || keys.size >= 2
    }

    /** Numeric checks still see the actual measurements and labels. Only validated wire metadata is excluded. */
    private fun measurementText(paragraph: String): String {
        var through = 0
        val body = StringBuilder()
        AnswerDatasetProjection.scan(paragraph, includeJson = true) { _, _, first, end ->
            if (end - first !in 2..32768) return@scan
            val payload = paragraph.substring(first, end)
            if (AnswerDataset.parse(payload) == null) return@scan
            val fields = Json.parseToJsonElement(payload) as? JsonObject ?: return@scan
            body.append(paragraph, through, first).append(JsonObject(fields - "version" - "rowSources"))
            through = end
        }
        return if (through == 0) paragraph else body.append(paragraph, through, paragraph.length).toString()
    }

    private val recordIdentifiers = Regex("""(?i)\b(?:PMID\s*:?\s*\d{1,12}|PMC\d{1,12}|NCT\d{8})\b""")
    private val calendarDate = Regex("""\b(?:19|20)\d\d-(?:0[1-9]|1[0-2])-(?:0[1-9]|[12]\d|3[01])\b""")
    private val sourceCount = Regex("""(?i)\b(\d+)\s+(?:readable\s+|distinct\s+|saved\s+)?(?:sources?|papers?|articles?)\b""")

    /** Only an actual count of this packet's sources is bookkeeping. Trial sizes remain measurements. */
    internal fun measurementProse(value: String, packet: ResearchDeliveryPacket): String {
        val withoutDates = calendarDate.replace(value) {
            if (runCatching { java.time.LocalDate.parse(it.value) }.isSuccess) "" else it.value
        }
        return sourceCount.replace(recordIdentifiers.replace(withoutDates, "")) {
            if (it.groupValues[1].toIntOrNull() == packet.studies.size) "sources" else it.value
        }
    }

    fun validate(text: String, packet: ResearchDeliveryPacket): Result = inspect(text, packet, sectionOnly = false)

    /** Local replacement eligibility never grants acceptance of the full report. */
    fun sectionIssues(text: String, packet: ResearchDeliveryPacket): List<String> = inspect(text, packet, sectionOnly = true).issues

    private fun inspect(text: String, packet: ResearchDeliveryPacket, sectionOnly: Boolean): Result {
        val issues = mutableListOf<String>()
        val repairHints = mutableListOf<String>()
        val mismatch = ResearchReportReferences.mismatchedLabels(text, packet)
        if (mismatch.isNotEmpty()) {
            issues += "CITATION_TARGET_MISMATCH"
            repairHints += "Correct each citation label to match its registered URL: ${mismatch.take(8).joinToString()}."
        }
        val allIds = ResearchReportReferences.cited(text, packet)
        val body = ResearchReportReferences.body(text, packet)
        val navigation = (packet.sections + listOf("References", "Findings", "Summary", "Limitations", "Methods", "Results", "Introduction", "Background", "Conclusion", "Source links")).map { it.lowercase(java.util.Locale.ROOT) }.toSet()
        val paragraphs = body.split(Regex("\n\\s*\n")).flatMap { rawParagraph ->
            val lines = rawParagraph.lines()
            val prose = lines.filterNot(heading::containsMatchIn).joinToString("\n")
            val findings = lines.filter(heading::containsMatchIn).map { it.replaceFirst(heading, "") }.filter { title ->
                val label = title.replace(citations, "").replace(Regex("^\\d+(?:\\.\\d+)*[.)]?\\s+"), "").trim().lowercase(java.util.Locale.ROOT)
                label !in navigation &&
                    (
                        headingFinding.containsMatchIn(title) ||
                            numbers.containsMatchIn(title) &&
                            (scientificLanguage.containsMatchIn(title) || ResearchReportReferences.cited(title, packet).isNotEmpty())
                        )
            }
            listOf(prose) + findings
        }.filter(String::isNotBlank)
        val ids = paragraphs.flatMapTo(linkedSetOf()) { ResearchReportReferences.cited(it, packet) }
        val known = (packet.studies + packet.unread).associateBy { it.id }
        if (text.isBlank()) issues += "EMPTY_REPORT"
        val unknown = allIds.filterNot(known::containsKey)
        if (unknown.isNotEmpty()) {
            issues += "UNKNOWN_CITATION"
            fun labels(ids: List<String>) = ids.take(12).joinToString(" ") { "[${it.take(64)}]" }.ifEmpty { "none" }
            repairHints += "Unregistered citations ${labels(unknown)}. Use a readable ID only when its passage supports the finding, or remove the unsupported finding. " +
                "Readable IDs include ${labels(packet.studies.map { it.id })}. Unread leads include ${labels(packet.unread.map { it.id })} and must be described as unread."
        }
        NumericalClaimCheck.failure(body)?.let { issues += it }
        if (!packet.snapshot.complete && !Regex("(?i)partial|incomplete|coverage.*limited|limited.*coverage").containsMatchIn(text.take(1200))) issues += "PARTIAL_COVERAGE_NOT_DISCLOSED"
        if (!ResearchReportReviewStatus.hasDisclosure(text)) issues += "REVIEW_STATUS_NOT_DISCLOSED"
        if (packet.detail != ResearchReportDetail.BRIEF) {
            packet.sections.filterNot { text.contains(it, ignoreCase = true) }.forEach { issues += "MISSING_SECTION:$it" }
        }
        packet.studies.take(3).filter { it.id !in ids }.forEach { issues += "OMITTED_LEADING_STUDY:${it.id}" }
        packet.unread.take(if (packet.detail == ResearchReportDetail.BRIEF) 1 else 3).filter { it.id !in ids }.forEach { issues += "OMITTED_UNREAD_LEAD:${it.id}" }
        val confidence = if ("Evidence strength:" in text) ResearchReportReviewStatus.confidence(packet) else ""
        for ((index, paragraph) in paragraphs.withIndex()) {
            // Factual headings are checked independently; their citations cannot support following prose.
            val cited = ResearchReportReferences.cited(paragraph, packet)
            if (paragraph.isBlank() || paragraph == confidence) continue
            val projected = measurementText(paragraph)
            val measurements = measurementProse(projected, packet)
            if (projected != paragraph && cited.isEmpty()) issues += "UNSOURCED_RESEARCH_VISUAL"
            val scientific = scientificLanguage.containsMatchIn(paragraph) || headingFinding.containsMatchIn(paragraph)
            if (scientific && cited.isEmpty() && !Regex("(?i)unknown|unavailable|could not|not established|no verified|not verified").containsMatchIn(paragraph)) {
                issues += "UNSOURCED_SCIENTIFIC_PARAGRAPH"
                repairHints += "Paragraph ${index + 1} needs supporting source IDs from the packet, or removal of unsupported findings: ${paragraph.take(500)}"
            }
            if (cited.isEmpty() &&
                !scientific &&
                (factual.containsMatchIn(paragraph) || numbers.containsMatchIn(measurements.replace(link, ""))) &&
                !Regex("(?i)unknown|unavailable|could not|not established|no verified|not verified").containsMatchIn(paragraph)
            ) {
                issues += "UNSOURCED_FACTUAL_PARAGRAPH"
                repairHints += "Cite the captured support for paragraph ${index + 1} or remove the unsupported assertion."
            }
            val readable = cited.mapNotNull { id -> packet.studies.firstOrNull { it.id == id } }
            if (cited.any { id -> packet.unread.any { it.id == id } } && !Regex("(?i)unread|not read|metadata.only|retrieval failed").containsMatchIn(paragraph)) issues += "METADATA_PRESENTED_AS_READ"
            if (readable.isNotEmpty()) {
                val passages = readable.flatMap { source ->
                    listOf(source.passage) + packet.claimsFor(source).map { source.forQuote(it.quote, it.passageHash).passage }
                }.distinct()
                val support = passages.joinToString("\n") + "\n" + readable.joinToString("\n") { it.publishedAt + " " + it.publicationYear?.toString().orEmpty() }
                val allowed = numbers.findAll(support).map { measurementKey(it.value) }.toSet()
                val withoutLinks = measurements.replace(Regex("https?://[^\\s)]+|\\[S[0-9a-f]+\\]|10\\.\\d{4,9}/[^\\s]+"), "")
                val grounding = ResearchNumericalGrounding.issues(withoutLinks, passages, readable.flatMap { source -> packet.claimsFor(source).filter { it.verdict == "Supported" && it.exactQuoteVerified }.flatMap { it.facts } }, packet.snapshot.numericalFactBindingRequired || packet.claims.any { it.numericalFactBindingRequired })
                issues += grounding
                val unsupported = numbers.findAll(withoutLinks).filter { measurementKey(it.value) !in allowed }
                    .map { it.value.take(32) }.distinct().take(4).toList()
                if (unsupported.isNotEmpty()) issues += "NUMERICAL_CLAIM_NOT_IN_CITED_PASSAGE"
                if (unsupported.isNotEmpty() || grounding.isNotEmpty()) {
                    val labels = readable.take(4).joinToString(" ") { "[${it.id.take(64)}]" }
                    val excerpts = readable.take(3).joinToString(" ") { source ->
                        val quote = packet.claimsFor(source).firstOrNull { it.exactQuoteVerified }?.quote
                        "[${source.id}] " + (quote ?: packet.passageExcerpts[source.id] ?: source.passage).take(400)
                    }
                    paragraph.split(sentenceBreak).filter { sentence ->
                        numbers.findAll(measurementProse(sentence, packet)).any { it.value in unsupported || grounding.isNotEmpty() }
                    }.take((12 - repairHints.size).coerceAtLeast(0)).forEach { sentence ->
                        repairHints += "Correct only this sentence in paragraph ${index + 1} using $labels. " +
                            "Values to check: ${unsupported.ifEmpty { numbers.findAll(sentence).map { it.value }.take(8).toList() }.joinToString()}. " +
                            "Sentence: ${sentence.take(600)}. Cited passages: $excerpts. Remove an unsupported measurement. Never guess."
                    }
                }
            }
        }
        val urls = Regex("https?://[^\\s)<>]+").findAll(text).map { it.value.trimEnd('.', ',', ';') }.toSet()
        val allowedUrls = known.values.flatMap { listOf(it.url, it.canonicalUrl, it.doi.takeIf(String::isNotBlank)?.let { doi -> "https://doi.org/$doi" }.orEmpty()) }.toSet()
        if (urls.any { ResearchReportReferences.canonical(it) !in allowedUrls.filter(String::isNotBlank).map(ResearchReportReferences::canonical) }) issues += "UNREGISTERED_REFERENCE_URL"
        ids.mapNotNull(known::get).filter { source -> source.url !in urls && source.canonicalUrl !in urls && (source.doi.isBlank() || "https://doi.org/${source.doi}" !in urls) }.forEach { issues += "DIRECT_REFERENCE_MISSING:${it.id}" }

        // Catch polarity inversions during local checks too. A rejected finding
        // must not reappear as a retained paragraph in the evidence fallback.
        val citedSupport = packet.claims.filter { it.sourceId in ids && it.verdict == "Supported" && it.exactQuoteVerified && it.relevance != "Irrelevant" }
        if (citedSupport.isNotEmpty()) {
            val supportedById = citedSupport.groupBy { it.sourceId }
            for (paragraph in paragraphs) {
                val cited = ResearchReportReferences.cited(paragraph, packet)
                val claims = cited.flatMap { supportedById[it].orEmpty() }
                if (claims.isEmpty()) continue
                val sentences = paragraph.split(sentenceBreak).map(::normalizedSentence).filter(String::isNotBlank)
                for (claim in claims) {
                    val expected = normalizedSentence(claim.text)
                    if (sentences.any { reversed(expected, it) }) {
                        issues += "CLAIM_DIRECTION_MISMATCH"
                        if (repairHints.size < 12) repairHints += "Check negation and direction for [${claim.sourceId}] against the retained claim and its exact quote."
                        break
                    }
                }
            }
        }
        if (sectionOnly) return Result(issues.distinct(), ids)
        val blocks = ResearchReportBlocks.parse(text, packet)
        val coverage = assessResearchCoverage(packet.snapshot.questionPlan, packet.claims, packet.studies)
        val capturedQuestions = if (coverage.missingQuestionIds.isEmpty()) {
            emptySet()
        } else {
            assessResearchCoverage(packet.snapshot.questionPlan, packet.snapshot.claims, packet.snapshot.sources).coveredQuestionIds
        }
        coverage.missingQuestionIds.forEach { questionId ->
            val code = when {
                questionId in capturedQuestions -> "QUESTION_EVIDENCE_EXCLUDED_BY_BUDGET"
                questionId in coverage.metadataRequiredQuestionIds -> "QUESTION_EVIDENCE_METADATA_REQUIRED"
                else -> "QUESTION_EVIDENCE_UNCOVERED"
            }
            issues += "$code:$questionId"
            val question = packet.snapshot.questionPlan.firstOrNull { it.id == questionId }
            repairHints += "Question $questionId lacks a supported, source-bound claim${question?.let { " for: ${it.text.take(300)}" }.orEmpty()}. Preserve it as an explicit research gap; do not infer an answer from metadata or unrelated sources."
        }
        packet.snapshot.questionPlan.forEach { question ->
            val supporting = coverage.relevantClaims.filter { it.questionId == question.id }.map { it.sourceId }.toSet()
            if (supporting.isNotEmpty() && supporting.none { it in ids }) issues += "QUESTION_EVIDENCE_NOT_CITED:${question.id}"
        }
        val statements = paragraphs.flatMap { paragraph ->
            val cited = ResearchReportReferences.cited(paragraph, packet)
            if (cited.isEmpty()) return@flatMap emptyList()
            paragraph.split(sentenceBreak).mapNotNull { raw ->
                val statement = normalizedSentence(raw)
                if (statement.isBlank()) return@mapNotNull null
                val local = ResearchReportReferences.cited(raw, packet)
                Triple(local.ifEmpty { cited }, terms(statement), statement)
            }
        }
        val eligibleClaims = packet.claims.filter {
            it.exactQuoteVerified && it.relevance != "Irrelevant" && it.verdict in setOf("Supported", "Contradicted", "Insufficient")
        }
        // A paraphrase may cover a topic. Only an exact restatement of a supported,
        // question-bound finding is eligible for the stricter coverage indicator.
        var exactCount = 0
        val coveredClaims = eligibleClaims.filter { claim ->
            if (packet.studies.none { it.isRetracted != true && researchClaimMatchesCapture(claim, it) }) return@filter false
            val expected = normalizedSentence(claim.text)
            val keyTerms = terms(expected)
            val related = statements.filter { (cited, paragraphTerms, _) ->
                claim.sourceId in cited &&
                    keyTerms.isNotEmpty() &&
                    keyTerms.intersect(paragraphTerms).size >= minOf(keyTerms.size, maxOf(1, kotlin.math.ceil(keyTerms.size * 0.4).toInt()))
            }
            if (claim.verdict == "Supported" && related.any { reversed(expected, it.third) }) return@filter false
            if (claim in coverage.relevantClaims &&
                related.any { it.third == expected } &&
                !reversed(normalizedSentence(claim.quote), expected)
            ) {
                exactCount++
            }
            related.isNotEmpty()
        }
        val uncoveredClaims = eligibleClaims - coveredClaims.toSet()
        uncoveredClaims.take(20).forEach { claim ->
            issues += "EVIDENCE_CLAIM_NOT_COVERED:${dev.chungjungsoo.gptmobile.data.research.researchHash(claim.sourceId + claim.text + claim.quote).take(16)}"
            if (repairHints.isEmpty()) repairHints += "Include the source-bound ${claim.verdict.lowercase()} claim from [${claim.sourceId}] or explicitly identify it as a research gap: ${claim.text.take(320)}"
        }
        if (packet.claims.any { it.verdict == "Contradicted" } && !Regex("(?i)contradict|disagree|mixed|negative|uncertain|no (?:significant|benefit|effect)|not support").containsMatchIn(body)) issues += "COUNTEREVIDENCE_NOT_DISCLOSED"
        val semanticCoverageVerified = issues.isEmpty() &&
            eligibleClaims.isNotEmpty() &&
            exactCount == eligibleClaims.size &&
            uncoveredClaims.isEmpty() &&
            coverage.missingQuestionIds.isEmpty() &&
            (packet.detail == ResearchReportDetail.BRIEF || packet.sections.all { section -> text.contains(section, ignoreCase = true) })
        return Result(issues.distinct(), ids, blocks, repairHints.take(12), semanticCoverageVerified, coveredClaims.size, eligibleClaims.size)
    }

    /** A failed repair delivers captured evidence and honest gaps, never an unchecked scientific answer. */
    fun fallback(packet: ResearchDeliveryPacket): String = buildString {
        fun claims(source: ResearchSource) = packet.claimsFor(source).filter { it.exactQuoteVerified && it.relevance != "Irrelevant" }
            .sortedWith(compareByDescending<ResearchClaim> { it.verdict == "Contradicted" }.thenByDescending { it.relevance == "Relevant" })
            .distinctBy { it.quote }
        append("## Executive findings\n\n")
        ResearchReportReviewStatus.confidence(packet).takeIf(String::isNotEmpty)?.let { append(it).append("\n\n") }
        append(if (packet.snapshot.complete) "The research collection finished. " else "Partial coverage: the research run did not complete. ")
        append("This is a partial report built from saved passages, not a written conclusion. ")
        if (packet.claims.any { it.extractedBy.isNotBlank() && it.extractedBy == it.reviewedBy }) {
            append("The same model extracted and checked some claims. Those checks are not independent. ")
        }
        append("Scientific interpretation and independent verification are not established.\n\n")
        val gaps = packet.gaps()
        if (gaps.isNotEmpty()) {
            append("## Still unanswered\n\n")
            // Suggested questions repeat one subject. Name it once.
            val subjects = gaps.map(ResearchSubject::of).distinct()
            val rows = if (gaps.size > 1 && subjects.size == 1) gaps.map(ResearchSubject::angle) else gaps
            rows.forEach { append("- ").append(it).append('\n') }
            append('\n')
        }
        val (withPassages, withoutPassages) = packet.studies.partition { it.readable && it.isRetracted != true && claims(it).isNotEmpty() }
        if (packet.studies.isNotEmpty()) append("## Leading studies\n\n")
        withPassages.forEach { source ->
            append("### ${ResearchExcerpt.title(source.title)} [${source.id}]\n\n")
            val found = claims(source)
            found.take(2).forEach { claim ->
                val label = when (claim.verdict) {
                    "Supported" -> "Passage check: supported"
                    "Contradicted" -> "Passage check: contradicted"
                    "Insufficient" -> "Passage check: not enough evidence"
                    else -> "Not reviewed yet"
                }
                append("> ${claim.quote.trim().replace("\n", "\n> ")}\n\n*$label*")
                if (packet.verifiedIndependentReview(claim)) append(" *· independently reviewed*")
                append(" [${source.id}]\n\n")
            }
            if (source.retrievalQuality != "FULL_TEXT") append("Only part of this source was read.\n\n")
        }
        if (withoutPassages.isNotEmpty()) {
            if (withPassages.isNotEmpty()) append("### Read, not yet reviewed\n\n")
            withoutPassages.forEach { source ->
                append("- **${ResearchExcerpt.title(source.title)}** [${source.id}]\n\n  ")
                if (!source.readable || source.isRetracted == true) {
                    append("This source is unavailable for evidence.\n")
                } else {
                    val excerpt = ResearchExcerpt.of(source.passage)
                    append(if (excerpt == null) "The saved text has no usable findings.\n" else "“$excerpt”\n")
                }
            }
            append('\n')
        }
        if (packet.unread.isNotEmpty()) {
            append("## Not read yet\n\n")
            append("These were found but stay unread, so none of their results are used here.\n\n")
            packet.unread.distinctBy { ResearchExcerpt.title(it.title).lowercase() }.forEach { append("- ${ResearchExcerpt.title(it.title)} [${it.id}]\n") }
        }
        if (packet.studies.isNotEmpty()) {
            append("\n## Safety and limitations\n\nThe retained excerpts may omit methods, adverse events or other limitations. Absence of reported harm does not establish safety.\n\n")
        }
        if (packet.studies.isNotEmpty() || packet.unread.isNotEmpty()) append("## References\n\n")
        (packet.studies + packet.unread).forEach { append("- [${it.id}] [${ResearchExcerpt.title(it.title).replace('[', '(').replace(']', ')')}](${it.url})${if (it.doi.isBlank()) "" else " · DOI: ${it.doi}"}\n") }
        append("\nSearch date: ${packet.searchDate}. Delivery checks are structural and numerical; semantic coverage is unverified.")
    }.let { report ->
        if (packet.contract == ResearchReportContract.SCIENTIFIC) {
            report
        } else {
            ResearchDeliveryPacket.SECTIONS.zip(packet.sections).fold(report) { text, (old, new) -> text.replace("## $old", "## $new") }
                .replace("Scientific interpretation", "Interpretation")
                .replace("scientific truth", "factual accuracy")
                .replace("relevant study", "relevant source")
                .replace("bibliographic metadata; issue year alone does not establish a new finding", "source metadata; publication date alone does not establish a new finding")
                .replace("methods, adverse events or other limitations. Absence of reported harm does not establish safety", "context, tradeoffs or other limitations. Missing observations do not establish reliability")
        }
    }
}
