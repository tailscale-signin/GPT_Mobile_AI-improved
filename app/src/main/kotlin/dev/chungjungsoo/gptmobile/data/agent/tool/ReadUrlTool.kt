package dev.chungjungsoo.gptmobile.data.agent.tool

import android.text.Html
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.crawl.CrawlPolicy
import dev.chungjungsoo.gptmobile.data.crawl.CrawlerOriginCooldown
import dev.chungjungsoo.gptmobile.data.crawl.CrawlerPolicyDenied
import dev.chungjungsoo.gptmobile.data.crawl.CrawlerRequestPolicy
import dev.chungjungsoo.gptmobile.data.crawl.CrawlerRobotsRequest
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.research.SearchPerformanceLearning
import dev.chungjungsoo.gptmobile.data.research.SearchPerformanceOutcome
import dev.chungjungsoo.gptmobile.data.research.searchPerformanceRetentionAllowed
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.charset
import io.ktor.http.isSuccess
import io.ktor.utils.io.readAvailable
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.Proxy
import java.net.URI
import java.net.UnknownHostException
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

class ReadUrlTool(
    private val dns: Dns = Dns.SYSTEM,
    private val allowAddress: (InetAddress) -> Boolean = { false },
    private val htmlToText: (String) -> String = ::androidHtmlToText,
    private val outputLimitBytes: Int = MAX_OUTPUT_BYTES,
    private val deniedHosts: MutableSet<String> = ConcurrentHashMap.newKeySet(),
    private val documentContext: android.content.Context? = null,
    private val unavailableUrls: MutableSet<String> = ConcurrentHashMap.newKeySet(),
    private val preserveLineBreaks: Boolean = false,
    private val unavailableStatuses: MutableMap<String, Int> = ConcurrentHashMap(),
    private val timedOutUntil: MutableMap<String, Long> = ConcurrentHashMap(),
    private val failedDocumentUntil: MutableMap<String, Long> = ConcurrentHashMap()
) : AgentTool,
    dev.chungjungsoo.gptmobile.data.agent.TrustedToolOperation {
    override val operationEffect = dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect.READ_ONLY

    /** Scheduling hint only. Execution still checks permissions, DNS, redirects and expiry. */
    internal fun coolingDown(raw: String): Boolean {
        val url = runCatching { URI(raw).toASCIIString() }.getOrNull() ?: return false
        return url in unavailableUrls ||
            missingUntil[url]?.let { it.until > System.currentTimeMillis() } == true ||
            timedOutUntil[url]?.let { it > System.nanoTime() } == true
    }

    fun withOutputLimit(bytes: Int): ReadUrlTool = ReadUrlTool(dns, allowAddress, htmlToText, bytes.coerceIn(0, MAX_OUTPUT_BYTES), deniedHosts, documentContext, unavailableUrls, preserveLineBreaks, unavailableStatuses, timedOutUntil, failedDocumentUntil)

    override val definition: AgentToolDefinition = AgentToolDefinition(
        name = "read_url",
        description = "Read a public HTTP or HTTPS URL. For a fresh web page send url, optional includeLinks and domain rules. Omit all document fields unless reading a document or a chart image. Never guess continuation fields.",
        capabilities = setOf(dev.chungjungsoo.gptmobile.data.agent.AgentToolCapability.PAGE_READER),
        inputSchema = buildJsonObject {
            put("type", "object")
            put(
                "properties",
                buildJsonObject {
                    put("url", buildJsonObject { put("type", "string") })
                    for (name in listOf("includeDomains", "excludeDomains")) {
                        put(
                            name,
                            buildJsonObject {
                                put("type", "array")
                                put("maxItems", 20)
                                put("items", buildJsonObject { put("type", "string") })
                            }
                        )
                    }
                    put(
                        "extractDocument",
                        buildJsonObject {
                            put("type", "boolean")
                            put("description", "Follow a document extraction handoff. Downloads a complete document to temporary disk, at most 16 MiB; reads at most 100 PDF pages or 80,000 characters. Partial binary files are never parsed. For on-device chart OCR use true on an authorized HTTPS chartImage URL (PNG, JPEG or WebP, up to 2 MiB). Omit all ranges and hashes for images.")
                        }
                    )
                    put(
                        "documentPageStart",
                        buildJsonObject {
                            put("type", "integer")
                            put("minimum", 1)
                            put("description", "First PDF page to extract; use the nextReadArguments from a previous result.")
                        }
                    )
                    put(
                        "documentPageLimit",
                        buildJsonObject {
                            put("type", "integer")
                            put("minimum", 1)
                            put("maximum", 100)
                            put("description", "PDF pages only. Omit on web pages and ordinary text sources.")
                        }
                    )
                    put(
                        "documentTextOffset",
                        buildJsonObject {
                            put("type", "integer")
                            put("minimum", 0)
                            put("maximum", 80000)
                            put("description", "Omit for web pages and initial document reads. Positive offsets require expectedDocumentSha256. Copy the complete nextReadArguments from the previous excerpt unchanged.")
                        }
                    )
                    put(
                        "expectedDocumentSha256",
                        buildJsonObject {
                            put("type", "string")
                            put("pattern", "^[a-f0-9]{64}$")
                            put("description", "Omit for a fresh read. Required for a positive documentTextOffset. Copy the exact document identity supplied in nextReadArguments, including page continuations.")
                        }
                    )
                    put(
                        "includeLinks",
                        buildJsonObject {
                            put("type", "boolean")
                            put("description", "Return structured text and page links, including up to four potential figures in citationMetadata.chartImage1 through chartImage4. These are uninspected links. Keep domain rules on separate reads.")
                        }
                    )
                }
            )
            put("required", JsonArray(listOf(JsonPrimitive("url"))))
            put("additionalProperties", false)
        }
    )

    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
        if (kotlinx.coroutines.currentCoroutineContext()[AdaptiveWebSearch]?.pagesAllowed == false) {
            return AgentToolResult(callId, ToolResultContent.Text("This request excludes page reads."), true, errorCode = "PERMISSION_DENIED", dispatched = false)
        }
        documentContinuationError(arguments)?.let { return error(callId, "Read URL failed: $it", code = "INVALID_ARGUMENTS") }
        val start = parseUrl(arguments) ?: return error(callId, "Read URL failed: url must be a valid HTTP(S) URL without userinfo or fragment.")
        val url = start.toASCIIString()
        val metadata = kotlinx.coroutines.currentCoroutineContext()[CrawlerRobotsRequest] != null
        if (kotlinx.coroutines.currentCoroutineContext()[AdaptiveWebSearch]?.rules?.acceptsLink(url, metadata) == false) {
            return AgentToolResult(callId, ToolResultContent.Text("The link is outside this message’s source selection."), true, errorCode = "PERMISSION_DENIED", dispatched = false)
        }
        val pageDeadline = kotlinx.coroutines.currentCoroutineContext()[ReadUrlDeadline]
        fun expired() = error(callId, "The page deadline passed before dispatch. Keep the preview.", code = "READ_DEADLINE")
        suspend fun cached(): AgentToolResult {
            if (pageDeadline?.remainingMillis() == 0L) return expired()
            val missing = missingUntil[url]
            if (missing != null && missing.until > System.currentTimeMillis()) {
                if (missing.status == 402) {
                    return sourceUnavailable(callId, "This exact source recently required payment. Use an independent public source or the retained evidence.", "NEGATIVE_CACHE", missing.status)
                }
                if (missing.status == 429) {
                    return sourceUnavailable(callId, "This host is rate-limited. Choose another source or retry after the cooldown.", "NEGATIVE_CACHE", missing.status)
                }
                if (missing.status in setOf(404, 405, 410)) {
                    return sourceUnavailable(callId, "This page was unavailable on the previous attempt. No new request was sent. Keep prior evidence or choose a different authorized URL.", "NEGATIVE_CACHE", missing.status)
                }
                return sourceUnavailable(callId, "This exact source recently refused or failed access. Choose another source or retry after the cooldown.", "NEGATIVE_CACHE", missing.status)
            }
            if (missing != null) missingUntil.remove(url, missing)
            if (metadata) return executeOnce(callId, arguments, start)
            // Coalesce a burst of retries for the same slow page, including those
            // already waiting on the striped lock. Other URLs remain eligible.
            val until = timedOutUntil[url]
            if (until != null && until > System.nanoTime()) {
                return sourceUnavailable(callId, "This page just timed out. Choose another source or retry after the cooldown.", "TIMEOUT_COOLDOWN")
            }
            if (until != null) timedOutUntil.remove(url, until)
            // Coalesce only a confirmed parser failure for this exact range and
            // document pin. A text read, a different range or a different file
            // must retain its own admission and source checks.
            val documentKey = if (arguments["extractDocument"] == JsonPrimitive(true)) {
                listOf(
                    url,
                    arguments["documentPageStart"] ?: 1,
                    arguments["documentPageLimit"] ?: 100,
                    arguments["documentTextOffset"] ?: 0,
                    arguments["expectedDocumentSha256"] ?: ""
                ).joinToString("\u0000")
            } else {
                null
            }
            if (documentKey != null && (failedDocumentUntil[documentKey] ?: Long.MIN_VALUE) > System.nanoTime()) {
                val failure = error(callId, "This document range could not be read. Keep earlier excerpts or choose another authorized source.", code = "READER_FAILED")
                return failure.copy(executionReceipt = readUrlDocumentFailure(callId, cached = true))
            }
            val result = executeOnce(callId, arguments, start)
            if (documentKey != null &&
                result.executionReceipt?.get("reader_refusal") == JsonPrimitive("DOCUMENT_EXTRACTION_FAILED") &&
                result.executionReceipt?.get("document_problem") !in setOf(JsonPrimitive("UNRELATED"), JsonPrimitive("PAGE_BUDGET"))
            ) {
                val now = System.nanoTime()
                failedDocumentUntil.entries.removeAll { it.value <= now }
                if (failedDocumentUntil.size < 32) failedDocumentUntil[documentKey] = now + TIMEOUT_COOLDOWN_NANOS
            }
            if (result.errorCode == "TIMEOUT") {
                val now = System.nanoTime()
                if (timedOutUntil.size >= 256) timedOutUntil.entries.removeAll { it.value <= now }
                if (timedOutUntil.size < 256) timedOutUntil[url] = now + TIMEOUT_COOLDOWN_NANOS
            }
            return result
        }
        // Robots has its own scoped lock and may be called between content redirects.
        // It must not recursively wait for the content URL's striped lock.
        if (metadata) return cached()
        val lock = requestLocks[(url.hashCode() and Int.MAX_VALUE) % requestLocks.size]
        if (pageDeadline == null) return lock.withLock { cached() }
        // Time only lock acquisition. A timeout after dispatch must retain
        // its transmission state and must never look like a local refusal.
        val owner = Any()
        return try {
            kotlinx.coroutines.withTimeoutOrNull(pageDeadline.remainingMillis()) { lock.lock(owner) } ?: return expired()
            cached()
        } finally {
            if (lock.holdsLock(owner)) lock.unlock(owner)
        }
    }

    private suspend fun executeOnce(callId: String, arguments: JsonObject, start: URI): AgentToolResult {
        if (start.toASCIIString() in unavailableUrls) return sourceUnavailable(callId, "This source was already unavailable in this turn. Choose another source.", "TURN_SUPPRESSION", unavailableStatuses[start.toASCIIString()])
        if (!dev.chungjungsoo.gptmobile.data.research.academic.ResearchConnectivityGate.shared.available(start.host)) return error(callId, "DNS_RECOVERY: waiting for network recovery after DNS failures on multiple services.")
        val policy = kotlinx.coroutines.currentCoroutineContext()[AdaptiveWebSearch]
        // A previously denied origin must not consume a page allowance. Check
        // redirects again inside read because they can change the origin.
        if (readUrlCacheOrigin(start) in deniedHosts) return deniedOrigin(callId)
        // A previous URL on this origin may have supplied Retry-After. Preserve
        // the last page for another source and recheck on each redirect below.
        CrawlerOriginCooldown.deadline(start.toASCIIString())?.let { until ->
            val limited = error(callId, "Read URL failed: this origin is rate-limited. Choose another source or retry after the cooldown.", code = "RATE_LIMITED")
            return limited.copy(
                executionReceipt = JsonObject(
                    limited.executionReceipt.orEmpty() + buildMap {
                        put("retryAfterAtMillis", JsonPrimitive(until))
                        put("request_replay_allowed", JsonPrimitive(false))
                        put("source_availability_observation", JsonPrimitive("HOST_COOLDOWN"))
                    }
                )
            )
        }
        val pageDeadline = kotlinx.coroutines.currentCoroutineContext()[ReadUrlDeadline]
        fun remainingMillis() = minOf(pageDeadline?.remainingMillis() ?: Long.MAX_VALUE, policy?.remainingAcquisitionMillis() ?: Long.MAX_VALUE)
        val remaining = remainingMillis()
        if (remaining == 0L) {
            return error(callId, "Read URL failed: no page time remains. Retain the search preview.", code = "READ_DEADLINE")
        }
        val health = dev.chungjungsoo.gptmobile.data.research.PageReadHealth.shared
        val learningEpoch = SearchPerformanceLearning.epoch()
        val learningMode = policy?.effort?.name ?: "DEFAULT"
        val metadata = kotlinx.coroutines.currentCoroutineContext()[CrawlerRobotsRequest] != null
        // A content read may need a nested robots lookup on the same host.
        // Its parent already owns the recovery probe.
        val healthLease = if (metadata) {
            null
        } else {
            health.acquire(start.host, learningEpoch)
                ?: return sourceUnavailable(callId, "This host is cooling down or already has a recovery probe. Choose another source.", "HOST_COOLDOWN", null)
        }
        var responseReceived = false
        var enteredReader = false
        var requestStarted = false
        var learningTicket: SearchPerformanceLearning.Ticket? = null
        var learningStarted = 0L
        val result = try {
            val learningAllowed = !metadata && searchPerformanceRetentionAllowed()
            learningTicket = if (metadata) {
                null
            } else {
                SearchPerformanceLearning.beginPage(
                    start.toASCIIString(),
                    contentType = if ((arguments["extractDocument"] as? JsonPrimitive)?.booleanOrNull == true) "document" else "html",
                    allowed = learningAllowed,
                    mode = learningMode
                )?.takeIf { it.generation == learningEpoch }
            }
            val ceiling = if (metadata || (arguments["extractDocument"] as? JsonPrimitive)?.booleanOrNull == true) {
                25_000L
            } else {
                dev.chungjungsoo.gptmobile.data.research.PageReadHealth.ceiling(policy?.effort)
            }
            val started = System.nanoTime()
            // HTML timing does not predict the work needed by a document extraction request.
            val predicted = if (metadata || (arguments["extractDocument"] as? JsonPrimitive)?.booleanOrNull == true) {
                null
            } else {
                SearchPerformanceLearning.predictedPageMillis(start.toASCIIString(), learningAllowed, learningMode)
            }
            val acquired = kotlinx.coroutines.withTimeoutOrNull(minOf(remainingMillis(), health.deadline(start.host, ceiling, predicted, SearchPerformanceLearning.epoch()))) {
                dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkGate.run("read_url") {
                    // Waiting behind another parser is not a page attempt. Recheck
                    // the shared clock before charging either content-page ledger.
                    requirePageWindow()
                    if (!metadata && policy?.reservePage() == false) {
                        return@run AgentToolResult(callId, ToolResultContent.Text(PAGES_SPENT), true, errorCode = "PAGE_EFFORT_EXHAUSTED", dispatched = false)
                    }
                    if (!metadata && !dev.chungjungsoo.gptmobile.data.retrieval.RetrievalPageAdmission.reserve()) {
                        return@run AgentToolResult(callId, ToolResultContent.Text(PAGES_SPENT), true, errorCode = "RETRIEVAL_PAGE_BUDGET_EXHAUSTED", dispatched = false)
                    }
                    enteredReader = true
                    read(
                        callId,
                        start,
                        (arguments["includeLinks"] as? JsonPrimitive)?.booleanOrNull == true,
                        (arguments["includeDomains"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content?.lowercase() },
                        (arguments["excludeDomains"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content?.lowercase() },
                        (arguments["extractDocument"] as? JsonPrimitive)?.booleanOrNull == true,
                        (arguments["documentPageStart"] as? JsonPrimitive)?.intOrNull ?: 1,
                        (arguments["documentPageLimit"] as? JsonPrimitive)?.intOrNull ?: 100,
                        (arguments["documentTextOffset"] as? JsonPrimitive)?.intOrNull ?: 0,
                        (arguments["expectedDocumentSha256"] as? JsonPrimitive)?.contentOrNull,
                        onRequestStarted = {
                            if (!requestStarted) learningStarted = System.nanoTime()
                            requestStarted = true
                        }
                    ) { responseReceived = true }
                }
            }
            if (acquired == null && !requestStarted && (!enteredReader || remainingMillis() == 0L)) {
                return error(callId, "Page reading stopped before dispatch. Keep the preview.", code = "READ_DEADLINE")
            }
            if (acquired == null) {
                healthLease?.let(health::timeout)
            } else if (!acquired.isError) {
                healthLease?.let { health.success(it, (System.nanoTime() - started) / 1_000_000, SearchPerformanceLearning.epoch()) }
            }
            acquired ?: error(callId, "Read URL failed: page deadline reached. Choose another source.", true, requestSent = null)
        } catch (exception: CancellationException) {
            if (requestStarted) dev.chungjungsoo.gptmobile.data.research.recordSearchPerformanceCancellation(learningTicket, (System.nanoTime() - learningStarted) / 1_000_000L)
            throw exception
        } catch (exception: dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkDeferred) {
            throw exception
        } catch (exception: PageWindowExpired) {
            if (requestStarted) {
                error(callId, "The page deadline passed during retrieval.", true, requestSent = true, code = "TIMEOUT")
            } else {
                error(callId, "Page reading stopped before dispatch. Keep the preview.", code = "READ_DEADLINE")
            }
        } catch (exception: CrawlerPolicyDenied) {
            error(callId, exception.message.orEmpty(), code = exception.code)
        } catch (exception: ReadUrlException) {
            // Domain scope belongs to the current request, not the source. A later
            // authorized scope must be evaluated again rather than treated as missing.
            val refusal = exception.redirectRefusal
            if ((refusal != null && refusal != RedirectRefusal.DOMAIN_SCOPE) ||
                exception.httpStatus in setOf(402, 404, 405, 410) ||
                exception.message.orEmpty().contains("binary")
            ) {
                unavailableUrls += start.toASCIIString()
            }
            val status = exception.httpStatus
            if (status == 402) unavailableStatuses[start.toASCIIString()] = status
            if (status in setOf(401, 402, 403, 407, 404, 405, 410) || status in setOf(429, 503) && exception.retryAfterAtMillis != null) {
                val now = System.currentTimeMillis()
                val duration = when (status) {
                    401, 402, 403, 407 -> 60_000L
                    429, 503 -> ((exception.retryAfterAtMillis ?: now) - now).coerceIn(0, 300_000L)
                    else -> 300_000L
                }
                if (duration > 0) {
                    val observedStatus = requireNotNull(status)
                    if (observedStatus in setOf(404, 405, 410)) unavailableStatuses[start.toASCIIString()] = observedStatus
                    if (missingUntil.size >= 256) missingUntil.entries.removeAll { it.value.until <= now }
                    if (missingUntil.size < 256) missingUntil[start.toASCIIString()] = MissingSource(now + duration, observedStatus)
                }
            }
            recordFailure(start, "protocol", exception.javaClass.simpleName, exception.message)
            val message = when (status) {
                404, 405, 410 -> "Read URL failed: HTTP $status. This page is unavailable. Keep prior evidence or choose a different authorized URL. Do not repeat this URL."
                401 -> "Read URL failed: HTTP 401. This page requires authentication. Use another authorized source or the retained evidence."
                403 -> "Read URL failed: HTTP 403. This origin denied access. Use another authorized source or the retained evidence."
                402 -> "Read URL failed: HTTP 402. This page requires payment. Use an independent public source or the retained evidence."
                else -> "Read URL failed: ${exception.message}."
            }
            if (exception.documentFailure != null) {
                val causes = dev.chungjungsoo.gptmobile.data.network.sanitizedCauseTypes(exception.documentFailure)
                val problem = DocumentReadProblem.classify(exception.documentFailure)
                error(callId, problem.guidance, dispatched = true, code = "READER_FAILED").copy(
                    executionReceipt = JsonObject(
                        readUrlDocumentFailure(callId, cached = false, receivedBytes = exception.documentBytesReceived) +
                            ("cause_types" to JsonArray(causes.map(::JsonPrimitive))) +
                            ("document_problem" to JsonPrimitive(problem.name))
                    )
                )
            } else if (refusal != null) {
                observedFailure(error(callId, message, exception.dispatched, status = exception.httpStatus, code = "REDIRECT_FAILED"), refusal.name)
            } else {
                error(callId, message, exception.dispatched, status = exception.httpStatus).let { failure ->
                    exception.retryAfterAtMillis?.let { until -> failure.copy(executionReceipt = JsonObject(failure.executionReceipt.orEmpty() + ("retryAfterAtMillis" to JsonPrimitive(until)))) } ?: failure
                }
            }
        } catch (exception: UnknownHostException) {
            recordFailure(start, "dns", exception.javaClass.simpleName, null)
            error(callId, "Read URL failed: DNS lookup could not resolve the hostname. Check the URL and network connection.")
        } catch (exception: java.net.SocketTimeoutException) {
            healthLease?.let(health::timeout)
            recordFailure(start, "timeout", exception.javaClass.simpleName, null)
            error(callId, "Read URL failed: the website timed out. Try another source.", true, requestSent = null)
        } catch (exception: Exception) {
            val failure = SearchTransportFailure.from(exception)
            // The shared search classifier uses UNAVAILABLE for unrecognized exceptions.
            // A local conversion fault after a response is not evidence of a network outage.
            if (failure.code == "UNAVAILABLE" && generateSequence<Throwable>(exception) { it.cause }.take(8).none { it is java.io.IOException }) {
                recordFailure(start, "reader", exception.javaClass.simpleName, "READER_FAILED")
                error(
                    callId,
                    "The page reader could not process this source. Keep the preview and choose a different source.",
                    dispatched = true,
                    requestSent = if (responseReceived) true else null,
                    code = "READER_FAILED"
                )
            } else {
                // Ktor may wrap socket and request timeouts in a transport exception.
                // Feed those observations into the same host circuit as direct timeouts.
                if (failure.code == "TIMEOUT") healthLease?.let(health::timeout)
                recordFailure(start, failure.phase, exception.javaClass.simpleName, failure.code)
                error(callId, "Read URL failed: ${failure.message}", failure.requestSent != false, requestSent = failure.requestSent, code = failure.code)
            }
        } finally {
            healthLease?.let(health::release)
        }
        if (learningTicket != null && requestStarted && !result.sharedResult) {
            val content = when (val value = result.retainedContent ?: result.content) {
                is ToolResultContent.Text -> value.text
                is ToolResultContent.Json -> ((value.value as? JsonObject)?.get("content") as? JsonPrimitive)?.contentOrNull.orEmpty()
                is ToolResultContent.ResourceLinks -> ""
            }
            val question = kotlinx.coroutines.currentCoroutineContext()[PassageSelection]?.question
            val outcome = when {
                !result.isError && content.trim().length < 32 -> SearchPerformanceOutcome.EMPTY
                !result.isError && !question.isNullOrBlank() && !ResearchAcquisitionPlan(question).usefulPassage(content) -> SearchPerformanceOutcome.IRRELEVANT
                !result.isError -> SearchPerformanceOutcome.USEFUL
                result.errorCode == "TIMEOUT" -> SearchPerformanceOutcome.TIMEOUT
                result.errorCode == "RATE_LIMITED" -> SearchPerformanceOutcome.RATE_LIMITED
                result.errorCode in setOf("SOURCE_ACCESS_BLOCKED", "SOURCE_PAYMENT_REQUIRED") -> SearchPerformanceOutcome.ACCESS_BLOCKED
                result.errorCode in setOf("READER_FAILED", "SOURCE_UNAVAILABLE", "SOURCE_SERVER_ERROR", "SOURCE_HTTP_ERROR") -> SearchPerformanceOutcome.FAILURE
                else -> SearchPerformanceOutcome.LOCAL_FAILURE
            }
            SearchPerformanceLearning.record(
                learningTicket,
                outcome,
                (System.nanoTime() - learningStarted) / 1_000_000L,
                if (outcome == SearchPerformanceOutcome.USEFUL) 100 else 0,
                searchPerformanceRetentionAllowed(),
                readerFailure = result.errorCode == "READER_FAILED",
                directHtmlUrl = if (policy?.instant == true && (arguments["extractDocument"] as? JsonPrimitive)?.booleanOrNull != true) start.toASCIIString() else null
            )
        }
        if (!responseReceived || !result.isError) return result
        // A later redirect precheck cannot undo a completed request or refund its work.
        // Keep final-hop dispatch uncertain when its outcome is unknown; record prior evidence separately.
        return result.copy(
            dispatched = true,
            executionReceipt = result.executionReceipt?.let { receipt ->
                JsonObject(
                    receipt + buildMap {
                        if (receipt["transport_state"] == JsonPrimitive("UNKNOWN_OUTCOME") || receipt["state"] == JsonPrimitive("UNKNOWN_OUTCOME")) {
                            put("priorResponseReceived", JsonPrimitive(true))
                        } else {
                            put("requestSent", JsonPrimitive(true))
                        }
                        if (receipt["state"] == JsonPrimitive("PRECHECK_REJECTED")) {
                            put("state", JsonPrimitive("FAILED"))
                            put("phase", JsonPrimitive("REDIRECT_PRECHECK"))
                        }
                    }
                )
            }
        )
    }

    private suspend fun read(callId: String, start: URI, includeLinks: Boolean, includeDomains: List<String>, excludeDomains: List<String>, extractDocument: Boolean, documentPageStart: Int, documentPageLimit: Int, documentTextOffset: Int, expectedDocumentSha256: String?, onRequestStarted: () -> Unit, onResponseReceived: () -> Unit): AgentToolResult {
        val outputAllowance = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.ToolOutputAllowance]?.bytes
        val selection = kotlinx.coroutines.currentCoroutineContext()[PassageSelection]
        val reportPolicy = kotlinx.coroutines.currentCoroutineContext()[AdaptiveWebSearch]?.takeIf {
            selection != null &&
                !it.rules.conserve &&
                it.rules.publicQuery == null &&
                (it.effort.isProOrUltra || PrimaryReport.wantsAll(selection.question)) &&
                PrimaryReport.relevant(selection.question)
        }
        val outputCap = minOf(outputLimitBytes, outputAllowance ?: outputLimitBytes).coerceAtLeast(0)
        val crawlerPolicy = kotlinx.coroutines.currentCoroutineContext()[CrawlerRequestPolicy]
        val robotsRequest = kotlinx.coroutines.currentCoroutineContext()[CrawlerRobotsRequest]
        var current = start
        var redirects = 0
        val seen = mutableSetOf(current.toASCIIString())
        while (true) {
            if (kotlinx.coroutines.currentCoroutineContext()[AdaptiveWebSearch]?.rules?.acceptsLink(current.toString(), robotsRequest != null) == false) {
                throw ReadUrlException("Redirect outside the selected sources", redirectRefusal = RedirectRefusal.DOMAIN_SCOPE)
            }
            if (!dev.chungjungsoo.gptmobile.data.research.researchDomainAllowed(current.toString(), includeDomains, excludeDomains)) throw ReadUrlException("redirect or source outside allowed domain scope", redirectRefusal = RedirectRefusal.DOMAIN_SCOPE)
            crawlerPolicy?.validate(current.toString(), metadata = robotsRequest != null)
            val authority = readUrlCacheOrigin(current)
            if (authority in deniedHosts) return deniedOrigin(callId)
            val cooldown = CrawlerOriginCooldown.remainingMillis(current.toString())
            if (cooldown > 0) return error(callId, "Read URL failed: this host is rate-limited for another ${(cooldown + 999) / 1000} seconds. Choose another source.", code = "RATE_LIMITED")
            val research = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.ResearchAcquisitionContext]
            if (research?.budget?.tryChargeRequests(1) == false) throw ReadUrlException("BUDGET_EXHAUSTED: the configured research request limit has been reached")
            val result = request(current, contentPage = robotsRequest == null && redirects == 0, onRequestStarted = onRequestStarted) { response ->
                onResponseReceived()
                val status = response.status.value
                if (status in REDIRECT_STATUSES) {
                    if (redirects >= MAX_REDIRECTS) throw ReadUrlException("too many redirects", dispatched = true, httpStatus = status, redirectRefusal = RedirectRefusal.HOP_LIMIT)
                    val location = response.headers[HttpHeaders.Location]?.trim().orEmpty()
                    if (location.isBlank()) throw ReadUrlException("missing Location header", dispatched = true, httpStatus = status, redirectRefusal = RedirectRefusal.LOCATION_MISSING)
                    val next = parseResolvedRedirect(current, location, status)
                    if (!seen.add(next.toASCIIString())) throw ReadUrlException("redirect loop", dispatched = true, httpStatus = status, redirectRefusal = RedirectRefusal.LOOP)
                    if (robotsRequest == null && redirects == 0) crawlerPolicy?.observedSeedRedirect(current.toString(), next.toString())
                    current = next
                    redirects += 1
                    return@request null
                }
                // Authentication can be required for a single resource while
                // other pages on the same origin remain public. Cache 401s
                // by URL through missingUntil; retain the origin guard for 403.
                if (status == 403) deniedHosts += authority
                val retryAfterAt = if (status == 429 || status == 503 && response.headers[HttpHeaders.RetryAfter] != null) CrawlerOriginCooldown.defer(current.toString(), response.headers[HttpHeaders.RetryAfter]) else null
                if (!response.status.isSuccess()) throw ReadUrlException("HTTP $status", dispatched = true, httpStatus = status, retryAfterAtMillis = retryAfterAt)
                if (robotsRequest != null) {
                    val body = readBounded(response, current.host.orEmpty(), CrawlPolicy.MAX_ROBOTS_BYTES)
                    robotsRequest.capture(body.bytes, !body.truncated)
                    return@request AgentToolResult(callId, ToolResultContent.Text("Robots policy read."), false)
                }
                val contentType = response.headers[HttpHeaders.ContentType].orEmpty()
                val mime = contentType.substringBefore(';').trim().lowercase()
                val image = mime in ChartImageReader.formats
                val documentExtension = when (mime) {
                    "application/pdf" -> "pdf"
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> "xlsx"
                    "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> "pptx"
                    else -> null
                }
                if (image && (!extractDocument || documentContext == null || redirects != 0 || !ChartImageReader.isFigureUrl(current.toString()))) {
                    throw ReadUrlException("Chart OCR requires an explicit extraction on a direct, permitted HTTPS figure URL. Use another source if unavailable.", dispatched = true)
                }
                if (!isTextContent(contentType) && !image && (documentExtension == null || documentContext == null)) throw ReadUrlException("unsupported binary content ($contentType); use an enabled document reader or attach the document", dispatched = true)
                val refusal = ReadUrlRecovery.documentRefusal(
                    documentExtension,
                    extractDocument,
                    documentPageStart,
                    documentPageLimit,
                    documentTextOffset,
                    expectedDocumentSha256
                )
                if (refusal != null) {
                    recordFailure(start, "document_scope", "ReaderRefusal", refusal.name)
                    return@request observedFailure(error(callId, refusal.guidance, dispatched = true, code = refusal.code), refusal.name)
                }
                val boundedBody = when {
                    image -> readBounded(response, current.host.orEmpty(), ChartImageReader.MAX_BYTES)
                    extractDocument && documentExtension != null && documentContext != null -> BoundedBody(byteArrayOf(), false)
                    else -> readBounded(response, current.host.orEmpty())
                }
                val transcript = if (image) {
                    if (boundedBody.truncated || status != 200 || response.headers[HttpHeaders.ContentRange] != null) {
                        throw ReadUrlException("Chart OCR requires a complete image up to 2 MiB. No text was extracted.", dispatched = true)
                    }
                    ChartImageOcr.read(requireNotNull(documentContext), boundedBody.bytes, mime)
                        ?: throw ReadUrlException("The chart text could not be read. Use other evidence and leave missing values unavailable.", dispatched = true)
                } else {
                    null
                }
                var sourceBytesRead = boundedBody.consumedBytes
                var documentSha256: String? = null
                var reportScope: String? = null
                val rawText = if (documentExtension == null && !image) boundedBody.bytes.toString(contentType.charsetOrUtf8()) else ""
                val document = if (documentExtension != null && documentContext != null) {
                    if (boundedBody.truncated) return@request documentExtractionHandoff(callId, current, includeDomains, excludeDomains, documentPageStart, documentPageLimit, documentTextOffset, expectedDocumentSha256, bodyReceived = boundedBody.consumedBytes > 0)
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        val file = java.io.File.createTempFile("research-", ".$documentExtension", documentContext.cacheDir)
                        try {
                            val digest = java.security.MessageDigest.getInstance("SHA-256")
                            if (extractDocument) {
                                val channel = response.bodyAsChannel()
                                file.outputStream().use { output ->
                                    copyCompleteDocument(
                                        read = { buffer -> channel.readAvailable(buffer, 0, buffer.size) },
                                        write = { buffer, size ->
                                            if (research?.budget?.tryChargeDownloadedBytes(size) == false) throw ReadUrlException("BUDGET_EXHAUSTED: the configured research download limit has been reached", dispatched = true)
                                            output.write(buffer, 0, size)
                                            digest.update(buffer, 0, size)
                                            sourceBytesRead += size
                                        }
                                    )
                                }
                            } else {
                                file.writeBytes(boundedBody.bytes)
                                digest.update(boundedBody.bytes)
                            }
                            documentSha256 = digest.digest().joinToString("") { "%02x".format(it) }
                            if (expectedDocumentSha256 != null && expectedDocumentSha256 != documentSha256) throw ReadUrlException("SOURCE_CHANGED: the document changed since the previous excerpt; restart reading instead of combining different versions", dispatched = true)
                            try {
                                if (documentExtension == "pdf" &&
                                    reportPolicy != null &&
                                    selection != null &&
                                    extractDocument &&
                                    documentPageStart == 1 &&
                                    documentPageLimit == 100 &&
                                    documentTextOffset == 0 &&
                                    expectedDocumentSha256 == null
                                ) {
                                    PrimaryReportReader.read(
                                        documentContext,
                                        file,
                                        selection.question,
                                        reportPolicy.effort == dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.ULTRA,
                                        selection.question.contains(start.toASCIIString()),
                                        selection.reportAliases
                                    ).also { reportScope = it.note }
                                } else {
                                    kotlinx.coroutines.runInterruptible {
                                        dev.chungjungsoo.gptmobile.util.DocumentExtraction.extract(documentContext, file, mime, documentPageStart, documentPageLimit)
                                    }
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (deferred: dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkDeferred) {
                                throw deferred
                            } catch (failure: Exception) {
                                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                                // This is a local parser rejection after the download,
                                // not an unknown network outcome that a retry can fix.
                                throw ReadUrlException(
                                    "unable to extract this document range. Check the page range and document permissions or choose another source",
                                    dispatched = true,
                                    documentFailure = failure,
                                    documentBytesReceived = sourceBytesRead > 0
                                )
                            }
                        } finally {
                            file.delete()
                        }
                    }
                } else {
                    null
                }
                val html = isHtmlContent(contentType)
                val text = transcript ?: document?.text ?: if (html) htmlToText(rawText) else rawText
                val normalizedText = if (preserveLineBreaks || image || reportScope != null) text.replace("\r\n", "\n").trim() else normalizeWhitespace(text)
                if (documentTextOffset > normalizedText.length || documentTextOffset > 0 && documentTextOffset == normalizedText.length) throw ReadUrlException("document text offset is outside the captured page range", dispatched = true)
                if (documentTextOffset > 0 && normalizedText[documentTextOffset - 1].isHighSurrogate() && normalizedText.getOrNull(documentTextOffset)?.isLowSurrogate() == true) throw ReadUrlException("document text offset splits a Unicode character", dispatched = true)
                val chunks = research?.retainBody?.invoke(normalizedText).orEmpty()
                val remainingText = normalizedText.substring(documentTextOffset)
                val links = when {
                    includeLinks -> researchLinks(rawText, current.toString()).filter { it.length <= 2048 }.take(32)
                    html && reportPolicy != null -> researchLinks(rawText, current.toString())
                        .filter { PrimaryReport.followable(it, true) && reportPolicy.rules.acceptsLink(it) }.take(6)
                    else -> emptyList()
                }
                val metadata = when {
                    reportScope != null -> mapOf("reportScope" to requireNotNull(reportScope))
                    image -> mapOf("reader" to "on_device_ocr")
                    html -> capturedCitationMetadata(rawText)
                    else -> emptyMap()
                }
                var figures = if (includeLinks && html) {
                    ChartImageReader.candidates(rawText, current.toString(), includeDomains, excludeDomains, selection?.question)
                } else {
                    emptyMap()
                }
                val extractionIncomplete = image || boundedBody.truncated || document?.note != null || document?.warnings.orEmpty().isNotEmpty()
                fun resultForText(plainText: String): dev.chungjungsoo.gptmobile.data.research.ResearchDocumentResult {
                    val displayTruncated = plainText != remainingText
                    val selectedPassages = reportScope != null || displayTruncated && selection != null && !remainingText.startsWith(plainText)
                    val partial = extractionIncomplete || displayTruncated || documentTextOffset > 0
                    val nextArguments = if (reportScope == null && document != null && (displayTruncated && plainText.isNotEmpty() || !displayTruncated && document.nextPage != null)) {
                        buildJsonObject {
                            put("url", current.toString())
                            put("extractDocument", true)
                            put("documentPageStart", if (displayTruncated) documentPageStart else requireNotNull(document.nextPage))
                            put("documentPageLimit", documentPageLimit)
                            if (displayTruncated) put("documentTextOffset", documentTextOffset + plainText.length)
                            documentSha256?.let { put("expectedDocumentSha256", it) }
                            put("includeDomains", JsonArray(includeDomains.map(::JsonPrimitive)))
                            put("excludeDomains", JsonArray(excludeDomains.map(::JsonPrimitive)))
                        }
                    } else {
                        null
                    }
                    return dev.chungjungsoo.gptmobile.data.research.ResearchDocumentResult(
                        url = current.toString(),
                        content = plainText,
                        truncated = partial,
                        bodyChunks = chunks,
                        links = links,
                        status = if (partial) "partially_read" else "read",
                        citationMetadata = metadata + figures,
                        sourceBytesRead = sourceBytesRead,
                        sourceBytesExpected = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()?.takeIf { it >= 0 },
                        sourceComplete = !extractionIncomplete,
                        sourceSha256 = documentSha256,
                        textStartOffset = if (selectedPassages) null else documentTextOffset,
                        textEndOffset = if (selectedPassages) null else documentTextOffset + plainText.length,
                        extractedTextCharacters = normalizedText.length,
                        truncationReasons = buildList {
                            if (image) add("OCR_TEXT_ONLY: chart geometry, colors and values were not independently verified.")
                            if (boundedBody.truncated) add("SOURCE_BYTE_LIMIT: bytes after ${boundedBody.bytes.size} were not read.")
                            document?.note?.let { add("DOCUMENT_RANGE: $it") }
                            if (selectedPassages) {
                                add("OUTPUT_LIMIT: selected non-contiguous passages. Omitted text was not delivered.")
                            } else if (displayTruncated) {
                                add(
                                    "OUTPUT_LIMIT: characters $documentTextOffset–${documentTextOffset + plainText.length} of ${normalizedText.length} were delivered; ${if (nextArguments != null) {
                                        "follow nextReadArguments for remaining text before later pages"
                                    } else if (chunks.isEmpty()) {
                                        "the omitted text is not available in this result"
                                    } else {
                                        "retained chunks must be examined separately"
                                    }}."
                                )
                            }
                            if (documentTextOffset > 0) add("TEXT_RANGE: preceding characters belong to the earlier excerpt.")
                        },
                        firstPage = document?.firstPage,
                        lastPage = document?.lastPage,
                        totalPages = document?.totalPages,
                        nextReadArguments = nextArguments,
                        extractionWarnings = if (image) listOf(ChartImageReader.WARNING) else document?.warnings.orEmpty(),
                        httpCache = dev.chungjungsoo.gptmobile.data.crawl.CrawlHttpCache.capture(
                            listOf("cache-control", "pragma", "date", "age", "expires", "vary", "set-cookie", "etag", "last-modified").mapNotNull { name -> response.headers.getAll(name)?.let { name to if (name == "set-cookie") "present" else it.joinToString(",").take(4096) } }.toMap(),
                            System.currentTimeMillis()
                        )
                    )
                }
                val note = "\n[Source excerpt truncated; the full document was not examined.]"
                val selected = if (selection != null &&
                    research == null &&
                    !includeLinks &&
                    !extractDocument &&
                    document == null &&
                    documentTextOffset == 0 &&
                    remainingText.toByteArray().size > outputCap
                ) {
                    selection.excerpt(remainingText, outputCap - note.toByteArray().size)
                } else {
                    null
                }
                fun fitText(value: String, bytes: Int): String {
                    val prefix = truncateUtf8(value, bytes)
                    if (reportScope != null && prefix != value) return prefix.substringBeforeLast('\n', "")
                    return if (image) ChartImageReader.completeRows(value, prefix) else prefix
                }
                var plainText = selected ?: fitText(remainingText, outputCap)
                var documentResult = resultForText(plainText)
                if (outputAllowance != null && (includeLinks || extractDocument || document != null)) {
                    // Discovery metadata must never crowd the actual article out of a small result.
                    if (figures.isNotEmpty() && resultForText(truncateUtf8(plainText, 512)).toJson().toString().toByteArray().size > outputAllowance) {
                        figures = emptyMap()
                        documentResult = resultForText(plainText)
                    }
                    // Leave space for the exact cursor, source identity and evidence qualifications.
                    // Otherwise the outer tool budget would discard the whole JSON record.
                    while (plainText.isNotEmpty()) {
                        val excess = documentResult.toJson().toString().toByteArray().size - outputAllowance
                        if (excess <= 0) break
                        plainText = fitText(plainText, (plainText.toByteArray().size - excess - 64).coerceAtLeast(0))
                        documentResult = resultForText(plainText)
                    }
                    if (documentResult.toJson().toString().toByteArray().size > outputAllowance || plainText.isEmpty() && remainingText.isNotEmpty()) {
                        return@request error(
                            callId,
                            "The document excerpt and its continuation details do not fit in the available response space. No additional text was delivered; continue when more response space is available.",
                            dispatched = true,
                            code = "BUDGET_EXHAUSTED"
                        ).copy(
                            outputBudgetExhausted = true,
                            executionReceipt = searchOperationReceipt(callId, "read_url", "OUTPUT_ADMISSION", true, true, "BUDGET_EXHAUSTED"),
                            retainedContent = ToolResultContent.Json(resultForText(remainingText).toJson())
                        )
                    }
                }
                val content = if (includeLinks || extractDocument || document != null) {
                    ToolResultContent.Json(documentResult.toJson())
                } else {
                    ToolResultContent.Text(if (documentResult.truncated) truncateUtf8(plainText, (outputCap - note.toByteArray().size).coerceAtLeast(0)) + note.takeIf { outputCap >= it.toByteArray().size }.orEmpty() else plainText)
                }
                AgentToolResult(
                    callId = callId,
                    content = content,
                    isError = false,
                    retainedContent = ToolResultContent.Json(documentResult.toJson()).takeUnless { content is ToolResultContent.Json }
                )
            }
            if (result != null) return result
        }
    }

    private suspend fun <T> request(uri: URI, contentPage: Boolean, onRequestStarted: () -> Unit, consume: suspend (HttpResponse) -> T): T {
        val policy = kotlinx.coroutines.currentCoroutineContext()[CrawlerRequestPolicy]
        return if (policy != null) policy.acquire(uri.toString()) { requestAdmitted(uri, contentPage, onRequestStarted, consume) } else requestAdmitted(uri, contentPage, onRequestStarted, consume)
    }

    private class PageWindowExpired : Exception()

    private suspend fun requirePageWindow() {
        val context = kotlinx.coroutines.currentCoroutineContext()
        if (context[ReadUrlDeadline]?.remainingMillis() == 0L || context[AdaptiveWebSearch]?.remainingAcquisitionMillis() == 0L) throw PageWindowExpired()
    }

    private suspend fun <T> requestAdmitted(uri: URI, contentPage: Boolean, onRequestStarted: () -> Unit, consume: suspend (HttpResponse) -> T): T = dev.chungjungsoo.gptmobile.data.agent.withResearchAcquisitionPermit(uri.toString()) {
        requirePageWindow()
        // Redirect and policy requests still charge the physical request and byte ledgers.
        // Only the first request for a content page consumes the content-page allowance.
        if (contentPage) kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.ResearchAcquisitionContext]?.root?.reserveAcquisition(page = true)
        val gate = dev.chungjungsoo.gptmobile.data.research.academic.ResearchConnectivityGate.shared
        val lease = gate.acquire(uri.host) ?: throw ReadUrlException("DNS_RECOVERY: waiting for network recovery")
        try {
            val pinnedAddresses = resolveSafe(uri.host)
            gate.resolved(uri.host)
            val pinnedDns = Dns { hostname ->
                if (!hostname.equals(uri.host, ignoreCase = true)) throw UnknownHostException(hostname)
                pinnedAddresses
            }
            // ponytail: per-call client isolates DNS pins; pool per agent run only if profiling shows setup cost matters.
            val client = HttpClient(OkHttp) {
                install(dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolStatisticsHttpPlugin)
                install(dev.chungjungsoo.gptmobile.data.network.PrivateExternalServiceGate)
                followRedirects = false
                install(io.ktor.client.plugins.HttpTimeout) {
                    connectTimeoutMillis = 8_000
                    socketTimeoutMillis = 12_000
                    requestTimeoutMillis = 20_000
                }
                engine {
                    dns = pinnedDns
                    clientCacheSize = 0
                    config {
                        followRedirects(false)
                        followSslRedirects(false)
                        proxy(Proxy.NO_PROXY)
                    }
                }
            }
            try {
                val crawler = kotlinx.coroutines.currentCoroutineContext()[CrawlerRequestPolicy] != null || kotlinx.coroutines.currentCoroutineContext()[CrawlerRobotsRequest] != null
                val request = client.prepareGet(uri.toASCIIString()) {
                    if (crawler) header(HttpHeaders.UserAgent, CrawlPolicy.USER_AGENT)
                }
                requirePageWindow()
                onRequestStarted()
                request.execute { response ->
                    gate.success(uri.host)
                    consume(response)
                }
            } finally {
                client.close()
            }
        } catch (failure: Exception) {
            gate.failed(uri.host, failure)
            throw failure
        } finally {
            gate.release(lease)
        }
    }

    private suspend fun resolveSafe(host: String): List<InetAddress> {
        val addresses = try {
            // The platform resolver blocks its thread and ignores cancellation. Wait for it
            // from here, so a slow lookup cannot hold a page past its own time limit.
            lookups.async { runCatching { dns.lookup(host) } }.await().getOrThrow()
        } catch (exception: UnknownHostException) {
            throw UnknownHostException("DNS lookup failed")
        }
        if (addresses.isEmpty()) throw UnknownHostException("DNS lookup failed")
        if (addresses.any { !allowAddress(it) && SpecialUseAddress.isSpecialUse(it) }) {
            throw ReadUrlException("unsafe DNS address rejected")
        }
        return addresses
    }

    private suspend fun readBounded(response: HttpResponse, host: String, bodyLimit: Int = MAX_BODY_BYTES): BoundedBody {
        val contentLength = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()?.takeIf { it >= 0 }
        val channel = response.bodyAsChannel()
        val output = ByteArrayOutputStream(minOf(8192, bodyLimit))
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var consumed = 0L
        var overflow = false
        while (true) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            // Read one extra byte to distinguish an exact-sized response from a truncated prefix.
            val read = channel.readAvailable(buffer, 0, minOf(buffer.size, bodyLimit - output.size() + 1))
            if (read < 0) break
            if (read == 0) {
                yield()
                continue
            }
            if (kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.ResearchAcquisitionContext]?.budget?.tryChargeDownloadedBytes(read) == false) throw ReadUrlException("BUDGET_EXHAUSTED: the configured research download limit has been reached", dispatched = true)
            consumed += read
            val retained = minOf(read, bodyLimit - output.size())
            output.write(buffer, 0, retained)
            if (retained < read) {
                overflow = true
                break
            }
        }
        val truncated = overflow || (contentLength != null && consumed < contentLength)
        if (truncated) {
            AppLogRecorder.record(
                "ReadUrl",
                "Read bounded oversized source · host=${host.take(160)} · retainedBytes=${output.size()} · consumedBytes=$consumed · expectedBytes=${contentLength ?: "unknown"} · maxBytes=$bodyLimit",
                "W"
            )
        }
        return BoundedBody(output.toByteArray(), truncated, consumed, contentLength)
    }

    private fun documentContinuationError(arguments: JsonObject): String? {
        if ("documentTextOffset" in arguments) {
            val offset = (arguments["documentTextOffset"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
            if (offset == null || offset !in 0..80000) {
                return "documentTextOffset must be an integer from 0 to 80000. Use the previous nextReadArguments unchanged."
            }
            if (offset > 0 && "expectedDocumentSha256" !in arguments) {
                return "A positive documentTextOffset requires expectedDocumentSha256. Copy the previous nextReadArguments unchanged. If unavailable, omit the offset and start a fresh read under the same domain limits."
            }
        }
        if ("expectedDocumentSha256" in arguments && (arguments["expectedDocumentSha256"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.matches(Regex("[a-f0-9]{64}")) != true) {
            return "expectedDocumentSha256 must be the exact document identity from the previous nextReadArguments."
        }
        return null
    }

    private fun parseUrl(arguments: JsonObject): URI? {
        if (arguments.keys.any { it !in setOf("url", "includeLinks", "includeDomains", "excludeDomains", "extractDocument", "documentPageStart", "documentPageLimit", "documentTextOffset", "expectedDocumentSha256") }) return null
        if ("extractDocument" in arguments && (arguments["extractDocument"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull == null) return null
        if ("includeLinks" in arguments && (arguments["includeLinks"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull == null) return null
        for (name in listOf("documentPageStart", "documentPageLimit")) {
            if (name !in arguments) continue
            val number = (arguments[name] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return null
            if (number < 1 || name == "documentPageLimit" && number > 100) return null
        }
        for (name in listOf("includeDomains", "excludeDomains")) {
            if (name !in arguments) continue
            val domains = arguments[name] as? JsonArray ?: return null
            if (domains.size > 20 || domains.any { (it as? JsonPrimitive)?.takeIf { entry -> entry.isString }?.content?.matches(Regex("[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+")) != true }) return null
        }
        val value = (arguments["url"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim().orEmpty()
        if (value.isBlank()) return null
        return runCatching { URI(value) }.getOrNull()?.takeIf { it.isAllowedUrl() }
    }

    private fun String.charsetOrUtf8(): Charset = runCatching { ContentType.parse(this).charset() }
        .getOrNull()
        ?: StandardCharsets.UTF_8

    private fun parseResolvedRedirect(base: URI, location: String, status: Int): URI {
        val next = base.toString().toHttpUrlOrNull()?.resolve(location)?.newBuilder()?.fragment(null)?.build()?.toUri()
            ?: throw ReadUrlException("malformed redirect URL", dispatched = true, httpStatus = status, redirectRefusal = RedirectRefusal.LOCATION_INVALID)
        if (!next.isAllowedUrl()) throw ReadUrlException("malformed redirect URL", dispatched = true, httpStatus = status, redirectRefusal = RedirectRefusal.LOCATION_INVALID)
        return next
    }

    private fun URI.isAllowedUrl(): Boolean {
        val scheme = scheme?.lowercase(Locale.US) ?: return false
        if (scheme != "http" && scheme != "https") return false
        if (host.isNullOrBlank()) return false
        if (rawUserInfo != null || rawFragment != null) return false
        return try {
            toURL()
            true
        } catch (ignored: Exception) {
            false
        }
    }

    private fun recordFailure(uri: URI, category: String, exceptionType: String, detail: String?) {
        AppLogRecorder.record(
            "ReadUrl",
            "Read failed · host=${uri.host.orEmpty().take(160)} · category=$category · exception=$exceptionType" +
                detail?.takeIf { it.isNotBlank() }?.let { " · detail=${it.take(240)}" }.orEmpty(),
            "W"
        )
    }

    private fun observedFailure(result: AgentToolResult, observation: String) =
        result.copy(executionReceipt = JsonObject(result.executionReceipt.orEmpty() + ("reader_refusal" to JsonPrimitive(observation))))

    private fun deniedOrigin(callId: String) =
        cachedRefusal(
            observedFailure(error(callId, "Read URL failed: this host denied access earlier in this turn. Choose another source.", code = "SOURCE_ACCESS_BLOCKED"), "TURN_DENIAL_CACHE")
        )

    private fun cachedRefusal(result: AgentToolResult): AgentToolResult = result.copy(
        executionReceipt = JsonObject(
            result.executionReceipt.orEmpty() + mapOf(
                "retryable" to JsonPrimitive(false),
                "request_replay_allowed" to JsonPrimitive(false),
                "recovery_action" to JsonPrimitive("USE_RETAINED_EVIDENCE_OR_ANOTHER_AUTHORIZED_SOURCE")
            )
        )
    )

    private fun sourceUnavailable(callId: String, detail: String, observation: String, status: Int? = null): AgentToolResult {
        val code = readUrlObservedStatusCode(status) ?: "SOURCE_UNAVAILABLE"
        val result = error(callId, "Read URL failed: $detail", code = code)
        val cached = cachedRefusal(result)
        return cached.copy(
            executionReceipt = JsonObject(
                cached.executionReceipt.orEmpty() + buildMap {
                    put("source_availability_observation", JsonPrimitive(observation))
                    if (observation == "TIMEOUT_COOLDOWN") put("original_error_code", JsonPrimitive("TIMEOUT"))
                    // This is the observed source status, not a claim that another request occurred.
                    status?.let { put("sourceHttpStatus", JsonPrimitive(it)) }
                }
            )
        )
    }

    private fun error(callId: String, message: String, dispatched: Boolean = false, requestSent: Boolean? = dispatched, status: Int? = null, code: String = readerFailureCode(message, status)): AgentToolResult = AgentToolResult(
        callId = callId,
        content = ToolResultContent.Text(message.take(ERROR_BYTES)),
        isError = true,
        errorCode = code,
        dispatched = dispatched,
        executionReceipt = readUrlFailureReceipt(callId, dispatched, requestSent, code, status),
        retainedContent = ToolResultContent.Json(
            dev.chungjungsoo.gptmobile.data.research.ResearchDocumentResult(
                url = "",
                status = readerFailureStatus(code),
                failureCode = code,
                failureReason = message.take(ERROR_BYTES)
            ).toJson()
        )
    )

    private fun readerFailureCode(message: String, status: Int? = null): String = when {
        status != null -> readUrlObservedStatusCode(status) ?: "SOURCE_HTTP_ERROR"
        "BUDGET_EXHAUSTED" in message -> "BUDGET_EXHAUSTED"
        "SOURCE_CHANGED" in message -> "SOURCE_CHANGED"
        "document text offset" in message -> "INVALID_ARGUMENTS"
        "url must be a valid" in message -> "INVALID_ARGUMENTS"
        "JAVA_HEAP_PRESSURE" in message -> "JAVA_HEAP_PRESSURE"
        "DNS_RECOVERY" in message -> "DNS_RECOVERY"
        "DNS" in message -> "DNS_FAILED"
        "redirect" in message.lowercase() -> "REDIRECT_FAILED"
        "403" in message || "401" in message || "denied access" in message -> "SOURCE_ACCESS_BLOCKED"
        "rate-limit" in message || "429" in message -> "RATE_LIMITED"
        "timed out" in message || "deadline" in message -> "TIMEOUT"
        else -> "READER_FAILED"
    }

    private fun readerFailureStatus(code: String): String = when (code) {
        "JAVA_HEAP_PRESSURE", "BUDGET_EXHAUSTED" -> "waiting_capacity"
        "DNS_RECOVERY", "DNS_FAILED" -> "offline"
        "SOURCE_ACCESS_BLOCKED" -> "blocked"
        "SOURCE_PAYMENT_REQUIRED" -> "payment_required"
        "RATE_LIMITED" -> "rate_limited"
        "REDIRECT_FAILED" -> "redirect_failed"
        "SOURCE_CHANGED" -> "source_changed"
        "TIMEOUT" -> "timeout"
        else -> "unavailable"
    }

    private companion object {
        private val requestLocks = Array(32) { Mutex() }
        private data class MissingSource(val until: Long, val status: Int)
        private val missingUntil = ConcurrentHashMap<String, MissingSource>()

        // Abandoned lookups finish here. The bound keeps an unreachable resolver from using every I/O thread.
        private val lookups = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(8))
        const val MAX_BODY_BYTES = 1024 * 1024 // 1 MB bounded buffer to prevent OOM
        const val MAX_OUTPUT_BYTES = 64 * 1024 // 64 KB output limit aligned with tests
        const val ERROR_BYTES = 2000
        const val TIMEOUT_COOLDOWN_NANOS = 10_000_000_000L
        const val MAX_REDIRECTS = 5
        const val PAGES_SPENT = "This answer has opened every page it may. Do not call a page reader again. Answer from the pages and search results already collected."
        val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)
    }
}

internal object SpecialUseAddress {
    fun isSpecialUse(address: InetAddress): Boolean {
        if (
            address.isAnyLocalAddress ||
            address.isLoopbackAddress ||
            address.isLinkLocalAddress ||
            address.isSiteLocalAddress ||
            address.isMulticastAddress
        ) {
            return true
        }
        return when (address) {
            is Inet4Address -> isSpecialUseIpv4(address.address)
            is Inet6Address -> isSpecialUseIpv6(address.address)
            else -> false
        }
    }

    private fun isSpecialUseIpv4(bytes: ByteArray): Boolean {
        val a = bytes[0].toInt() and 0xff
        val b = bytes[1].toInt() and 0xff
        val c = bytes[2].toInt() and 0xff
        return a == 0 ||
            a == 10 ||
            a == 127 ||
            (a == 169 && b == 254) ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168) ||
            (a == 100 && b in 64..127) ||
            (a == 192 && b == 0 && c == 0) ||
            (a == 192 && b == 0 && c == 2) ||
            (a == 198 && (b == 18 || b == 19)) ||
            (a == 198 && b == 51 && c == 100) ||
            (a == 203 && b == 0 && c == 113) ||
            a >= 224
    }

    private fun isSpecialUseIpv6(bytes: ByteArray): Boolean {
        val first = bytes[0].toInt() and 0xff
        val second = bytes[1].toInt() and 0xff
        return first == 0xfc ||
            first == 0xfd ||
            (first == 0x20 && second == 0x01 && bytes[2].toInt() == 0x0d && (bytes[3].toInt() and 0xff) == 0xb8) ||
            isTeredo(bytes) ||
            isLocalNat64(bytes) ||
            nat64Ipv4(bytes)?.let(::isSpecialUseIpv4) == true ||
            sixToFourIpv4(bytes)?.let(::isSpecialUseIpv4) == true ||
            ipv4Mapped(bytes)?.let(::isSpecialUseIpv4) == true ||
            ipv4Compatible(bytes)?.let(::isSpecialUseIpv4) == true
    }

    private fun isTeredo(bytes: ByteArray): Boolean = bytes.matchesPrefix(0x20, 0x01, 0x00, 0x00)

    private fun isLocalNat64(bytes: ByteArray): Boolean = bytes.matchesPrefix(0x00, 0x64, 0xff, 0x9b, 0x00, 0x01)

    private fun nat64Ipv4(bytes: ByteArray): ByteArray? {
        if (!bytes.matchesPrefix(0x00, 0x64, 0xff, 0x9b) || bytes.sliceArray(4..11).any { it.toInt() != 0 }) return null
        return bytes.copyOfRange(12, 16)
    }

    private fun sixToFourIpv4(bytes: ByteArray): ByteArray? {
        if (!bytes.matchesPrefix(0x20, 0x02)) return null
        return bytes.copyOfRange(2, 6)
    }

    private fun ipv4Mapped(bytes: ByteArray): ByteArray? {
        if (bytes.size != 16) return null
        if (bytes.take(10).any { it.toInt() != 0 }) return null
        if ((bytes[10].toInt() and 0xff) != 0xff || (bytes[11].toInt() and 0xff) != 0xff) return null
        return bytes.copyOfRange(12, 16)
    }

    private fun ipv4Compatible(bytes: ByteArray): ByteArray? {
        if (bytes.size != 16 || bytes.take(12).any { it.toInt() != 0 }) return null
        return bytes.copyOfRange(12, 16)
    }

    private fun ByteArray.matchesPrefix(vararg prefix: Int): Boolean = prefix.indices.all { index ->
        (this[index].toInt() and 0xff) == prefix[index]
    }
}

private enum class RedirectRefusal { DOMAIN_SCOPE, HOP_LIMIT, LOCATION_MISSING, LOOP, LOCATION_INVALID }

private class ReadUrlException(message: String, val dispatched: Boolean = false, val httpStatus: Int? = null, val redirectRefusal: RedirectRefusal? = null, val retryAfterAtMillis: Long? = null, val documentFailure: Exception? = null, val documentBytesReceived: Boolean = false) : Exception(message)

private data class BoundedBody(
    val bytes: ByteArray,
    val truncated: Boolean,
    val consumedBytes: Long = bytes.size.toLong(),
    val expectedBytes: Long? = null
)

/** Head metadata belongs to this permitted response, never a separately fetched provider. */
private fun capturedCitationMetadata(html: String): Map<String, String> {
    val prefix = truncateUtf8(html, 64 * 1024)
    val end = Regex("(?i)</head\\s*>").find(prefix)?.range?.first ?: prefix.length
    val head = org.jsoup.Jsoup.parse(prefix.take(end)).head()
    val allowed = setOf("citation_doi", "citation_pmid", "citation_pmcid", "citation_article_type")
    return head.select("meta[name][content]").asSequence().take(128)
        .map { it.attr("name").lowercase(Locale.ROOT) to truncateUtf8(it.attr("content").trim(), 512) }
        .filter { it.first in allowed && it.second.isNotBlank() }.groupBy({ it.first }, { it.second })
        .mapNotNull { (key, values) -> values.distinct().singleOrNull()?.let { key to it } }.toMap()
}

private fun androidHtmlToText(html: String): String {
    val articleBodies = Regex(
        """"articleBody"\s*:\s*"((?:\\.|[^"\\])*)"""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    ).findAll(html).map { match ->
        match.groupValues[1]
            .replace("\\n", " ")
            .replace("\\r", " ")
            .replace("\\t", " ")
            .replace("\\\"", "\"")
            .replace("\\/", "/")
    }.filter { it.isNotBlank() }.take(3).toList()

    // Strip non-visible blocks one tag at a time. A single regex with a numeric
    // back-reference was fragile under the Android/JVM regex implementations and
    // could leak consent-manager JavaScript into the extracted article text.
    var visibleHtml = html
    listOf("script", "style", "noscript", "template", "svg", "nav", "header", "footer", "aside").forEach { tag ->
        visibleHtml = Regex(
            """<$tag\b[^>]*>.*?</$tag\s*>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        ).replace(visibleHtml, " ")
    }
    StructuredPageText.extract(visibleHtml)?.let { visible ->
        return (articleBodies + visible).filter { it.isNotBlank() }.distinct().joinToString("\n\n")
    }
    // Prefer article/main content so navigation and consent text cannot consume the output cap.
    val article = Regex("""<(?:article|main)\b[^>]*>(.*?)</(?:article|main)\s*>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        .find(visibleHtml)?.groupValues?.get(1)
    if (!article.isNullOrBlank()) visibleHtml = article
    val visible = runCatching {
        Html.fromHtml(visibleHtml, Html.FROM_HTML_MODE_LEGACY).toString()
    }.getOrElse {
        // Local JVM tests and non-Android execution paths do not provide the
        // android.text.Html logging/runtime stack. Keep URL reading functional
        // with a conservative tag-strip fallback after active blocks are removed.
        visibleHtml
            .replace(Regex("""<!--.*?-->""", setOf(RegexOption.DOT_MATCHES_ALL)), " ")
            .replace(Regex("""<[^>]+>"""), " ")
            .replace("&nbsp;", " ", ignoreCase = true)
            .replace("&amp;", "&", ignoreCase = true)
            .replace("&lt;", "<", ignoreCase = true)
            .replace("&gt;", ">", ignoreCase = true)
            .replace("&quot;", "\"", ignoreCase = true)
            .replace("&#39;", "'", ignoreCase = true)
    }
    return (articleBodies + visible).filter { it.isNotBlank() }.distinct().joinToString("\n\n")
}

private fun isTextContent(contentType: String): Boolean {
    val type = contentType.substringBefore(";").trim().lowercase(Locale.US)
    return type.startsWith("text/") ||
        type == "application/json" ||
        type == "application/xml" ||
        type == "application/xhtml+xml" ||
        type.endsWith("+json") ||
        type.endsWith("+xml")
}

private fun isHtmlContent(contentType: String): Boolean {
    val type = contentType.substringBefore(";").trim().lowercase(Locale.US)
    return type == "text/html" || type == "application/xhtml+xml"
}

private fun normalizeWhitespace(value: String): String = value.replace(Regex("\\s+"), " ").trim()

private fun truncateUtf8(value: String, maxBytes: Int): String {
    val result = StringBuilder()
    var index = 0
    var bytes = 0
    while (index < value.length) {
        val codePoint = value.codePointAt(index)
        val chunk = String(Character.toChars(codePoint))
        val chunkBytes = chunk.toByteArray(StandardCharsets.UTF_8).size
        if (bytes + chunkBytes > maxBytes) break
        result.append(chunk)
        bytes += chunkBytes
        index += Character.charCount(codePoint)
    }
    return result.toString()
}

/** EOF is required: an oversized binary prefix is never handed to a document parser. */
internal suspend fun copyCompleteDocument(read: suspend (ByteArray) -> Int, write: (ByteArray, Int) -> Unit, maxBytes: Int = 16 * 1024 * 1024) {
    val buffer = ByteArray(8192)
    var total = 0
    while (true) {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        val count = read(buffer)
        if (count < 0) return
        if (count == 0) {
            yield()
            continue
        }
        if (count > maxBytes - total) throw ReadUrlException("document exceeds the bounded extraction limit. Attach it or choose another source", dispatched = true)
        write(buffer, count)
        total += count
    }
}
