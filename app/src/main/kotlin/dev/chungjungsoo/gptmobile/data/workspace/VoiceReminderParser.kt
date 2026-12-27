package dev.chungjungsoo.gptmobile.data.workspace

internal data class VoiceReminder(val subject: String, val minutes: Long)

/** Match a direct spoken request only. Unclear commands are handled locally without guessing a time. */
internal object VoiceReminderParser {
    private val command = Regex(
        """^(?:(?:hey[,\s]+)?(?:nexus(?:\s+ai)?|virtual\s+assist(?:ant)?)[,\s]+)?(?:please[,\s]+)?(?:(?:can|could|would|will)\s+you\s+(?:please[,\s]+)?)?(?:remind\s+me(?![,\s]+(?:who|what|when|where|why|which|how|whether|of|if)\b)|(?:set|create|add)\s+(?:me\s+)?(?:a\s+)?reminder(?:\s+for\s+me)?)\b""",
        RegexOption.IGNORE_CASE
    )
    private val timeFirst = Regex("""(?:in|for) (.+?)[, ]+(?:to|about) (.+)""", RegexOption.IGNORE_CASE)
    private val timeLast = Regex("""(?:to|about) (.+) in (.+)""", RegexOption.IGNORE_CASE)
    private val closingPlease = Regex("""[, ]+please$""", RegexOption.IGNORE_CASE)

    // Look ahead so a location ("in the kitchen") cannot consume a later "in ten minutes".
    private val extraDelay = Regex("""\b(?:in|after) (?=(.{1,48}?(?:min(?:ute)?s?|hrs?|hours?|days?|weeks?))\b)""", RegexOption.IGNORE_CASE)
    private val interval = Regex("""(.+?)\s*(min(?:ute)?s?|hrs?|hours?|days?|weeks?)""")
    private val compound = Regex("""(.+?)\s*(?:hrs?|hours?)[, ]+(?:and )?(.+?)\s*min(?:ute)?s?""")
    private val units = listOf(
        "", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
        "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen"
    )
    private val tens = listOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
    private val whitespace = Regex("""\s+""")

    fun isCommand(transcript: String): Boolean = command.containsMatchIn(transcript.trimStart().take(160))

    private fun body(transcript: String): String? {
        if (transcript.length > 512) return null
        val text = transcript.trim().replace(whitespace, " ")
        val prefix = command.find(text) ?: return null
        return text.substring(prefix.value.length).trim(' ', ',', '.', '!', '?').replace(closingPlease, "")
    }

    private fun subject(raw: String): String? {
        val text = raw.trim(' ', ',')
        if (text.length !in 1..240 || text.none(Char::isLetterOrDigit)) return null
        // A second spoken interval needs clarification. Never silently keep just one timer.
        if (extraDelay.findAll(text).any { minutes(it.groupValues[1].lowercase().trim()) != null }) return null
        return text
    }

    /** This phrase permits a suggestion only. The caller must ask before writing any reminder. */
    fun beforeClass(transcript: String): String? {
        val body = body(transcript) ?: return null
        val match = Regex("""(?:to|about) (.+) before (?:my )?class""", RegexOption.IGNORE_CASE).matchEntire(body)
        return match?.groupValues?.get(1)?.let(::subject)
    }

    fun parse(transcript: String): VoiceReminder? {
        val body = body(transcript) ?: return null
        val first = timeFirst.matchEntire(body)
        val (duration, rawSubject) = if (first != null) {
            first.groupValues[1] to first.groupValues[2]
        } else {
            val last = timeLast.matchEntire(body) ?: return null
            last.groupValues[2] to last.groupValues[1]
        }
        val subject = subject(rawSubject) ?: return null
        val minutes = minutes(duration.lowercase().trimEnd('.'))?.takeIf { it in 1..525_600L } ?: return null
        return VoiceReminder(subject, minutes)
    }

    private fun minutes(value: String): Long? {
        when (value) {
            "a quarter of an hour", "a quarter hour" -> return 15
            "half an hour", "a half hour", "half hour" -> return 30
            "an hour and a half", "one hour and a half", "one and a half hours" -> return 90
        }
        compound.matchEntire(value)?.let { match ->
            val hours = number(match.groupValues[1]) ?: return null
            val minutes = number(match.groupValues[2])?.takeIf { it < 60 } ?: return null
            return hours * 60 + minutes
        }
        val match = interval.matchEntire(value) ?: return null
        val amount = number(match.groupValues[1]) ?: return null
        return when (match.groupValues[2].first()) {
            'w' -> amount * 10080
            'd' -> amount * 1440
            'h' -> amount * 60
            else -> amount
        }
    }

    private fun number(value: String): Long? {
        if (value == "a" || value == "an") return 1
        value.toLongOrNull()?.let { return it.takeIf { count -> count in 1..525_600L } }
        val words = value.replace('-', ' ').split(' ')
        val unit = units.indexOf(words.last())
        if (words.size == 1 && unit > 0) return unit.toLong()
        val ten = tens.indexOf(words.first())
        if (ten < 2) return null
        return when {
            words.size == 1 -> 10L * ten
            words.size == 2 && unit in 1..9 -> 10L * ten + unit
            else -> null
        }
    }
}
