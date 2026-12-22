package dev.chungjungsoo.gptmobile.data.agent

/** Only self-contained requests can take the shortcut. Never infer a device location. */
internal object DirectFactRoute {
    private val temperature = Regex("""(?i)^(?:what(?:['’]s| is) (?:the )?|show (?:me )?(?:the )?)?(?:current |today['’]s )?(?:temp(?:erature)?|weather) (?:in |for )?([\p{L}\p{M}.'’\-]+(?: [\p{L}\p{M}.'’\-]+){0,4}?)(?: today| now| right now)?[?.!]*$""")
    private val unsafePlace = Regex("""(?i)\b(?:me|my|here|there|home|work|near|location|and|or|with|tomorrow|yesterday|tonight|today|now|forecast|next|last|this|week|weekend|on|at|from|by|for|in|high|low|hourly|daily|celsius|fahrenheit|without|offline|please|morning|evening|monday|tuesday|wednesday|thursday|friday|saturday|sunday)\b""")
    private val exchange = Regex("""(?i)^(?:convert |how much is )?\d+(?:\.\d+)? [a-z]{3} (?:to|in) [a-z]{3}\??$""")
    private val arithmetic = Regex("""(?i)^(?:what is |calculate )?[\d(). +*/%\-]{1,96}\??$""")
    private val clock = Regex("""(?i)^(?:what(?: is|'s) (?:the )?(?:current )?(?:time|date)(?: today| now)?|what time is it|today's date|current time)\??$""")
    private val reading = Regex("""(?i)(?<!\d)[+−-]?\d{1,3}(?:[.,]\d+)?\s*(?:°|degrees?\b|[cf]\b|celsius\b|fahrenheit\b)""")

    fun city(task: String): String? = if (task.length > 160) null else
        temperature.matchEntire(task.trim())?.groupValues?.get(1)?.takeIf {
            it.length in 2..64 && it.first().isLetter() && !unsafePlace.containsMatchIn(it)
        }

    fun currency(task: String) = exchange.matches(task.trim())
    fun tool(task: String): String? = when {
        task.length > 160 -> null
        city(task) != null || currency(task) -> "web_search"
        clock.matches(task.trim()) -> "current_date"
        arithmetic.matches(task.trim()) && task.any(Char::isDigit) && task.any { it in "+-*/%" } -> "calculate_expression"
        else -> null
    }

    fun missingTemperature(task: String, answer: String) =
        !task.contains("weather", ignoreCase = true) && city(task) != null && !reading.containsMatchIn(answer)
}
