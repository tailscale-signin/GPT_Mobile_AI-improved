package dev.chungjungsoo.gptmobile.data.research

import java.net.URI
import java.security.MessageDigest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Public research artifacts never enter personal memory. */
data class ResearchSource(
    val id: String,
    val url: String,
    val title: String,
    val status: String = "Discovered",
    val passage: String = "",
    val depth: Int = 0,
    val retrievedAt: Long = 0,
    val publishedAt: String = "",
    val engines: List<String> = emptyList(),
    val fingerprint: String = "",
    val originId: String = "",
    val location: String = "Page excerpt",
    val doi: String = identifierFromResearchUrl(url, "doi"),
    val pmid: String = identifierFromResearchUrl(url, "pmid"),
    val pmcid: String = identifierFromResearchUrl(url, "pmcid"),
    val canonicalUrl: String = SourceIdentity.canonicalResearchUrl(url),
    val host: String = runCatching { java.net.URI(canonicalUrl).host.orEmpty() }.getOrDefault(""),
    val publicationYear: Int? = null,
    val titleFingerprint: String = title.trim().lowercase().takeIf(String::isNotBlank)?.let(::researchHash).orEmpty(),
    val contentFingerprint: String = passage.trim().lowercase().takeIf(String::isNotBlank)?.let(::researchHash).orEmpty(),
    val retrievalQuality: String = when (status) {
        "Read", "Used as evidence" -> "PARTIAL_TEXT"
        "Partially read" -> "PARTIAL_TEXT"
        "Blocked" -> "BLOCKED"
        "Failed" -> "EMPTY"
        else -> "LEAD"
    },
    val equivalenceGroup: String = SourceIdentity.create(url, title, passage, doi, pmid, pmcid, publicationYear).equivalenceKey,
    val paperId: String = "",
    val versionId: String = "",
    val providerReceipts: List<String> = emptyList(),
    val reviewStatus: String = "unknown",
    val publicationType: String = "unknown",
    val isPreprint: Boolean? = null,
    val isRetracted: Boolean? = null,
    val contentLicense: String? = null,
    val bodyChunks: List<String> = emptyList(),
    val accessUrl: String = "",
    val failureReason: String = "",
    val bibliographyJson: String = "{}",
    val publicCapture: Boolean = false,
    val retrievalReceipt: String = "",
    val structuredFullText: Boolean = false,
    val sectionNames: Set<String> = emptySet(),
    val captureTruncated: Boolean? = null,
    val studyDesigns: Set<String> = emptySet(),
    val population: String = "",
    val intervention: String = "",
    val outcomes: String = "",
    val metadataProvenance: List<String> = emptyList(),
    val discoveredByProfiles: Set<String> = emptySet(),
    val readByProfiles: Set<String> = emptySet(),
    val publicationStatusObservations: List<ResearchPublicationStatusObservation> = emptyList(),
    val supportingExcerpts: Map<Int, String> = emptyMap(),
    val savedCharacters: Int = 0,
    val analyzedCharacters: Int = 0
) {
    private val validatedContent by lazy { SourceContentValidator.validate(passage, abstractOnly = retrievalQuality == "ABSTRACT", url = url) }

    // Captures are immutable. Repeated acquisition/coverage checks can reuse the
    // normalized full-text identity; copy(passage=...) gets a fresh lazy value.
    internal val diversityTextIdentity by lazy { ResearchSourceDiversity.textKey(passage) }
    val readable: Boolean get() = originId.isBlank() && retrievalQuality in setOf("FULL_TEXT", "PARTIAL_TEXT") && status in setOf("Read", "Partially read", "Used as evidence") && passage.isNotBlank() && validatedContent.usable

    /** Keep the original preview and its claims immutable. Each additional quote has its own exact window. */
    internal fun forQuote(quote: String, hash: String = ""): ResearchSource {
        if (quote.isBlank() || quote in passage && (hash.isBlank() || hash == researchHash(passage))) return this
        val window = supportingExcerpts.entries.firstOrNull { quote in it.value && (hash.isBlank() || hash == researchHash(it.value)) } ?: return this
        return copy(
            passage = window.value,
            versionId = capturedResearchVersion(this),
            location = "Saved text at UTF-16 offset ${window.key}",
            supportingExcerpts = emptyMap()
        )
    }

    fun json() = buildJsonObject {
        if (supportingExcerpts.isNotEmpty()) {
            put("supportingExcerpts", JsonObject(supportingExcerpts.mapKeys { it.key.toString() }.mapValues { JsonPrimitive(it.value) }))
        }
        if (savedCharacters > 0) put("savedCharacters", savedCharacters)
        if (analyzedCharacters > 0) put("analyzedCharacters", analyzedCharacters)
        put("structuredFullText", structuredFullText)
        put("sectionNames", JsonArray(sectionNames.map(::JsonPrimitive)))
        captureTruncated?.let { put("captureTruncated", it) }
        put("studyDesigns", JsonArray(studyDesigns.map(::JsonPrimitive)))
        put("population", population)
        put("intervention", intervention)
        put("outcomes", outcomes)
        put("discoveredByProfiles", JsonArray(discoveredByProfiles.sorted().map(::JsonPrimitive)))
        put("readByProfiles", JsonArray(readByProfiles.sorted().map(::JsonPrimitive)))
        put("metadataProvenance", JsonArray(metadataProvenance.map(::JsonPrimitive)))
        put("publicationStatusObservations", JsonArray(publicationStatusObservations.map { kotlinx.serialization.json.Json.encodeToJsonElement(ResearchPublicationStatusObservation.serializer(), it) }))
        put("publicCapture", publicCapture)
        put("retrievalReceipt", retrievalReceipt)
        put("bibliographyJson", bibliographyJson)
        put("bodyChunks", JsonArray(bodyChunks.map(::JsonPrimitive)))
        put("accessUrl", accessUrl)
        put("failureReason", failureReason.take(240))
        put("id", id)
        put("url", url)
        put("title", title)
        put("status", status)
        put("passage", passage)
        put("depth", depth)
        put("retrievedAt", retrievedAt)
        put("publishedAt", publishedAt)
        put("engines", JsonArray(engines.map(::JsonPrimitive)))
        put("fingerprint", fingerprint)
        put("originId", originId)
        put("location", location)
        put("doi", doi)
        put("pmid", pmid)
        put("pmcid", pmcid)
        put("canonicalUrl", canonicalUrl)
        put("host", host)
        publicationYear?.let { put("publicationYear", it) }
        put("titleFingerprint", titleFingerprint)
        put("contentFingerprint", contentFingerprint)
        put("retrievalQuality", retrievalQuality)
        put("equivalenceGroup", equivalenceGroup)
        put("paperId", paperId)
        put("versionId", versionId)
        put("providerReceipts", JsonArray(providerReceipts.map(::JsonPrimitive)))
        put("reviewStatus", reviewStatus)
        put("publicationType", publicationType)
        put("sourceRole", sourceRole().name)
        put("sourceRoleBasis", if (sourceRole() in setOf(ResearchSourceRole.INFERRED_PRIMARY, ResearchSourceRole.INFERRED_SECONDARY)) "TITLE_INFERENCE" else "OBSERVED_PUBLICATION_METADATA")
        isPreprint?.let { put("isPreprint", it) }
        isRetracted?.let { put("isRetracted", it) }
        contentLicense?.let { put("contentLicense", it) }
    }
}

