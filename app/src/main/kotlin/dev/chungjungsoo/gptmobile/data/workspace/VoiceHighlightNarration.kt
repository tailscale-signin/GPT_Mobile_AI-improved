package dev.chungjungsoo.gptmobile.data.workspace

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Prepare two different scripts from checked, public evidence before showing the alert.
 * History, private questions and explanations of relevance stay out of the speech request.
 */
internal object VoiceHighlightNarration {
    private val spaces = Regex("""\s+""")
    private val separators = Regex("""[^\p{L}\p{N}]+""")
    private val foliage = Regex("""(?i)\b(foliage|trees?|willow|vegetation|forest|saplings?)\b""")
    private val lighting = Regex("""(?i)\b(light(?:ing|s)?|shadow[s]?|lumen|ray tracing|reflections?)\b""")

    private fun normalized(text: String) = separators.replace(text.lowercase(Locale.ROOT), " ").trim()

    private fun sentence(text: String): String = when {
        text.isBlank() || text.last() in ".!?" -> text
        else -> "$text."
    }

    private fun seconds(text: String) = (text.split(spaces).size / 2.55 + 0.4).roundToInt().coerceAtLeast(1)

    private fun topic(follow: AssistFollow?, item: AssistHighlight): String {
        val label = AssistBriefing.plain(follow?.name.orEmpty())
        return when {
            item.kind == "opening" -> "New openings"
            item.kind == "deal" -> "Local offers"
            label.equals("unreal engine", true) -> "Unreal Engine"
            label.equals("3d modelling", true) -> "3D modelling"
            label.isBlank() -> "Your update"
            else -> label.replaceFirstChar { it.uppercase() }
        }
    }

    /** Suggestions are labelled separately from the source's reported facts. */
    private fun suggestion(topic: String, item: AssistHighlight): String {
        val subject = "${item.title} ${item.detail}"
        return when {
            item.kind == "opening" -> "Check the opening date and hours with the business before planning a visit."
            item.kind == "deal" -> "Check the final price, restrictions and expiry date on the merchant’s page."
            item.kind == "score" -> "Compare the final score with the last meeting between these teams. What made the difference this time?"
            item.kind == "news" -> "Check the team’s next fixture. What could this change for the starting lineup?"
            topic == "Unreal Engine" && foliage.containsMatchIn(subject) ->
                "For a classroom exercise, ask students to place three variations of one tree side by side. From a distance, can they still spot the repeated asset?"
            topic in setOf("Blender", "Unreal Engine", "3D modelling", "Game development") && lighting.containsMatchIn(subject) ->
                "Render the same camera angle before and after changing one light. Compare the shadow edges and the time each frame takes."
            topic in setOf("Blender", "Unreal Engine", "3D modelling", "Game development") ->
                "Try the change on a copy of a small scene. Compare the result and frame time with the original before updating a larger project."
            topic in setOf("On-device inference", "Machine learning", "Large language models", "Artificial intelligence") ->
                "Compare the same prompt on both versions. Which answer is more useful, and how long does each take to begin?"
            topic in setOf("Software architecture", "Android development", "Vector databases") ->
                "Try a small reproduction in a test project. Record the previous behaviour, make one change and compare the results."
            topic == "Astrophotography" -> "Compare two exposures of the same patch of sky. Look at star shape and detail in the darkest regions."
            else -> "Compare the announcement with earlier coverage. What changed, and what questions does the source leave unanswered?"
        }
    }

    fun compose(feed: AssistFeedState, item: AssistHighlight, follow: AssistFollow?, saved: Boolean): VoiceHighlightBrief {
        val p = feed.preferences
        val topic = topic(follow, item)
        val title = AssistBriefing.plain(item.title)
        val source = when (val host = item.source.removePrefix("www.")) {
            "forums.unrealengine.com" -> "the Unreal Engine forums"
            "unrealengine.com" -> "Unreal Engine"
            "blender.org" -> "Blender"
            else -> host
        }
        val excerpt = AssistBriefing.plain(item.detail)
        val accepted = if (item.aiWritten) AssistPublicBriefing.checked(item.briefing, item)?.takeIf(VoiceHighlights::safeSpeech).orEmpty() else ""
        val evidence = listOf(accepted, excerpt).firstOrNull {
            it.isNotBlank() && !it.endsWith("...") && !it.endsWith("…") && normalized(it) != normalized(title)
        }.orEmpty()
        val action = suggestion(topic, item)
        val clipTarget = p.voiceClipSeconds.coerceIn(8, 15)
        val summaryTarget = p.voiceSummarySeconds.coerceIn(15, 45)
        val date = item.publishedDate.takeIf { it.isNotBlank() }?.let {
            LocalDate.parse(it).format(DateTimeFormatter.ofPattern("MMMM d", Locale.ENGLISH))
        }
        val lead = when {
            item.kind == "score" -> "Here’s the final score from ESPN."
            date == null -> "I found this update on $source."
            else -> "Here’s a highlight from $source, published on $date."
        }
        val headline = sentence(title)
        // Never truncate a fact, negation, date or quantity to meet a speaking-time target.
        val invitation = if (action.contains("classroom")) "I have a classroom exercise for you." else "I’ve prepared a short summary for you."
        val teaser = listOf("$lead $headline $invitation", "$lead $headline", headline)
            .firstOrNull { seconds(it) <= clipTarget + 1 }
            ?: "I found a report from $source. Open the highlight for a closer look at what changed."
        // The summary must still report a fact when an excerpt is missing or too long.
        // Fall back to the complete headline rather than speaking only a suggestion.
        val detail = sentence(evidence).takeIf {
            teaser.contains(headline) && it.isNotBlank() && seconds(it) <= summaryTarget
        } ?: headline
        val summary = if (seconds("$detail $action") <= summaryTarget + 1) "$detail $action" else detail
        val explanation = buildString {
            append(if (follow == null) item.why else AssistFeedRules.why(follow))
            when {
                p.learning && follow != null && feed.preferredInterest.isNotBlank() && follow.name.equals(feed.preferredInterest, true) ->
                    append(" You selected this as your top interest.")
                follow?.boosted == true -> append(" You asked for more updates like this.")
                p.learning && follow?.interest?.any { it.chat > 0 } == true -> append(" Recent questions raised this topic’s priority.")
                p.learning && follow != null && feed.voiceHistory.any { it.key != item.deliveryKey && it.followId == follow.id && it.feedback > 0 } ->
                    append(" You’ve opened highlights on this topic.")
            }
            if (item.publishedDate.isEmpty() && item.kind in setOf("topic", "news")) append(" The publisher didn’t provide a publication date.")
            append(" The suggestion is from Nexus AI.")
        }
        return VoiceHighlightBrief(
            item = item,
            topic = topic,
            title = title,
            teaser = teaser,
            summary = summary,
            whatChanged = evidence.ifEmpty { title },
            suggestion = action,
            why = explanation,
            saved = saved,
            clipSeconds = seconds(teaser),
            summarySeconds = seconds(summary)
        )
    }
}
