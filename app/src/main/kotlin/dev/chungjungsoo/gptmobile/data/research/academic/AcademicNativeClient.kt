package dev.chungjungsoo.gptmobile.data.research.academic

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.agent.tool.SpecialUseAddress
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.research.SourceIdentity
import dev.chungjungsoo.gptmobile.data.research.researchDomainAllowed
import dev.chungjungsoo.gptmobile.data.research.researchHash
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.readAvailable
import java.io.File
import java.net.Proxy
import java.net.URI
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Dns
import org.jsoup.Jsoup
import org.jsoup.parser.Parser

internal data class AcademicSearchRequest(
    val query: String,
    val depth: Int,
    val maxResults: Int = 25,
    val page: Int = 1,
    val fromYear: Int? = null,
    val toYear: Int? = null,
    val reviewStatus: String = "any",
    val maxProviderCalls: Int = 3,
    val includeDomains: List<String> = emptyList(),
    val excludeDomains: List<String> = emptyList()
)

internal data class AcademicAccessPolicy(val included: List<String> = emptyList(), val excluded: List<String> = emptyList(), val providers: Set<String> = emptySet()) {
    fun allows(provider: String) = providers.isEmpty() || provider in providers
}

/** Fixed public origins, DNS-pinned connections, bounded bodies, durable quotas and no credentials. */
@Singleton
class AcademicNativeClient @Inject constructor(@param:ApplicationContext context: Context) {
    private val preferences = context.getSharedPreferences("academic-quotas-v1", Context.MODE_PRIVATE)
    private val evidenceDirectory = File(context.filesDir, "academic-evidence-v1")
    private val cursorDirectory = File(context.filesDir, "research-history")
    private val downloadDirectory = File(context.cacheDir, "academic-downloads")
    private val permits = CORE.associateWith { Semaphore(1) } + mapOf("opencitations" to Semaphore(1))
    private val global = Semaphore(8)
    private val sourcePermits = Array(64) { Semaphore(2) }
    private val snapshotMutex = Mutex()
    private val quotaLocks = ConcurrentHashMap<String, Mutex>()
    private val statuses = ConcurrentHashMap<String, AcademicProviderStatus>()
    private val telemetry = dev.chungjungsoo.gptmobile.data.research.telemetry.ResearchTelemetryStore(File(context.filesDir, "research-telemetry"))
    private val totals = dev.chungjungsoo.gptmobile.data.research.ResearchResultCache<String, Long>(30 * 60_000L, 64)
    private val cache = dev.chungjungsoo.gptmobile.data.research.ResearchResultCache<String, List<AcademicPaper>>(30 * 60_000L, 64, maxWeight = 8L * 1024 * 1024, weigh = { Json.encodeToString(it).toByteArray().size })
    private val connectivity = ResearchConnectivityGate.shared
    private val searchRotation = java.util.concurrent.atomic.AtomicInteger()
    private val papers = dev.chungjungsoo.gptmobile.data.research.ResearchResultCache<String, AcademicPaper>(30 * 60_000L, 1200, maxWeight = 4L * 1024 * 1024, weigh = { Json.encodeToString(it).toByteArray().size })
    private val transientEvidence = dev.chungjungsoo.gptmobile.data.research.ResearchResultCache<String, AcademicEvidence>(10 * 60_000L, 32, maxWeight = 4L * 1024 * 1024, weigh = { it.text.toByteArray().size + 2048 })
    private val cursors = ConcurrentHashMap<String, String>()
    private fun remember(paper: AcademicPaper): AcademicPaper {
        if (papers.size >= 1200) papers.keys.firstOrNull()?.let(papers::remove)
        papers[paper.paperId] = paper
        return paper
    }
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val http = HttpClient(OkHttp) {
        install(dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolStatisticsHttpPlugin)
        install(dev.chungjungsoo.gptmobile.data.network.PrivateExternalServiceGate)
        followRedirects = false
        install(HttpTimeout) {
            connectTimeoutMillis = dev.chungjungsoo.gptmobile.data.research.ResearchTimeouts.CONNECT_MS
            socketTimeoutMillis = dev.chungjungsoo.gptmobile.data.research.ResearchTimeouts.SOCKET_MS
            requestTimeoutMillis = dev.chungjungsoo.gptmobile.data.research.ResearchTimeouts.HTTP_ATTEMPT_MS
        }
        engine {
            dns = Dns { host ->
                Dns.SYSTEM.lookup(host).also { addresses ->
                    require(addresses.isNotEmpty() && addresses.none(SpecialUseAddress::isSpecialUse)) { "Academic endpoint resolved to a non-public address" }
                }
            }
            config {
                proxy(Proxy.NO_PROXY)
                followRedirects(false)
                followSslRedirects(false)
                retryOnConnectionFailure(false)
            }
        }
    }

    fun status(): List<AcademicProviderStatus> = (CORE + "opencitations").map { id ->
        val stats = telemetry.rollup(id)
        (statuses[id] ?: AcademicProviderStatus(id, "unknown", limitation = if (id == "arxiv") "Preprints; PDF reading requires an authorized PDF reader" else "Public metadata; provider limits and local policy are separate")).copy(requests = stats.attempts, successes = stats.successes, failures = stats.failures)
    }

