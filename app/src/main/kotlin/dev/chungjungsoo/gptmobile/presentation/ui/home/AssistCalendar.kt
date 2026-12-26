package dev.chungjungsoo.gptmobile.presentation.ui.home

import dev.chungjungsoo.gptmobile.data.workspace.AssistHighlight
import dev.chungjungsoo.gptmobile.data.workspace.AssistPreferences
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

internal data class AssistGreeting(val title: String, val question: String)

/** Fixed observances only. These dates make no claims about business closures or observed days off. */
internal object AssistCalendar {
    private val holidays = mapOf("01-01" to "New Year’s Day", "12-25" to "Christmas")
    private val occasionsByRegion = mapOf(
        "CA" to mapOf("07-01" to "Canada Day", "12-26" to "Boxing Day"),
        "PT" to mapOf("04-25" to "Freedom Day", "06-10" to "Portugal Day"),
        "US" to mapOf("06-19" to "Juneteenth", "07-04" to "Independence Day"),
        "FR" to mapOf("07-14" to "Bastille Day"),
        "GB" to mapOf("11-05" to "Bonfire Night", "12-26" to "Boxing Day"),
        "DE" to mapOf("10-03" to "German Unity Day"),
        "BR" to mapOf("09-07" to "Independence Day"),
        "ES" to mapOf("10-12" to "National Day of Spain"),
        "IT" to mapOf("06-02" to "Republic Day"),
        "MX" to mapOf("09-16" to "Independence Day"),
        "AU" to mapOf("01-26" to "Australia Day"),
        "IE" to mapOf("03-17" to "St Patrick’s Day"),
        "IN" to mapOf("01-26" to "Republic Day", "08-15" to "Independence Day"),
        "JP" to mapOf("02-11" to "National Foundation Day")
    )
    val regions: Map<String, String> = occasionsByRegion.keys.associateWith { Locale.Builder().setRegion(it).build().getDisplayCountry(Locale.ENGLISH) }
    private val dateKey = DateTimeFormatter.ofPattern("MM-dd", Locale.ROOT)

    private fun region(preferences: AssistPreferences) = preferences.region.ifBlank { Locale.getDefault().country }.uppercase(Locale.ROOT)

    fun occasions(preferences: AssistPreferences): Map<String, String> = holidays + occasionsByRegion[region(preferences)].orEmpty()

    fun occasion(preferences: AssistPreferences, date: LocalDate): String? {
        val key = date.format(dateKey)
        if (key in preferences.mutedDates) return null
        if (preferences.holidays) holidays[key]?.let { return it }
        return if (preferences.regional) occasionsByRegion[region(preferences)]?.get(key) else null
    }

    fun greeting(preferences: AssistPreferences, now: LocalDateTime = LocalDateTime.now()): String {
        val greeting = when (val occasion = occasion(preferences, now.toLocalDate())) {
            "Christmas" -> "Merry Christmas"
            "New Year’s Day" -> "Happy New Year"
            null -> when (now.hour) {
                in 5..11 -> "Good morning"
                in 12..16 -> "Good afternoon"
                else -> "Good evening"
            }
            else -> "Happy $occasion"
        }
        val name = preferences.name.trim()
        return if (name.isBlank()) greeting else "$greeting, $name"
    }

    fun welcome(preferences: AssistPreferences, now: LocalDateTime): AssistGreeting {
        val title = greeting(preferences, now)
        val occasion = occasion(preferences, now.toLocalDate())
        return when {
            occasion != null -> AssistGreeting("$title ✨", "What’s on your mind today?")
            now.hour in 5..11 -> AssistGreeting("$title ☀️", "What’s first on your list?")
            now.hour in 12..16 -> AssistGreeting("$title 👋", "What are you working on?")
            now.hour in 17..22 -> AssistGreeting("$title 🌙", "What’s on your mind?")
            else -> AssistGreeting("Hey, ${preferences.name.trim().ifEmpty { "night owl" }} 🥱", "What’s keeping you up?")
        }
    }

    fun next(
        preferences: AssistPreferences,
        today: LocalDate,
        zone: ZoneId,
        dismissed: List<String>
    ): AssistHighlight? {
        if (!preferences.regional && !preferences.holidays) return null
        for (offset in 0L..14L) {
            val day = today.plusDays(offset)
            val title = occasion(preferences, day) ?: continue
            val id = "calendar:$day"
            if (id in dismissed) continue
            val regionName = regions[region(preferences)].takeUnless { title in holidays.values }
            return AssistHighlight(
                id = id,
                kind = "calendar",
                title = title,
                detail = day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)),
                source = regionName ?: "Holiday calendar",
                url = "",
                at = day.atStartOfDay(zone).toInstant().toEpochMilli(),
                expires = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(),
                why = if (regionName == null) "You enabled holiday greetings." else "You enabled important dates for $regionName."
            )
        }
        return null
    }
}
