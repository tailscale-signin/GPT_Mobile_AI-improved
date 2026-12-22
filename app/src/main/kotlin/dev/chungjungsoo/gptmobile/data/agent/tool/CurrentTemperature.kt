package dev.chungjungsoo.gptmobile.data.agent.tool

import java.net.URLEncoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Public place names only. The caller owns authorization, deadlines and physical request accounting. */
internal object CurrentTemperature {
    private fun JsonObject.field(name: String) = (get(name) as? JsonPrimitive)?.content

    /** Only a validated native result can seed this value. The aggregate must also return it intact. */
    class Observation(private val query: String, private val source: JsonObject) {
        fun answer(task: String, accepted: List<JsonObject>): String? {
            if (query != task || task.contains("weather", ignoreCase = true)) return null
            val url = source.field("url") ?: return null
            val snippet = source.field("snippet") ?: return null
            if (accepted.singleOrNull()?.let { it.field("url") == url && it.field("snippet") == snippet } != true) return null
            return "$snippet [Open-Meteo]($url)"
        }
    }

    fun matchesTitle(city: String, title: String): Boolean {
        val prefix = "Current temperature in "
        if (!title.startsWith(prefix, ignoreCase = true)) return false
        val actual = title.drop(prefix.length).split(',').map { it.trim() }
        val requested = city.split(',').map { it.trim() }
        if (actual.size !in 1..3 || !requested.first().equals(actual.first(), true)) return false
        return when (requested.size) {
            1 -> true
            2 -> actual.drop(1).any { it.equals(requested[1], true) }
            3 -> actual.size == 3 && requested.indices.all { requested[it].equals(actual[it], true) }
            else -> false
        }
    }

    suspend fun read(city: String, nowSeconds: Long, fetch: suspend (String) -> JsonObject?): JsonObject? {
        val parts = city.split(',').map { it.trim() }
        val name = parts.first()
        val encoded = URLEncoder.encode(name, "UTF-8")
        val locations = fetch("https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=5&language=en")
        val candidates = (locations?.get("results") as? JsonArray)?.filterIsInstance<JsonObject>()
            ?.filter { candidate ->
                val region = candidate.field("admin1")
                val country = candidate.field("country")
                candidate.field("name").equals(name, true) &&
                    when (parts.size) {
                        1 -> true
                        2 -> region.equals(parts[1], true) || country.equals(parts[1], true)
                        3 -> region.equals(parts[1], true) && country.equals(parts[2], true)
                        else -> false
                    }
            }.orEmpty()
        val place = candidates.firstOrNull() ?: return null
        if (candidates.size > 1) {
            val largest = place.field("population")?.toLongOrNull() ?: return null
            if (candidates.drop(1).any { (it.field("population")?.toLongOrNull() ?: 0L) >= largest / 5 }) return null
        }
        val lat = place.field("latitude")?.toDoubleOrNull()?.takeIf { it in -90.0..90.0 } ?: return null
        val lon = place.field("longitude")?.toDoubleOrNull()?.takeIf { it in -180.0..180.0 } ?: return null
        val url = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m&timeformat=unixtime"
        val data = fetch(url) ?: return null
        if ((data["current_units"] as? JsonObject)?.field("temperature_2m") != "°C") return null
        val current = data["current"] as? JsonObject ?: return null
        val time = current.field("time")?.toLongOrNull()?.takeIf { it in (nowSeconds - 3600)..(nowSeconds + 300) } ?: return null
        val degrees = current.field("temperature_2m")?.toDoubleOrNull()?.takeIf { it in -100.0..70.0 } ?: return null
        val label = Regex("""[\p{L}\p{M}.'’ \-]{1,64}""")
        val location = listOfNotNull(name, place.field("admin1"), place.field("country")).filter { label.matches(it) }.joinToString(", ")
        return buildJsonObject {
            put("title", "Current temperature in $location")
            put("snippet", "$location · $degrees °C at ${java.time.Instant.ofEpochSecond(time)}. Current model estimate by Open-Meteo.")
            put("engine", "Open-Meteo")
            put("url", url)
        }
    }
}
