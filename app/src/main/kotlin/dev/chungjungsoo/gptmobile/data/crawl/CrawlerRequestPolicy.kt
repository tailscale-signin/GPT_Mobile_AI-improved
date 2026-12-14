package dev.chungjungsoo.gptmobile.data.crawl

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import java.net.URI
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject

internal class CrawlerPolicyDenied(val code: String, message: String) : IllegalStateException(message)

/** App-owned purpose: a tool argument cannot exclude its work from content-page admission. */
internal class CrawlerRobotsRequest(val url: String) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<CrawlerRobotsRequest>
    var policy: CrawlPolicy.RobotsPolicy? = null
        private set

    fun capture(bytes: ByteArray, complete: Boolean) {
        check(policy == null) { "Robots policy was already captured" }
        policy = try {
            CrawlPolicy.parseRobots(bytes, complete)
        } catch (failure: Exception) {
            throw CrawlerPolicyDenied("ROBOTS_POLICY_UNAVAILABLE", "ROBOTS_DENIED_OR_UNAVAILABLE: complete robots policy could not be parsed")
        }
    }
}

/** A robots lookup can occur between redirects while the content tool owns a tool permit.
 * Physical network adapters still acquire the shared crawler and research HTTP permits.
 */
internal class CrawlerPolicyReader(private val reader: AgentTool) : AgentTool {
    override val definition = reader.definition
    override val managesExecutionBudget = true
    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = reader.execute(callId, arguments)
}

/** Native requests check this trusted policy before DNS and before every redirected request. */
internal class CrawlerRequestPolicy(
    hosts: Set<String>,
    val workers: Int,
    private val allowed: suspend () -> Boolean,
    private val allowedPorts: Set<Int> = setOf(-1, 80, 443),
    private val allowSeedCanonicalRedirect: Boolean = false,
    private val robots: suspend (String) -> Boolean
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<CrawlerRequestPolicy>
    private val originalHosts = hosts.toSet()
    private val acceptedHosts = hosts.toMutableSet()
    val hosts: Set<String> get() = acceptedHosts.toSet()

    /** Only a source's observed first redirect can nominate its exact bare/www alias.
     * The nominated destination still passes robots and pinned public DNS before dispatch.
     */
    fun observedSeedRedirect(from: String, target: String) {
        if (!allowSeedCanonicalRedirect) return
        val sourceHost = URI(from).host.lowercase()
        val targetHost = URI(target).host.lowercase()
        if (sourceHost in originalHosts && (targetHost == "www.$sourceHost" || sourceHost == "www.$targetHost")) acceptedHosts += targetHost
    }

    suspend fun validate(url: String, metadata: Boolean = false) {
        if (!allowed()) throw CrawlerPolicyDenied("PERMISSION_DENIED", "Crawler permission changed")
        val destination = URI(url)
        if (destination.host?.lowercase() !in hosts || destination.port !in allowedPorts) throw CrawlerPolicyDenied("SOURCE_SCOPE_BLOCKED", "Crawler destination is outside allowed domain or port scope")
        CrawlerOriginCooldown.requireAvailable(url)
        if (!metadata && !robots(url)) throw CrawlerPolicyDenied("ROBOTS_DENIED", "ROBOTS_DENIED_OR_UNAVAILABLE")
        if (!allowed()) throw CrawlerPolicyDenied("PERMISSION_DENIED", "Crawler permission changed")
    }

    suspend fun <T> acquire(url: String, block: suspend () -> T): T = CrawlerResourcePool.acquire(URI(url).host, workers) {
        if (!allowed()) throw CrawlerPolicyDenied("PERMISSION_DENIED", "Crawler permission changed")
        CrawlerOriginCooldown.requireAvailable(url)
        CrawlerOriginCooldown.pace(url)
        CrawlerOriginCooldown.requireAvailable(url)
        block()
    }
}

/** One process-wide source-origin cooldown, independent of the selected reader or chat.
 * If the bounded cache is full, its overflow delay stays conservative without evicting a refusal.
 */
internal object CrawlerOriginCooldown {
    private const val BUCKETS = 256
    private val until = LinkedHashMap<String, Long>()
    private var overflowUntil = 0L
    private val locks = Array(BUCKETS) { Mutex() }
    private val nextStart = LongArray(BUCKETS)

    private fun origin(url: String): String {
        val uri = URI(url)
        return "${uri.scheme.lowercase()}://${uri.host.lowercase()}:${if (uri.port >= 0) {
            uri.port
        } else if (uri.scheme.equals("https", true)) {
            443
        } else {
            80
        }}"
    }
    private fun index(url: String): Int = (origin(url).hashCode() and Int.MAX_VALUE) % BUCKETS

    fun deadline(url: String, now: Long = System.currentTimeMillis()): Long? = synchronized(until) { maxOf(until[origin(url)] ?: 0L, overflowUntil).takeIf { it > now } }

    fun remainingMillis(url: String, now: Long = System.currentTimeMillis()): Long = deadline(url, now)?.let { it - now } ?: 0L

    fun requireAvailable(url: String) {
        val remaining = remainingMillis(url)
        if (remaining > 0L) throw CrawlerPolicyDenied("RATE_LIMITED", "RATE_LIMITED: source cooldown has ${(remaining + 999) / 1000} seconds remaining")
    }

    fun restore(url: String, deadline: Long, now: Long = System.currentTimeMillis()) {
        if (deadline <= now) return
        synchronized(until) {
            until.entries.removeAll { it.value <= now }
            val key = origin(url)
            if (key in until || until.size < BUCKETS) until[key] = maxOf(until[key] ?: 0L, deadline) else overflowUntil = maxOf(overflowUntil, deadline)
        }
    }

    fun defer(url: String, retryAfter: String? = null, now: Long = System.currentTimeMillis()): Long {
        val value = retryAfter?.trim().orEmpty()
        val seconds = value.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }?.toLongOrNull()
        val date = runCatching { java.time.ZonedDateTime.parse(value, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrNull()
        // Do not shorten a site's long Retry-After to a local retry window.
        val deadline = when {
            seconds != null -> if (seconds > (Long.MAX_VALUE - now) / 1000) Long.MAX_VALUE else now + seconds * 1000
            value.isNotEmpty() && value.all(Char::isDigit) -> Long.MAX_VALUE
            date != null -> date.coerceAtLeast(now)
            else -> now + 60_000
        }.coerceAtLeast(now + 1000)
        return synchronized(until) {
            until.entries.removeAll { it.value <= now }
            val key = origin(url)
            if (key in until || until.size < BUCKETS) {
                maxOf(until[key] ?: 0L, deadline).also { until[key] = it }
            } else {
                maxOf(overflowUntil, deadline).also { overflowUntil = it }
            }
        }
    }

    suspend fun pace(url: String) {
        val bucket = index(url)
        locks[bucket].withLock {
            val now = System.nanoTime() / 1_000_000
            val wait = nextStart[bucket] - now
            if (wait > 0) delay(wait)
            nextStart[bucket] = System.nanoTime() / 1_000_000 + 1000
        }
    }
}
