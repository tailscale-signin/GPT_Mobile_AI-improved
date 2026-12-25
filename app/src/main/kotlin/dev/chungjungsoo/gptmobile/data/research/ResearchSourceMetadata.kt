package dev.chungjungsoo.gptmobile.data.research

/** Enrich only bytes already captured under the accepted scope; no provider is enabled here. */
fun enrichResearchSourceMetadata(source: ResearchSource, captured: String, citationMetadata: Map<String, String> = emptyMap()): ResearchSource {
    val reference = Regex("(?im)^\\s*(?:references|bibliography)\\s*[:\\n]|\\bReferences\\s*\\n", RegexOption.IGNORE_CASE).find(captured)?.range?.first
    val front = captured.take(reference ?: captured.length).take(16000)
    val document = if (front.contains("<meta", true)) org.jsoup.Jsoup.parse(front) else null
    fun meta(name: String) = citationMetadata[name]?.take(512) ?: document?.selectFirst("meta[name=$name]")?.attr("content").orEmpty()
    val capturedDoi = SourceIdentity.normalizeDoi(meta("citation_doi").ifBlank { Regex("(?i)\\bdoi\\s*:?\\s*(?:https?://(?:dx\\.)?doi\\.org/)?(10\\.[0-9]{4,9}/[^\\s<>]+)").find(front)?.groupValues?.get(1).orEmpty() })
    val doi = SourceIdentity.normalizeDoi(source.doi).ifBlank { capturedDoi }
    val pmcid = source.pmcid.ifBlank { identifierFromResearchUrl(source.url, "pmcid") }.ifBlank { meta("citation_pmcid") }.ifBlank { Regex("(?i)\\b(PMC[0-9]{1,12})\\b").find(front)?.value?.uppercase().orEmpty() }.uppercase().takeIf { it.matches(Regex("PMC[0-9]{1,12}")) }.orEmpty()
    val pmid = source.pmid.ifBlank { identifierFromResearchUrl(source.url, "pmid") }.ifBlank { meta("citation_pmid") }.ifBlank { Regex("(?i)\\bPMID\\s*:?\\s*([0-9]{1,12})\\b").find(front)?.groupValues?.get(1).orEmpty() }
    val labeled = meta("citation_article_type").ifBlank { Regex("(?i)(?:publication type|article type|study design)\\s*:\\s*([^\\n.]{1,100})").find(front)?.groupValues?.get(1).orEmpty() }
    fun designsIn(value: String): Set<String> = buildSet {
        val designText = value.lowercase().replace('-', ' ')
        if (Regex("randomi[sz]ed").containsMatchIn(designText)) add("RANDOMIZED_TRIAL")
        if ("controlled" in designText) add("CONTROLLED_TRIAL")
        if ("observational" in designText || "cohort" in designText || "case control" in designText) add("OBSERVATIONAL")
        if ("systematic review" in designText) add("SYSTEMATIC_REVIEW")
        if ("meta analys" in designText) add("META_ANALYSIS")
    }
    val labeledDesigns = designsIn(labeled)
    val titleDesigns = designsIn(source.title)
    val designs = labeledDesigns + titleDesigns
    val inferredDesigns = titleDesigns - labeledDesigns - source.studyDesigns
    val existingType = source.publicationType.takeUnless { it.isBlank() || it == "unknown" }
    val replacingInference = "publication_type:title_inference" in source.metadataProvenance && labeled.isNotBlank()
    val type = if (replacingInference) labeled else existingType ?: labeled.ifBlank { designs.firstOrNull()?.lowercase() ?: "unknown" }
    val roleBasis = when {
        replacingInference || existingType == null && labeled.isNotBlank() -> "publication_type:source_label"
        existingType == null && designs.isNotEmpty() -> "publication_type:title_inference"
        else -> null
    }
    return source.copy(
        doi = doi,
        pmid = pmid.takeIf { it.matches(Regex("[0-9]{1,12}")) }.orEmpty(),
        pmcid = pmcid,
        publicationType = type,
        studyDesigns = source.studyDesigns + designs,
        equivalenceGroup = SourceIdentity.create(source.url, source.title, source.passage, doi, pmid, pmcid, source.publicationYear).equivalenceKey,
        metadataProvenance = (
            source.metadataProvenance.filterNot { replacingInference && it == "publication_type:title_inference" || it.removePrefix("study_design:title_inference:") in labeledDesigns } +
                inferredDesigns.map { "study_design:title_inference:$it" } + "authorized_capture:${researchHash(captured)}" +
                listOfNotNull(
                    roleBasis,
                    citationMetadata.takeIf { it.isNotEmpty() }?.let { "authorized_citation_metadata:${researchHash(source.url + source.versionId + researchHash(captured) + it.toSortedMap())}" },
                    "identifier_conflict:doi".takeIf { source.doi.isNotBlank() && capturedDoi.isNotBlank() && SourceIdentity.normalizeDoi(source.doi) != capturedDoi }
                )
            ).distinct()
    )
}
