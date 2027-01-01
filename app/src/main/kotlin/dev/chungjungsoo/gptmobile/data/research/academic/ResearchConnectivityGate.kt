package dev.chungjungsoo.gptmobile.data.research.academic

import java.net.UnknownHostException

/** Correlated DNS loss admits one recovery probe while known healthy hosts keep working. */
internal class ResearchConnectivityGate(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    companion object {
        val shared = ResearchConnectivityGate()
        private const val WINDOW = 15_000L
        private const val HEALTHY_WINDOW = 120_000L
        private const val MAX_HOSTS = 128
    }

    private val failedHosts = linkedMapOf<String, Long>()
    private val healthyHosts = linkedMapOf<String, Long>()
    private val hostCooldowns = linkedMapOf<String, Long>()
    private var blockedUntil = 0L
    private var backoff = WINDOW
    private var leaseSequence = 0L
    private var probeLease: Long? = null
    private var probeHost: String? = null
    private var probeStarted = 0L
    private var answeredHost: String? = null
    private var answeredAt = 0L

    @Synchronized fun available(host: String? = null): Boolean {
        expire()
        if (dnsIndependent(host) || healthy(host)) return true
        if (cooling(host)) return false
        return now() >= blockedUntil && probeLease == null
    }

    /** Zero means an ordinary request; a positive token owns the single recovery probe. */
    @Synchronized fun acquire(host: String? = null): Long? {
        expire()
        if (!dnsIndependent(host) && !healthy(host) && cooling(host)) return null
        if (dnsIndependent(host) || healthy(host) || failedHosts.size < 2 && blockedUntil == 0L) return 0L
        if (now() < blockedUntil || probeLease != null) return null
        return (++leaseSequence).also {
            probeLease = it
            probeHost = host?.lowercase()?.trim()?.removeSuffix(".")
            probeStarted = now()
        }
    }

    @Synchronized fun release(lease: Long) {
        if (lease != 0L && probeLease == lease) {
            probeLease = null
            probeHost = null
        }
    }

    @Synchronized fun recoveryDelayMillis(host: String? = null): Long {
        expire()
        if (dnsIndependent(host) || healthy(host)) return 0
        val hostDelay = host?.lowercase()?.trim()?.removeSuffix(".")?.let { hostCooldowns[it] }?.minus(now())?.coerceAtLeast(0) ?: 0
        return maxOf(hostDelay, (blockedUntil - now()).coerceAtLeast(0), if (probeLease == null) 0 else (120_000L - (now() - probeStarted)).coerceAtLeast(0))
    }

    @Synchronized fun success(host: String) {
        val key = host.lowercase().trim().removeSuffix(".")
        if (key.isEmpty()) return
        failedHosts.remove(key)
        hostCooldowns.remove(key)
        healthyHosts[key] = now()
        trim(healthyHosts)
        if (probeLease != null && probeHost == key) {
            // A successful recovery probe establishes connectivity for new hosts.
            // Keep the previously failing hosts on their own bounded cooldown.
            failedHosts.keys.forEach { hostCooldowns[it] = now() + WINDOW }
            trim(hostCooldowns)
            failedHosts.clear()
            blockedUntil = 0L
            backoff = WINDOW
        } else if (failedHosts.isEmpty()) {
            blockedUntil = 0L
            backoff = WINDOW
        }
    }

    /**
     * The resolver just answered for [host]. Other names that fail around the same time have their own
     * problem, such as a filtered domain, so they must not hold back every publisher not yet contacted.
     * Report only a fresh lookup here. A reused connection proves nothing about name resolution.
     */
    @Synchronized fun resolved(host: String) {
        val key = host.lowercase().trim().removeSuffix(".")
        if (key.isEmpty() || dnsIndependent(key)) return
        answeredHost = key
        answeredAt = now()
        failedHosts.remove(key)
        if (blockedUntil == 0L && failedHosts.size < 2) return
        failedHosts.keys.forEach { hostCooldowns[it] = maxOf(hostCooldowns[it] ?: 0L, answeredAt + WINDOW) }
        trim(hostCooldowns)
        failedHosts.clear()
        blockedUntil = 0L
        backoff = WINDOW
    }

    /** Compatibility for explicit network-change callers only; responses must use success(host). */
    @Synchronized fun success() = reset()

    @Synchronized fun reset() {
        failedHosts.clear()
        healthyHosts.clear()
        hostCooldowns.clear()
        blockedUntil = 0L
        backoff = WINDOW
        probeLease = null
        probeHost = null
        answeredHost = null
    }

    @Synchronized fun failed(host: String, error: Throwable) {
        if (dnsIndependent(host)) return
        if (generateSequence(error) { it.cause }.take(16).none { it is UnknownHostException || it is java.nio.channels.UnresolvedAddressException }) return
        val key = host.lowercase().trim().removeSuffix(".")
        if (key.isEmpty()) return
        val time = now()
        healthyHosts.remove(key)
        // A name that worked a moment ago and now fails is a sign of a real outage.
        if (answeredHost == key) answeredHost = null
        if (answeredHost != null && time - answeredAt <= WINDOW && probeLease == null) {
            if ((hostCooldowns[key] ?: 0L) <= time) hostCooldowns[key] = time + WINDOW
            trim(hostCooldowns)
            return
        }
        if (blockedUntil == 0L) failedHosts.entries.removeAll { time - it.value > WINDOW }
        failedHosts[key] = time
        // A single failed publisher should not be retried on every search round.
        // In-flight failures do not extend an existing host cooldown.
        if ((hostCooldowns[key] ?: 0L) <= time) hostCooldowns[key] = time + WINDOW
        trim(hostCooldowns)
        trim(failedHosts)
        // Requests already in flight can fail after the circuit opens. Do not
        // extend the recovery window for each of those failures.
        if (probeLease != null && probeHost != key) return
        if (failedHosts.size >= 2 && (time >= blockedUntil || probeLease != null)) {
            blockedUntil = time + backoff
            backoff = (backoff * 2).coerceAtMost(120_000L)
        }
    }

    /** Literal endpoints (including LAN/VPN IPs) do not depend on public DNS. */
    private fun dnsIndependent(host: String?): Boolean {
        val value = host?.trim()?.removePrefix("[")?.removeSuffix("]") ?: return false
        if (value.equals("localhost", true)) return true
        if (':' in value) return value.matches(Regex("[0-9a-fA-F:.]+"))
        val parts = value.split('.')
        return parts.size == 4 && parts.all { part -> part.isNotEmpty() && part.all(Char::isDigit) && part.toIntOrNull() in 0..255 }
    }

    private fun healthy(host: String?): Boolean = host?.lowercase()?.trim()?.removeSuffix(".")?.let { key ->
        key !in failedHosts && healthyHosts[key]?.let { now() - it < HEALTHY_WINDOW } == true
    } == true

    private fun cooling(host: String?): Boolean = host?.lowercase()?.trim()?.removeSuffix(".")?.let { key ->
        hostCooldowns[key]?.let { it > now() }
    } == true

    private fun expire() {
        healthyHosts.entries.removeAll { now() - it.value >= HEALTHY_WINDOW }
        hostCooldowns.entries.removeAll { it.value <= now() }
        if (probeLease != null && now() - probeStarted >= 120_000L) {
            probeLease = null
            probeHost = null
        }
    }

    private fun trim(values: MutableMap<String, Long>) {
        while (values.size > MAX_HOSTS) values.remove(values.keys.first())
    }
}
