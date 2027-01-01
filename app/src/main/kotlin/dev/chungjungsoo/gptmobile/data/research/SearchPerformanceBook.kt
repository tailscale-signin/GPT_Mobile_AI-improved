package dev.chungjungsoo.gptmobile.data.research

import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Useful evidence and successful transport are deliberately different outcomes. */
internal enum class SearchPerformanceOutcome {
    USEFUL,
    IRRELEVANT,
    EMPTY,
    TIMEOUT,
    FAILURE,
    RATE_LIMITED,
    ACCESS_BLOCKED,
    CANCELLED,
    LOCAL_FAILURE
}

/** A bounded, permission-free statistical model. Keys never contain queries, URLs or credentials. */
internal class SearchPerformanceBook(private val now: () -> Long = System::currentTimeMillis) {
    internal data class Estimate(
        val samples: Int,
        val effectiveSamples: Double,
        val usefulRate: Int,
        val quality: Int,
        val predictedMillis: Long,
        val p50Millis: Long?,
        val p90Millis: Long?,
        val p95Millis: Long?,
        val censored: Int,
        val pooled: Boolean = false
    )

    private data class Sample(val at: Long, val millis: Long, val outcome: SearchPerformanceOutcome, val quality: Int)
    private val routes = LinkedHashMap<String, List<Sample>>(32, 0.75f, true)

    @Synchronized fun record(key: String, outcome: SearchPerformanceOutcome, millis: Long, quality: Int = 0) {
        if (!KEY.matches(key) || outcome == SearchPerformanceOutcome.LOCAL_FAILURE) return
        val time = now()
        prune(time)
        val sample = Sample(time, millis.coerceIn(0, MAX_DURATION), outcome, quality.coerceIn(0, 100))
        routes[key] = (routes[key].orEmpty() + sample).takeLast(MAX_SAMPLES)
        while (routes.size > MAX_ROUTES) routes.remove(routes.keys.first())
    }

    @Synchronized fun estimate(key: String): Estimate? {
        val time = now()
        val samples = routes[key].orEmpty().filter { time - it.at in 0..MAX_AGE }
        val complete = samples.filter { it.outcome != SearchPerformanceOutcome.CANCELLED }
        if (complete.size < MIN_SAMPLES) return null
        fun weight(sample: Sample) = 0.5.pow((time - sample.at).toDouble() / HALF_LIFE)
        val total = complete.sumOf(::weight)
        // Old sparse histories return to the neutral prior instead of remaining permanent favorites.
        if (total < 2.5) return null
        val useful = complete.filter { it.outcome == SearchPerformanceOutcome.USEFUL }
        val usefulWeight = useful.sumOf(::weight)
        // Two neutral prior observations prevent a handful of successes claiming perfect reliability.
        val reliability = ((usefulWeight + 1.0) / (total + 2.0) * 100).toInt().coerceIn(0, 100)
        val quality = (complete.sumOf { it.quality * weight(it) } / total).roundToInt().coerceIn(0, 100)
        val sorted = useful.sortedBy { it.millis }
        fun percentile(q: Double, minimum: Int): Long? {
            if (sorted.size < minimum) return null
            val target = usefulWeight * q
            var seen = 0.0
            for (sample in sorted) {
                seen += weight(sample)
                if (seen >= target) return sample.millis
            }
            return sorted.lastOrNull()?.millis
        }
        val p50 = percentile(0.5, MIN_SAMPLES)
        val p90 = percentile(0.9, 10)
        val p95 = percentile(0.95, 20)
        val prediction = p90 ?: useful.takeIf { it.isNotEmpty() }?.let { values ->
            (values.sumOf { it.millis * weight(it) } / usefulWeight).roundToLong()
        } ?: 1_500L
        return Estimate(complete.size, total, reliability, quality, prediction.coerceIn(1, MAX_DURATION), p50, p90, p95, samples.size - complete.size)
    }

    @Synchronized fun counts(): Pair<Int, Int> {
        prune(now())
        return routes.size to routes.values.sumOf { it.size }
    }

    @Synchronized fun clear() = routes.clear()

    @Synchronized fun snapshot(): JsonObject {
        prune(now())
        return buildJsonObject {
            put("schema", 1)
            put(
                "routes",
                JsonArray(
                    routes.map { (key, samples) ->
                        buildJsonObject {
                            put("id", key)
                            put(
                                "samples",
                                JsonArray(
                                    samples.map { sample ->
                                        JsonArray(listOf(JsonPrimitive(sample.at), JsonPrimitive(sample.millis), JsonPrimitive(sample.outcome.name), JsonPrimitive(sample.quality)))
                                    }
                                )
                            )
                        }
                    }
                )
            )
        }
    }

    /** Merge restoration with observations made during asynchronous startup; malformed records are ignored. */
    @Synchronized fun restore(value: JsonObject) {
        if (value["schema"] != JsonPrimitive(1)) return
        val time = now()
        val saved = value["routes"] as? JsonArray ?: return
        for (entry in saved.takeLast(MAX_ROUTES)) {
            val row = entry as? JsonObject ?: continue
            val key = (row["id"] as? JsonPrimitive)?.contentOrNull?.takeIf(KEY::matches) ?: continue
            val records = row["samples"] as? JsonArray ?: continue
            val decoded = records.takeLast(MAX_SAMPLES).mapNotNull { item ->
                val parts = item as? JsonArray ?: return@mapNotNull null
                if (parts.size != 4) return@mapNotNull null
                val at = (parts[0] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
                val duration = (parts[1] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
                val outcome = (parts[2] as? JsonPrimitive)?.contentOrNull?.let { name -> SearchPerformanceOutcome.entries.firstOrNull { it.name == name } } ?: return@mapNotNull null
                val quality = (parts[3] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
                if (time - at !in 0..MAX_AGE || duration !in 0..MAX_DURATION || quality !in 0..100 || outcome == SearchPerformanceOutcome.LOCAL_FAILURE) return@mapNotNull null
                Sample(at, duration, outcome, quality)
            }
            routes[key] = (decoded + routes[key].orEmpty()).sortedBy { it.at }.takeLast(MAX_SAMPLES)
        }
        prune(time)
        while (routes.size > MAX_ROUTES) routes.remove(routes.keys.first())
    }

    private fun prune(time: Long) {
        val entries = routes.entries.iterator()
        while (entries.hasNext()) {
            val entry = entries.next()
            val current = entry.value.filter { time - it.at in 0..MAX_AGE }
            if (current.isEmpty()) entries.remove() else entry.setValue(current)
        }
    }

    companion object {
        const val MAX_ROUTES = 384
        const val MAX_SAMPLES = 48
        const val MIN_SAMPLES = 3
        const val MAX_AGE = 30 * 24 * 60 * 60_000L
        const val HALF_LIFE = 7 * 24 * 60 * 60_000L
        private const val MAX_DURATION = 300_000L
        private val KEY = Regex("[a-f0-9]{64}")

        /** Hash only identities and coarse categories. Never pass a user query as a component. */
        fun key(vararg components: String): String = MessageDigest.getInstance("SHA-256")
            .digest(components.joinToString("\u0000").toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

        fun host(url: String): String? = runCatching {
            URI(if (url.contains("://")) url else "https://$url").host?.lowercase(Locale.ROOT)?.removeSuffix(".")
        }.getOrNull()?.takeIf { it.length in 1..253 }

        fun network(value: String): String = when (value.lowercase(Locale.ROOT)) {
            "wifi", "cellular", "ethernet", "vpn", "offline" -> value.lowercase(Locale.ROOT)
            else -> "unknown"
        }
    }
}
