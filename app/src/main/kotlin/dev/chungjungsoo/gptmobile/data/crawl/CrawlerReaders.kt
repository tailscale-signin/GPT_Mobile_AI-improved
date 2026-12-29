package dev.chungjungsoo.gptmobile.data.crawl

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.ReadUrlTool
import dev.chungjungsoo.gptmobile.data.agent.tool.SpecialUseAddress
import dev.chungjungsoo.gptmobile.data.agent.tool.crawlerArguments
import dev.chungjungsoo.gptmobile.data.agent.tool.pageText
import dev.chungjungsoo.gptmobile.data.agent.tool.researchPayload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

internal class CrawlerAcquisitionOnly : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<CrawlerAcquisitionOnly>
}

/** A saved job carries its original research budget through concurrent reader and inference calls. */
internal class CrawlerRunContext(private val original: CrawlScope) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<CrawlerRunContext>

    val revision: String get() = original.revision

    fun scopeFor(current: CrawlScope): CrawlScope {
        require(original.evidenceScope == current.evidenceScope) { "Crawler job belongs to a different conversation or permission revision" }
        return original
    }
}

/** Remote evidence needs an opaque, durable authority; unknown authority is never reusable. */
internal fun crawlerEngineIdentity(selectionId: String, connectionUid: String?, authorizationIdentity: String?): String? {
    if (connectionUid == null) return selectionId
    if (authorizationIdentity?.matches(Regex("[a-f0-9]{64}")) != true) return null
    return crawlHash("crawler-engine:v1:$selectionId:$authorizationIdentity")
}

/** Recognized source gates are terminal for managed fallback, even when HTTP returned success. */
internal enum class CrawlerContentRefusal(val code: String, val detail: String) {
    ACCESS_CHALLENGE("SOURCE_ACCESS_CHALLENGE", "The source requires an access challenge; managed reader fallback stopped."),
    CONSENT_REQUIRED("SOURCE_CONSENT_REQUIRED", "The source requires consent; managed reader fallback stopped."),
    ACCESS_BLOCKED("SOURCE_ACCESS_BLOCKED", "The source requires access or browser state; managed reader fallback stopped."),
    JAVASCRIPT_REQUIRED("SOURCE_JAVASCRIPT_REQUIRED", "The source requires JavaScript; select a supported acquisition route explicitly."),
    SCRIPT_SHELL("SOURCE_SCRIPT_SHELL", "The reader returned a script shell without usable evidence; select a supported acquisition route explicitly.");

    companion object {
        fun fromCode(code: String?): CrawlerContentRefusal? = entries.firstOrNull { it.code == code } ?: when (code) {
            "CHALLENGE", "CAPTCHA", "BLOCKED" -> ACCESS_CHALLENGE
            "CONSENT_REQUIRED" -> CONSENT_REQUIRED
            "AUTH_REQUIRED", "SOURCE_FORBIDDEN", "LOGIN_REQUIRED" -> ACCESS_BLOCKED
            "JAVASCRIPT_REQUIRED", "JS_REQUIRED" -> JAVASCRIPT_REQUIRED
            "SCRIPT_SHELL" -> SCRIPT_SHELL
            else -> null
        }
    }
}

internal class CrawlerContentRefused(val refusal: CrawlerContentRefusal) : IllegalStateException("${refusal.code}: ${refusal.detail}")

/** Keep typed provider observations separate from untrusted error prose. */
internal class CrawlerReaderFailure(
    val code: String?,
    val httpStatus: Int?,
    detail: String
) : IllegalStateException("${code.orEmpty()} ${detail.take(240)}")

/** A pre-dispatch adapter incompatibility is not a source failure or permission grant. */
internal class CrawlerAdapterContractRejected(detail: String) : IllegalStateException("CRAWLER_POLICY_UNVERIFIED: $detail")

