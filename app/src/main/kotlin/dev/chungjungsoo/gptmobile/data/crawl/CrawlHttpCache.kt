package dev.chungjungsoo.gptmobile.data.crawl

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

/** Retained citations are history; automatic source and analysis reuse obey HTTP freshness. */
internal object CrawlHttpCache {
    fun capture(headers: Map<String, String>, fetchedAt: Long): JsonObject {
        val values = headers.mapKeys { it.key.lowercase() }
        val directives = values["cache-control"].orEmpty().lowercase().split(',').mapNotNull { part ->
            part.trim().takeIf(String::isNotEmpty)?.let { it.substringBefore('=').trim() to it.substringAfter('=', "").trim().trim('"') }
        }.toMap()
        val prohibited = "no-store" in directives || "private" in directives || "set-cookie" in values
        val validationRequired = "no-cache" in directives || values["pragma"].orEmpty().contains("no-cache", ignoreCase = true)
        val vary = values["vary"].orEmpty().lowercase().split(',').map(String::trim).filter(String::isNotEmpty).toSet()
        var reusable = !prohibited && !validationRequired && vary.all { it in setOf("accept", "accept-encoding", "user-agent") }
        val captured = fetchedAt / 1000.0
        val lifetime = runCatching {
            fun date(value: String): Double = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() / 1000.0
            val age = values["age"]?.trim()?.toLong()?.also { require(it >= 0) }?.toDouble() ?: 0.0
            val originDate = values["date"]?.let(::date) ?: captured
            val maximumAge = directives["max-age"]?.let { value ->
                require(value.isNotEmpty() && value.length <= 11 && value.all { it in '0'..'9' })
                value.toLong().toDouble()
            } ?: values["expires"]?.let { (date(it) - originDate).coerceAtLeast(0.0) } ?: 60.0
            (maximumAge - maxOf(age, captured - originDate, 0.0)).coerceIn(0.0, 604800.0)
        }.getOrElse {
            reusable = false
            0.0
        }
        return buildJsonObject {
            put("schemaVersion", 1)
            put("validatedAt", captured)
            put("freshUntil", captured + if (reusable) lifetime else 0.0)
            put("storable", !prohibited)
            put("reusable", reusable && lifetime > 0)
            put("vary", JsonArray(vary.take(32).map(::JsonPrimitive)))
            values["etag"]?.take(1024)?.let { put("etag", it) }
            values["last-modified"]?.take(1024)?.let { put("lastModified", it) }
        }
    }

    fun freshnessSeconds(page: CrawlPage): Int = freshnessSeconds(page.retrievedAt, page.httpCache)

    private fun freshnessSeconds(retrievedAt: Long, httpCache: JsonObject?): Int {
        val policy = httpCache ?: return 60
        if (policy["schemaVersion"] != JsonPrimitive(1) ||
            (policy["storable"] as? JsonPrimitive)?.booleanOrNull != true ||
            (policy["reusable"] as? JsonPrimitive)?.booleanOrNull != true
        ) {
            return 0
        }
        val until = (policy["freshUntil"] as? JsonPrimitive)?.doubleOrNull ?: return 0
        if (!until.isFinite()) return 0
        return (until - retrievedAt / 1000.0).coerceIn(0.0, 300.0).toInt()
    }

    fun reusable(page: CrawlPage, now: Long = System.currentTimeMillis()): Boolean {
        // Replay URLs may resolve to another capture over time; never certify freshness of history.
        if (listOf(page.url, page.finalUrl).any { url -> runCatching { java.net.URI(url).host.equals("web.archive.org", true) }.getOrDefault(false) }) return false
        return reusable(page.retrievedAt, page.httpCache, now)
    }

    fun reusable(retrievedAt: Long, httpCache: JsonObject?, now: Long = System.currentTimeMillis()): Boolean {
        val lifetime = freshnessSeconds(retrievedAt, httpCache)
        return retrievedAt > 0 && lifetime > 0 && now >= retrievedAt && now - retrievedAt < lifetime * 1000L
    }
}