data class ResearchClaim(val text: String, val sourceId: String, val quote: String, val verdict: String = "Unreviewed", val questionId: String = "", val relevance: String = "Unknown", val exactQuoteVerified: Boolean = false, val extractedBy: String = "", val extractionInvocationId: String = "", val reviewedBy: String = "", val reviewInvocationId: String = "", val independentReview: Boolean = false, val rationale: String = "", val counterEvidence: String = "", val reviewedSourceVersion: String = "", val reviewRubric: String = "", val facts: List<ResearchClaimFact> = emptyList(), val sourceVersion: String = "", val passageHash: String = "", val locator: String = "", val numericalFactBindingRequired: Boolean = false, val extractionProfileUid: String = "", val reviewProfileUid: String = "") {
    fun json() = buildJsonObject {
        put("claimId", researchHash(sourceId + text + quote))
        put("text", text)
        put("sourceId", sourceId)
        put("sourceVersion", sourceVersion)
        put("passageHash", passageHash)
        put("locator", locator)
        put("quote", quote)
        put("verdict", verdict)
        put("questionId", questionId)
        put("relevance", relevance)
        put("exactQuoteVerified", exactQuoteVerified)
        put("claimSupportAssessment", if (reviewInvocationId.isBlank() || verdict == "Unreviewed") "UNREVIEWED" else verdict.uppercase())
        put("extractedBy", extractedBy)
        put("extractionInvocationId", extractionInvocationId)
        put("extractionProfileUid", extractionProfileUid)
        put("reviewedBy", reviewedBy)
        put("reviewInvocationId", reviewInvocationId)
        put("reviewProfileUid", reviewProfileUid)
        put("independentReview", independentReview)
        put("independentReviewStatus", researchIndependentReviewStatus(this@ResearchClaim).name)
        put("producerIdentityStatus", if (researchCanonicalModelKnown(extractedBy) && extractionInvocationId.isNotBlank()) "KNOWN" else "UNKNOWN")
        put("reviewerIdentityStatus", if (researchCanonicalModelKnown(reviewedBy) && reviewInvocationId.isNotBlank()) "KNOWN" else "UNKNOWN")
        put("producerProfileStatus", if (extractionProfileUid.isNotBlank()) "KNOWN" else "UNKNOWN")
        put("reviewerProfileStatus", if (reviewProfileUid.isNotBlank()) "KNOWN" else "UNKNOWN")
        put("rationale", rationale)
        put("counterEvidence", counterEvidence)
        put("reviewedSourceVersion", reviewedSourceVersion)
        put("reviewRubric", reviewRubric)
        put("facts", JsonArray(facts.map { it.json() }))
        put("numericalFactBindingRequired", numericalFactBindingRequired)
        put("relationMetadata", if (facts.isEmpty()) "UNKNOWN" else "CAPTURE_BOUND_NOT_INDEPENDENT_VALIDATION")
    }
}

