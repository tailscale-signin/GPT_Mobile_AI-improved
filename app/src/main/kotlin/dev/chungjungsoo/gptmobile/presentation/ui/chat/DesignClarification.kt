package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.model.QuestionFrequency
import dev.chungjungsoo.gptmobile.data.model.UiDemoIntent

private val creation = Regex(
    """(?i)^(?:(?:can|could|would) you )?(?:please )?(?:help (?:me )?)?""" +
        """(?:design|redesign|create|make|build|sketch|draft|mock[ -]?up|prototype|demo(?:nstrate)?|preview|show me|give me|i want|i need|i(?:['’]d| would) like) """
)
private val lookup = Regex(
    """(?i)\b(?:show me|give me|i (?:want|need|would like)|i['’]d like) (?:to (?:visit|open|see) |(?:the|our|my|their) |(?:[\p{L}-]+ ){0,4}[\p{L}-]+['’]s )"""
)
private const val LOOK = "(?:(?:colou?r )?(?:theme|palette)|colou?r scheme|(?:visual )?style|design direction)"
private val lookSubject = Regex("^(?:a |the )?($LOOK) for ", RegexOption.IGNORE_CASE)
private val lookQuestion = Regex(
    "(?:, | and )(?:let me (?:choose|pick)|ask me (?:about|to choose)) (?:a |the )?($LOOK)$",
    RegexOption.IGNORE_CASE
)
private val directedBrief = Regex(
    """(?i)\b(?:this|that|these|it|previous|above|same|existing|current|match|like|keep|preserve|use|using|""" +
        """choose|decide|surprise|pick|your|questions?|ask|skip|without|no|just|only|exactly|prefer|""" +
        """\d+|one|two|three|four|five|six|seven|eight|nine|ten|several|couple|few|multiple|different|variations?|variants?|versions?|examples?|options?|""" +
        """styles?|theme|palette|colou?r(?:s|ful)?|direction|font|typography|rounded|compact|minimal(?:ist)?|clean|simple|modern|sleek|""" +
        """flat|bold|playful|elegant|retro|pastel|gradient|neon|glass\w*|material|brutalist|futuristic|monochrome|""" +
        """dark|light|black|white|gr[ae]y|blue|navy|red|green|purple|pink|orange|yellow|gold|teal|mint|amber|lilac|ink|paper|""" +
        """violet|indigo|lavender|turquoise|magenta|cyan|coral|rainbow|consent|approval|permission|authori[sz]ation|""" +
        """do not|don['’]t|never|single[ -]choice|multi[ -]?select|figma|flutter|swift(?:ui)?|xaml|svelte|url|link|official|""" +
        """api|code|html|css|javascript|kotlin|json|docs?|documentation|specification|repo(?:sitory)?|github|""" +
        """with|including|featuring|showing|containing|labelled|labeled|titled|named|and|export|run|tests?|then)\b"""
)
private val componentPrefix = Regex("""^(?:(?:me|an?|the|new|app|mobile|phone|android|interactive|ui) )+""")
private val appContext = Regex(""" for (?:[\p{L}-]+ ){0,3}app$""")
private val questionPopup = Regex(
    """(?:(?:multiple[ -]choice(?: question)?|question|selection) (?:pop[ -]?ups?|modals?|dialog(?:ue)?s?)|""" +
        """pop[ -]?up questions?|pop[ -]?up with (?:multiple )?choices)(?: for (?:my|the|an?) (?:mobile |android )?app)?"""
)
private val chat = Regex("""chat (?:screen|page|layout|panel|ui|interface)""")
private val settings = Regex("""settings (?:screen|page|panel|sheet|menu|pop[ -]?up)""")
private val popup = Regex("""pop[ -]?ups?|modals?|dialog(?:ue)?s?|bottom sheets?""")
private val menu = Regex("""menus?|drop[ -]?downs?|pop[ -]?overs?""")
private val onboarding = Regex("""onboarding (?:screens?|pages?|panels?|forms?|layouts?)""")
private val toggle = Regex("""toggles?|switch(?:es)?""")
private val slider = Regex("""sliders?""")
private val form = Regex("""forms?""")
private val dashboard = Regex("""(?i)\bdashboard\b""")
private val website = Regex("""(?i)\b(?:web[ -]?(?:site|page)|(?:landing|home) page|site)\b""")

