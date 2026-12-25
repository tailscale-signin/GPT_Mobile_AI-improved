package dev.chungjungsoo.gptmobile.data.network

/** Process-local observations of a single configured route. No prompts, identifiers or credentials in samples. */
internal class ProviderRouteHealth(
    private val now: () -> Long = { System.nanoTime() / 1_000_000L },
    private val capacity: Int = 64
) {
    enum class Bottleneck { HTTP_HEADERS, FIRST_TEXT, STREAM, UNKNOWN }

    data class Result(
        val durationMillis: Long,
        val firstTextMillis: Long?,
        val headersMillis: Long?,
        val characters: Long,
        val cacheHit: Boolean?
    )

    data class Profile(
        val samples: Int,
        val consecutiveFailures: Int,
        val retryCircuitOpen: Boolean,
        val medianFirstTextMillis: Long?,
        val p90Millis: Long?,
        val charactersPerSecond: Long?,
        val cacheHits: Int,
        val cacheObservations: Int,
        val longestPhase: Bottleneck
    ) {
        /** Only narrows the existing automatic retry envelope. A new authorized request is always allowed. */
        fun attempts(allowed: Int): Int = when {
            retryCircuitOpen -> minOf(1, allowed)
            consecutiveFailures > 0 -> minOf(2, allowed)
            else -> allowed
        }

        fun initialDelay(normal: Long, ceiling: Long): Long {
            val observed = medianFirstTextMillis?.div(4) ?: 0L
            val minimum = if (consecutiveFailures > 0) 750L else 0L
            return maxOf(normal, minOf(ceiling, maxOf(minimum, observed)))
        }
    }

    private class Route(var lastUpdate: Long) {
        val observations = ArrayDeque<Pair<Long, Result>>()
        var failures = 0
        var openUntil = 0L
    }

    private val routes = linkedMapOf<String, Route>()

    init {
        require(capacity > 0)
    }

    @Synchronized
    fun success(key: String, result: Result): Profile? {
        if (result.durationMillis !in 0..3_600_000L ||
            result.firstTextMillis == null ||
            result.firstTextMillis !in 0L..result.durationMillis ||
            result.characters !in 1..Int.MAX_VALUE.toLong()
        ) {
            return null
        }
        return record(key, result)
    }

    @Synchronized
    fun transientFailure(key: String): Profile = record(key, null)

    private fun record(key: String, result: Result?): Profile {
        val time = now()
        prune(time)
        val route = routes.remove(key) ?: Route(time)
        if (result != null) {
            route.failures = 0
            route.openUntil = 0L
            route.observations.addLast(time to result)
            if (route.observations.size > 16) route.observations.removeFirst()
        } else {
            // Late errors from a parallel burst cannot perpetually extend the open window.
            if (time >= route.openUntil) {
                route.failures = (route.failures + 1).coerceAtMost(6)
                if (route.failures >= 3) route.openUntil = time + (15_000L shl (route.failures - 3))
            }
        }
        route.lastUpdate = time
        routes[key] = route
        if (routes.size > capacity) routes.remove(routes.keys.first())
        return profile(route, time)
    }

    @Synchronized
    fun current(key: String): Profile? {
        val time = now()
        prune(time)
        return routes[key]?.let { profile(it, time) }
    }

    private fun prune(time: Long) {
        routes.entries.removeAll { time - it.value.lastUpdate !in 0..600_000L }
    }

    private fun profile(route: Route, time: Long): Profile {
        val results = route.observations.filter { time - it.first in 0..600_000L }.map { it.second }
        fun percentile(values: List<Long>, percent: Int = 50): Long? =
            if (values.size < 3) null else values.sorted()[(values.size * percent - 1) / 100]
        val first = percentile(results.mapNotNull { it.firstTextMillis })
        val headers = percentile(results.mapNotNull { row -> row.headersMillis?.takeIf { it in 0L..requireNotNull(row.firstTextMillis) } })
        val stream = percentile(results.map { it.durationMillis - requireNotNull(it.firstTextMillis) })
        val speed = percentile(
            results.mapNotNull { row ->
                val duration = row.durationMillis - requireNotNull(row.firstTextMillis)
                if (duration >= 250) row.characters * 1000 / duration else null
            }
        )
        val phase = when {
            first == null || stream == null -> Bottleneck.UNKNOWN
            stream > first -> Bottleneck.STREAM
            headers != null && headers <= first && headers > first / 2 -> Bottleneck.HTTP_HEADERS
            else -> Bottleneck.FIRST_TEXT
        }
        return Profile(
            results.size, route.failures, time < route.openUntil,
            first, percentile(results.map { it.durationMillis }, 90), speed,
            results.count { it.cacheHit == true }, results.count { it.cacheHit != null }, phase
        )
    }
}