/** Redacted execution history. Raw tool arguments and credentials are never stored here. */
data class ResearchToolEvent(
    val query: String,
    val engine: String,
    val reader: String = "",
    val argumentsDigest: String = "",
    val outcome: String,
    val sourceIds: List<String> = emptyList(),
    val failureReason: String = "",
    val latencyMs: Long = 0,
    val cacheHit: Boolean = false,
    val shared: Boolean = false,
    val recordedAt: Long = 0
) {
    fun json() = buildJsonObject {
        put("query", query.take(500))
        put("engine", engine.take(120))
        put("reader", reader.take(120))
        put("argumentsDigest", argumentsDigest.take(64))
        put("outcome", outcome.take(40))
        put("sourceIds", JsonArray(sourceIds.take(120).map { JsonPrimitive(it.take(64)) }))
        put("failureReason", failureReason.ifBlank { if (outcome.uppercase() in setOf("FAILED", "BLOCKED", "CONSTRAINED", "BUDGET_EXHAUSTED", "AUTH_FAILED", "RATE_LIMITED", "TIMEOUT")) "TOOL_${outcome.uppercase()}" else "" }.take(240))
        put("latencyMs", latencyMs.coerceAtLeast(0))
        put("cacheHit", cacheHit)
        put("shared", shared)
        put("recordedAt", recordedAt.coerceAtLeast(0))
    }
}

