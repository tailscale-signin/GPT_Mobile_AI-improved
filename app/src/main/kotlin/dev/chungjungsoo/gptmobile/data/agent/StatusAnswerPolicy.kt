package dev.chungjungsoo.gptmobile.data.agent

import java.time.Instant
import java.time.LocalDate
import java.time.Month
import java.time.ZoneId
import java.util.Locale

/** Local consistency checks for short vital-status lookups. These never establish that an event occurred. */
internal class StatusAnswerPolicy(acceptedAtMillis: Long, zone: ZoneId = ZoneId.systemDefault()) {
    private val today = Instant.ofEpochMilli(acceptedAtMillis).atZone(zone).toLocalDate()
    val guidance = "Device date $today ($zone). Compare full calendar dates against this date, not the model knowledge cutoff. " +
        "Distinguish the event date from publication or update dates, and the place of collapse from where death was pronounced. " +
        "Omit ambiguous details. Never infer survival from missing evidence. Keep supported dates and citations."

    fun mistakenFutureClaim(candidate: String, review: String): Boolean {
        if (!future.containsMatchIn(review)) return false
        val reported = dates(candidate)
        val challenged = dates(review)
        return reported.isNotEmpty() &&
            reported.none { it > today } &&
            (challenged.isEmpty() || challenged.all { it in reported })
    }

    /**
     * A unique, past, explicitly event-linked date in the current evidence is a
     * candidate omission, not permission to manufacture a date from a byline.
     * The reviewer must still establish subject identity and citation support.
     */
    fun missingSupportedEventDate(answer: String, evidence: String): Boolean {
        if (!affirmative.containsMatchIn(answer) || contrary.containsMatchIn(answer)) return false
        val events = dates(evidence, eventOnly = true).filter { it <= today }.toSet()
        return events.size == 1 && dates(answer, eventOnly = true).none { it in events }
    }

    /** Only an explicit, unambiguous age attached to a death statement is eligible. */
    fun missingSupportedAge(answer: String, evidence: String): Boolean {
        if (!affirmative.containsMatchIn(answer) || contrary.containsMatchIn(answer)) return false
        val ages = eventAges(evidence)
        return ages.size == 1 && eventAges(answer).none { it in ages }
    }

    private fun eventAges(text: String): Set<Int> = eventAge.findAll(text).mapNotNull {
        it.groupValues[1].toIntOrNull()?.takeIf { age -> age in 0..125 }
    }.toSet()

    fun correctionConflict(candidate: String, correction: String, evidence: String): String? {
        val retained = dates(evidence)
        val supported = dates(candidate).filter { it <= today && it in retained }
        val updated = dates(correction)
        if (cited(candidate) && !cited(correction)) return "CORRECTION_CITATIONS_LOST"
        val addedIds = sourceIds(correction) - sourceIds(candidate)
        if (addedIds.isNotEmpty() && !sourceIds(evidence).containsAll(addedIds)) return "CORRECTION_UNOBSERVED_SOURCE"
        if (updated.any { it > today } && deceased.containsMatchIn(correction)) return "CORRECTION_FUTURE_EVENT"
        if (unsupportedPlace(correction, evidence) && !unsupportedPlace(candidate, evidence)) return "CORRECTION_PLACE_CONFLICT"
        if (supported.isNotEmpty() && !missingSupportedEventDate(candidate, evidence) && missingSupportedEventDate(correction, evidence)) return "CORRECTION_DATE_LOST"
        val supportedAges = eventAges(candidate).intersect(eventAges(evidence))
        if (supportedAges.size == 1 && missingSupportedAge(correction, evidence)) return "CORRECTION_AGE_LOST"
        if (supported.isEmpty() || !deceased.containsMatchIn(candidate)) return null
        if (contrary.containsMatchIn(correction) && !contrary.containsMatchIn(evidence)) return "CORRECTION_STATUS_CONFLICT"
        // A byline date can also occur verbatim in the evidence. A replacement needs an event passage.
        if (updated.none { it in supported }) {
            val events = dates(evidence, eventOnly = true)
            if (updated.none { it in events && it <= today }) return "CORRECTION_DATE_LOST"
        }
        return null
    }

    fun unsupportedPlace(answer: String, evidence: String): Boolean =
        atHome.containsMatchIn(answer) && hospital.containsMatchIn(evidence) && !atHome.containsMatchIn(evidence)

