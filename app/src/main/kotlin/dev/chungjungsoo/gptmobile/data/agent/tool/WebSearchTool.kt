package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.truncateUtf8
import dev.chungjungsoo.gptmobile.data.model.SearchSafeSearch
import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.Normalizer
import java.time.Clock
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoField
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.jsoup.nodes.Element

enum class WebSearchProvider {
    FIRECRAWL,
    PERPLEXITY,
    EXA,
    BRAVE,
    AUTO
}

data class WebSearchProviderConfig(
    val provider: WebSearchProvider,
    val bearerToken: String,
    val endpointUrl: String,
    val allowLocalSearch: Boolean = false,
    val connectionUid: String? = null,
    val safeSearch: SearchSafeSearch = SearchSafeSearch.MODERATE
)

class WebSearchTool(
    private val config: WebSearchProviderConfig,
    private val networkClient: NetworkClient,
    private val clock: Clock = Clock.systemUTC(),
    modelToolName: String = "web_search",
    private val autoSearchEndpointTemplates: List<String> = DEFAULT_AUTO_SEARCH_ENDPOINTS,
    private val autoSearchBlockedUntilMs: AtomicLong = DEFAULT_AUTO_SEARCH_BLOCKED_UNTIL_MS,
    private val weatherTransportUrl: ((String) -> String)? = null
) : AgentTool,
    dev.chungjungsoo.gptmobile.data.agent.TrustedToolOperation {
    override val operationEffect = dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect.READ_ONLY
    private val authenticationBlockedUntilMs = perplexityAuthBlocks.computeIfAbsent(authenticationBlockKey()) { AtomicLong(0) }

    private fun authenticationBlockKey(): String {
        val value = "${config.endpointUrl.trimEnd('/')}|${config.bearerToken.trim()}"
        return MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).take(12).joinToString("") { "%02x".format(it) }
    }

    override val definition: AgentToolDefinition = AgentToolDefinition(
        name = modelToolName,
        description = "Search the web and return normalized results with title, url, snippet, and optional publishedDate.",
        capabilities = setOf(dev.chungjungsoo.gptmobile.data.agent.AgentToolCapability.WEB_SEARCH),
        searchSafeSearchPolicy = config.safeSearch.name,
        nativeSearchSafeSearchModes = supportedSafeSearchModes().map { it.name }.toSet(),
        inputSchema = buildJsonObject {
            put("type", "object")
            put(
                "properties",
                buildJsonObject {
                    put("query", buildJsonObject { put("type", "string") })
                    put(
                        "maxResults",
                        buildJsonObject {
                            put("type", "integer")
                            put("minimum", 1)
                            put("maximum", 10)
                        }
                    )
                    put("includeDomains", domainArraySchema())
                    put("excludeDomains", domainArraySchema())
                    if (config.provider != WebSearchProvider.AUTO) {
                        put(
                            "recencyDays",
                            buildJsonObject {
                                put("type", "integer")
                                put("minimum", 0)
                            }
                        )
                    }
                }
            )
            put("required", JsonArray(listOf(JsonPrimitive("query"))))
            put("additionalProperties", false)
        }
    )

    private class RouteFailure(
        val outcome: SearchEvidenceOutcome,
        val status: Int? = null,
        val cached: Boolean = false,
        val cooldownUntil: Long = 0,
        val code: String = outcome.name,
        val requestSent: Boolean? = status?.let { true },
        val phase: String = "PROVIDER_RESPONSE"
    ) : IllegalStateException("Search outcome ${outcome.name}; HTTP ${status ?: "unknown"}; cached=$cached; cooldownUntil=$cooldownUntil")
    private data class AutoAttempt(val results: List<JsonObject>? = null, val failure: RouteFailure? = null)
    private val lastAutoFailure = autoFailureRecords.computeIfAbsent(autoSearchBlockedUntilMs) { java.util.concurrent.atomic.AtomicReference<RouteFailure?>() }

    /** Live, credential-scoped admission, including the built-in public route. */
    internal fun preflight(): String? = when {
        config.provider == WebSearchProvider.AUTO -> if (!config.allowLocalSearch && clock.millis() < autoSearchBlockedUntilMs.get()) "cooldown" else null
        config.bearerToken.isBlank() || clock.millis() < authenticationBlockedUntilMs.get() -> "authentication_failed"
        dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.retryAfterMillis(config.endpointUrl) > 0 -> "cooldown"
        else -> null
    }

    fun resetAccessFailureAfterRepair() {
        authenticationBlockedUntilMs.set(0)
        accessFailureRecords.remove(authenticationBlockKey())
        dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.checkAgain(config.endpointUrl)
    }

    private fun structuredFailure(callId: String, outcome: SearchEvidenceOutcome, message: String, status: Int? = null, requestSent: Boolean? = false, bodyReceived: Boolean = false, retryAt: Long = 0, cached: Boolean = false, failureCode: String = outcome.name, phase: String = "PROVIDER_RESPONSE", requestId: String? = null): AgentToolResult {
        val receipt = searchOperationReceipt(callId, config.provider.name, phase, requestSent, bodyReceived, failureCode, status, requestId, effect = operationEffect)
        val observation = SearchServiceObservation(config.provider.name, config.endpointUrl, failureCode, status, requestSent, bodyReceived, clock.millis(), retryAt, message.take(240))
        if (!cached) SearchServiceHealth.record(config.connectionUid ?: config.provider.name, observation)
        return AgentToolResult(
            callId,
            ToolResultContent.Json(
                buildJsonObject {
                    put("evidenceOutcome", outcome.name)
                    put("errorCode", failureCode)
                    put("failurePhase", phase)
                    put("retryable", searchFailureRetryable(failureCode))
                    put("receipt", receipt)
                    put("error", message.take(240))
                    put("engine", config.provider.name)
                    status?.let { put("httpStatus", it) }
                    put("requestSent", requestSent)
                    put("bodyReceived", bodyReceived)
                    put("cachedFailure", cached)
                    put("cooldownUntil", retryAt)
                    put("results", JsonArray(emptyList()))
                }
            ),
            true,
            errorCode = failureCode,
            dispatched = requestSent != false,
            executionReceipt = receipt
        )
    }

    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
        if (kotlinx.coroutines.currentCoroutineContext()[AdaptiveWebSearch]?.searchAllowed == false) {
            return AgentToolResult(callId, ToolResultContent.Text("This request requires an offline answer."), true, errorCode = "PERMISSION_DENIED", dispatched = false)
        }
        val rules = kotlinx.coroutines.currentCoroutineContext()[AdaptiveWebSearch]?.rules ?: WebTurnRules()
        val raw = parseRequest(arguments) ?: return error(callId, "Invalid web search request: ${validationErrors(arguments).joinToString("; ")}.")

        val restricted = rules.include.isNotEmpty() || rules.exclude.isNotEmpty()
        val request = raw.copy(
            query = rules.publicQuery ?: raw.query,
            includeDomains = if (restricted) rules.include else raw.includeDomains,
            excludeDomains = if (restricted) rules.exclude else raw.excludeDomains,
            rules = rules
        )
        if (config.safeSearch == SearchSafeSearch.STRICT && config.safeSearch !in supportedSafeSearchModes()) {
            return structuredFailure(callId, SearchEvidenceOutcome.UNAVAILABLE, SafeSearchUnsupported().message.orEmpty(), failureCode = "SAFE_SEARCH_UNSUPPORTED", phase = "SEARCH_PRECHECK")
        }
        return try {
            if (config.provider == WebSearchProvider.AUTO) executeAutoSearch(callId, request) else executeConfiguredProvider(callId, request)
        } catch (_: SearchAllowanceReached) {
            AgentToolResult(callId, ToolResultContent.Text("Selected intelligence search allowance reached."), true, errorCode = "SEARCH_EFFORT_EXHAUSTED", dispatched = false)
        }
    }

    private suspend fun chargeResearchRequest() {
        kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.ResearchAcquisitionContext]?.root?.reserveAcquisition(page = false)
        if (!admitSearchTransport()) throw SearchAllowanceReached()
        check(kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.ResearchAcquisitionContext]?.budget?.tryChargeRequests(1, dev.chungjungsoo.gptmobile.data.agent.ResearchRunLedger.AcquisitionLane.SEARCH) != false) { "User research request limit reached" }
    }

    private class SearchAllowanceReached : IllegalStateException("Selected intelligence search allowance reached.")

    private suspend fun researchBody(text: String): String {
        check(kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.ResearchAcquisitionContext]?.budget?.tryChargeDownloadedBytes(text.toByteArray().size) != false) { "User research download limit reached" }
        return text
    }

    private suspend fun executeConfiguredProvider(callId: String, request: WebSearchRequest): AgentToolResult {
        var requestSent: Boolean? = false
        var bodyReceived = false
        var httpStatus: Int? = null
        var requestId: String? = null
        return try {
            if (config.bearerToken.isBlank()) {
                val provider = when (config.provider) {
                    WebSearchProvider.FIRECRAWL -> "Firecrawl"
                    WebSearchProvider.PERPLEXITY -> "Perplexity"
                    WebSearchProvider.EXA -> "Exa"
                    WebSearchProvider.BRAVE -> "Brave Search"
                    WebSearchProvider.AUTO -> "Web search"
                }
                return structuredFailure(
                    callId,
                    SearchEvidenceOutcome.AUTH_REQUIRED,
                    "Add a $provider API key in Settings → Plugins/Tools before using this search provider.",
                    requestSent = false,
                    phase = "SEARCH_PRECHECK"
                )
            }
            if (clock.millis() < authenticationBlockedUntilMs.get()) {
                val previous = accessFailureRecords[authenticationBlockKey()]
                return structuredFailure(callId, SearchEvidenceOutcome.AUTH_REQUIRED, previous?.message ?: "Search access is blocked. Use Test connection / Retry after repair.", previous?.httpStatus, retryAt = authenticationBlockedUntilMs.get(), cached = true)
            }
            val response = withSearchConnection(config.endpointUrl) {
                chargeResearchRequest()
                requestSent = null // Dispatch started; transmission is unknown until an HTTP response arrives.
                if (config.provider == WebSearchProvider.BRAVE) {
                    networkClient.searchClient().get(config.endpointUrl) {
                        timeout { requestTimeoutMillis = 30_000 }
                        header("X-Subscription-Token", config.bearerToken.trim())
                        header("Accept", "application/json")
                        parameter("q", braveSearchQuery(request.query, request.includeDomains, request.excludeDomains))
                        parameter("count", request.maxResults)
                        parameter("result_filter", "web")
                        if (request.rules.language.isNotEmpty()) {
                            val locale = Locale.forLanguageTag(request.rules.language)
                            parameter("search_lang", locale.language)
                            if (locale.country.length == 2) parameter("country", locale.country)
                        }
                        parameter("text_decorations", false)
                        parameter("safesearch", config.safeSearch.name.lowercase(Locale.ROOT))
                        request.recencyDays?.let { parameter("freshness", braveSearchFreshness(it, clock)) }
                    }
                } else {
                    networkClient.searchClient().post(config.endpointUrl) {
                        timeout { requestTimeoutMillis = 30_000 }
                        when (config.provider) {
                            WebSearchProvider.EXA -> header("x-api-key", config.bearerToken.trim())
                            WebSearchProvider.FIRECRAWL, WebSearchProvider.PERPLEXITY -> bearerAuth(config.bearerToken.trim())
                            WebSearchProvider.AUTO, WebSearchProvider.BRAVE -> Unit
                        }
                        setBody(payload(request))
                    }
                }
            }
            requestSent = true
            httpStatus = response.status.value
            requestId = response.headers["x-request-id"] ?: response.headers["request-id"] ?: response.headers["x-correlation-id"]
            if (response.status.value !in 200..299) {
                if (response.status.value in setOf(401, 402, 403)) {
                    authenticationBlockedUntilMs.set(if (response.status.value == 402) clock.millis() + 5 * 60_000L else Long.MAX_VALUE)
                    accessFailureRecords[authenticationBlockKey()] = SearchServiceObservation(config.provider.name, config.endpointUrl, "AUTH_REQUIRED", response.status.value, true, false, clock.millis(), authenticationBlockedUntilMs.get(), providerFailureMessage(response.status.value))
                }
                return structuredFailure(
                    callId,
                    if (response.status.value == 429) {
                        SearchEvidenceOutcome.RATE_LIMITED
                    } else if (response.status.value in setOf(401, 402, 403)) {
                        SearchEvidenceOutcome.AUTH_REQUIRED
                    } else {
                        SearchEvidenceOutcome.UNAVAILABLE
                    },
                    providerFailureMessage(response.status.value),
                    response.status.value,
                    true,
                    false,
                    authenticationBlockedUntilMs.get(),
                    requestId = requestId
                )
            }
            val body = researchBody(response.bodyAsText())
            bodyReceived = true
            val content = runCatching { normalized(config.provider, body, request) }.getOrElse { exception ->
                if (exception is CancellationException) throw exception
                return if (exception is MissingRequiredResultFieldException) {
                    structuredFailure(callId, SearchEvidenceOutcome.PARSE_FAILED, "Provider response is missing required source fields.", httpStatus, true, true, phase = "PARSING", requestId = requestId)
                } else {
                    structuredFailure(callId, SearchEvidenceOutcome.PARSE_FAILED, "Provider response could not be decoded or normalized.", httpStatus, true, true, phase = "PARSING", requestId = requestId)
                }
            }
            SearchServiceHealth.record(config.connectionUid ?: config.provider.name, SearchServiceObservation(config.provider.name, config.endpointUrl, "SUCCESS", response.status.value, true, true, clock.millis(), message = "Search connection responded"))
            AgentToolResult(
                callId = callId,
                content = ToolResultContent.Json(content),
                isError = false,
                executionReceipt = searchOperationReceipt(callId, config.provider.name, "NORMALIZATION", true, true, status = httpStatus, requestId = requestId, effect = operationEffect)
            )
        } catch (exception: CancellationException) {
            throw exception
        } catch (limit: SearchAllowanceReached) {
            throw limit
        } catch (failure: Exception) {
            val transport = SearchTransportFailure.from(failure)
            if (requestSent == null) requestSent = transport.requestSent
            structuredFailure(
                callId,
                if (transport.code == "TIMEOUT") SearchEvidenceOutcome.TIMEOUT else SearchEvidenceOutcome.UNAVAILABLE,
                transport.message,
                httpStatus,
                requestSent,
                bodyReceived,
                retryAt = dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.retryAfterMillis(config.endpointUrl).takeIf { it > 0 }?.let { clock.millis() + it } ?: 0,
                failureCode = transport.code,
                phase = transport.phase,
                requestId = requestId
            )
        }
    }

    private suspend fun <T> withSearchConnection(endpoint: String, request: suspend () -> T): T = dev.chungjungsoo.gptmobile.data.agent.withResearchAcquisitionPermit(endpoint) {
        val health = dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth
        health.requireAvailable(endpoint)
        try {
            request().also { health.recordHandshakeSuccess(endpoint) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (limit: SearchAllowanceReached) {
            throw limit
        } catch (failure: Exception) {
            if (health.classify(failure) in setOf(
                    dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.DNS_FAILED,
                    dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.ROUTE_UNAVAILABLE,
                    dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.CONNECTION_REFUSED,
                    dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.CONNECT_TIMEOUT,
                    dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.REQUEST_TIMEOUT,
                    dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.STREAM_INTERRUPTED,
                    dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.STREAM_IDLE_TIMEOUT
                )
            ) {
                health.recordFailure(endpoint, failure)
            }
            throw failure
        }
    }

    private fun providerFailureMessage(status: Int): String {
        val provider = when (config.provider) {
            WebSearchProvider.FIRECRAWL -> "Firecrawl"
            WebSearchProvider.PERPLEXITY -> "Perplexity"
            WebSearchProvider.EXA -> "Exa"
            WebSearchProvider.BRAVE -> "Brave Search"
            WebSearchProvider.AUTO -> "Web search"
        }
        return when (status) {
            401 -> "$provider web search authentication failed (HTTP 401). Update this connection's $provider API key in Settings → Plugins/Tools. AI platform keys are configured separately."
            402 -> "$provider search billing or quota requires repair (HTTP 402). Use Test connection after repairing the account."
            403 -> "$provider web search access was denied (HTTP 403). Check this search connection's API key permissions and provider account."
            429 -> "$provider web search rate limit reached (HTTP 429). Wait before retrying or check your search plan allowance."
            else -> "Web search failed: HTTP $status."
        }
    }

    private suspend fun executeAutoSearch(callId: String, request: WebSearchRequest): AgentToolResult = coroutineScope {
        val effort = kotlinx.coroutines.currentCoroutineContext()[AdaptiveWebSearch]
        val city = dev.chungjungsoo.gptmobile.data.agent.DirectFactRoute.city(request.query)
        if (city != null &&
            request.rules.acceptsDate(null) &&
            request.includeDomains.isEmpty() &&
            request.excludeDomains.isEmpty() &&
            (autoSearchEndpointTemplates == DEFAULT_AUTO_SEARCH_ENDPOINTS || weatherTransportUrl != null)
        ) {
            val source = try {
                withTimeoutOrNull(2_200L) {
                    CurrentTemperature.read(city, clock.instant().epochSecond) { endpoint ->
                        val url = weatherTransportUrl?.invoke(endpoint) ?: endpoint
                        withSearchConnection(url) {
                            chargeResearchRequest()
                            val response = networkClient.searchClient().get(url)
                            if (response.status.value == 200) {
                                NetworkClient.json.parseToJsonElement(researchBody(response.bodyAsText())).jsonObject
                            } else {
                                null
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (limit: SearchAllowanceReached) {
                throw limit
            } catch (_: java.io.IOException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
            if (source != null) {
                effort?.temperatureObservation = CurrentTemperature.Observation(request.query, source)
                val payload = JsonObject(
                    compactSearchResults(listOf(source), request.maxResults) + mapOf(
                        "safeSearchStatus" to JsonPrimitive("not_applicable_structured_data"),
                        "evidenceOutcome" to JsonPrimitive(SearchEvidenceOutcome.SUCCESS.name),
                        "providerFamilies" to JsonArray(listOf(JsonPrimitive("Open-Meteo")))
                    )
                )
                return@coroutineScope AgentToolResult(
                    callId,
                    ToolResultContent.Json(payload),
                    false,
                    executionReceipt = searchOperationReceipt(callId, "Open-Meteo", "NORMALIZATION", true, true, status = 200, effect = operationEffect)
                )
            }
        }
        val localFirst = (effort?.sequential == true || effort != null && AuthoritativeSearchEvidence.focusedLookup(request.query)) &&
            config.allowLocalSearch &&
            config.safeSearch != SearchSafeSearch.STRICT &&
            config.endpointUrl.isNotBlank()
        if (localFirst) {
            val results = try {
                withTimeoutOrNull(2_000) { tryTermuxMcpSearch(request) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (limit: SearchAllowanceReached) {
                throw limit
            } catch (_: Exception) {
                null
            }
            val filtered = results.orEmpty()
            if (filtered.isNotEmpty()) {
                val content = JsonObject(
                    compactSearchResults(filtered, request.maxResults, listOf("Local search")) + mapOf(
                        "safeSearchStatus" to JsonPrimitive("unsupported_by_provider"),
                        "unsupportedFilters" to JsonArray(
                            buildList {
                                if (request.recencyDays != null) add(JsonPrimitive("recencyDays"))
                                add(JsonPrimitive("safeSearch"))
                            }
                        )
                    )
                )
                return@coroutineScope AgentToolResult(callId, ToolResultContent.Json(content), false)
            }
            // A failed or empty local read leaves the authorized web route available.
            // Do not dispatch the local request a second time in this search.
        }
        val local = async {
            if (localFirst || !config.allowLocalSearch || config.safeSearch == SearchSafeSearch.STRICT || config.endpointUrl.isBlank()) return@async emptyList<JsonObject>()
            try {
                withTimeoutOrNull(2_000) { tryTermuxMcpSearch(request) }.orEmpty()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SearchAllowanceReached) {
                emptyList()
            } catch (_: Exception) {
                emptyList()
            }
        }
        val web = async {
            try {
                val results = withTimeoutOrNull(15_000) { queryDuckDuckGo(request) }
                if (results == null) {
                    val until = clock.millis() + AUTO_SEARCH_BACKOFF_MS
                    autoSearchBlockedUntilMs.updateAndGet { maxOf(it, until) }
                    val failure = RouteFailure(SearchEvidenceOutcome.TIMEOUT, cooldownUntil = until)
                    lastAutoFailure.set(failure)
                    AutoAttempt(failure = failure)
                } else {
                    AutoAttempt(results)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SearchAllowanceReached) {
                AutoAttempt(failure = RouteFailure(SearchEvidenceOutcome.UNAVAILABLE, code = "SEARCH_EFFORT_EXHAUSTED", requestSent = false, phase = "SEARCH_PRECHECK"))
            } catch (failure: Exception) {
                val transport = SearchTransportFailure.from(failure)
                AutoAttempt(failure = failure as? RouteFailure ?: RouteFailure(if (transport.code == "TIMEOUT") SearchEvidenceOutcome.TIMEOUT else SearchEvidenceOutcome.UNAVAILABLE, code = transport.code, requestSent = transport.requestSent, phase = transport.phase))
            }
        }
        val localResults = local.await()
        val webAttempt = web.await()
        val webResults = webAttempt.results
        if (localResults.isEmpty() && webResults == null) {
            val failure = requireNotNull(webAttempt.failure)
            val sent = if (localFirst || config.allowLocalSearch && config.safeSearch != SearchSafeSearch.STRICT && config.endpointUrl.isNotBlank()) {
                null
            } else if (failure.cached) {
                false
            } else {
                failure.requestSent
            }
            val receipt = searchOperationReceipt(callId, "DuckDuckGo", if (failure.cached) "COOLDOWN" else failure.phase, sent, !failure.cached && failure.status != null, failure.code, failure.status, effect = operationEffect)
            if (!failure.cached && failure.code != "SEARCH_EFFORT_EXHAUSTED") SearchServiceHealth.record("builtin-duckduckgo", SearchServiceObservation("DuckDuckGo", "DuckDuckGo public frontends", failure.code, failure.status, sent, failure.status != null, clock.millis(), failure.cooldownUntil, failure.message.orEmpty()))
            return@coroutineScope AgentToolResult(
                callId,
                ToolResultContent.Json(
                    buildJsonObject {
                        put("evidenceOutcome", failure.outcome.name)
                        put("errorCode", failure.code)
                        put("failurePhase", if (failure.cached) "COOLDOWN" else failure.phase)
                        put("retryable", searchFailureRetryable(failure.code))
                        put("receipt", receipt)
                        put("engine", "DuckDuckGo")
                        put("error", failure.message)
                        failure.status?.let { put("httpStatus", it) }
                        put("cachedFailure", failure.cached)
                        put("cooldownUntil", failure.cooldownUntil)
                        put("requestSent", sent)
                        put("bodyReceived", !failure.cached && failure.status != null)
                        SearchServiceHealth.observations.value["builtin-duckduckgo"]?.let {
                            put("observedAt", it.observedAt)
                            put("route", it.route)
                        }
                        put("results", JsonArray(emptyList()))
                    }
                ),
                true,
                errorCode = failure.code,
                dispatched = sent != false,
                executionReceipt = receipt
            )
        }
        val localEngine = "Local search"
        val results = (
            localResults.map { JsonObject(it + ("engine" to JsonPrimitive(localEngine))) } +
                webResults.orEmpty().map { JsonObject(it + ("engine" to JsonPrimitive("DuckDuckGo"))) }
            ).filter { SearchUrlIdentity.parse(it["url"]?.jsonPrimitive?.content.orEmpty()) != null }.distinctBy {
            canonicalSearchUrl(it["url"]?.jsonPrimitive?.content.orEmpty())
        }
        val engines = buildList {
            if (localResults.isNotEmpty()) add(localEngine)
            if (!webResults.isNullOrEmpty()) add("DuckDuckGo")
        }
        AgentToolResult(
            callId,
            ToolResultContent.Json(
                JsonObject(
                    compactSearchResults(results, request.maxResults * 2, engines) + mapOf(
                        "evidenceOutcome" to JsonPrimitive(
                            if (webAttempt.failure != null) {
                                SearchEvidenceOutcome.PARTIAL.name
                            } else if (results.isEmpty()) {
                                SearchEvidenceOutcome.EMPTY_VALID.name
                            } else {
                                SearchEvidenceOutcome.SUCCESS.name
                            }
                        ),
                        "failedEngineOutcome" to (webAttempt.failure?.outcome?.name?.let(::JsonPrimitive) ?: kotlinx.serialization.json.JsonNull),
                        "unsupportedFilters" to JsonArray(
                            buildList {
                                if (request.recencyDays != null) add(JsonPrimitive("recencyDays"))
                                if (localResults.isNotEmpty()) add(JsonPrimitive("localSearch.safeSearch"))
                            }
                        ),
                        "providerFamilies" to JsonArray(engines.map(::JsonPrimitive)),
                        "fallbackScope" to JsonPrimitive("Selected and authorized engines only; DuckDuckGo HTML and Lite share one provider.")
                    )
                )
            ),
            false,
            executionReceipt = searchOperationReceipt(callId, "AUTO", "NORMALIZATION", true, true, effect = operationEffect)
        )
    }

    private suspend fun tryTermuxMcpSearch(request: WebSearchRequest): List<JsonObject>? {
        val endpoint = config.endpointUrl.takeIf { it.isNotBlank() } ?: return null
        val response = withSearchConnection(endpoint) {
            chargeResearchRequest()
            networkClient.searchClient().get(endpoint) {
                parameter("query", request.query)
                parameter("limit", request.maxResults)
            }
        }
        if (response.status.value !in 200..299) return null
        val bodyText = researchBody(response.bodyAsText())
        val root = NetworkClient.json.parseToJsonElement(bodyText).jsonObject
        val rawResults = root["results"]?.jsonArray ?: return null
        return rawResults.asSequence().take(MAX_CANDIDATE_ROWS).mapNotNull { element ->
            val obj = runCatching { element.jsonObject }.getOrNull() ?: return@mapNotNull null
            val title = obj.string("title") ?: return@mapNotNull null
            val url = obj.string("url")?.let(::resolveSearchRedirect) ?: return@mapNotNull null
            if (!request.accepts(url) || !request.rules.acceptsDate(obj.string("publishedDate"))) return@mapNotNull null
            val snippet = obj.string("snippet") ?: obj.string("description") ?: ""
            buildJsonObject {
                put("title", title)
                put("url", url)
                put("snippet", snippet)
                obj.string("publishedDate")?.let { put("publishedDate", it) }
            }
        }.take(request.maxResults).toList()
    }

    private suspend fun queryDuckDuckGo(request: WebSearchRequest): List<JsonObject> {
        if (clock.millis() < autoSearchBlockedUntilMs.get()) {
            val previous = lastAutoFailure.get()
            throw RouteFailure(previous?.outcome ?: SearchEvidenceOutcome.UNAVAILABLE, previous?.status, cached = true, cooldownUntil = autoSearchBlockedUntilMs.get(), code = previous?.code ?: "UNAVAILABLE", requestSent = false, phase = "COOLDOWN")
        }
        var lastFailure = RouteFailure(SearchEvidenceOutcome.UNAVAILABLE)
        val discoveryQuery = buildString {
            append(request.query)
            if (request.includeDomains.isNotEmpty()) append(request.includeDomains.joinToString(" OR ", prefix = " ") { "site:$it" })
            request.excludeDomains.forEach { append(" -site:$it") }
        }
        val encodedQuery = URLEncoder.encode(discoveryQuery, StandardCharsets.UTF_8.name())
        val effort = kotlinx.coroutines.currentCoroutineContext()[AdaptiveWebSearch]
        val templates = if (effort?.sequential == true || effort != null && AuthoritativeSearchEvidence.focusedLookup(request.query)) autoSearchEndpointTemplates.take(1) else autoSearchEndpointTemplates
        val endpoints = templates.map { it.replace("{query}", encodedQuery) }

        for (url in endpoints) {
            try {
                val response = withSearchConnection(url) {
                    chargeResearchRequest()
                    networkClient.searchClient().get(url) {
                        header("User-Agent", USER_AGENT)
                        parameter(
                            "kp",
                            when (config.safeSearch) {
                                SearchSafeSearch.OFF -> "-2"
                                SearchSafeSearch.MODERATE -> "-1"
                                SearchSafeSearch.STRICT -> "1"
                            }
                        )
                        header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                        val language = request.rules.language
                        header("Accept-Language", language.ifEmpty { "en-US,en;q=0.9" })
                        if (language.isNotEmpty()) {
                            val locale = Locale.forLanguageTag(language)
                            if (locale.country.length == 2) parameter("kl", locale.country.lowercase(Locale.ROOT) + "-" + locale.language)
                        }
                    }
                }
                if (response.status.value in AUTO_SEARCH_BACKOFF_STATUSES) {
                    val body = researchBody(response.bodyAsText())
                    val outcome = when {
                        response.status.value == 429 -> SearchEvidenceOutcome.RATE_LIMITED
                        response.status.value == 202 -> SearchEvidenceOutcome.CHALLENGE
                        Regex("(?i)captcha|challenge-form|anomaly-modal").containsMatchIn(body) -> SearchEvidenceOutcome.CHALLENGE
                        else -> SearchEvidenceOutcome.UNAVAILABLE
                    }
                    throw RouteFailure(outcome, response.status.value)
                }
                if (response.status.value !in 200..299) throw RouteFailure(SearchEvidenceOutcome.UNAVAILABLE, response.status.value)
                if (response.status.value in 200..299) {
                    val html = researchBody(response.bodyAsText())
                    if (html.isNotBlank()) {
                        val scoped = request.includeDomains.isNotEmpty() || request.excludeDomains.isNotEmpty()
                        val parsed = parseDuckDuckGoHtml(html, if (scoped) MAX_CANDIDATE_ROWS else request.maxResults)
                        val validEmpty = Regex("(?i)no results found|no results for|no more results").containsMatchIn(html) &&
                            !Regex("(?i)anomaly|captcha|challenge-form").containsMatchIn(html)
                        if (parsed.isNotEmpty() || validEmpty) {
                            val accepted = parsed.filter { request.accepts(it.string("url").orEmpty()) && request.rules.acceptsDate(it.string("publishedDate")) }.take(request.maxResults)
                            SearchServiceHealth.record(
                                "builtin-duckduckgo",
                                SearchServiceObservation(
                                    "DuckDuckGo",
                                    url,
                                    "SUCCESS",
                                    response.status.value,
                                    true,
                                    true,
                                    clock.millis(),
                                    message = if (accepted.isEmpty()) "Search responded with no matching results" else "Search connection responded"
                                )
                            )
                            return accepted
                        }
                    }
                }
                throw RouteFailure(SearchEvidenceOutcome.PARSE_FAILED, response.status.value)
            } catch (e: CancellationException) {
                throw e
            } catch (limit: SearchAllowanceReached) {
                throw limit
            } catch (failure: Exception) {
                val transport = SearchTransportFailure.from(failure)
                lastFailure = failure as? RouteFailure ?: RouteFailure(if (transport.code == "TIMEOUT") SearchEvidenceOutcome.TIMEOUT else SearchEvidenceOutcome.UNAVAILABLE, code = transport.code, requestSent = transport.requestSent, phase = transport.phase)
                if (lastFailure.code in setOf("DNS_FAILED", "DNS_RECOVERY", "CONNECTION_FAILED")) break
                if (lastFailure.outcome in setOf(SearchEvidenceOutcome.CHALLENGE, SearchEvidenceOutcome.RATE_LIMITED)) break
            }
        }
        autoSearchBlockedUntilMs.set(clock.millis() + AUTO_SEARCH_BACKOFF_MS)
        val saved = RouteFailure(lastFailure.outcome, lastFailure.status, cooldownUntil = autoSearchBlockedUntilMs.get(), code = lastFailure.code, requestSent = lastFailure.requestSent, phase = lastFailure.phase)
        lastAutoFailure.set(saved)
        throw saved
    }

    private fun parseDuckDuckGoHtml(html: String, maxResults: Int): List<JsonObject> {
        val document = org.jsoup.Jsoup.parse(html)
        if (document.selectFirst("#challenge-form, form[action*=anomaly], .anomaly-modal, .anomaly-modal__modal") != null) {
            throw RouteFailure(SearchEvidenceOutcome.CHALLENGE, 200)
        }
        val results = mutableListOf<JsonObject>()
        fun add(link: Element, preview: Element?, date: String?) {
            val title = link.text().trim()
            val url = extractActualUrl(link.attr("href"))
            if (title.isBlank() || SearchUrlIdentity.parse(url) == null) return
            results += buildJsonObject {
                put("title", title)
                put("url", url)
                put("snippet", preview?.text().orEmpty().take(4000))
                date?.let { put("publishedDate", it) }
            }
        }

        // Lite puts the title and passage in separate table rows. Pair only adjacent
        // records in the same table so a missing passage cannot borrow the next one.
        val lite = document.select("a.result-link[href], .result-snippet")
        for ((index, link) in lite.withIndex()) {
            if (!link.hasClass("result-link")) continue
            val preview = lite.getOrNull(index + 1)?.takeIf {
                it.hasClass("result-snippet") && it.closest("table") === link.closest("table")
            }
            // Lite can put the timestamp beside the title or on its URL row after the passage.
            val row = link.closest("tr")
            val next = row?.nextElementSibling()
            val metadata: Element? = if (next != null && next === preview?.closest("tr")) next.nextElementSibling() else next
            val date = row?.let(::duckDuckGoDate) ?: metadata?.takeUnless {
                it.selectFirst("a.result-link, .result-snippet") != null
            }?.let(::duckDuckGoDate)
            add(link, preview, date)
            if (results.size >= maxResults) return results
        }
        if (results.isNotEmpty()) return results

        // HTML results keep a title and its passage together, independent of attribute order.
        for (block in document.select(".web-result, .result, .result__body, [data-testid=result]")) {
            val link = block.selectFirst("a.result__a[href], a[data-testid=result-title-a][href], h2 a[href]") ?: continue
            if (results.any { it["url"] == JsonPrimitive(extractActualUrl(link.attr("href"))) }) continue
            add(link, block.selectFirst(".result__snippet, .snippet, [data-testid=result-snippet]"), duckDuckGoDate(block))
            if (results.size >= maxResults) break
        }
        return results
    }

    /** Preserve explicit publication metadata. A date in a headline or passage may describe an event. */
    private fun duckDuckGoDate(block: Element): String? {
        for (node in block.select("time[datetime], .result-timestamp, .result__timestamp, .timestamp, .result__extras__url > span, .link-text + span")) {
            if (node.closest("a, h2, .result-snippet, .result__snippet, .snippet, [data-testid=result-snippet]") != null) continue
            val value = node.attr("datetime").ifBlank { node.text() }.trim()
            if (value.length !in 10..64) continue
            try {
                if (value.length == 10) return LocalDate.parse(value).toString()
                val parsed = DateTimeFormatter.ISO_DATE_TIME.parse(value)
                // A local clock time without an offset does not identify an instant.
                return if (parsed.isSupported(ChronoField.OFFSET_SECONDS)) value else LocalDate.from(parsed).toString()
            } catch (_: DateTimeParseException) {
                // Skip malformed or non-date metadata.
            }
        }
        return null
    }

    private fun extractActualUrl(rawUrl: String): String {
        if (rawUrl.isBlank()) return ""
        val absolute = when {
            rawUrl.startsWith("//") -> "https:$rawUrl"
            rawUrl.startsWith("/html/?") -> "https://duckduckgo.com/l/?" + rawUrl.substringAfter('?')
            rawUrl.startsWith("/") -> "https://duckduckgo.com$rawUrl"
            else -> rawUrl
        }
        return resolveSearchRedirect(absolute).orEmpty()
    }

    private fun cleanHtml(text: String): String {
        val withoutTags = text.replace(Regex("<[^>]+>"), " ")
        val decoded = withoutTags
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
        val normalized = Normalizer.normalize(decoded, Normalizer.Form.NFKC)
        return normalized.replace(Regex("\\s+"), " ").trim()
    }

    private fun parseRequest(arguments: JsonObject): WebSearchRequest? {
        if (validationErrors(arguments).isNotEmpty()) return null
        return WebSearchRequest(
            query = arguments["query"]!!.jsonPrimitive.content.trim(),
            maxResults = intArgument(arguments, "maxResults") ?: 10,
            includeDomains = domains(arguments["includeDomains"]),
            excludeDomains = domains(arguments["excludeDomains"]),
            recencyDays = intArgument(arguments, "recencyDays")
        )
    }

    private fun validationErrors(arguments: JsonObject): List<String> {
        val errors = mutableListOf<String>()
        val query = stringArgument(arguments, "query")?.trim().orEmpty()
        val maxResults = intArgument(arguments, "maxResults")
        val recencyDays = intArgument(arguments, "recencyDays")
        val includeDomains = domains(arguments["includeDomains"])
        val excludeDomains = domains(arguments["excludeDomains"])

        if (query.isBlank()) errors += "query is required"
        if (arguments["maxResults"] != null && maxResults == null) errors += "maxResults must be an integer"
        if (maxResults != null && maxResults !in 1..10) errors += "maxResults must be between 1 and 10"
        if (arguments["recencyDays"] != null && recencyDays == null) errors += "recencyDays must be an integer"
        if (recencyDays != null && recencyDays < 0) errors += "recencyDays must be nonnegative"
        if (arguments["includeDomains"] != null && arguments["includeDomains"] !is JsonArray) errors += "includeDomains must be an array"
        if (arguments["excludeDomains"] != null && arguments["excludeDomains"] !is JsonArray) errors += "excludeDomains must be an array"
        if (!domainElementsAreStrings(arguments["includeDomains"]) || !domainElementsAreStrings(arguments["excludeDomains"])) errors += "domains must be strings"
        if (!(includeDomains + excludeDomains).all(::isSearchDomain)) errors += "domains must be host names"
        if (includeDomains.isNotEmpty() && excludeDomains.isNotEmpty()) errors += "includeDomains and excludeDomains cannot both be set"
        if (config.provider == WebSearchProvider.BRAVE && errors.isEmpty()) {
            runCatching {
                braveSearchQuery(query, includeDomains, excludeDomains)
                recencyDays?.let { braveSearchFreshness(it, clock) }
            }.exceptionOrNull()?.let { errors += it.message ?: "invalid Brave search parameters" }
        }
        return errors
    }

    private fun payload(request: WebSearchRequest): JsonObject = when (config.provider) {
        WebSearchProvider.FIRECRAWL -> buildJsonObject {
            put("query", request.query)
            put("limit", request.maxResults)
            put("safe", config.safeSearch != SearchSafeSearch.OFF)
            if (request.includeDomains.isNotEmpty()) put("includeDomains", request.includeDomains.toJsonArray())
            if (request.excludeDomains.isNotEmpty()) put("excludeDomains", request.excludeDomains.toJsonArray())
            request.recencyDays?.let { put("tbs", firecrawlTbs(it)) }
        }

        WebSearchProvider.PERPLEXITY -> buildJsonObject {
            put("query", request.query)
            put("max_results", request.maxResults)
            val domainFilter = request.includeDomains.ifEmpty { request.excludeDomains.map { "-$it" } }
            if (domainFilter.isNotEmpty()) put("search_domain_filter", domainFilter.toJsonArray())
            request.recencyDays?.let { put("search_after_date_filter", usDate(today().minusDays(it.toLong()))) }
        }

        WebSearchProvider.EXA -> buildJsonObject {
            put("query", request.query)
            put("numResults", request.maxResults)
            put("moderation", config.safeSearch != SearchSafeSearch.OFF)
            if (request.includeDomains.isNotEmpty()) put("includeDomains", request.includeDomains.toJsonArray())
            if (request.excludeDomains.isNotEmpty()) put("excludeDomains", request.excludeDomains.toJsonArray())
            request.recencyDays?.let { put("startPublishedDate", todayInstantMinusDays(it)) }
            put("contents", buildJsonObject { put("highlights", true) })
        }

        WebSearchProvider.BRAVE -> error("Brave Search uses GET parameters")

        WebSearchProvider.AUTO -> buildJsonObject {
            put("query", request.query)
            put("limit", request.maxResults)
        }
    }

    private fun normalized(provider: WebSearchProvider, body: String, request: WebSearchRequest): JsonObject {
        val engine = when (provider) {
            WebSearchProvider.FIRECRAWL -> "Firecrawl"
            WebSearchProvider.PERPLEXITY -> "Perplexity"
            WebSearchProvider.EXA -> "Exa"
            WebSearchProvider.BRAVE -> "Brave Search"
            WebSearchProvider.AUTO -> "Web search"
        }
        val root = NetworkClient.json.parseToJsonElement(body).jsonObject
        val rawResults = when (provider) {
            WebSearchProvider.FIRECRAWL -> root["data"]?.jsonObject?.get("web")?.jsonArray
            WebSearchProvider.PERPLEXITY -> root["results"]?.jsonArray
            WebSearchProvider.EXA -> root["results"]?.jsonArray
            WebSearchProvider.BRAVE -> {
                val web = root["web"]
                if (web == null || web is kotlinx.serialization.json.JsonNull) {
                    require(root.string("type") == "search") { "missing search response" }
                    JsonArray(emptyList())
                } else {
                    web.jsonObject["results"]?.jsonArray
                }
            }
            WebSearchProvider.AUTO -> root["results"]?.jsonArray
        } ?: throw IllegalArgumentException("missing results")
        val results = rawResults.asSequence().take(MAX_CANDIDATE_ROWS).mapNotNull { element ->
            val value = element.jsonObject
            val rawUrl = value.string("url") ?: throw MissingRequiredResultFieldException()
            val url = resolveSearchRedirect(rawUrl) ?: return@mapNotNull null
            val published = value.string("publishedDate") ?: value.string("published_date") ?: value.string("published_at") ?: value.string("date")
            if (!request.accepts(url) || !request.rules.acceptsDate(published)) return@mapNotNull null
            val title = value.string("title")
            val snippet = value.string("snippet") ?: value.string("description") ?: value.highlights() ?: value.string("text") ?: value.string("summary")
                ?: if (provider == WebSearchProvider.BRAVE) "" else null
            if (title == null || snippet == null) throw MissingRequiredResultFieldException()
            buildJsonObject {
                put("title", if (provider == WebSearchProvider.BRAVE) cleanHtml(title) else title)
                put("url", url)
                put("snippet", if (provider == WebSearchProvider.BRAVE) cleanHtml(snippet) else snippet)
                put("engine", engine)
                published?.let { put("publishedDate", it) }
            }
        }.take(request.maxResults).toList()
        return JsonObject(
            compactSearchResults(results, request.maxResults, listOf(engine)) + (
                "metrics" to buildJsonObject {
                    put("foundCount", minOf(rawResults.size, MAX_CANDIDATE_ROWS))
                }
                )
        )
    }

    private fun compactSearchResults(results: List<JsonObject>, maxResults: Int, engines: List<String> = emptyList()): JsonObject {
        val compact = mutableListOf<JsonObject>()
        var bytes = 0
        for (result in results.filter { SearchUrlIdentity.parse(it.string("url").orEmpty()) != null }.take(maxResults)) {
            val entry = buildJsonObject {
                put("title", truncateUtf8(result.string("title").orEmpty(), 256))
                // Keep links intact so the model and UI can still open the source.
                put("url", result.string("url").orEmpty())
                put("snippet", truncateUtf8(result.string("snippet").orEmpty(), 768))
                result.string("engine")?.let { put("engine", it) }
                result.string("publishedDate")?.let { put("publishedDate", it.take(64)) }
            }
            val size = entry.toString().toByteArray(Charsets.UTF_8).size
            if (bytes + size > 8_000) continue
            compact += entry
            bytes += size
        }
        return buildJsonObject {
            put("results", JsonArray(compact))
            put("safeSearchRequested", config.safeSearch.name)
            put("safeSearchStatus", if (config.safeSearch in supportedSafeSearchModes()) "applied_to_provider_request" else "unsupported_by_provider")
            val used = (engines + results.mapNotNull { it.string("engine") }).distinct()
            if (used.isNotEmpty()) put("engines", JsonArray(used.map(::JsonPrimitive)))
        }
    }

    private fun supportedSafeSearchModes(): List<SearchSafeSearch> = when (config.provider) {
        WebSearchProvider.AUTO, WebSearchProvider.BRAVE -> SearchSafeSearch.entries
        WebSearchProvider.FIRECRAWL, WebSearchProvider.EXA -> listOf(SearchSafeSearch.OFF, SearchSafeSearch.MODERATE)
        WebSearchProvider.PERPLEXITY -> emptyList()
    }

    private fun domains(element: JsonElement?): List<String> = element
        ?.let { runCatching { it.jsonArray }.getOrNull() }
        ?.mapNotNull { stringValue(it)?.trim()?.lowercase(Locale.US) }
        .orEmpty()

    private fun today(): LocalDate = LocalDate.now(clock)

    private fun firecrawlTbs(days: Int): String {
        val start = today().minusDays(days.toLong())
        val end = today()
        return "cdr:1,cd_min:${usDate(start)},cd_max:${usDate(end)}"
    }

    private fun todayInstantMinusDays(days: Int): String = clock.instant().minusSeconds(days * 24L * 60L * 60L).toString()

    private fun usDate(date: LocalDate): String = date.format(DateTimeFormatter.ofPattern("MM/dd/yyyy", Locale.US))

    private fun error(callId: String, message: String): AgentToolResult = AgentToolResult(
        callId = callId,
        content = ToolResultContent.Text(message.take(240)),
        isError = true,
        errorCode = when {
            "HTTP 429" in message -> SearchEvidenceOutcome.RATE_LIMITED.name
            "HTTP 401" in message || "HTTP 403" in message || "API key" in message -> SearchEvidenceOutcome.AUTH_REQUIRED.name
            "TIMEOUT" in message -> SearchEvidenceOutcome.TIMEOUT.name
            message.startsWith("PARSE_FAILED:") -> SearchEvidenceOutcome.PARSE_FAILED.name
            message.startsWith("Invalid web search request") -> "INVALID_ARGUMENTS"
            else -> SearchEvidenceOutcome.UNAVAILABLE.name
        },
        dispatched = false
    )

    private fun intArgument(arguments: JsonObject, name: String): Int? = runCatching {
        arguments[name]?.jsonPrimitive?.takeUnless { it.toString().startsWith("\"") }?.intOrNull
    }.getOrNull()

    private fun stringArgument(arguments: JsonObject, name: String): String? = runCatching {
        arguments[name]?.let { stringValue(it) }
    }.getOrNull()

    private companion object {
        val perplexityAuthBlocks = ConcurrentHashMap<String, AtomicLong>()
        val accessFailureRecords = ConcurrentHashMap<String, SearchServiceObservation>()
        val autoFailureRecords = ConcurrentHashMap<AtomicLong, java.util.concurrent.atomic.AtomicReference<RouteFailure?>>()
        const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/123.0.0.0 Safari/537.36"
        const val MAX_CANDIDATE_ROWS = 100
        const val AUTO_SEARCH_BACKOFF_MS = 5 * 60 * 1000L
        val AUTO_SEARCH_BACKOFF_STATUSES = setOf(202, 403, 429)
        val DEFAULT_AUTO_SEARCH_ENDPOINTS = listOf(
            "https://lite.duckduckgo.com/lite/?q={query}",
            "https://html.duckduckgo.com/html/?q={query}"
        )
        val DEFAULT_AUTO_SEARCH_BLOCKED_UNTIL_MS = AtomicLong(0L)
    }
}

private data class WebSearchRequest(
    val query: String,
    val maxResults: Int,
    val includeDomains: List<String>,
    val excludeDomains: List<String>,
    val recencyDays: Int?,
    val rules: WebTurnRules = WebTurnRules()
)

private class MissingRequiredResultFieldException : Exception()

private fun domainArraySchema(): JsonObject = buildJsonObject {
    put("type", "array")
    put("items", buildJsonObject { put("type", "string") })
}

private fun List<String>.toJsonArray(): JsonArray = buildJsonArray {
    this@toJsonArray.forEach { add(JsonPrimitive(it)) }
}

private fun WebSearchRequest.accepts(url: String): Boolean = matchesSearchDomains(url, includeDomains, excludeDomains)

private fun domainElementsAreStrings(element: JsonElement?): Boolean = element !is JsonArray ||
    element.all { value ->
        stringValue(value) != null
    }

private fun JsonObject.string(name: String): String? = this[name]?.let { stringValue(it) }?.takeIf { it.isNotBlank() }

private fun JsonObject.highlights(): String? = this["highlights"]
    ?.let { runCatching { it.jsonArray }.getOrNull() }
    ?.mapNotNull { stringValue(it)?.takeIf { highlight -> highlight.isNotBlank() } }
    ?.joinToString("\n")
    ?.takeIf { it.isNotBlank() }

private fun stringValue(element: JsonElement): String? {
    val primitive = runCatching { element.jsonPrimitive }.getOrNull() ?: return null
    return primitive.contentOrNull?.takeIf { primitive.toString().startsWith("\"") }
}
