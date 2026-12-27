package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.model.QuestionFrequency
import dev.chungjungsoo.gptmobile.data.model.UiDemoIntent

private val creation = Regex(
    """(?i)^(?:(?:can|could|would) you )?(?:please )?(?:help (?:me )?)?""" +
        """(?:design|redesign|create|make|build|sketch|draft|mock[ -]?up|prototype|show me|give me|i want|i need|i(?:['’]d| would) like) """
)
private val directedBrief = Regex(
    """(?i)\b(?:this|that|these|it|previous|above|same|existing|current|match|like|keep|preserve|use|using|""" +
        """choose|decide|surprise|pick|your|questions?|ask|skip|without|no|just|only|exactly|prefer|""" +
        """\d+|one|two|three|four|five|six|seven|eight|nine|ten|several|couple|few|multiple|different|variations?|variants?|versions?|examples?|options?|""" +
        """styles?|theme|palette|colou?r(?:s|ful)?|direction|font|typography|rounded|compact|minimal(?:ist)?|clean|simple|modern|sleek|""" +
        """flat|bold|playful|elegant|retro|pastel|gradient|neon|glass\w*|material|brutalist|futuristic|monochrome|""" +
        """dark|light|black|white|gr[ae]y|blue|navy|red|green|purple|pink|orange|yellow|gold|teal|mint|amber|lilac|ink|paper|""" +
        """api|code|html|css|javascript|kotlin|json|docs?|documentation|specification|repo(?:sitory)?|github|""" +
        """and (?:send|share|upload|save|release|open|start|install)|export|run|tests?|then)\b"""
)
private val settings = Regex("""(?i)^(?:(?:me|an?|the|new|app|mobile|phone|android) )*settings (?:screen|page|panel|sheet|menu|popup)$""")
private val dashboard = Regex("""(?i)\bdashboard\b""")
private val website = Regex("""(?i)\b(?:web[ -]?(?:site|page)|(?:landing|home) page|site)\b""")

/** Ask before generating a preview so its single-fence response contract stays intact. */
internal fun designClarification(draft: String, frequency: QuestionFrequency): ChatClarification? {
    if (frequency != QuestionFrequency.MORE || draft.length !in 6..240) return null
    val text = draft.trim().trimEnd('.', '?', '!')
    val start = creation.find(text) ?: return null
    val brief = text.substring(start.value.length)
    if (brief.any { !it.isLetterOrDigit() && it !in " -'’," } || directedBrief.containsMatchIn(brief)) return null
    if (!UiDemoIntent.requested(text)) return null
    return when {
        settings.matches(brief) -> ChatClarification(
            question = "Which sections should the settings include?",
            options = listOf(
                ClarificationOption("Appearance", "Theme and text size"),
                ClarificationOption("Notifications", "Alerts and quiet hours"),
                ClarificationOption("Privacy", "Data sharing and personalization"),
                ClarificationOption("Accessibility", "Contrast and reduced motion")
            ),
            multiple = true
        )
        dashboard.containsMatchIn(brief) -> ChatClarification(
            question = "What should stand out on the dashboard?",
            options = listOf(
                ClarificationOption("Key numbers first", "Show the main totals at a glance.", recommended = true),
                ClarificationOption("Changes over time", "Highlight recent gains and drops."),
                ClarificationOption("Side-by-side comparison", "Compare groups using the same measures.")
            ),
            multiple = false
        )
        website.containsMatchIn(brief) -> ChatClarification(
            question = "What should visitors see first?",
            options = listOf(
                ClarificationOption("Headline and one main action", "Give visitors a clear next step.", recommended = true),
                ClarificationOption("Visual showcase", "Lead with a large illustration and a short caption."),
                ClarificationOption("Editorial layout", "Use a short introduction and sections to explore.")
            ),
            multiple = false
        )
        else -> ChatClarification(
            question = "Which look would you prefer?",
            options = listOf(
                ClarificationOption("Clean and spacious", "Use clear labels and plenty of space.", recommended = true),
                ClarificationOption("Compact and organised", "Group related controls to reduce scrolling."),
                ClarificationOption("Bold and colourful", "Use strong contrast to draw attention to key actions.")
            ),
            multiple = false
        )
    }
}