    /** With no source passages, permit only a dated, explicitly qualified historical answer. */
    fun qualifiedHistoricalAnswer(answer: String): Boolean {
        if (cited(answer) || contrary.containsMatchIn(answer) || !affirmative.containsMatchIn(answer)) return false
        if (!qualification.containsMatchIn(answer) || !knowledge.containsMatchIn(answer)) return false
        return dates(answer, eventOnly = true).isNotEmpty() && dates(answer).none { it > today }
    }

    private fun cited(text: String): Boolean = citation.containsMatchIn(text)

    private fun sourceIds(text: String): Set<String> = sourceId.findAll(text).map { it.value.uppercase(Locale.ROOT) }.toSet()

    private fun dates(text: String, eventOnly: Boolean = false): Set<LocalDate> = date.findAll(text).mapNotNull { match ->
        if (eventOnly) {
            val start = match.range.first
            val context = text.substring(maxOf(0, start - 96), start).substringAfterLast('\n').substringAfterLast('.')
            val marker = dateContext.findAll(context).lastOrNull()?.value ?: return@mapNotNull null
            if (!deceased.matches(marker)) return@mapNotNull null
        }
        val parts = match.groupValues
        runCatching {
            if (parts[1].isNotEmpty()) {
                LocalDate.parse(parts[1])
            } else {
                val name = parts[2].ifEmpty { parts[5] }.take(3).uppercase(Locale.ROOT)
                val day = parts[3].ifEmpty { parts[4] }.toInt()
                LocalDate.of(parts[6].toInt(), Month.values().first { it.name.startsWith(name) }, day)
            }
        }.getOrNull()
    }.toSet()

    companion object {
        private const val MONTH = "(Jan(?:uary)?|Feb(?:ruary)?|Mar(?:ch)?|Apr(?:il)?|May|Jun(?:e)?|Jul(?:y)?|Aug(?:ust)?|Sep(?:t(?:ember)?)?|Oct(?:ober)?|Nov(?:ember)?|Dec(?:ember)?)"
        private val date = Regex("""(?i)\b(?:(\d{4}-\d{2}-\d{2})|(?:$MONTH\.?\s+(\d{1,2})(?:st|nd|rd|th)?|(\d{1,2})(?:st|nd|rd|th)?\s+$MONTH\.?),?\s+(\d{4}))\b""")
        private val future = Regex("""(?i)\b(?:future|has(?: not|n['’]t) (?:yet )?(?:occurred|happened|arrived)|after (?:today|the current date))\b""")
        private val deceased = Regex("""(?i)\b(?:dead|died|deceased|passed away|death)\b""")
        private val affirmative = Regex("""(?i)\b(?:died|passed away|(?:is|pronounced) (?:dead|deceased))\b""")
        private val eventAge = Regex("""(?i)\b(?:died|passed away|pronounced dead)\b[^.!?\n]{0,100}?\b(?:at (?:the )?age (?:of )?|aged )(\d{1,3})\b""")
        private val dateContext = Regex("""(?i)\b(?:dead|died|deceased|passed away|death|published|updated|reported|posted|announced|released)\b""")
        private val sourceId = Regex("""(?i)\bS\d+\b""")
        private val contrary = Regex("""(?i)\b(?:alive|living|not (?:yet )?(?:dead|deceased)|(?:has|had)(?: not|n['’]t) (?:died|passed away)|(?:no|insufficient) (?:reliable )?evidence|hoax|unconfirmed)\b""")
        private val atHome = Regex("""(?i)\b(?:died|passed away|pronounced dead)\s+(?:at|in)\s+(?:(?:his|her|their|the)\s+)?(?:home|residence|house)\b""")
        private val hospital = Regex("""(?i)\b(?:died|passed away|pronounced dead)\b[^.!?\n]{0,90}\bhospital\b""")
        private val citation = Regex("""(?i)https?://|\[(?:S?\d+(?:,\s*S?\d+)*)]""")
        private val qualification = Regex("""(?i)\b(?:(?:cannot|can['’]t|could(?: not|n['’]t)|unable to|failed to|did(?: not|n['’]t))\b.{0,48}\b(?:verify|check|confirm|search|browse)|(?:verification|search|check)\b.{0,36}\b(?:failed|unavailable))\b""")
        private val knowledge = Regex("""(?i)\b(?:knowledge|memory|training data|previously (?:known|reported)|information I (?:already )?have)\b""")
    }
}
