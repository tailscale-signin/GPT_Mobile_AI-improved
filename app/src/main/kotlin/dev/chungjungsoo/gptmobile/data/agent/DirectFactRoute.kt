package dev.chungjungsoo.gptmobile.data.agent

/** Per-run delivery observation, independent of stream termination and persisted task status. */
internal class SearchDelivery(val runId: String) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<SearchDelivery>

    @Volatile private var missing = false

    fun observe(run: String, noSources: Boolean, recoveredEvidence: Boolean) {
        if (run == runId) missing = noSources && !recoveredEvidence
    }

    fun unresolved(task: String, answer: String) = missing || DirectFactRoute.missingReading(task, answer)
}

/** Only self-contained requests can take the shortcut. Never infer a device location. */
internal object DirectFactRoute {
    private val temperature = Regex("""(?i)^(?:what(?:['’]s| is) (?:the )?|show (?:me )?(?:the )?)?(?:current |today['’]s )?(?:temp(?:erature)?|weather) (?:in |for )?([\p{L}\p{M}.'’\-]+(?: [\p{L}\p{M}.'’\-]+){0,4}?)(?: today| now| right now)?[?.!]*$""")
    private val unsafePlace = Regex("""(?i)\b(?:me|my|here|there|home|work|near|location|and|or|with|tomorrow|yesterday|tonight|today|now|forecast|next|last|this|week|weekend|on|at|from|by|for|in|high|low|hourly|daily|celsius|fahrenheit|without|offline|please|morning|evening|monday|tuesday|wednesday|thursday|friday|saturday|sunday)\b""")
    private val exchange = Regex("""(?i)^(?:convert |how much is )?\d+(?:\.\d+)? ([a-z]{3}) (?:to|in) ([a-z]{3})\??$""")
    private val arithmetic = Regex("""(?i)^(?:what is |calculate )?[\d(). +*/%\-]{1,96}\??$""")
    private val clock = Regex("""(?i)^(?:what(?: is|'s) (?:the )?(?:current )?(?:time|date)(?: today| now)?|what time is it|today's date|current time)\??$""")
    private val reading = Regex("""(?i)(?<!\d)[+−-]?\d{1,3}(?:[.,]\d+)?\s*(?:°|degrees?\b|[cf]\b|celsius\b|fahrenheit\b)""")

    fun city(task: String): String? {
        if (task.length > 160) return null
        return temperature.matchEntire(task.trim())?.groupValues?.get(1)?.takeIf {
            it.length in 2..64 && it.first().isLetter() && !unsafePlace.containsMatchIn(it)
        }
    }

    private val currencyCodes by lazy { java.util.Currency.getAvailableCurrencies().map { it.currencyCode }.toSet() }

    fun currency(task: String): Boolean {
        if (task.length > 160) return false
        val match = exchange.matchEntire(task.trim()) ?: return false
        return match.groupValues.drop(1).all { it.uppercase(java.util.Locale.ROOT) in currencyCodes }
    }

    fun tool(task: String): String? = when {
        task.length > 160 -> null
        city(task) != null || currency(task) -> "web_search"
        clock.matches(task.trim()) -> "current_date"
        arithmetic.matches(task.trim()) && task.any(Char::isDigit) && task.any { it in "+-*/%" } -> "calculate_expression"
        else -> null
    }

    private val weatherReading = Regex("""(?i)\b(?:sunny|clear sky|overcast|cloudy|raining|snowing|foggy|drizzle|thunderstorms?)\b""")
    private val conversion = Regex("""(?i)(?<![\d.])\d[\d,]*(?:\.\d+)?\s*([a-z]{3})\b""")

    fun missingReading(task: String, answer: String): Boolean {
        if (city(task) != null) {
            return !reading.containsMatchIn(answer) &&
                (!task.contains("weather", true) || !weatherReading.containsMatchIn(answer))
        }
        if (!currency(task)) return false
        val target = task.trim().removeSuffix("?").takeLast(3)
        return conversion.findAll(answer).none { it.groupValues[1].equals(target, true) } &&
            !Regex("""(?i)\b$target\s*[$€£¥]?\s*\d""").containsMatchIn(answer)
    }

    fun missingTemperature(task: String, answer: String) =
        !task.contains("weather", ignoreCase = true) && city(task) != null && !reading.containsMatchIn(answer)
}