    internal suspend fun search(request: AcademicSearchRequest, selection: MultiSearchResearchSelection, allowed: suspend () -> Boolean): AcademicSearchResult = coroutineScope {
        require(request.query.length in 1..500 && request.maxResults in 1..50 && request.page > 0)
        require(request.fromYear == null || request.toYear == null || request.fromYear <= request.toYear)
        val query = request.query.lowercase()
        val routed = when {
            dev.chungjungsoo.gptmobile.data.research.ResearchSubject.isBiomedical(query) -> listOf("pubmed", "europepmc", "openalex", "crossref")
            Regex("dataset|software|research data").containsMatchIn(query) -> listOf("datacite", "openalex", "crossref")
            Regex("gpu|npu|android|transformer|physics|learning|cryptograph|algorithm").containsMatchIn(query) -> listOf("arxiv", "openalex", "crossref")
            else -> listOf("openalex", "crossref", "datacite")
        }
        val rotation = Math.floorMod(searchRotation.getAndIncrement(), CORE.size)
        val rotated = CORE.drop(rotation) + CORE.take(rotation)
        val planned = (routed.take(if (routed.first() == "pubmed") 2 else 1) + rotated + routed).distinct()
            .filter { selection.enabledProviders.isEmpty() || it in selection.enabledProviders }.take(request.maxProviderCalls.coerceIn(1, CORE.size))
        val results = planned.map { provider ->
            async(Dispatchers.IO) {
                val receipt = UUID.randomUUID().toString()
                val key = researchHash("$provider|${request.copy(query = request.query.trim().replace(Regex("\\s+"), " "), maxProviderCalls = 1)}")
                var cacheHit = false
                var dispatched = false
                var providerTotal: Long? = totals[key]
                val started = System.nanoTime()
                try {
                    check(allowed()) { "permission_denied" }
                    currentCoroutineContext().ensureActive()
                    val reuse = dev.chungjungsoo.gptmobile.data.agent.researchCaptureCachingAllowed()
                    val saved = if (reuse) cache[key] else null
                    cacheHit = saved != null
                    val papers = saved ?: permits.getValue(provider).withPermit {
                        (if (reuse) cache[key] else null)?.let {
                            cacheHit = true
                            return@withPermit it
                        }
                        run {
                            reserve(provider, allowed)
                            check(allowed()) { "permission_denied" }
                            dispatched = true
                            val body = fetch(searchUrl(provider, request), request.includeDomains, request.excludeDomains, allowed, provider).first
                            if (provider == "pubmed") {
                                val page = dev.chungjungsoo.gptmobile.data.research.engines.PubMedEngineAdapter.parsePage(body)
                                providerTotal = page.total
                                totals[key] = page.total
                                val records = if (page.ids.isEmpty()) {
                                    emptyList()
                                } else {
                                    reserve(provider, allowed)
                                    val xml = fetch(dev.chungjungsoo.gptmobile.data.research.engines.PubMedEngineAdapter.fetchUrl(page.ids), request.includeDomains, request.excludeDomains, allowed, provider).first
                                    dev.chungjungsoo.gptmobile.data.research.engines.PubMedEngineAdapter.parseRecords(xml).filter { it.identifiers["pmid"] in page.ids }.map { observeAcademicPublicationStatus(it, provider, receipt, System.currentTimeMillis()) }
                                }
                                cache[key] = records
                                records
                            } else {
                                if (provider == "europepmc") {
                                    val cursor = json.parseToJsonElement(body).jsonObject.string("nextCursorMark")
                                    if (cursor.isNotBlank()) {
                                        if (cursors.size >= 192) cursors.keys.firstOrNull()?.let(cursors::remove)
                                        check(cursor != loadCursor(provider, request) || parseSearch(provider, body).isEmpty()) { "Provider returned a repeated cursor; refine the query" }
                                        saveCursor(provider, request, request.page + 1, cursor)
                                    }
                                }
                                parseSearch(provider, body).map { observeAcademicPublicationStatus(it, provider, receipt, System.currentTimeMillis()) }.also { cache[key] = it }
                            }
                        }
                    }
                    val filtered = papers.filter { paper ->
                        researchDomainAllowed(paper.openAccessUrl?.takeIf(String::isNotBlank) ?: paper.canonicalUrl, request.includeDomains, request.excludeDomains) &&
                            (request.fromYear == null || paper.year?.let { it >= request.fromYear } == true) &&
                            (request.toYear == null || paper.year?.let { it <= request.toYear } == true) &&
                            (request.reviewStatus == "any" || paper.reviewStatus == request.reviewStatus)
                    }.map { remember(it.copy(sourceProviders = listOf(provider), providerReceipts = (it.providerReceipts + receipt).distinct())) }
                    currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.research.AcademicDiscoveryObserver]?.accept?.invoke(
                        filtered.map { json.encodeToJsonElement(AcademicPaper.serializer(), it).jsonObject }
                    )
                    val state = AcademicProviderStatus(
                        provider,
                        if (providerTotal != null && providerTotal!! > 10_000) {
                            "partial"
                        } else if (filtered.isEmpty()) {
                            "empty"
                        } else {
                            "success"
                        },
                        filtered.size,
                        cacheHit,
                        receiptId = receipt,
                        totalMatches = providerTotal,
                        limitation = if (providerTotal != null && providerTotal!! > 10_000) "Partial coverage: $providerTotal PubMed matches; only the first 10,000 are retrievable. Refine or partition the query." else null
                    )
                    statuses[provider] = state
                    telemetry.record(dev.chungjungsoo.gptmobile.data.research.telemetry.ResearchAttempt(receipt, provider, "search", System.currentTimeMillis(), outcome = if (filtered.isEmpty()) "EMPTY" else "SUCCESS", cacheHit = cacheHit, dispatched = dispatched, durationMs = (System.nanoTime() - started) / 1_000_000))
                    filtered to state
                } catch (cancelled: CancellationException) {
                    telemetry.record(dev.chungjungsoo.gptmobile.data.research.telemetry.ResearchAttempt(receipt, provider, "search", System.currentTimeMillis(), outcome = "CANCELLED", dispatched = dispatched, cacheHit = cacheHit, durationMs = (System.nanoTime() - started) / 1_000_000))
                    throw cancelled
                } catch (failure: Exception) {
                    telemetry.record(dev.chungjungsoo.gptmobile.data.research.telemetry.ResearchAttempt(receipt, provider, "search", System.currentTimeMillis(), outcome = "FAILED", dispatched = dispatched, cacheHit = cacheHit, durationMs = (System.nanoTime() - started) / 1_000_000))
                    val state = AcademicProviderStatus(
                        provider,
                        when {
                            failure is AcademicHttpFailure && failure.status == 429 -> "rate_limited"
                            failure is AcademicHttpFailure && failure.status in setOf(401, 403) -> "authentication_required"
                            failure.message == "local_daily_policy" -> "local_policy_limit"
                            failure.message == "network_recovery" -> "waiting_for_network"
                            failure.message == "permission_denied" -> "permission_denied"
                            else -> "unavailable"
                        },
                        retryAtMs = (failure as? AcademicHttpFailure)?.retryAtMs,
                        limitation = failure.message?.take(180),
                        receiptId = receipt
                    )
                    statuses[provider] = state
                    emptyList<AcademicPaper>() to state
                }
            }
        }.awaitAll()
        val merged = applyAcademicPublicationUpdates(mergeAcademicPapers(results.flatMap { it.first })).map(::remember)
        val states = results.map { it.second }
        AcademicSearchResult(
            searchId = UUID.randomUUID().toString(),
            query = request.query,
            status = if (states.isNotEmpty() && states.all { it.state in setOf("success", "empty") }) "complete" else "partial",
            papers = merged.take(request.maxResults),
            providers = states,
            truncated = merged.size > request.maxResults || results.any { it.first.size >= minOf(request.maxResults, 20) },
            nextCursor = (request.page + 1).toString().takeIf { request.page < Int.MAX_VALUE && results.any { it.first.size >= minOf(request.maxResults, 20) } }
        )
    }

    internal suspend fun getPaper(identifier: String, allowed: suspend () -> Boolean, policy: AcademicAccessPolicy = AcademicAccessPolicy(), refresh: Boolean = false): AcademicPaper? = withContext(Dispatchers.IO) {
        check(allowed()) { "permission_denied" }
        val doi = SourceIdentity.normalizeDoi(identifier.removePrefix("doi:"))
        val reuse = !refresh && dev.chungjungsoo.gptmobile.data.agent.researchCaptureCachingAllowed()
        (
            (if (reuse) papers[if (doi.isNotBlank()) "doi:$doi" else identifier] else null) ?: papers.values.takeIf { reuse }?.firstOrNull { cached ->
                cached.identifiers["pmcid"] == identifier.removePrefix("pmcid:").uppercase() ||
                    cached.identifiers["pmid"] == identifier.removePrefix("pmid:")
            }
            )?.let { saved ->
            require(researchDomainAllowed(saved.openAccessUrl?.takeIf(String::isNotBlank) ?: saved.canonicalUrl, policy.included, policy.excluded)) { "Paper domain is excluded" }
            require(saved.sourceProviders.any(policy::allows)) { "Academic provider disabled" }
            return@withContext saved
        }
        if (doi.isNotEmpty()) {
            val provider = "crossref"
            require(policy.allows(provider)) { "Academic provider disabled" }
            return@withContext permits.getValue(provider).withPermit {
                reserve(provider, allowed)
                val obj = json.parseToJsonElement(fetch("https://api.crossref.org/works/${encode(doi)}", policy.included, policy.excluded, allowed, provider).first).jsonObject
                remember(observeAcademicPublicationStatus(crossref(obj["message"]!!.jsonObject).copy(sourceProviders = listOf(provider)), provider, UUID.randomUUID().toString(), System.currentTimeMillis()))
            }
        }
        val arxiv = identifier.removePrefix("arxiv:").substringAfter("arxiv.org/abs/", identifier.removePrefix("arxiv:")).substringAfter("arxiv.org/pdf/").removeSuffix(".pdf")
        if (arxiv.matches(Regex("(?:[0-9]{4}\\.[0-9]{4,5}|[a-z-]+/[0-9]{7})(?:v[0-9]+)?"))) {
            require(policy.allows("arxiv")) { "Academic provider disabled" }
            return@withContext permits.getValue("arxiv").withPermit {
                reserve("arxiv", allowed)
                parseSearch("arxiv", fetch("https://export.arxiv.org/api/query?id_list=${encode(arxiv)}", policy.included, policy.excluded, allowed, "arxiv").first).firstOrNull()?.let { observeAcademicPublicationStatus(it.copy(sourceProviders = listOf("arxiv")), "arxiv", UUID.randomUUID().toString(), System.currentTimeMillis()) }?.let(::remember)
            }
        }
        val pmcid = identifier.removePrefix("pmcid:").uppercase()
        val pmid = identifier.removePrefix("pmid:")
        require(pmcid.matches(Regex("PMC[0-9]+")) || pmid.matches(Regex("[0-9]{1,12}"))) { "Native lookup supports DOI, arXiv, PMID and PMCID. Use the gateway for other identifiers." }
        if (pmid.matches(Regex("[0-9]{1,12}")) && policy.allows("pubmed")) {
            return@withContext permits.getValue("pubmed").withPermit {
                reserve("pubmed", allowed)
                val xml = fetch(dev.chungjungsoo.gptmobile.data.research.engines.PubMedEngineAdapter.fetchUrl(listOf(pmid)), policy.included, policy.excluded, allowed, "pubmed").first
                dev.chungjungsoo.gptmobile.data.research.engines.PubMedEngineAdapter.parseRecords(xml).firstOrNull { it.identifiers["pmid"] == pmid }?.let { observeAcademicPublicationStatus(it.copy(sourceProviders = listOf("pubmed")), "pubmed", UUID.randomUUID().toString(), System.currentTimeMillis()) }?.let(::remember)
            }
        }
        val query = if (pmcid.startsWith("PMC")) "EXT_ID:$pmcid" else "EXT_ID:$pmid AND SRC:MED"
        require(policy.allows("europepmc")) { "Academic provider disabled" }
        return@withContext search(AcademicSearchRequest(query, 20, 1, includeDomains = policy.included, excludeDomains = policy.excluded), MultiSearchResearchSelection(true, 20, enabledProviders = setOf("europepmc")), allowed).papers.firstOrNull()
    }

    internal suspend fun read(paper: AcademicPaper, allowed: suspend () -> Boolean, policy: AcademicAccessPolicy = AcademicAccessPolicy(), persistent: Boolean = true, maxTextCharacters: Int = 24000, targetedCrawl: Boolean = false): AcademicEvidence = withContext(Dispatchers.IO) {
        check(allowed()) { "permission_denied" }
        fun recorded(evidence: AcademicEvidence): AcademicEvidence {
            telemetry.record(
                dev.chungjungsoo.gptmobile.data.research.telemetry.ResearchAttempt(
                    UUID.randomUUID().toString(),
                    paper.sourceProviders.firstOrNull() ?: "academic-reader",
                    "read",
                    System.currentTimeMillis(),
                    outcome = if (evidence.retrievalStatus in setOf("read", "partially_read")) "SUCCESS" else "EMPTY"
                )
            )
            return evidence
        }
        try {
            val pmc = paper.identifiers["pmcid"].orEmpty()
            val arxiv = paper.identifiers["arxiv"].orEmpty()
            val url = when {
                pmc.matches(Regex("PMC[0-9]+")) -> "https://www.ebi.ac.uk/europepmc/webservices/rest/$pmc/fullTextXML"
                arxiv.isNotBlank() -> "https://arxiv.org/html/$arxiv"
                else -> academicHtmlAlternative(paper.openAccessUrl.orEmpty().ifBlank { if (targetedCrawl) paper.canonicalUrl else "" })
            }
            if (url.isBlank() && paper.abstract.isNotBlank()) {
                val evidence = AcademicEvidence(paper.paperId, paper.versionId + ":abstract:" + researchHash(paper.abstract), paper.canonicalUrl, paper.observedAtMillis ?: 0L, researchHash(paper.abstract), paper.abstract, "abstract_only", section = "Provider abstract", providerReceipts = paper.providerReceipts)
                check(allowed()) { "permission_denied" }
                if (persistent) save(evidence) else transientEvidence[researchHash("${evidence.paperId}|${evidence.versionId}")] = evidence
                return@withContext recorded(evidence)
            }
            if (url.isBlank()) return@withContext recorded(AcademicEvidence(paper.paperId, paper.versionId, paper.canonicalUrl, System.currentTimeMillis(), "", "", "metadata_only"))
            if (url.substringBefore('?').endsWith(".pdf", true)) return@withContext recorded(AcademicEvidence(paper.paperId, paper.versionId, url, System.currentTimeMillis(), "", "", "pdf_unsupported_without_gateway"))
            val provider = if (pmc.isNotBlank()) {
                "europepmc"
            } else if (arxiv.isNotBlank()) {
                "arxiv"
            } else {
                paper.sourceProviders.firstOrNull() ?: "crossref"
            }
            require(provider == "source-url" || policy.allows(provider)) { "Academic provider disabled" }
            val readerIdentity = if (pmc.isNotBlank() || arxiv.isNotBlank()) provider else "source:${URI(url).host.orEmpty().lowercase()}"
            val readerPermit = permits[readerIdentity] ?: sourcePermits[(readerIdentity.hashCode() and Int.MAX_VALUE) % sourcePermits.size]
            var body = readerPermit.withPermit {
                reserve(readerIdentity, allowed)
                fetch(url, policy.included, policy.excluded, allowed, readerIdentity, sourceDocument = pmc.isBlank())
            }
            if (body.second.contains("pdf", true) || body.first.startsWith("%PDF")) return@withContext recorded(AcademicEvidence(paper.paperId, paper.versionId, url, System.currentTimeMillis(), "", "", "pdf_unsupported_without_gateway"))
            var sourceUrl = url
            if (targetedCrawl && pmc.isBlank() && arxiv.isBlank()) {
                for (candidate in targetedArticleLinks(body.first, url, paper.doi)) {
                    check(allowed()) { "permission_denied" }
                    val followed = readerPermit.withPermit {
                        reserve(readerIdentity, allowed)
                        fetch(candidate, policy.included, policy.excluded, allowed, readerIdentity, sourceDocument = true)
                    }
                    if (followed.second.contains("pdf", true) || followed.first.startsWith("%PDF")) continue
                    val doc = Jsoup.parse(followed.first)
                    val declaredDoi = doc.selectFirst("meta[name=citation_doi]")?.attr("content").orEmpty()
                    if (declaredDoi.isNotBlank() && paper.doi.isNotBlank() && SourceIdentity.normalizeDoi(declaredDoi) != SourceIdentity.normalizeDoi(paper.doi)) continue
                    if (Regex("(?i)verify you are human|access denied|captcha").containsMatchIn(doc.text().take(4000))) break
                    if ((doc.selectFirst("article") ?: doc.selectFirst("main"))?.text().orEmpty().length >= 500) {
                        body = followed
                        sourceUrl = candidate
                        break
                    }
                }
            }
            val document = dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkGate.run("academic_parse") { Jsoup.parse(body.first, "", if (pmc.isNotBlank()) Parser.xmlParser() else Parser.htmlParser()) }
            document.select("script,style,nav,form,header,footer").remove()
            val article = if (pmc.isNotBlank()) document.selectFirst("body") else document.selectFirst("article") ?: document.selectFirst("main") ?: document.selectFirst(".ltx_document")
            // Jsoup's text() folds block boundaries. Preserve real section headings for
            // extraction while keeping the same normalized prose for quote verification.
            val documentHash = researchHash(body.first)
            val boundary = "§" + documentHash.take(24) + "§"
            article?.select("sec > title, h1, h2, h3, h4, h5, h6")?.forEach { heading ->
                heading.before(org.jsoup.nodes.TextNode(boundary))
                heading.after(org.jsoup.nodes.TextNode(boundary))
            }
            val abstract = if (pmc.isNotBlank()) document.selectFirst("front article-meta abstract")?.text().orEmpty() else ""
            val prose = article?.text().orEmpty().replace(boundary, "\n").trim()
            val fullText = if (abstract.isNotBlank() && prose.isNotBlank() && abstract !in prose) "Abstract\n$abstract\n$prose" else prose
            val challenge = Regex("(?i)verify you are human|enable javascript and cookies|access denied|captcha").containsMatchIn(fullText.take(1000))
            val text = fullText.take(maxTextCharacters.coerceIn(24000, 240000)).trimEnd { it.isHighSurrogate() }
            val admission = dev.chungjungsoo.gptmobile.data.research.SourceContentValidator.validate(text, url = sourceUrl)
            val capturedHash = researchHash(text)
            val evidence = AcademicEvidence(
                paper.paperId, paper.versionId + ":" + researchHash(documentHash + capturedHash), sourceUrl, System.currentTimeMillis(), capturedHash, text,
                if (challenge || !admission.usable) {
                    "unavailable"
                } else if (fullText.length > text.length) {
                    "partially_read"
                } else {
                    "read"
                },
                contentLicense = paper.contentLicense, providerReceipts = paper.providerReceipts, canonicalUrl = paper.canonicalUrl,
                structuredFullText = pmc.isNotBlank() && document.selectFirst("article > body") != null && fullText.length == text.length && !challenge,
                sectionNames = if (pmc.isNotBlank() && fullText.length == text.length) document.select("body sec > title").map { it.text().lowercase() }.toSet() else emptySet(),
                declaredFigures = if (pmc.isNotBlank()) document.select("body fig").size else null,
                declaredSupplements = if (pmc.isNotBlank()) document.select("supplementary-material").size else null,
                declaredTables = if (pmc.isNotBlank()) document.select("body table-wrap").size else null
            )
            if (evidence.retrievalStatus in setOf("read", "partially_read")) {
                if (persistent) {
                    save(evidence)
                } else {
                    val runtime = Runtime.getRuntime()
                    if (runtime.maxMemory() - runtime.totalMemory() + runtime.freeMemory() < 16L * 1024 * 1024) throw dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkDeferred("JAVA_HEAP_PRESSURE: academic_read")
                    transientEvidence[researchHash("${evidence.paperId}|${evidence.versionId}")] = evidence
                }
            }
            return@withContext recorded(evidence)
        } catch (cancelled: CancellationException) {
            telemetry.record(dev.chungjungsoo.gptmobile.data.research.telemetry.ResearchAttempt(UUID.randomUUID().toString(), paper.sourceProviders.firstOrNull() ?: "academic-reader", "read", System.currentTimeMillis(), outcome = "CANCELLED"))
            throw cancelled
        } catch (failure: Exception) {
            telemetry.record(dev.chungjungsoo.gptmobile.data.research.telemetry.ResearchAttempt(UUID.randomUUID().toString(), paper.sourceProviders.firstOrNull() ?: "academic-reader", "read", System.currentTimeMillis(), outcome = "FAILED"))
            throw failure
        }
    }

    internal suspend fun citations(doi: String, direction: String, allowed: suspend () -> Boolean, policy: AcademicAccessPolicy = AcademicAccessPolicy()): JsonObject = withContext(Dispatchers.IO) {
        val normalized = SourceIdentity.normalizeDoi(doi.removePrefix("doi:"))
        require(normalized.isNotEmpty() && direction in setOf("references", "citations"))
        require(policy.allows("opencitations")) { "Academic provider disabled" }
        return@withContext permits.getValue("opencitations").withPermit {
            reserve("opencitations", allowed)
            val rows = json.parseToJsonElement(fetch("https://api.opencitations.net/index/v2/$direction/doi:${encode(normalized)}", policy.included, policy.excluded, allowed, "opencitations").first).jsonArray
            buildJsonObject {
                put("provider", "opencitations")
                put("direction", direction)
                put("edges", JsonArray(rows.take(30)))
                put("truncated", rows.size > 30)
                put("relation", "citation_edge_not_claim_support")
            }
        }
    }

    internal suspend fun evidence(paperId: String, versionId: String): AcademicEvidence? = withContext(Dispatchers.IO) {
        val identity = researchHash("$paperId|$versionId")
        transientEvidence[identity]?.let { return@withContext it }
        val file = File(evidenceDirectory, "$identity.json")
        if (!file.isFile || file.length() > 1024 * 1024) return@withContext null
        dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkGate.run("academic_evidence") {
            runCatching {
                val metadata = json.decodeFromString<AcademicEvidence>(file.readText())
                require(metadata.paperId == paperId && metadata.versionId == versionId)
                val text = metadata.bodyReference?.let { name ->
                    require(name.matches(Regex("[a-f0-9]{64}\\.body")))
                    val body = File(evidenceDirectory, name)
                    require(body.length() <= 1024 * 1024)
                    body.readText()
                } ?: metadata.text
                require(researchHash(text) == metadata.textHash)
                metadata.copy(text = text).also { transientEvidence[identity] = it }
            }.getOrNull()
        }
    }
    private suspend fun save(evidence: AcademicEvidence) = snapshotMutex.withLock {
        withContext(Dispatchers.IO) {
            require(evidence.textHash == researchHash(evidence.text))
            evidenceDirectory.mkdirs()
            val bytes = evidence.text.toByteArray()
            require(bytes.size <= 1024 * 1024)
            check(evidenceDirectory.usableSpace >= bytes.size + 8L * 1024 * 1024) { "Paused for device resources: insufficient storage" }
            fun atomic(file: File, content: ByteArray) {
                val target = android.util.AtomicFile(file)
                val output = target.startWrite()
                try {
                    output.write(content)
                    target.finishWrite(output)
                } catch (failure: Throwable) {
                    target.failWrite(output)
                    throw failure
                }
            }
            val body = evidence.textHash + ".body"
            atomic(File(evidenceDirectory, body), bytes)
            val identity = researchHash("${evidence.paperId}|${evidence.versionId}")
            atomic(File(evidenceDirectory, "$identity.json"), json.encodeToString(evidence.copy(text = "", bodyReference = body)).toByteArray())
            val records = evidenceDirectory.listFiles { entry -> entry.extension == "json" }.orEmpty().sortedBy { it.lastModified() }
            var total = evidenceDirectory.listFiles().orEmpty().sumOf { it.length() }
            var count = records.size
            val references = if (total > 64L * 1024 * 1024) {
                records.associateWith { entry -> runCatching { json.decodeFromString<AcademicEvidence>(entry.readText()).bodyReference }.getOrNull() }
            } else {
                emptyMap()
            }
            val users = references.values.filterNotNull().groupingBy { it }.eachCount().toMutableMap()
            for (record in records) {
                if (total <= 64L * 1024 * 1024 && count <= 256) break
                if (record.name == "$identity.json") continue
                val size = record.length()
                if (record.delete()) {
                    total -= size
                    count--
                    val ref = references[record] ?: continue
                    val left = users.getValue(ref) - 1
                    users[ref] = left
                    if (left == 0 && ref.matches(Regex("[a-f0-9]{64}\\.body"))) {
                        val file = File(evidenceDirectory, ref)
                        val length = file.length()
                        if (file.delete()) total -= length
                    }
                }
            }
            val liveBodies = evidenceDirectory.listFiles { entry -> entry.extension == "json" }.orEmpty().mapNotNull { entry -> runCatching { json.decodeFromString<AcademicEvidence>(entry.readText()).bodyReference }.getOrNull() }.toSet()
            evidenceDirectory.listFiles { entry -> entry.extension == "body" && entry.name !in liveBodies }.orEmpty().forEach { it.delete() }
        }
    }

    private suspend fun reserve(provider: String, allowed: suspend () -> Boolean) = quotaLocks.computeIfAbsent(provider) { Mutex() }.withLock {
        reserveLocked(provider, allowed)
    }

    private suspend fun reserveLocked(provider: String, allowed: suspend () -> Boolean) {
        check(allowed()) { "permission_denied" }
        val now = System.currentTimeMillis()
        check(!preferences.getBoolean("$provider:authBlocked", false)) { "authentication_blocked_retest_required" }
        val cooldown = preferences.getLong("$provider:cooldown", 0)
        if (cooldown > now) throw AcademicHttpFailure(429, cooldown)
        val spacing = when (provider) {
            "arxiv", "opencitations" -> 3000
            "datacite" -> 5000
            else -> 1000
        }
        delay((preferences.getLong("$provider:last", 0) + spacing - now).coerceIn(0, spacing.toLong()))
        check(allowed()) { "permission_denied" }
        currentCoroutineContext().ensureActive()
        val day = System.currentTimeMillis() / 86_400_000
        val count = if (preferences.getLong("$provider:day", -1) == day) preferences.getInt("$provider:count", 0) else 0
        val maximum = if (provider == "openalex") 50 else 500
        check(count < maximum) { "local_daily_policy" }
        withContext(Dispatchers.IO) { check(preferences.edit().putLong("$provider:day", day).putInt("$provider:count", count + 1).putLong("$provider:last", System.currentTimeMillis()).commit()) }
    }

    private suspend fun fetch(url: String, included: List<String> = emptyList(), excluded: List<String> = emptyList(), allowed: suspend () -> Boolean, provider: String, sourceDocument: Boolean = false): Pair<String, String> {
        var last: Exception? = null
        repeat(3) { attempt ->
            try {
                if (!connectivity.available(URI(url).host)) throw AcademicNetworkRecovery()
                if (attempt > 0) reserve(provider, allowed)
                return fetchOnce(url, included, excluded, allowed, provider, sourceDocument)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (failure is AcademicNetworkRecovery) throw failure
                if (!connectivity.available(URI(url).host)) throw AcademicNetworkRecovery(failure)
                val retryable = (failure is AcademicHttpFailure && failure.status in 500..599) || failure is java.io.IOException || failure is io.ktor.client.plugins.HttpRequestTimeoutException
                if (!retryable || attempt == 2) throw failure
                last = failure
                delay(250L * (attempt + 1) + kotlin.random.Random.nextLong(100))
            }
        }
        throw checkNotNull(last)
    }

    private suspend fun fetchOnce(url: String, included: List<String> = emptyList(), excluded: List<String> = emptyList(), allowed: suspend () -> Boolean, provider: String, sourceDocument: Boolean = false): Pair<String, String> = global.withPermit {
        var target = url
        val visited = mutableListOf<String>()
        repeat(4) {
            if (target in visited) throw AcademicRedirectFailure(visited + target)
            visited += target
            check(allowed()) { "permission_denied" }
            currentCoroutineContext().ensureActive()
            val uri = URI(target)
            require(uri.scheme == "https" && uri.host != null && (sourceDocument || uri.host in HOSTS) && uri.userInfo == null && uri.port in setOf(-1, 443) && (!sourceDocument || researchDomainAllowed(target, included, excluded))) { "Academic host is not permitted" }
            AcademicServiceLimiter.shared.await(uri.host, allowed)
            val boundBudget = currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.tool.AcademicRequestBudgetContext]?.budget
            val operation = currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.tool.AcademicRequestBudgetContext]?.operation
            val lane = when {
                operation == "search_papers" -> dev.chungjungsoo.gptmobile.data.agent.ResearchRunLedger.AcquisitionLane.SEARCH
                sourceDocument || uri.path.endsWith("fullTextXML") || operation == "read_paper" -> dev.chungjungsoo.gptmobile.data.agent.ResearchRunLedger.AcquisitionLane.READ
                else -> dev.chungjungsoo.gptmobile.data.agent.ResearchRunLedger.AcquisitionLane.METADATA
            }
            var redirect: String? = null
            val started = System.nanoTime()
            val eventId = UUID.randomUUID().toString()
            var responseCode: Int? = null
            var successful = false
            val lease = connectivity.acquire(uri.host) ?: throw AcademicNetworkRecovery()
            val combinedAttempt = try {
                dev.chungjungsoo.gptmobile.data.agent.CombinedAcquisitionBoundary.reserve("academic-http:$eventId", 1, freePublicEndpoint = true)
            } catch (failure: Throwable) {
                connectivity.release(lease)
                throw failure
            }
            var networkStarted = false
            val result = try {
                boundBudget?.reserve("http_request", lane = lane)
                dev.chungjungsoo.gptmobile.data.agent.withResearchAcquisitionPermit(target) {
                    currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.ResearchAcquisitionContext]?.root?.reserveAcquisition(page = lane == dev.chungjungsoo.gptmobile.data.agent.ResearchRunLedger.AcquisitionLane.READ)
                    networkStarted = true
                    http.prepareGet(target) {
                        header("User-Agent", "GPTMobileAcademic/1 (keyless public research)")
                        timeout { requestTimeoutMillis = if (sourceDocument || uri.path.endsWith("fullTextXML")) 30_000 else 20_000 }
                    }.execute { response ->
                        responseCode = response.status.value
                        connectivity.success(uri.host)
                        if (response.status.value in 300..399) {
                            redirect = uri.resolve(response.headers["Location"] ?: error("Missing redirect target")).toString()
                            return@execute null
                        }
                        if (response.status.value == 429) {
                            val retry = response.headers["Retry-After"]
                            val now = System.currentTimeMillis()
                            val duration = dev.chungjungsoo.gptmobile.data.network.ProviderRetryPolicy.retryAfterMillis(retry.orEmpty(), now) ?: 60_000
                            val until = dev.chungjungsoo.gptmobile.data.network.ProviderRetryPolicy.deadlineMillis(now, duration)
                            withContext(Dispatchers.IO) { preferences.edit().putLong("$provider:cooldown", until).commit() }
                            throw AcademicHttpFailure(429, until, target)
                        }
                        if (response.status.value == 401) {
                            withContext(Dispatchers.IO) { preferences.edit().putBoolean("$provider:authBlocked", true).commit() }
                        }
                        if (response.status.value !in 200..299) throw AcademicHttpFailure(response.status.value, sourceUrl = target)
                        val stream = response.bodyAsChannel()
                        check(downloadDirectory.mkdirs() || downloadDirectory.isDirectory)
                        check(downloadDirectory.usableSpace >= 8L * 1024 * 1024) { "Insufficient space for academic reading" }
                        val download = File.createTempFile("academic-", ".body", downloadDirectory)
                        try {
                            val buffer = ByteArray(8192)
                            var size = 0
                            download.outputStream().use { output ->
                                while (true) {
                                    check(allowed()) { "permission_denied" }
                                    val read = stream.readAvailable(buffer)
                                    if (read < 0) break
                                    require(size + read <= 2 * 1024 * 1024) { "Academic response exceeds 2 MiB" }
                                    boundBudget?.chargeBytes(read)
                                    output.write(buffer, 0, read)
                                    size += read
                                }
                            }
                            successful = true
                            dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkGate.run("academic_body") { download.readText(Charsets.UTF_8) } to response.headers["Content-Type"].orEmpty()
                        } finally {
                            stream.cancel(null)
                            download.delete()
                        }
                    }
                }
            } catch (failure: Exception) {
                connectivity.failed(uri.host, failure)
                throw failure
            } finally {
                connectivity.release(lease)
                combinedAttempt?.finish(
                    if (!networkStarted) {
                        0
                    } else if (responseCode != null) {
                        1
                    } else {
                        null
                    },
                    networkStarted
                )
                telemetry.record(
                    dev.chungjungsoo.gptmobile.data.research.telemetry.ResearchAttempt(
                        eventId = eventId,
                        engineId = provider,
                        operation = if (sourceDocument) "transport_read" else "transport_lookup",
                        recordedAt = System.currentTimeMillis(),
                        durationMs = (System.nanoTime() - started) / 1_000_000,
                        outcome = if (!currentCoroutineContext().isActive) {
                            "TRANSPORT_CANCELLED"
                        } else if (responseCode?.let { it in 300..399 } == true) {
                            "REDIRECT"
                        } else if (successful) {
                            "TRANSPORT_SUCCESS"
                        } else {
                            "TRANSPORT_FAILED"
                        },
                        httpCode = responseCode
                    )
                )
            }
            if (result != null) return@withPermit result
            target = checkNotNull(redirect)
        }
        throw AcademicRedirectFailure(visited)
    }

    private suspend fun saveCursor(provider: String, request: AcademicSearchRequest, page: Int, token: String) {
        val key = cursorKey(provider, request, page)
        if (cursors.size >= 256) cursors.keys.firstOrNull()?.let(cursors::remove)
        cursors[key] = token
        val scope = currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.tool.AcademicRequestBudgetContext] ?: return
        if (!scope.persistent || scope.runKey.isBlank()) return
        withContext(Dispatchers.IO) {
            check(cursorDirectory.mkdirs() || cursorDirectory.isDirectory)
            val atomic = android.util.AtomicFile(File(cursorDirectory, researchHash("${scope.runKey}:$key") + ".cursor"))
            val output = atomic.startWrite()
            try {
                output.write(
                    buildJsonObject {
                        put("chatId", scope.runKey.substringBefore(':').toIntOrNull() ?: 0)
                        put("key", key)
                        put("token", token)
                    }.toString().toByteArray()
                )
                atomic.finishWrite(output)
            } catch (error: Exception) {
                atomic.failWrite(output)
                throw error
            }
        }
    }

    private suspend fun loadCursor(provider: String, request: AcademicSearchRequest): String? {
        if (request.page == 1) return "*"
        val key = cursorKey(provider, request, request.page)
        cursors[key]?.let { return it }
        val scope = currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.tool.AcademicRequestBudgetContext] ?: return null
        if (!scope.persistent || scope.runKey.isBlank()) return null
        return withContext(Dispatchers.IO) {
            val file = File(cursorDirectory, researchHash("${scope.runKey}:$key") + ".cursor")
            if (!file.isFile || file.length() !in 1..64 * 1024) {
                null
            } else {
                val value = Json.parseToJsonElement(android.util.AtomicFile(file).openRead().use { it.readBytes() }.decodeToString()).jsonObject
                check(value.string("key") == key)
                value.string("token").takeIf { it.length in 1..4096 }
            }
        }
    }

    private suspend fun cursorKey(provider: String, request: AcademicSearchRequest, page: Int): String {
        val owner = currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.tool.AcademicRequestBudgetContext]?.runKey.orEmpty()
        return researchHash("cursor-v2|$provider|$owner|${request.copy(page = 1, maxProviderCalls = 1)}") + ":$page"
    }
    private suspend fun searchUrl(provider: String, request: AcademicSearchRequest): String {
        val query = encode(request.query)
        val limit = minOf(request.maxResults, 20)
        val page = request.page
        val offset = Math.multiplyExact(page.toLong() - 1, limit.toLong())
        return when (provider) {
            "openalex" -> "https://api.openalex.org/works?search=$query&per-page=$limit&page=$page"
            "crossref" -> "https://api.crossref.org/works?query.bibliographic=$query&rows=$limit&offset=$offset"
            "arxiv" -> "https://export.arxiv.org/api/query?search_query=${encode(arxivQuery(request.query))}&start=$offset&max_results=$limit"
            "pubmed" -> dev.chungjungsoo.gptmobile.data.research.engines.PubMedEngineAdapter.searchUrl(request)
            "europepmc" -> {
                val cursor = loadCursor(provider, request) ?: error("Cursor unavailable; resume requires the saved provider checkpoint")
                val translated = request.query + if (request.fromYear != null || request.toYear != null) " AND FIRST_PDATE:[${request.fromYear ?: 1800}-01-01 TO ${request.toYear ?: 3000}-12-31]" else ""
                "https://www.ebi.ac.uk/europepmc/webservices/rest/search?query=${encode(translated)}&format=json&resultType=core&pageSize=$limit&cursorMark=${encode(cursor)}"
            }
            "datacite" -> "https://api.datacite.org/dois?query=$query&page%5Bsize%5D=$limit&page%5Bnumber%5D=$page"
            else -> error("Provider is not in the native allowlist")
        }
    }

    internal fun parseSearch(provider: String, body: String): List<AcademicPaper> {
        if (provider == "pubmed") return dev.chungjungsoo.gptmobile.data.research.engines.PubMedEngineAdapter.parseRecords(body)
        if (provider == "arxiv") {
            return Jsoup.parse(body, "", Parser.xmlParser()).select("entry").map { item ->
                val id = item.selectFirst("id")?.text().orEmpty().substringAfter("/abs/")
                val url = "https://arxiv.org/abs/$id"
                AcademicPaper(
                    "arxiv:$id", item.selectFirst("title")?.text().orEmpty(), url, identifiers = mapOf("arxiv" to id),
                    authors = item.select("author > name").map { it.text() }.take(30),
                    year = item.selectFirst("published")?.text()?.take(4)?.toIntOrNull(), publicationType = "preprint", reviewStatus = "preprint", isPreprint = true,
                    openAccessUrl = "https://arxiv.org/html/$id", versionGroup = "arxiv:${id.replace(Regex("v[0-9]+$"), "")}", abstract = item.selectFirst("summary")?.text().orEmpty().take(4000)
                )
            }
        }
        val obj = json.parseToJsonElement(body).jsonObject
        return when (provider) {
            "crossref" -> obj.obj("message").rows("items").map(::crossref)
            "openalex" -> obj.rows("results").map { row ->
                val doi = SourceIdentity.normalizeDoi(row.string("doi"))
                val url = if (doi.isNotEmpty()) "https://doi.org/$doi" else row.string("id")
                AcademicPaper(
                    academicPaperId(doi, url = url),
                    row.string("display_name"),
                    url,
                    doi,
                    year = row["publication_year"]?.jsonPrimitive?.intOrNull,
                    authors = row.rows("authorships").map { it.obj("author").string("display_name") }.filter(String::isNotBlank).take(30),
                    publicationType = row.string("type").ifBlank { "unknown" },
                    isRetracted = row["is_retracted"]?.jsonPrimitive?.booleanOrNull,
                    openAccessUrl = row.obj("open_access").string("oa_url").takeIf(String::isNotBlank)
                )
            }
            "datacite" -> obj.rows("data").map { row ->
                val attrs = row.obj("attributes")
                val doi = SourceIdentity.normalizeDoi(attrs.string("doi"))
                val url = "https://doi.org/$doi"
                AcademicPaper(
                    academicPaperId(doi, url = url),
                    attrs.rows("titles").firstOrNull()?.string("title").orEmpty(),
                    url,
                    doi,
                    year = attrs["publicationYear"]?.jsonPrimitive?.intOrNull,
                    publicationType = attrs.obj("types").string("resourceTypeGeneral").ifBlank { "unknown" }
                )
            }
            else -> obj.obj("resultList").rows("result").map { row ->
                val doi = SourceIdentity.normalizeDoi(row.string("doi"))
                val ids = mapOf("pmid" to row.string("id").takeIf { row.string("source") == "MED" }.orEmpty(), "pmcid" to row.string("pmcid")).filterValues(String::isNotBlank)
                val url = if (ids["pmcid"] != null) "https://pmc.ncbi.nlm.nih.gov/articles/${ids["pmcid"]}/" else "https://europepmc.org/article/${row.string("source")}/${row.string("id")}"
                val abstract = Jsoup.parse(row.string("abstractText")).text()
                AcademicPaper(
                    academicPaperId(doi, ids, url), row.string("title"), url, doi, ids,
                    year = row.string("pubYear").toIntOrNull(), openAccessUrl = url.takeIf { row.string("isOpenAccess") == "Y" },
                    authors = row.obj("authorList").rows("author").map { it.string("fullName").ifBlank { it.string("collectiveName") } }.filter(String::isNotBlank),
                    abstract = abstract, sourceAccess = if (abstract.isBlank()) "metadata_only" else "abstract_only",
                    journal = row.obj("journalInfo").obj("journal").string("title"),
                    subjects = row.obj("meshHeadingList").rows("meshHeading").map { it.string("descriptorName") }.filter(String::isNotBlank),
                    publicationType = (row.obj("pubTypeList")["pubType"] as? JsonArray).orEmpty().map { it.jsonPrimitive.content }.joinToString("; ").ifBlank { "unknown" },
                    contentLicense = row.string("license").takeIf(String::isNotBlank),
                    publicationDate = row.string("firstPublicationDate"), providerRecordId = "${row.string("source")}:${row.string("id")}",
                    isRetracted = true.takeIf { row.string("isRetracted") == "Y" }
                )
            }
        }.filter { it.title.isNotBlank() && it.paperId != "doi:" }
    }
    private fun crossref(row: JsonObject): AcademicPaper {
        val doi = SourceIdentity.normalizeDoi(row.string("DOI"))
        val url = "https://doi.org/$doi"
        val year = ((row.obj("published")["date-parts"] as? JsonArray)?.firstOrNull() as? JsonArray)?.firstOrNull()?.jsonPrimitive?.intOrNull
        return AcademicPaper(
            academicPaperId(doi, url = url),
            (row["title"] as? JsonArray)?.firstOrNull()?.jsonPrimitive?.content.orEmpty(),
            url,
            doi,
            year = year,
            publicationType = row.string("type").ifBlank { "unknown" },
            authors = row.rows("author").map { (it.string("given") + " " + it.string("family")).trim() }.filter(String::isNotBlank).take(30),
            reviewStatus = if (row.string("type") == "posted-content") "preprint" else "unknown",
            isPreprint = true.takeIf { row.string("type") == "posted-content" },
            publicationStatusObservations = crossrefPublicationUpdates(row)
        )
    }
    private fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.obj(key: String) = get(key) as? JsonObject ?: JsonObject(emptyMap())
    private fun JsonObject.rows(key: String) = (get(key) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")
    companion object {
        val CORE = listOf("openalex", "crossref", "arxiv", "europepmc", "datacite", "pubmed")
        private val arxivWord = Regex("[\\p{L}\\p{N}][\\p{L}\\p{N}-]{2,}")
        private val arxivFiller = setOf("the", "and", "for", "with", "that", "this", "from", "what", "which", "how", "does", "are", "why", "when", "where", "can", "benefits", "effects", "evidence", "randomized", "controlled", "trial", "systematic", "review", "limitations")

        /** arXiv joins bare words with OR, which returns any paper that shares one of them. */
        internal fun arxivQuery(query: String): String {
            if (':' in query || '"' in query) return "all:$query"
            val terms = arxivWord.findAll(query).map { it.value }.filter { it.lowercase() !in arxivFiller }.distinct().take(4).toList()
            return if (terms.isEmpty()) "all:$query" else terms.joinToString(" AND ") { "all:$it" }
        }

        private val HOSTS = setOf("eutils.ncbi.nlm.nih.gov", "api.openalex.org", "api.crossref.org", "export.arxiv.org", "arxiv.org", "www.ebi.ac.uk", "api.datacite.org", "api.opencitations.net")
    }
}
