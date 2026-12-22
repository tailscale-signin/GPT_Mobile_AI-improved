package dev.chungjungsoo.gptmobile.data.agent

/** Per-run delivery observation, independent of stream termination and persisted task status. */
internal class SearchDelivery(val runId: String) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<SearchDelivery>

    enum class Outcome { FULFILLED, EVIDENCE_UNAVAILABLE, ANSWER_MISMATCH, UNASSESSED }

    private data class Observation(val missing: Boolean, val reading: Double?)

    @Volatile private var observed = Observation(false, null)

    fun observe(run: String, noSources: Boolean, recoveredEvidence: Boolean, nativeAnswer: String? = null) {
        if (run != runId) return
        val reading = nativeAnswer?.takeIf { recoveredEvidence }?.let(DirectFactRoute::firstCelsius)
        observed = Observation(noSources && !recoveredEvidence, reading)
    }

    private fun matches(expected: Double, actual: Double) = kotlin.math.abs(expected - actual) <= 0.51

    fun matchesReading(answer: String): Boolean {
        val expected = observed.reading ?: return false
        val actual = DirectFactRoute.firstCelsius(answer) ?: return false
        return matches(expected, actual)
    }

    fun outcome(task: String, answer: String): Outcome {
        val capture = observed
        if (capture.missing || DirectFactRoute.missingReading(task, answer)) return Outcome.EVIDENCE_UNAVAILABLE
        if (capture.reading == null || DirectFactRoute.city(task) == null) return Outcome.UNASSESSED
        val delivered = DirectFactRoute.firstCelsius(answer) ?: return Outcome.UNASSESSED
        return if (matches(capture.reading, delivered)) Outcome.FULFILLED else Outcome.ANSWER_MISMATCH
    }

    fun unresolved(task: String, answer: String) = when (outcome(task, answer)) {
        Outcome.EVIDENCE_UNAVAILABLE, Outcome.ANSWER_MISMATCH -> true
        else -> false
    }
}

/** Only self-contained requests can take the shortcut. Never infer a device location. */
internal object DirectFactRoute {
    private val temperature = Regex("""(?i)^(?:what(?:['’]s| is) (?:the )?|show (?:me )?(?:the )?)?(?:current |today['’]s )?(?:temp(?:erature)?|weather) (?:in |for )?([\p{L}\p{M}.'’\-]+(?: [\p{L}\p{M}.'’\-]+){0,4}?(?:, *[\p{L}\p{M}.'’\-]+(?: [\p{L}\p{M}.'’\-]+){0,3}?){0,2})(?: today| now| right now)?[?.!]*$""")
    private val unsafePlace = Regex("""(?i)\b(?:me|my|here|there|home|work|near|location|and|or|with|tomorrow|yesterday|tonight|today|now|forecast|next|last|this|week|weekend|on|at|from|by|for|in|high|low|hourly|daily|celsius|fahrenheit|without|offline|please|morning|evening|monday|tuesday|wednesday|thursday|friday|saturday|sunday)\b""")
    private val exchange = Regex("""(?i)^(?:convert |how much is )?\d+(?:\.\d+)? ([a-z]{3}) (?:to|in) ([a-z]{3})\??$""")
    private val arithmetic = Regex("""(?i)^(?:what is |calculate )?[\d(). +*/%\-]{1,96}\??$""")
    private val clock = Regex("""(?i)^(?:what(?: is|'s) (?:the )?(?:current )?(?:time|date)(?: today| now)?|what time is it|today's date|current time)\??$""")
    private val reading = Regex("""(?i)(?<!\d)[+−-]?\d{1,3}(?:[.,]\d+)?\s*(?:°|degrees?\b|[cf]\b|celsius\b|fahrenheit\b)""")

    fun city(task: String): String? {
        if (task.length > 160) return null
        return temperature.matchEntire(task.trim())?.groupValues?.get(1)?.takeIf {
            it.length in 2..64 && it.first().isLetter() && it.split(',').all { part -> part.trim().let { name -> name.length >= 2 && name.first().isLetter() && !unsafePlace.containsMatchIn(name) } }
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

    private val temperatureValue = Regex("""(?i)(?<![\d.])([+−-]?\d{1,3}(?:[.,]\d+)?)\s*(?:°\s*|degrees?\s*)?(celsius|fahrenheit|c|f)\b""")

    fun firstCelsius(text: String): Double? {
        val match = temperatureValue.find(text.take(2048)) ?: return null
        val number = match.groupValues[1].replace('−', '-').replace(',', '.').toDoubleOrNull() ?: return null
        return if (match.groupValues[2].startsWith("f", true)) (number - 32.0) / 1.8 else number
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