data class ResearchSnapshot(
    val task: String,
    val phase: String = "Planning",
    val round: Int = 0,
    val searches: Int = 0,
    val attempts: Int = 0,
    val engineResponses: Int = 0,
    val engineFailures: Int = 0,
    val sources: List<ResearchSource> = emptyList(),
    val claims: List<ResearchClaim> = emptyList(),
    val questions: List<String> = emptyList(),
    val questionPlan: List<ResearchQuestion> = emptyList(),
    val planningStatus: String = "Legacy unknown",
    val extractedSourceVersions: Set<String> = emptySet(),
    val cancellationOrigin: String = "UNKNOWN",
    val reviewRecord: ResearchReviewRecord? = null,
    val queries: List<String> = emptyList(),
    val notes: List<String> = emptyList(),
    val updatedAt: Long = System.currentTimeMillis(),
    val complete: Boolean = false,
    val toolEvents: List<ResearchToolEvent> = emptyList(),
    val modelEvents: List<ResearchModelEvent> = emptyList(),
    val targetSources: Int = 0,
    val frontierCursors: Map<String, String> = emptyMap(),
    val delegationPlan: dev.chungjungsoo.gptmobile.data.delegation.DelegationPlanCheckpoint? = null,
    val taskId: String = "",
    val rootWorkId: String = "",
    val originatingUserMessageId: Int = 0,
    val taskChatId: Int = 0,
    val numericalFactBindingRequired: Boolean = false,
    val reportStructure: String = "AUTO",
    val deferredStage: ResearchStageCursor? = null,
    val questionScopeRevision: Int = 0,
    val reviewedFormat: ResearchOutputFormat? = null,
    val pendingQueries: List<String> = emptyList()
) {
    internal val discoveredWorks by lazy { sources.distinctBy { it.equivalenceGroup.ifBlank { it.id } }.size }
    internal val readableWorks by lazy { sources.readableWorkCount() }

    fun json() = buildJsonObject {
        put("version", 6)
        deferredStage?.let { put("deferredStage", kotlinx.serialization.json.Json.encodeToJsonElement(ResearchStageCursor.serializer(), it)) }
        put("numericalFactBindingRequired", numericalFactBindingRequired)
        put("reportStructure", reportStructure)
        reviewedFormat?.let { put("reviewedFormat", it.name) }
        if (questionScopeRevision > 0) put("questionScopeRevision", questionScopeRevision)
        put("taskId", taskId)
        put("rootWorkId", rootWorkId)
        put("originatingUserMessageId", originatingUserMessageId)
        put("taskChatId", taskChatId)
        put("modelEvents", kotlinx.serialization.json.Json.encodeToJsonElement(kotlinx.serialization.builtins.ListSerializer(ResearchModelEvent.serializer()), modelEvents.takeLast(200)))
        delegationPlan?.let { put("delegationPlan", kotlinx.serialization.json.Json.encodeToJsonElement(dev.chungjungsoo.gptmobile.data.delegation.DelegationPlanCheckpoint.serializer(), it)) }
        put("targetSources", targetSources)
        if (pendingQueries.isNotEmpty()) {
            val queued = pendingQueries.asSequence().map(String::trim).filter { it.length in 3..500 }.distinct().take(64)
            put("pendingQueries", JsonArray(queued.map(::JsonPrimitive).toList()))
        }
        put("frontierCursors", JsonObject(frontierCursors.mapValues { JsonPrimitive(it.value) }))
        put("task", task)
        put("phase", phase)
        put("round", round)
        put("searches", searches)
        put("attempts", attempts)
        put("engineResponses", engineResponses)
        put("engineFailures", engineFailures)
        put("sources", JsonArray(sources.map { it.json() }))
        put("claims", JsonArray(claims.map { it.json() }))
        put("questions", JsonArray(questions.map(::JsonPrimitive)))
        put("questionPlan", JsonArray(questionPlan.map { it.json() }))
        put("planningStatus", planningStatus)
        put("extractedSourceVersions", JsonArray(extractedSourceVersions.map(::JsonPrimitive)))
        put("cancellationOrigin", cancellationOrigin)
        reviewRecord?.let { put("reviewRecord", it.json()) }
        put("queries", JsonArray(queries.map(::JsonPrimitive)))
        put("notes", JsonArray(notes.map(::JsonPrimitive)))
        put("toolEvents", JsonArray(toolEvents.takeLast(200).map { it.json() }))
        put("updatedAt", updatedAt)
        put("complete", complete)
    }

    companion object {
        fun parse(value: JsonObject): ResearchSnapshot? = runCatching {
            val version = value["version"]?.jsonPrimitive?.int
            require(version in 1..6)
            val sources = value.rows("sources").mapNotNull { s ->
                val id = s.text("id")
                val url = s.text("url").take(2048)
                if (!id.matches(Regex("S(?:[1-9][0-9]{0,9}|[a-f0-9]{16})")) ||
                    !runCatching {
                        URI(url).let { it.scheme?.lowercase() in setOf("http", "https") && !it.host.isNullOrBlank() && it.rawUserInfo == null }
                    }.getOrDefault(false)
                ) {
                    return@mapNotNull null
                }
                val status = s.text("status").takeIf { it in setOf("Discovered", "Metadata only", "Abstract", "Read", "Partially read", "Used as evidence", "Blocked", "Failed", "Deferred", "PENDING_DOCUMENT_EXTRACTION") } ?: "Failed"
                // A stored source record has a 64 KiB bound. The writer's shorter
                // prompt excerpt allowance must not rewrite captured evidence on
                // restore, which changes its hash and discards valid late quotes.
                val passage = s.text("passage").also { require(it.length <= 64 * 1024) }
                val source = ResearchSource(
                    id, url, s.text("title").take(1024).trimEnd { it.isHighSurrogate() }, status, passage, s.number("depth").coerceIn(0, 2),
                    (s["retrievedAt"] as? JsonPrimitive)?.longOrNull?.coerceAtLeast(0) ?: 0, s.text("publishedAt").take(80),
                    s.strings("engines").take(20).map { it.take(120) }, s.text("fingerprint").take(64), s.text("originId").take(64), s.text("location").take(240)
                )
                source.copy(
                    savedCharacters = s.number("savedCharacters").coerceAtLeast(0),
                    analyzedCharacters = s.number("analyzedCharacters").coerceIn(0, s.number("savedCharacters").coerceAtLeast(0)),
                    supportingExcerpts = (s["supportingExcerpts"] as? JsonObject).orEmpty().entries.associate { (position, raw) ->
                        val offset = position.toInt()
                        val window = raw.jsonPrimitive.content
                        require(offset >= 0 && window.length in 20..1800 && offset.toLong() + window.length <= s.number("savedCharacters"))
                        offset to window
                    },
                    bibliographyJson = s.text("bibliographyJson").ifBlank { "{}" },
                    structuredFullText = (s["structuredFullText"] as? JsonPrimitive)?.booleanOrNull == true,
                    sectionNames = s.strings("sectionNames").take(100).toSet(),
                    captureTruncated = (s["captureTruncated"] as? JsonPrimitive)?.booleanOrNull,
                    studyDesigns = s.strings("studyDesigns").take(20).toSet(),
                    population = s.text("population").take(1000), intervention = s.text("intervention").take(1000), outcomes = s.text("outcomes").take(1000),
                    metadataProvenance = s.strings("metadataProvenance").take(30),
                    publicationStatusObservations = researchPublicationObservations(s["publicationStatusObservations"]),
                    discoveredByProfiles = s.strings("discoveredByProfiles").take(64).toSet(),
                    readByProfiles = s.strings("readByProfiles").take(64).toSet(),
                    publicCapture = (s["publicCapture"] as? JsonPrimitive)?.booleanOrNull == true,
                    retrievalReceipt = s.text("retrievalReceipt").take(240),
                    doi = SourceIdentity.normalizeDoi(s.text("doi").ifBlank { source.doi }),
                    pmid = s.text("pmid").ifBlank { source.pmid }.takeIf { it.matches(Regex("[0-9]{1,12}")) }.orEmpty(),
                    pmcid = s.text("pmcid").ifBlank { source.pmcid }.uppercase().takeIf { it.matches(Regex("PMC[0-9]{1,12}")) }.orEmpty(),
                    canonicalUrl = SourceIdentity.canonicalResearchUrl(s.text("canonicalUrl").ifBlank { source.url }),
                    host = s.text("host").takeIf { it.matches(Regex("[A-Za-z0-9.-]{1,253}")) }?.lowercase().orEmpty().ifBlank { SourceIdentity.create(source.url).host },
                    publicationYear = (s["publicationYear"] as? JsonPrimitive)?.intOrNull?.takeIf { it in 1500..3000 },
                    titleFingerprint = s.text("titleFingerprint").takeIf { it.matches(Regex("[0-9a-f]{64}")) } ?: source.titleFingerprint,
                    contentFingerprint = s.text("contentFingerprint").takeIf { it.matches(Regex("[0-9a-f]{64}")) } ?: source.contentFingerprint,
                    retrievalQuality = s.text("retrievalQuality").takeIf { it in setOf("FULL_TEXT", "PARTIAL_TEXT", "ABSTRACT", "METADATA", "BLOCKED", "EMPTY", "LEAD") }
                        ?.let { if (status == "Partially read" && it == "FULL_TEXT") "PARTIAL_TEXT" else it }
                        ?: when (status) {
                            "Read", "Used as evidence" -> "PARTIAL_TEXT"
                            "Partially read" -> "PARTIAL_TEXT"
                            "Abstract" -> "ABSTRACT"
                            "Blocked" -> "BLOCKED"
                            "Failed" -> "EMPTY"
                            else -> "LEAD"
                        },
                    equivalenceGroup = s.text("equivalenceGroup").takeIf { it.length <= 512 }
                        ?: SourceIdentity.create(source.url, source.title, source.passage).equivalenceKey,
                    paperId = s.text("paperId").take(512), versionId = s.text("versionId").take(700),
                    providerReceipts = s.strings("providerReceipts").take(30), reviewStatus = s.text("reviewStatus").ifBlank { "unknown" },
                    publicationType = s.text("publicationType").take(80).ifBlank { "unknown" },
                    isPreprint = (s["isPreprint"] as? JsonPrimitive)?.booleanOrNull,
                    isRetracted = (s["isRetracted"] as? JsonPrimitive)?.booleanOrNull,
                    contentLicense = s.text("contentLicense").take(1000).takeIf(String::isNotBlank),
                    accessUrl = s.text("accessUrl"),
                    failureReason = s.text("failureReason").take(240),
                    bodyChunks = s.strings("bodyChunks").onEach { require(it.matches(Regex("[a-f0-9]{64}\\.chunk"))) }
                )
            }.distinctBy { source ->
                when {
                    source.paperId.isNotBlank() -> "${source.paperId}:${source.versionId}"
                    source.doi.isNotBlank() -> "doi:${source.doi}:${capturedResearchVersion(source)}"
                    source.pmid.isNotBlank() -> "pmid:${source.pmid}:${capturedResearchVersion(source)}"
                    source.pmcid.isNotBlank() -> "pmcid:${source.pmcid}:${capturedResearchVersion(source)}"
                    else -> "${source.canonicalUrl.ifBlank { source.url }}:${capturedResearchVersion(source)}"
                }
            }
            val claimRows = value.rows("claims")
            val claims = claimRows.mapNotNull { row ->
                val claim = validatedResearchClaims(listOf(row), sources, bindNewCapture = false).singleOrNull() ?: return@mapNotNull null
                val verdict = row.text("verdict").takeIf { it in setOf("Supported", "Contradicted", "Insufficient") } ?: "Unreviewed"
                claim.copy(rationale = row.text("rationale").take(1200), counterEvidence = row.text("counterEvidence").take(1200), reviewedSourceVersion = row.text("reviewedSourceVersion").take(700), reviewRubric = row.text("reviewRubric").take(80), verdict = verdict, questionId = row.text("questionId"), relevance = row.text("relevance").takeIf { it in setOf("Relevant", "Background", "Irrelevant") } ?: "Unknown", exactQuoteVerified = (row["exactQuoteVerified"] as? JsonPrimitive)?.booleanOrNull == true, extractedBy = row.text("extractedBy").take(200), extractionInvocationId = row.text("extractionInvocationId").take(128), extractionProfileUid = row.text("extractionProfileUid").take(128), reviewedBy = row.text("reviewedBy").take(200), reviewInvocationId = row.text("reviewInvocationId").take(128), reviewProfileUid = row.text("reviewProfileUid").take(128), independentReview = (row["independentReview"] as? JsonPrimitive)?.booleanOrNull == true && row.text("extractedBy").isNotBlank() && row.text("reviewedBy").isNotBlank() && row.text("extractedBy") != row.text("reviewedBy"))
            }
            ResearchSnapshot(
                deferredStage = value["deferredStage"]?.let { kotlinx.serialization.json.Json.decodeFromJsonElement(ResearchStageCursor.serializer(), it).also(ResearchStageCursor::validate) },
                numericalFactBindingRequired = (value["numericalFactBindingRequired"] as? JsonPrimitive)?.booleanOrNull == true,
                reportStructure = value.text("reportStructure").takeIf { name -> dev.chungjungsoo.gptmobile.data.model.ResearchReportStructure.entries.any { it.name == name } } ?: "AUTO",
                taskId = value.text("taskId"), rootWorkId = value.text("rootWorkId"), originatingUserMessageId = value.number("originatingUserMessageId"), taskChatId = value.number("taskChatId"),
                modelEvents = (value["modelEvents"] as? JsonArray).orEmpty().takeLast(200).mapNotNull { row -> runCatching { kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromJsonElement(ResearchModelEvent.serializer(), row) }.getOrNull() },
                delegationPlan = value["delegationPlan"]?.let { kotlinx.serialization.json.Json.decodeFromJsonElement(dev.chungjungsoo.gptmobile.data.delegation.DelegationPlanCheckpoint.serializer(), it) },
                pendingQueries = (value["pendingQueries"] as? JsonArray).orEmpty().asSequence()
                    .mapNotNull { (it as? JsonPrimitive)?.takeIf { field -> field.isString }?.content?.trim() }
                    .filter { it.length in 3..500 }.distinct().take(64).toList(),
                frontierCursors = (value["frontierCursors"] as? JsonObject)?.mapValues { (_, cursor) -> (cursor as JsonPrimitive).content.also { require(it.toIntOrNull()?.let { page -> page > 0 } == true) } }.orEmpty(),
                task = value.text("task"), targetSources = value.number("targetSources").coerceAtLeast(0), phase = value.text("phase").take(40), round = value.number("round").coerceAtLeast(0),
                searches = value.number("searches").coerceAtLeast(0), attempts = value.number("attempts").coerceAtLeast(0),
                engineResponses = value.number("engineResponses").coerceAtLeast(0), engineFailures = value.number("engineFailures").coerceAtLeast(0),
                sources = sources, claims = claims,
                questionPlan = parseQuestions((value["questionPlan"] as? JsonArray) ?: (value["questions"] as? JsonArray) ?: JsonArray(emptyList())),
                planningStatus = value.text("planningStatus").ifBlank { "Legacy unknown" },
                reviewedFormat = ResearchOutputFormat.entries.singleOrNull { it.name == value.text("reviewedFormat") },
                questionScopeRevision = value.number("questionScopeRevision").coerceAtLeast(0),
                extractedSourceVersions = value.strings("extractedSourceVersions").toSet(),
                cancellationOrigin = value.text("cancellationOrigin").ifBlank { "UNKNOWN" },
                reviewRecord = (value["reviewRecord"] as? JsonObject)?.let(ResearchReviewRecord::parse),
                questions = parseQuestions((value["questions"] as? JsonArray) ?: JsonArray(emptyList())).map { it.text }, queries = value.strings("queries").map { it.take(500) }, notes = value.strings("notes").take(20).map { it.take(500) },
                updatedAt = (value["updatedAt"] as? JsonPrimitive)?.longOrNull?.coerceAtLeast(0) ?: 0, complete = (value["complete"] as? JsonPrimitive)?.booleanOrNull == true,
                toolEvents = value.rows("toolEvents").takeLast(200).mapNotNull { event ->
                    val outcome = event.text("outcome").takeIf { it in setOf("SUCCESS", "PARTIAL", "EMPTY", "BLOCKED", "AUTH_FAILED", "RATE_LIMITED", "INVALID_RESPONSE", "BUDGET_EXHAUSTED", "CIRCUIT_OPEN", "CONSTRAINED", "TIMEOUT", "FAILED") }
                        ?: return@mapNotNull null
                    ResearchToolEvent(
                        query = event.text("query").take(500), engine = event.text("engine").take(120), reader = event.text("reader").take(120),
                        argumentsDigest = event.text("argumentsDigest").takeIf { it.matches(Regex("[0-9a-f]{64}")) }.orEmpty(), outcome = outcome,
                        sourceIds = event.strings("sourceIds").filter { it.matches(Regex("S(?:[1-9][0-9]{0,9}|[a-f0-9]{16})")) }.distinct().take(120),
                        failureReason = event.text("failureReason").take(240), latencyMs = (event["latencyMs"] as? JsonPrimitive)?.longOrNull?.coerceIn(0, 86_400_000) ?: 0,
                        cacheHit = (event["cacheHit"] as? JsonPrimitive)?.booleanOrNull == true, shared = (event["shared"] as? JsonPrimitive)?.booleanOrNull == true,
                        recordedAt = (event["recordedAt"] as? JsonPrimitive)?.longOrNull?.coerceAtLeast(0) ?: 0
                    )
                }
            )
        }.getOrNull()
    }
}