internal fun crawlerStopsFallback(error: Exception): Boolean {
    if (error is CrawlerPolicyDenied || error is CrawlerContentRefused) return true
    if (error is CrawlerReaderFailure) {
        if (error.httpStatus in setOf(401, 402, 403, 407, 429, 451)) return true
        if (error.code in setOf(
                "PERMISSION_DENIED", "AUTH_REQUIRED", "SOURCE_FORBIDDEN", "SOURCE_ACCESS_BLOCKED",
                "SOURCE_PAYMENT_REQUIRED", "SOURCE_SCOPE_BLOCKED", "ROBOTS_DENIED", "ROBOTS_POLICY_UNAVAILABLE",
                "ROBOTS_DISALLOWED", "ROBOTS_UNAVAILABLE", "ACCOUNTING_UNAVAILABLE", "INFERENCE_OUTCOME_UNKNOWN",
                "CRAWLER_PERMISSION_REVOKED", "NETWORK_TIMEOUT", "CANCELLED",
                "RATE_LIMITED", "SOURCE_CHANGED", "INVALID_ARGUMENTS", "PAGE_EFFORT_EXHAUSTED",
                "RETRIEVAL_PAGE_BUDGET_EXHAUSTED", "BUDGET_EXHAUSTED"
            )
        ) {
            return true
        }
    }
    val detail = error.message.orEmpty()
    return detail.contains("BUDGET_EXHAUSTED") ||
        detail.contains("permission", ignoreCase = true) ||
        Regex("(?i)HTTP (401|402|403|407|429|451)|RATE_LIMITED|CHALLENGE|CAPTCHA|AUTH_REQUIRED|ROBOTS_DENIED|SOURCE_ACCESS_BLOCKED|SOURCE_PAYMENT_REQUIRED|unsafe DNS|outside allowed domain").containsMatchIn(detail)
}

