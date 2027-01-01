package dev.chungjungsoo.gptmobile.data.research

/** Physical HTTP deadlines are smaller than aggregate operations; queue time is not network time. */
internal object ResearchTimeouts {
    const val CONNECT_MS = 8_000L
    const val SOCKET_MS = 12_000L
    const val HTTP_ATTEMPT_MS = 20_000L
    const val HTTP_ATTEMPTS = 3
    const val MODEL_MS = 45_000L

    fun operationMillis(tool: String, pageMillis: Long): Long = when (tool) {
        "deep_research_search_papers", "deep_research_citations" -> maxOf(pageMillis, HTTP_ATTEMPT_MS * HTTP_ATTEMPTS * 3 + 10_000L)
        "deep_research_read_paper", "deep_research_get_paper" -> maxOf(pageMillis, HTTP_ATTEMPT_MS * HTTP_ATTEMPTS + 10_000L)
        else -> pageMillis.coerceAtLeast(1L)
    }

    /** A claim covers the academic read, one authorized page fallback and checkpoint time. */
    fun leaseMillis(tool: String, pageMillis: Long): Long {
        val operation = operationMillis(tool, pageMillis)
        val fallback = pageMillis.coerceAtLeast(1L)
        if (operation > Long.MAX_VALUE - fallback) return Long.MAX_VALUE
        val attempts = operation + fallback
        return if (attempts > Long.MAX_VALUE - 10_000L) Long.MAX_VALUE else attempts + 10_000L
    }

    fun isAcademicRead(tool: String): Boolean = tool in setOf(
        "deep_research_search_papers",
        "deep_research_get_paper",
        "deep_research_read_paper",
        "deep_research_citations",
        "deep_research_verify_evidence",
        "deep_research_status"
    )
}

/** Bounded host observations guide page deadlines without changing provider timeouts. */
internal class PageReadHealth(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private data class Observation(val duration: Long = 0, val successes: Int = 0, val timeouts: Int = 0, val blockedUntil: Long = 0)
    private val hosts = linkedMapOf<String, Observation>()
    private val probes = mutableMapOf<String, Lease>()
    private var learningGeneration: Long? = null

    class Lease internal constructor(internal val host: String, internal val probe: Boolean, internal val learningGeneration: Long?)

    private fun refreshGeneration(generation: Long?) {
        if (generation == null || learningGeneration?.let { generation <= it } == true) return
        learningGeneration = generation
        hosts.replaceAll { _, value -> value.copy(duration = 0, successes = 0) }
    }

    @Synchronized fun available(host: String): Boolean {
        val key = host.lowercase()
        val blockedUntil = hosts[key]?.blockedUntil ?: 0
        return key !in probes && (blockedUntil == 0L || blockedUntil <= now())
    }

    /** After a cooldown, only one reader may test the host until that attempt finishes. */
    @Synchronized fun acquire(host: String, generation: Long? = null): Lease? {
        refreshGeneration(generation)
        val key = host.lowercase()
        val blockedUntil = hosts[key]?.blockedUntil ?: 0
        if (key in probes || blockedUntil != 0L && blockedUntil > now()) return null
        return Lease(key, blockedUntil != 0L, generation ?: learningGeneration).also { if (it.probe) probes[key] = it }
    }

    @Synchronized fun release(lease: Lease) {
        if (probes[lease.host] === lease) probes.remove(lease.host)
    }

    @Synchronized fun success(lease: Lease, elapsed: Long, generation: Long? = null) {
        refreshGeneration(generation)
        if (lease.probe && probes[lease.host] === lease || !lease.probe && (hosts[lease.host]?.blockedUntil ?: 0) == 0L) {
            if (lease.learningGeneration == learningGeneration) {
                success(lease.host, elapsed)
            } else if (lease.probe) {
                // A real recovery closes its circuit without restoring pre-reset timing.
                save(lease.host, Observation())
            }
        }
    }

    @Synchronized fun timeout(lease: Lease) {
        if (lease.probe && probes[lease.host] === lease || !lease.probe && (hosts[lease.host]?.blockedUntil ?: 0) == 0L) {
            timeout(lease.host)
        }
    }

    @Synchronized fun deadline(host: String, ceiling: Long, learnedMillis: Long? = null, generation: Long? = null): Long {
        refreshGeneration(generation)
        val limit = ceiling.coerceAtLeast(1)
        val observation = hosts[host.lowercase()]
            ?: return learnedMillis?.coerceIn(1, 300_000L)?.let { (it * 3 + 1000).coerceIn(minOf(3000, limit), limit) } ?: limit
        // A timeout invalidates the fast-page estimate. Give the next eligible
        // read (including a half-open probe) the original bounded window.
        if (observation.successes < 2 || observation.timeouts > 0) return limit
        return (observation.duration * 3 + 1000).coerceIn(minOf(3000, limit), limit)
    }

    @Synchronized fun success(host: String, elapsed: Long) {
        val key = host.lowercase()
        val old = hosts[key] ?: Observation()
        val duration = elapsed.coerceIn(1, 25_000)
        val fresh = old.successes == 0 || old.timeouts > 0
        save(key, Observation(if (fresh) duration else (old.duration * 3 + duration) / 4, if (fresh) 1 else (old.successes + 1).coerceAtMost(100)))
    }

    @Synchronized fun timeout(host: String) {
        val key = host.lowercase()
        val old = hosts[key] ?: Observation()
        val time = now()
        // Concurrent failures from the same open circuit must not extend it.
        if (old.blockedUntil != 0L && old.blockedUntil > time) return
        val count = (old.timeouts + 1).coerceAtMost(4)
        val cooldown = when (count) {
            1 -> 0L
            2 -> 20_000L
            3 -> 40_000L
            else -> 80_000L
        }
        save(key, old.copy(timeouts = count, blockedUntil = if (cooldown > 0) time + cooldown else 0))
    }

    private fun save(key: String, value: Observation) {
        hosts.remove(key)
        if (hosts.size >= 128) hosts.remove(hosts.keys.first())
        hosts[key] = value
    }

    companion object {
        val shared = PageReadHealth()

        fun ceiling(effort: dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort?): Long = when (effort) {
            dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.INSTANT -> 3_000
            dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.FAST -> 6_000
            dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.MEDIUM, dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.BALANCED -> 10_000
            dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.DEEP -> 15_000
            dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.PRO, dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.ULTRA -> 20_000
            null -> 25_000
        }
    }
}