/** Ask before generating a preview so its single-fence response contract stays intact. */
internal fun designClarification(draft: String, frequency: QuestionFrequency): ChatClarification? {
    if (frequency != QuestionFrequency.MORE || draft.length !in 6..240) return null
    val text = draft.trim().trimEnd('.', '?', '!')
    val start = creation.find(text) ?: return null
    if (lookup.containsMatchIn(text) || !UiDemoIntent.requested(text)) return null
    val request = text.substring(start.value.length)
    // Match only whole component names here. In any other context "questions"
    // can be part of an opt-out, such as "no follow-up questions".
    val componentName = request.lowercase().replace(componentPrefix, "")
    if (questionPopup.matches(componentName)) {
        return ChatClarification(
            question = "How should people answer the popup question?",
            options = listOf(
                ClarificationOption("Single choice", "Pick one answer from a short list.", recommended = true),
                ClarificationOption("Multiple selections", "Tick every answer that applies.")
            ),
            multiple = false
        )
    }
    // A requested theme decision is different from an already specified theme.
    // Check the remaining brief for constraints, opt-outs and prior references.
    val look = lookSubject.find(request) ?: lookQuestion.find(request)
    val brief = if (look == null) request else request.removeRange(look.range)
    if (brief.any { !it.isLetterOrDigit() && it !in " -'’," } || directedBrief.containsMatchIn(brief)) return null
    if (look != null) {
        val subject = look.groupValues[1].lowercase()
        return if (subject.endsWith("style") || subject == "design direction") styleChoice() else paletteChoice()
    }
    // Only offer a purpose for an unqualified component. A voice settings popup already has one.
    val component = componentName.replace(appContext, "")
    return when {
        chat.matches(component) -> ChatClarification(
            question = "Which parts of the chat should the preview include?",
            options = listOf(
                ClarificationOption("Message thread", "Show a short exchange between two people."),
                ClarificationOption("Message composer", "Try writing a sample message."),
                ClarificationOption("Suggested replies", "Choose from short responses."),
                ClarificationOption("Question popups", "Review choices in a dialog.")
            ),
            multiple = true
        )
        settings.matches(component) -> ChatClarification(
            question = "Which sections should the settings include?",
            options = listOf(
                ClarificationOption("Appearance", "Theme and text size"),
                ClarificationOption("Notifications", "Alerts and quiet hours"),
                ClarificationOption("Privacy", "Data sharing and personalization"),
                ClarificationOption("Accessibility", "Contrast and reduced motion")
            ),
            multiple = true
        )
        popup.matches(component) -> ChatClarification(
            question = "What should the popup do?",
            options = listOf(
                ClarificationOption("Confirmation dialog", "Let people review a choice before acting.", recommended = true),
                ClarificationOption("Welcome message", "Introduce the app and offer a first step."),
                ClarificationOption("Feature tip", "Explain a useful shortcut.")
            ),
            multiple = false
        )
        menu.matches(component) -> ChatClarification(
            question = "What should the menu help people do?",
            options = listOf(
                ClarificationOption("Navigate between sections", "Jump to a different part of the app.", recommended = true),
                ClarificationOption("Filter a list", "Narrow the results by category."),
                ClarificationOption("Choose an action", "Group shortcuts for the selected item.")
            ),
            multiple = false
        )
        onboarding.matches(component) -> ChatClarification(
            question = "What should new users see during setup?",
            options = listOf(
                ClarificationOption("Welcome message", "Explain how the app helps."),
                ClarificationOption("Feature tour", "Show the main tools in action."),
                ClarificationOption("Preference picker", "Let people personalise the experience."),
                ClarificationOption("First task", "Guide people through a sample activity.")
            ),
            multiple = true
        )
        toggle.matches(component) -> ChatClarification(
            question = "What should appear alongside the switch?",
            options = listOf(
                ClarificationOption("On and off labels", "Show the state in words as well as colour."),
                ClarificationOption("Short description", "Explain which setting changes."),
                ClarificationOption("Live feedback", "Update a sample when the switch moves.")
            ),
            multiple = true
        )
        form.matches(component) -> ChatClarification(
            question = "What kind of form should the preview show?",
            options = listOf(
                ClarificationOption("Feedback form", "Pair a rating with an optional comment.", recommended = true),
                ClarificationOption("Workshop registration", "Choose a session and topics of interest."),
                ClarificationOption("Preference form", "Try a mix of toggles and menus.")
            ),
            multiple = false
        )
        slider.matches(component) -> ChatClarification(
            question = "What should the slider control in the preview?",
            options = listOf(
                ClarificationOption("Audio level", "See the waveform respond as you drag.", recommended = true),
                ClarificationOption("Target percentage", "Set a goal between 0 and 100%."),
                ClarificationOption("Rating", "Score a sample on a 100-point scale.")
            ),
            multiple = false
        )
        component == "controls" -> ChatClarification(
            question = "Which controls should the preview include?",
            options = listOf(
                ClarificationOption("Switches", "Turn individual settings on or off."),
                ClarificationOption("Sliders", "Adjust a value along a range."),
                ClarificationOption("Drop-down menus", "Pick an item from a short list."),
                ClarificationOption("Checkboxes", "Select several items together.")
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
        else -> styleChoice()
    }
}

private fun styleChoice() = ChatClarification(
    question = "Which look would you prefer?",
    options = listOf(
        ClarificationOption("Clean and spacious", "Use clear labels and plenty of space.", recommended = true),
        ClarificationOption("Compact and organised", "Group related controls to reduce scrolling."),
        ClarificationOption("Bold and colourful", "Use strong contrast to draw attention to key actions.")
    ),
    multiple = false
)

private fun paletteChoice() = ChatClarification(
    question = "Which colour theme should the preview use?",
    options = listOf(
        ClarificationOption("Mint", "Follow the app’s current colours.", recommended = true, previewTheme = "mint"),
        ClarificationOption("Paper", "Warm white with rust accents.", previewTheme = "paper"),
        ClarificationOption("Lilac", "Deep violet with lavender accents.", previewTheme = "lilac"),
        ClarificationOption("Amber", "Charcoal with warm orange accents.", previewTheme = "amber"),
        ClarificationOption("Ink", "Near black with bright lime accents.", previewTheme = "ink")
    ),
    multiple = false
)