/** Only the versioned companion fetch envelope is interpreted, never page text. */
internal fun crawlerCompanionFailureCode(value: kotlinx.serialization.json.JsonElement): String? {
    val outer = value as? JsonObject ?: return null
    val envelope = outer["structuredContent"] as? JsonObject ?: outer
    if (envelope["schemaVersion"] != JsonPrimitive(1) || envelope["operation"] != JsonPrimitive("fetch")) return null
    val error = envelope["error"] as? JsonObject ?: return null
    val code = (error["code"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    // Companion transport errors may correspond to an unreconciled physical request.
    if (code in setOf("NETWORK_ERROR", "NETWORK_TIMEOUT", "ACCOUNTING_UNAVAILABLE")) return "ACCOUNTING_UNAVAILABLE"
    return code?.takeIf { it.matches(Regex("[A-Z][A-Z0-9_]{0,63}")) } ?: "ACCOUNTING_UNAVAILABLE"
}

/** Only typed transient observations trip the circuit; refusal and unqualified schema never do. */
internal fun crawlerTransientFailure(error: Exception): Boolean {
    if (crawlerStopsFallback(error)) return false
    return when (error) {
        is CrawlerReaderFailure -> error.httpStatus in setOf(500, 502, 503, 504) ||
            (error.httpStatus == null && error.code in setOf("TIMEOUT", "DNS_FAILED", "DNS_RECOVERY", "SOURCE_SERVER_ERROR", "TRANSPORT_TIMEOUT", "CONNECTION_FAILED", "NETWORK_ERROR"))
        is java.net.SocketTimeoutException, is java.net.ConnectException, is java.net.UnknownHostException -> true
        else -> false
    }
}

/** Keep the existing bounded detector; classify its refusal without publishing the source body. */
internal fun crawlerContentRefusal(text: String): CrawlerContentRefusal? {
    if (!dev.chungjungsoo.gptmobile.data.agent.tool.looksLikeConsentOrScriptShell(text)) return null
    val normalized = text.lowercase(java.util.Locale.ROOT)
    return when {
        listOf("verify you are human", "checking your browser", "complete the captcha", "performing security verification").any { it in normalized } -> CrawlerContentRefusal.ACCESS_CHALLENGE
        listOf("onetrust", "cookie preferences", "privacy choices", "consent manager", "manage preferences", "accept all cookies", "do not sell").any { it in normalized } -> CrawlerContentRefusal.CONSENT_REQUIRED
        listOf("enable javascript and cookies to continue", "please enable cookies", "cookies must be enabled", "cookies are disabled", "enable cookies in your browser", "your browser does not support cookies", "enable cookies to continue", "browser will redirect to your requested content").any { it in normalized } -> CrawlerContentRefusal.ACCESS_BLOCKED
        "enable javascript" in normalized || "please turn javascript on" in normalized -> CrawlerContentRefusal.JAVASCRIPT_REQUIRED
        else -> CrawlerContentRefusal.SCRIPT_SHELL
    }
}

/** Explicit dated replay identity only. No archive lookup or live-site fallback. */
internal fun crawlerArchiveProvenance(requestedUrl: String, resolvedUrl: String): JsonObject? {
    fun archivePath(url: String): Boolean = java.net.URI(url).let { it.host.equals("web.archive.org", true) && it.rawPath.startsWith("/web/") }
    if (!archivePath(requestedUrl) && !archivePath(resolvedUrl)) return null
    fun parse(url: String): Triple<String, Boolean, String>? {
        if (!archivePath(url)) return null
        val uri = java.net.URI(url)
        val match = Regex("/web/([0-9]{1,14})(id_)?/(https?://.+)").matchEntire(uri.rawPath) ?: return null
        val original = runCatching { CrawlPolicy.url(match.groupValues[3] + (uri.rawQuery?.let { "?$it" } ?: "")) }.getOrNull() ?: return null
        return Triple(match.groupValues[1], match.groupValues[2] == "id_", original)
    }
    fun changed(): Nothing = throw CrawlerReaderFailure("SOURCE_CHANGED", null, "Archive replay identity could not be verified")
    val requested = parse(requestedUrl) ?: changed()
    val resolved = parse(resolvedUrl) ?: changed()
    if (resolved.first.length != 14 || requested.third != resolved.third) changed()
    val capture = runCatching {
        java.time.LocalDateTime.parse(resolved.first, java.time.format.DateTimeFormatter.ofPattern("uuuuMMddHHmmss").withResolverStyle(java.time.format.ResolverStyle.STRICT))
            .atOffset(java.time.ZoneOffset.UTC).format(java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME)
    }.getOrElse { changed() }
    return buildJsonObject {
        put("kind", "archive")
        put("provider", "internet_archive_wayback")
        put("originalUrl", resolved.third)
        put("requestedReplayUrl", requestedUrl)
        put("resolvedReplayUrl", resolvedUrl)
        put("requestedTimestamp", requested.first)
        put("resolvedTimestamp", resolved.first)
        put("captureTime", capture)
        put("captureTimeBasis", "resolved_replay_url")
        put("rawReplayRequested", resolved.second)
        put("liveContentVerified", false)
    }
}

internal data class CrawlEngine(val id: String, val name: String, val tool: AgentTool, val allowed: suspend () -> Boolean = { true }, val cacheEnabled: Boolean = true) {
    /** Always recheck the live declaration; a repaired schema must not stay quarantined. */
    fun checkedArguments(url: String): JsonObject {
        val definition = tool.definition
        if (id != "native" && !CrawlerRemotePolicy.supports(definition)) {
            throw CrawlerAdapterContractRejected("this reader does not declare complete robots, redirect, public-destination and source-cooldown enforcement")
        }
        return crawlerArguments(definition, url) ?: throw CrawlerAdapterContractRejected("Reader has no compatible URL schema")
    }

    fun hasCompatibleContract(url: String): Boolean = try {
        checkedArguments(url)
        true
    } catch (_: CrawlerAdapterContractRejected) {
        false
    }

    suspend fun read(callId: String, url: String): CrawlPage {
        check(allowed()) { "Crawler engine permission changed" }
        CrawlerOriginCooldown.requireAvailable(url)
        val requestPolicy = kotlinx.coroutines.currentCoroutineContext()[CrawlerRequestPolicy]
        val arguments = checkedArguments(url)
        val properties = tool.definition.inputSchema["properties"] as? JsonObject
        val bounded = JsonObject(arguments + if (properties?.containsKey("includeLinks") == true) mapOf("includeLinks" to JsonPrimitive(true)) else emptyMap())
        val scoped = if (properties?.containsKey("includeDomains") == true) JsonObject(bounded + ("includeDomains" to JsonArray(listOf(JsonPrimitive(if (id == "native") java.net.URI(url).host.removePrefix("www.") else java.net.URI(url).host))))) else bounded
        if (id !in setOf("native", "jina")) {
            check(kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.ResearchAcquisitionContext]?.root == null) { "RESEARCH_REMOTE_BUDGET_CONTRACT_UNAVAILABLE: This reader cannot enforce the accepted root request limit." }
            check(kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch]?.reservePage() != false) { "BUDGET_EXHAUSTED:PAGE_EFFORT_EXHAUSTED" }
            check(dev.chungjungsoo.gptmobile.data.retrieval.RetrievalPageAdmission.reserve()) { "BUDGET_EXHAUSTED:RETRIEVAL_PAGE_BUDGET_EXHAUSTED" }
        }
        val result = withContext(CrawlerAcquisitionOnly()) {
            if (id == "native") {
                tool.execute(callId, scoped)
            } else if (requestPolicy != null) {
                requestPolicy.acquire(url) { tool.execute(callId, scoped) }
            } else {
                CrawlerResourcePool.acquire(java.net.URI(url).host) { tool.execute(callId, scoped) }
            }
        }
        val content = result.retainedContent ?: result.content
        val rawPayload = content.researchPayload()
        val companionCode = if (id != "native") crawlerCompanionFailureCode(rawPayload) else null
        val failureCode = companionCode ?: result.errorCode
        val until = (result.executionReceipt?.get("retryAfterAtMillis") as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
        if (failureCode == "RATE_LIMITED" || result.executionReceipt?.get("httpStatus") == JsonPrimitive(429) || until != null) {
            val seconds = until?.let { ((it - System.currentTimeMillis()).coerceAtLeast(0) + 999) / 1000 }
            CrawlerOriginCooldown.defer(url, seconds?.toString())
            error("RATE_LIMITED: source cooldown applies to every selected reader")
        }
        check(allowed()) { "Crawler engine permission changed" }
        check(failureCode !in setOf("PAGE_EFFORT_EXHAUSTED", "RETRIEVAL_PAGE_BUDGET_EXHAUSTED", "BUDGET_EXHAUSTED", "CRAWLER_BUDGET_EXHAUSTED")) { "BUDGET_EXHAUSTED:$failureCode" }
        check(!result.toolCallBudgetExhausted && !result.outputBudgetExhausted) { "BUDGET_EXHAUSTED" }
        if (result.isError || companionCode != null) CrawlerContentRefusal.fromCode(failureCode)?.let { throw CrawlerContentRefused(it) }
        if (result.isError || companionCode != null) {
            val httpStatus = (result.executionReceipt?.get("httpStatus") as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
            throw CrawlerReaderFailure(failureCode, httpStatus, if (companionCode != null) "Companion acquisition failed; inspect the retained operation." else result.content.toString())
        }
        val payload = CrawlerCompanionEvidence.normalize(rawPayload, url)
        val text = pageText(payload).ifBlank { if (payload is JsonPrimitive && payload.isString) payload.content else "" }
        check(text.isNotBlank()) { "Reader returned no usable evidence" }
        crawlerContentRefusal(text)?.let { throw CrawlerContentRefused(it) }
        val body = text.take(60_000)
        val objectValue = payload as? JsonObject
        val finalUrl = (objectValue?.get("url") as? JsonPrimitive)?.contentOrNull ?: if (id == "native") url else error("CRAWLER_POLICY_UNVERIFIED: remote final URL missing")
        val hosts = requestPolicy?.hosts ?: setOf(java.net.URI(url).host)
        check(CrawlPolicy.inScope(finalUrl, hosts) != null) { "Crawler final URL is outside allowed domain scope" }
        val assurance = if (id == "native") buildJsonObject { put("assurance", "NATIVE_ENFORCED") } else CrawlerRemotePolicy.verify(objectValue, url, finalUrl, hosts)
        val archive = crawlerArchiveProvenance(url, finalUrl)
        val citationFields = (objectValue?.get("citationMetadata") as? JsonObject).orEmpty() - setOf("sourceKind", "archiveProvenance")
        val metadata = JsonObject(citationFields + (CrawlerRemotePolicy.RECEIPT_KEY to assurance) + if (archive != null) mapOf("sourceKind" to JsonPrimitive("archive"), "archiveProvenance" to archive) else emptyMap())
        val links = (objectValue?.get("links") as? JsonArray).orEmpty().mapNotNull { link ->
            (link as? JsonPrimitive)?.contentOrNull ?: ((link as? JsonObject)?.get("url") as? JsonPrimitive)?.contentOrNull
        }
        return CrawlPage(url, finalUrl, (objectValue?.get("title") as? JsonPrimitive)?.contentOrNull.orEmpty(), body, if (archive != null) emptyList() else links.take(100), id, body != text || (objectValue?.get("truncated") as? JsonPrimitive)?.booleanOrNull == true, metadata = metadata, retrievedAt = (objectValue?.get("retrievedAt") as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: System.currentTimeMillis(), httpCache = objectValue?.get("httpCache") as? JsonObject)
    }
}

/** Optional proxy route: sends only an explicitly selected public URL, never cookies or chat history. */
internal class JinaCrawlerReader(
    private val reader: AgentTool = ReadUrlTool(preserveLineBreaks = true),
    private val resolve: (String) -> List<java.net.InetAddress> = { java.net.InetAddress.getAllByName(it).toList() }
) : AgentTool {
    override val definition = AgentToolDefinition(
        "jina_crawler_fetch",
        "Read a public URL through the optional anonymous Jina Reader service. Shared anonymous limits apply; no page challenge bypass is attempted.",
        buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { put("url", buildJsonObject { put("type", "string") }) })
            put("required", JsonArray(listOf(JsonPrimitive("url"))))
            put("additionalProperties", false)
        }
    )
    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
        val url = CrawlPolicy.url((arguments["url"] as? JsonPrimitive)?.content.orEmpty())
        CrawlerOriginCooldown.requireAvailable(url)
        if (kotlinx.coroutines.currentCoroutineContext()[CrawlerRequestPolicy] != null) return AgentToolResult(callId, ToolResultContent.Text("Jina does not attest per-source robots and redirect enforcement for managed crawling. Select the native reader or a qualified companion."), true, errorCode = "CRAWLER_POLICY_UNVERIFIED", dispatched = false)
        val searchResult = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.tool.PublicSearchPage]?.covers(url) == true
        withContext(Dispatchers.IO) {
            val addresses = try {
                resolve(java.net.URI(url).host)
            } catch (unresolved: java.net.UnknownHostException) {
                // Only a page that a public search returned can continue without a local address.
                if (searchResult) null else throw unresolved
            }
            require(addresses == null || addresses.isNotEmpty() && addresses.none(SpecialUseAddress::isSpecialUse)) { "Jina cannot read private destinations" }
        }
        if (!reserve()) return AgentToolResult(callId, ToolResultContent.Text("Jina anonymous Reader cooldown; try after one minute or select another authorized reader"), true, errorCode = "RATE_LIMITED", dispatched = false)
        val result = reader.execute(
            callId,
            buildJsonObject {
                put("url", "https://r.jina.ai/$url")
                put("includeLinks", true)
            }
        )
        if (result.isError) {
            if (result.errorCode == "RATE_LIMITED" || result.executionReceipt?.get("httpStatus") == JsonPrimitive(429)) synchronized(requests) { blockedUntil = CrawlerOriginCooldown.defer(url) }
            return result
        }
        val original = ((result.retainedContent ?: result.content) as? ToolResultContent.Json)?.value as? JsonObject ?: return result
        val body = (original["content"] as? JsonPrimitive)?.content.orEmpty()
        val finalUrl = Regex("(?im)^URL Source:\\s*(https?://\\S+)\\s*$").find(body)?.groupValues?.get(1)?.let { CrawlPolicy.inScope(it, setOf(java.net.URI(url).host)) }
            ?: return AgentToolResult(callId, ToolResultContent.Text("Jina did not return a verifiable final URL within the requested source scope."), true, errorCode = "CRAWLER_POLICY_UNVERIFIED", dispatched = true)
        val links = Regex("\\]\\((https?://[^\\s)]+)\\)").findAll(body).mapNotNull { match -> runCatching { CrawlPolicy.url(match.groupValues[1]) }.getOrNull() }.distinct().take(100).toList()
        return result.copy(content = ToolResultContent.Json(JsonObject(original + mapOf("url" to JsonPrimitive(finalUrl), "reader" to JsonPrimitive("Jina Reader"), "policyAssurance" to JsonPrimitive("UNVERIFIED_REMOTE_POLICY"), "links" to JsonArray(links.map(::JsonPrimitive))))), retainedContent = null)
    }
    companion object {
        private val requests = java.util.ArrayDeque<Long>()
        private var blockedUntil = 0L
        private fun reserve(): Boolean = synchronized(requests) {
            val now = System.currentTimeMillis()
            while (requests.isNotEmpty() && requests.first() <= now - 60_000) requests.removeFirst()
            if (now < blockedUntil || requests.size >= 20) {
                false
            } else {
                requests.addLast(now)
                true
            }
        }
    }
}