fun JsonObject.text(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
fun JsonObject.number(key: String): Int = (this[key] as? JsonPrimitive)?.intOrNull ?: 0
fun JsonObject.strings(key: String): List<String> = (this[key] as? JsonArray).orEmpty().filterIsInstance<JsonPrimitive>().mapNotNull { it.contentOrNull }
fun JsonObject.rows(key: String): List<JsonObject> = (this[key] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
fun researchHash(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
fun researchTerms(text: String): Set<String> = Regex("[\\p{L}\\p{N}]{3,}").findAll(text.lowercase()).map { it.value }.filterNot { it in setOf("the", "and", "for", "with", "that", "this", "from", "what", "which") }.toSet()
fun researchDomains(value: String): List<String> = value.split(',', '\n', ' ').map { it.trim().lowercase().removePrefix("www.") }.filter { it.matches(Regex("[a-z0-9-]+(?:\\.[a-z0-9-]+)+")) }.distinct().take(20)
fun researchDomainAllowed(url: String, include: List<String>, exclude: List<String>): Boolean {
    val host = runCatching { URI(url).host?.lowercase()?.removePrefix("www.") }.getOrNull() ?: return false
    fun matches(domain: String) = host == domain || host.endsWith(".$domain")
    return exclude.none(::matches) && (include.isEmpty() || include.any(::matches))
}

/** An exact quote is necessary but does not itself establish entailment. */
fun validatedResearchClaims(rows: List<JsonObject>, sources: List<ResearchSource>, bindNewCapture: Boolean = true, requireNumericalFacts: Boolean = false): List<ResearchClaim> = rows.mapNotNull { row ->
    val quote = row.text("quote").trim()
    val claim = row.text("text").trim()
    if (quote.length !in 20..1200 || claim.isBlank() || claim.length > 600) return@mapNotNull null
    if (row["facts"] != null && row["facts"] !is JsonArray) return@mapNotNull null
    val factRows = (row["facts"] as? JsonArray).orEmpty()
    val factBindingRequired = requireNumericalFacts || (row["numericalFactBindingRequired"] as? JsonPrimitive)?.booleanOrNull == true
    if (factRows.size > 8 || factRows.any { it !is JsonObject }) return@mapNotNull null
    sources.asSequence().filter { it.id == row.text("sourceId") && it.readable }
        .map { it.forQuote(quote, row.text("passageHash")) }
        .filter { quote in it.passage }
        .mapNotNull candidate@{ source ->
            if (row.text("reviewedSourceVersion").let { it.isNotBlank() && it != capturedResearchVersion(source) } ||
                row.text("sourceVersion").let { it.isNotBlank() && it != capturedResearchVersion(source) } ||
                row.text("passageHash").let { it.isNotBlank() && it != researchHash(source.passage) }
            ) {
                return@candidate null
            }
            val facts = factRows.map { ResearchClaimFact.bind(it as JsonObject, source, quote) }
            if (facts.any { it == null }) return@candidate null
            val bound = ResearchClaim(claim, source.id, quote, questionId = row.text("questionId"), exactQuoteVerified = source.paperId.isBlank(), facts = facts.filterNotNull(), sourceVersion = if (bindNewCapture) capturedResearchVersion(source) else row.text("sourceVersion"), passageHash = if (bindNewCapture) researchHash(source.passage) else row.text("passageHash"), locator = if (bindNewCapture) "${source.location.take(240)}; characters ${source.passage.indexOf(quote)}-${source.passage.indexOf(quote) + quote.length}" else row.text("locator").take(320), numericalFactBindingRequired = factBindingRequired)
            bound.takeIf { !factBindingRequired || researchQuantitiesBound(it) }
        }.firstOrNull()
}.distinctBy { listOf(it.text, it.quote, it.sourceId, it.sourceVersion) }

/** Bounded overlap flags likely copies; it never proves that publishers are independent. */
fun relatedResearchPassages(left: String, right: String): Boolean {
    fun shingles(text: String): Set<String> = Regex("[\\p{L}\\p{N}]+")
        .findAll(text.lowercase()).map { it.value }.take(1200).toList()
        .windowed(4).map { it.joinToString(" ") }.toSet()
    val a = shingles(left)
    val b = shingles(right)
    if (a.size < 20 || b.size < 20) return false
    return a.intersect(b).size.toDouble() / minOf(a.size, b.size) >= 0.85
}

/** Captures stay distinct; known shared work/text cannot inflate the distinct evidence target. */
fun Collection<ResearchSource>.readableWorkCount(): Int = ResearchSourceDiversity.observe(this).distinctEvidenceCount

/** Expiration invalidates dependent verification, never the entire saved corpus. */
internal fun ResearchSnapshot.withFreshEvidence(nowMillis: Long, maxAgeMillis: Long = researchFreshnessWindowMillis(task)): ResearchSnapshot {
    require(nowMillis >= 0 && maxAgeMillis >= 0)
    val expired = sources.filter { it.readable && (it.retrievedAt <= 0 || it.retrievedAt > nowMillis || nowMillis - it.retrievedAt > maxAgeMillis) }.map { it.id }.toSet()
    if (expired.isEmpty()) return this
    return copy(
        complete = false,
        reviewRecord = null,
        sources = sources.map { source ->
            if (source.id !in expired) return@map source
            val paper = source.paperId.isNotBlank()
            source.copy(
                status = if (paper) "Metadata only" else "Discovered",
                retrievalQuality = if (paper) "METADATA" else "LEAD",
                passage = "",
                fingerprint = "",
                contentFingerprint = "",
                retrievedAt = 0,
                versionId = "",
                bodyChunks = emptyList(),
                supportingExcerpts = emptyMap(),
                savedCharacters = 0,
                analyzedCharacters = 0,
                publicCapture = false,
                retrievalReceipt = "",
                readByProfiles = emptySet(),
                structuredFullText = false,
                sectionNames = emptySet(),
                captureTruncated = null
            )
        },
        claims = claims.map { claim ->
            if (claim.sourceId !in expired) return@map claim
            claim.copy(
                verdict = "Unreviewed",
                exactQuoteVerified = false,
                relevance = "Unknown",
                reviewedBy = "",
                reviewedSourceVersion = "",
                independentReview = false,
                reviewInvocationId = "",
                reviewProfileUid = "",
                counterEvidence = "",
                rationale = ""
            )
        },
        extractedSourceVersions = extractedSourceVersions.filterNot { key -> expired.any { key.startsWith("$it:") } }.toSet(),
        notes = (notes + "${expired.size} expired sources need refresh; other completed evidence is retained.").distinct()
    )
}

/** A review applies to an exact evidence revision and handoff, never all future claims. */
data class ResearchReviewRecord(val status: String, val corpusDigest: String, val inputHandoffDigest: String, val finalHandoff: String, val reviewerUid: String = "") {
    fun json() = buildJsonObject {
        put("version", 1)
        put("status", status)
        put("corpusDigest", corpusDigest)
        put("inputHandoffDigest", inputHandoffDigest)
        put("finalHandoff", finalHandoff)
        put("reviewerUid", reviewerUid)
    }
    companion object {
        fun parse(value: JsonObject): ResearchReviewRecord? = runCatching {
            require(value.number("version") == 1)
            val status = value.text("status").also { require(it in setOf("NOT_REQUESTED", "UNAVAILABLE", "PASSED", "REJECTED", "INCOMPLETE")) }
            val corpus = value.text("corpusDigest").also { require(it.matches(Regex("[0-9a-f]{64}"))) }
            val handoff = value.text("inputHandoffDigest").also { require(it.matches(Regex("[0-9a-f]{64}"))) }
            val final = value.text("finalHandoff").also { require(it.length <= 32768) }
            ResearchReviewRecord(status, corpus, handoff, final, value.text("reviewerUid").also { require(it.length <= 128) })
        }.getOrNull()
    }
}

fun ResearchSnapshot.evidenceRevisionDigest(): String {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    fun add(value: String) {
        digest.update(value.toByteArray(Charsets.UTF_8))
        digest.update(0.toByte())
    }
    add(task)
    questionPlan.forEach { add(it.json().toString()) }
    questions.forEach(::add)
    sources.sortedBy { it.id }.forEach { add(it.json().toString()) }
    claims.sortedWith(compareBy<ResearchClaim> { it.sourceId }.thenBy { it.text }.thenBy { it.quote }).forEach { add(it.json().toString()) }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

fun ResearchSnapshot.currentReviewRecord(): ResearchReviewRecord? = reviewRecord?.takeIf { it.corpusDigest == evidenceRevisionDigest() }

/** Explicit versions always win; only an unversioned legacy capture uses its exact body hash. */
fun capturedResearchVersion(source: ResearchSource): String = source.versionId.ifBlank { researchHash(source.passage) }
