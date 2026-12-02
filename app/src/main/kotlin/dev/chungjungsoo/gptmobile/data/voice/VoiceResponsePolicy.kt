package dev.chungjungsoo.gptmobile.data.voice

import kotlinx.serialization.Serializable

/** Presentation intent frozen on one accepted turn, independent of profile and tool authority. */
@Serializable
enum class VoiceResponsePolicy(
    private val replyLanguage: String? = null,
    private val languagePolicy: VoiceResponsePolicy? = null,
    val translationOnly: Boolean = false
) {
    CONVERSATIONAL,
    RESPONSIVE,
    FRENCH("French"),
    SPANISH("Spanish"),
    ITALIAN("Italian"),
    BRAZILIAN_PORTUGUESE("Brazilian Portuguese"),
    HINDI("Hindi"),
    MANDARIN("Mandarin Chinese"),
    JAPANESE("Japanese"),
    AMERICAN_ENGLISH("American English"),
    BRITISH_ENGLISH("British English"),
    REPLY_AMERICAN_ENGLISH(languagePolicy = AMERICAN_ENGLISH),
    TRANSLATE_AMERICAN_ENGLISH(languagePolicy = AMERICAN_ENGLISH, translationOnly = true),
    REPLY_BRITISH_ENGLISH(languagePolicy = BRITISH_ENGLISH),
    TRANSLATE_BRITISH_ENGLISH(languagePolicy = BRITISH_ENGLISH, translationOnly = true),
    REPLY_SPANISH(languagePolicy = SPANISH),
    TRANSLATE_SPANISH(languagePolicy = SPANISH, translationOnly = true),
    REPLY_FRENCH(languagePolicy = FRENCH),
    TRANSLATE_FRENCH(languagePolicy = FRENCH, translationOnly = true),
    REPLY_ITALIAN(languagePolicy = ITALIAN),
    TRANSLATE_ITALIAN(languagePolicy = ITALIAN, translationOnly = true),
    REPLY_BRAZILIAN_PORTUGUESE(languagePolicy = BRAZILIAN_PORTUGUESE),
    TRANSLATE_BRAZILIAN_PORTUGUESE(languagePolicy = BRAZILIAN_PORTUGUESE, translationOnly = true),
    REPLY_HINDI(languagePolicy = HINDI),
    TRANSLATE_HINDI(languagePolicy = HINDI, translationOnly = true),
    REPLY_MANDARIN(languagePolicy = MANDARIN),
    TRANSLATE_MANDARIN(languagePolicy = MANDARIN, translationOnly = true),
    REPLY_JAPANESE(languagePolicy = JAPANESE),
    TRANSLATE_JAPANESE(languagePolicy = JAPANESE, translationOnly = true),
    GERMAN("German"),
    DUTCH("Dutch"),
    REPLY_GERMAN(languagePolicy = GERMAN),
    TRANSLATE_GERMAN(languagePolicy = GERMAN, translationOnly = true),
    REPLY_DUTCH(languagePolicy = DUTCH),
    TRANSLATE_DUTCH(languagePolicy = DUTCH, translationOnly = true),
    EUROPEAN_PORTUGUESE("European Portuguese"),
    AZOREAN_PORTUGUESE("European Portuguese"),
    REPLY_EUROPEAN_PORTUGUESE(languagePolicy = EUROPEAN_PORTUGUESE),
    TRANSLATE_EUROPEAN_PORTUGUESE(languagePolicy = EUROPEAN_PORTUGUESE, translationOnly = true),
    REPLY_AZOREAN_PORTUGUESE(languagePolicy = AZOREAN_PORTUGUESE),
    TRANSLATE_AZOREAN_PORTUGUESE(languagePolicy = AZOREAN_PORTUGUESE, translationOnly = true);

    val fixesReplyLanguage: Boolean get() = languagePolicy != null

    /** The accepted fixed target survives queueing and replay; legacy language hints remain unfixed. */
    val targetLanguageTag: String?
        get() = when (languagePolicy) {
            AMERICAN_ENGLISH -> "en-US"
            BRITISH_ENGLISH -> "en-GB"
            SPANISH -> "es-ES"
            FRENCH -> "fr-FR"
            ITALIAN -> "it-IT"
            BRAZILIAN_PORTUGUESE -> "pt-BR"
            EUROPEAN_PORTUGUESE, AZOREAN_PORTUGUESE -> "pt-PT"
            HINDI -> "hi"
            MANDARIN -> "zh"
            JAPANESE -> "ja"
            GERMAN -> "de-DE"
            DUTCH -> "nl-NL"
            else -> null
        }

    /** The accepted policy retains a regional text preference even when current settings have changed. */
    internal val portugueseProfile: VoicePortugueseProfile?
        get() = when (languagePolicy ?: this) {
            AZOREAN_PORTUGUESE -> VoicePortugueseProfile(VoicePortugueseRegion.AZORES)
            EUROPEAN_PORTUGUESE -> VoicePortugueseProfile()
            else -> null
        }

    companion object {
        internal fun forLanguage(tag: String?, translate: Boolean = false, portugueseProfile: VoicePortugueseProfile = VoicePortugueseProfile()): VoiceResponsePolicy = when (VoiceLanguageIdentity.reply(tag)) {
            "en-US" -> if (translate) TRANSLATE_AMERICAN_ENGLISH else REPLY_AMERICAN_ENGLISH
            "en-GB" -> if (translate) TRANSLATE_BRITISH_ENGLISH else REPLY_BRITISH_ENGLISH
            "es-ES" -> if (translate) TRANSLATE_SPANISH else REPLY_SPANISH
            "fr-FR" -> if (translate) TRANSLATE_FRENCH else REPLY_FRENCH
            "it-IT" -> if (translate) TRANSLATE_ITALIAN else REPLY_ITALIAN
            "pt-BR" -> if (translate) TRANSLATE_BRAZILIAN_PORTUGUESE else REPLY_BRAZILIAN_PORTUGUESE
            "pt-PT" -> if (portugueseProfile.region == VoicePortugueseRegion.AZORES || VoiceLanguageIdentity.isLegacyAzores(tag)) {
                if (translate) TRANSLATE_AZOREAN_PORTUGUESE else REPLY_AZOREAN_PORTUGUESE
            } else {
                if (translate) TRANSLATE_EUROPEAN_PORTUGUESE else REPLY_EUROPEAN_PORTUGUESE
            }
            "hi" -> if (translate) TRANSLATE_HINDI else REPLY_HINDI
            "zh" -> if (translate) TRANSLATE_MANDARIN else REPLY_MANDARIN
            "ja" -> if (translate) TRANSLATE_JAPANESE else REPLY_JAPANESE
            "de-DE" -> if (translate) TRANSLATE_GERMAN else REPLY_GERMAN
            "nl-NL" -> if (translate) TRANSLATE_DUTCH else REPLY_DUTCH
            else -> if (translate) TRANSLATE_AMERICAN_ENGLISH else RESPONSIVE
        }
    }

    // The legacy conversational mode retains its original prompt; translation always uses the isolated contract.
    fun instruction(): String {
        val target = languagePolicy?.replyLanguage
        val regional = if (portugueseProfile?.region == VoicePortugueseRegion.AZORES) {
            val grounding = if (translationOnly) "source" else "source or conversation"
            "\nThe selected regional preference is the Azores. Use standard Portuguese spelling. Preserve grounded regional vocabulary, names and the source's meaning; do not invent dialect words, imitate an accent with phonetic spellings, or add regional content that the $grounding does not establish. The island selection is metadata, not evidence of how a person speaks."
        } else {
            ""
        }
        if (target != null) {
            if (translationOnly) {
                return VoiceTranslationSource.instruction(target) + regional
            }
            return RESPONSIVE.instruction() + "\nUse $target for the entire reply, both written and spoken, regardless of the input language or a spoken request to switch languages. Preserve names and necessary quotations." + regional
        }
        return if (this != CONVERSATIONAL) {
            """
            Voice delivery for this turn:
            Answer the user's actual question in the first breath. Start with the result, the specific subject and one useful fact, or one necessary clarification. Use a short complete first sentence when accurate. Skip greetings, praise, promises to help and generic waiting lines.
            For a lookup, start the authorized tool promptly. Speak verified information as it becomes available. The app can announce a running search, so skip a separate search preamble. Never guess a result, claim unfinished work is complete, or speak private reasoning or tool arguments.
            Continue in natural short sentences. Preserve the selected profile, tool permissions, privacy rules, exact names, numbers, units and necessary qualifications. Use conversation context for imperfect recognition and ask if ambiguity changes the answer.
            Keep Markdown decoration, tables, source URLs and long code out of spoken prose. Put useful nonspoken material after the answer inside <details>...</details>, with pipe-prefixed table rows. Exact-output requests take precedence.
            """.trimIndent() + "\n" + conversationalDelivery() + replyLanguage?.let { "\nUse $it for the spoken answer unless the user asks for a different language. Preserve quotations and proper names." }.orEmpty() + regional
        } else {
            legacyInstruction()
        }
    }

    private fun legacyInstruction(): String = """
        Voice delivery for this turn:
        The user is listening to your answer. Keep the selected profile's role, the user's task, exact facts, tool permissions and privacy rules.
        Lead with the useful answer. Do not turn a simple question into a report.
        Write natural spoken prose with short sentences, clear subjects and ordinary punctuation. Avoid headings, Markdown decoration, tables, raw URLs, citation numbers, code and parenthetical digressions in the spoken answer. When a short list helps, introduce at most three points with natural words such as first, next and finally. Preserve exact numbers, units, names, quotations and requested code; never simplify them into a different meaning.
        Speak only the user-facing answer. Do not narrate internal reasoning, planning, model instructions, tool arguments or phrases such as "The user is asking" or "Let me think". Use the provider's separate reasoning channel when available; never put hidden reasoning in answer content. A brief factual tool-status update is appropriate only when useful and must not claim a search or action happened before it did.
        Speech recognition can be imperfect. Use the conversation to understand ordinary wording, but never invent unheard words, recognition confidence, names, places or an intent that the context does not establish. If a distinction materially changes the answer, ask one short clarification. Do not list many possible interpretations or criticize the user's phrasing.
        For current facts, use available authorized sources when needed. Distinguish verified facts from uncertainty; never claim to have checked a source without a successful result. Keep necessary qualifications and any safety-critical detail in the spoken answer.
        Put optional visual detail, source links, long quotations, code or a requested comparison table after the spoken answer inside <details>...</details>. Use a short <summary> label there when useful. Tables inside details must have pipe-prefixed rows. These details remain available to read, but are not spoken automatically. Do not duplicate the spoken answer in details or create details when they add no value. Exact-output requests take precedence over this formatting preference.
        Finish naturally once the question is answered. Do not add a generic follow-up question to every reply.
    """.trimIndent() + "\n" + conversationalDelivery()

    private fun conversationalDelivery(): String = """
        Conversational answer format for every non-translation voice turn, including after research or tool use:
        Default to one to three short sentences, roughly fifteen to sixty words in English or a comparable amount in the reply language. Use fewer words for simple questions. Answer directly, as a person would speak, and stop when the user has what they need. For a simple yes-or-no question, say yes, no or the relevant qualification first, then give the essential reason or action. If the user merely says okay or thanks, acknowledge briefly without repeating the previous answer.
        Do not automatically produce a report, title, repeated question, background essay, section headings, recap, bullet list, confidence score, gaps section, source bibliography, tool trace or suggested next questions in the spoken answer. This applies even when the selected profile or research workflow normally asks for a structured report: retain useful supporting material in the written details instead of reading that report aloud. Mention a source naturally in speech only when needed for accuracy, meaningful attribution or the user's request.
        When supporting evidence or expanded explanation is useful or required, write it once after the complete spoken answer inside a single <details>...</details> block. Include source links, detailed comparisons, uncertainty evidence and required report sections there. Do not place a sources section or report outside that block merely because a tool was used. Omit details entirely when they add no value. Never duplicate the spoken answer in details.
        Brevity is a preference, not a hard limit. Keep material uncertainty, safety-critical qualifications, necessary steps and the answer's actual meaning in the spoken answer. If the user explicitly requests depth, a detailed spoken explanation, exact wording, or an exact output format, honor that request rather than truncating it or silently moving essential content out of speech. Do not use generic disclaimers or follow-up offers to pad a complete answer. Preserve the selected language, authorized tools, privacy rules and factual grounding.
    """.trimIndent()
}
