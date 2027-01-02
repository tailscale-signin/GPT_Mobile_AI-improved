package dev.chungjungsoo.gptmobile.data.photos

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.model.ClarificationAnswer

/**
 * How much a message calls for real photos beside the answer. This only decides which tool schema and
 * guidance the model receives. It never starts a search, and a photo search keeps its own permissions.
 */
internal enum class PhotoIntent {
    NONE,

    /** The subject is easier to understand when seen. The model decides whether photos help. */
    HELPFUL,

    /** The user asked to see photos. */
    REQUESTED;

    companion object {
        private const val MAX_LENGTH = 600
        private const val PHOTO = """(?:photo(?:graph)?s?|pictures?|pics?|images?|fotos?|fotografias?|imagens|imagem|im[aá]genes|imagen|bilder|immagini|foto['’]?s)"""

        private val photo = Regex("""(?iu)\b$PHOTO\b""")

        // A verb and a photo word in the same clause, in either order: "show me picture france paris",
        // "could you show me photos?", "any pics of that?", "add images to the guide".
        private val request = Regex(
            """(?iu)\b(?:show|see|give|find|get|send|search|display|look up|pull up|include|add|with|any|some|more|have|want|need|mostra(?:-me)?|mostre(?:-me)?|quero|ver|mu[eé]strame|ens[eé]ñame|montre[zr]?(?:-moi)?|voir|zeig(?:e)?|mostrami)\b[^.!?\n]{0,60}\b$PHOTO\b"""
        )
        private val terse = Regex("""(?iu)^(?:please )?(?:[\p{L}\p{M}\p{N}'’,-]+ ){0,6}$PHOTO(?: please| pls)?[?.! ]*$""")
        private val subjectFirst = Regex("""(?iu)^$PHOTO (?:of|from|showing|de|da|do|von|di) \S""")

        private val appearance = Regex(
            """(?iu)\bwhat (?:do|does|did|would) .{2,80} look like\b""" +
                """|\bhow (?:do|does|did|would) .{2,80} look(?: like)?\b""" +
                """|\bwhat .{2,60} looks? like\b|\bappearance of\b""" +
                """|(?<!\p{L})à quoi ressemble(?:nt)? .|\bc[oó]mo (?:se ve|es|son|[eé]|s[aã]o) .|\bwie sieht .{2,60} aus\b|\bcom['’]?[eè] fatt[oa] ."""
        )

        // Places, living things, food and objects people choose with their eyes.
        private val visualTopic = Regex(
            """(?iu)\b(?:landmarks?|sightseeing|things to (?:do|see)|places? to (?:visit|see|stay)|worth (?:visiting|seeing)|itinerary|road ?trip|travel(?:l?ing)?|vacation|holiday in|beach(?:es)?|waterfalls?|islands?|mountains?|castles?|cathedrals?|national parks?|skyline|viewpoints?|architecture|architectural style|interior design|decor|hairstyles?|haircuts?|outfits?|tattoos?|species|breeds?|wildlife|birds?|butterfl(?:y|ies)|flowers?|houseplants?|mushrooms?|identify (?:a|an|the)|traditional (?:dish(?:es)?|dress|clothing)|paintings?|sculptures?|constellations?)\b"""
        )

        // Questions about photos, and work on files, code or pictures the user already has, are not searches.
        private val aboutPhotos = Regex(
            """(?iu)^(?:who|why|when|how|which|is|are|was|were|did|should|do you (?:like|think|know)|i (?:like|love|hate|took|have)|tell me about|compare|explain)\b(?!.*\b(?:show|see|include|add|with)\b)"""
        )
        private val ownPicture = Regex("""(?iu)\b(?:this|that|these|those|my|our|your|attached|uploaded|above|the (?:attached|uploaded)) (?:\p{L}+ )?$PHOTO\b""")
        private val creation = Regex(
            """(?iu)\b(?:generat(?:e|ing)|creat(?:e|ing)|draw(?:ing)?|paint|render|design|make|edit|modify|enhance|upscale|crop|resize|compress|convert|upload|delete|remove|sort|rename|back ?up|restore|optimi[sz]e|describe|explain|analy[sz]e|caption|transcribe|gere|criar?|desenh[ae]|g[eé]n[eè]re|dessine|genera|dibuja)\b[^.!?\n]{0,60}\b$PHOTO\b"""
        )
        private val technical = Regex(
            """(?iu)\b(?:docker|container|kubernetes|oci|iso|disk|firmware|css|html|json|xml|sql|api|apis|sdk|url|urls|base64|markdown|python|javascript|typescript|kotlin|compose|react|flutter|swiftui|function|class|code|bug|error|exception|stack ?trace|repo(?:sitory)?|branch|pull request|commit|regex|schema|database|dataframe|config(?:uration)?|terminal|endpoint|permission|gallery app|photoshop|lightroom|photo editors?|image formats?|picture books?)\b"""
        )
        private val abstractSubject = Regex(
            """(?iu)\b(?:what|how) (?:do|does|did|would) (?:this|that|it|these|those|they|my|our|your|(?:the |a |an )?(?:\p{L}+ )?(?:code|data|numbers?|schedule|plan|budget|deal|contract|market|economy|resume|cv|email|letter|essay|report|spreadsheet|table|chart|graph|future|day|week|year|forecast|timeline|process|routine|career|job|success|syntax|output|response|request|message|file|format))\b"""
        )
        private val declined = Regex("""(?iu)\b(?:no|without|skip|don['’]?t (?:show|need|want|add|include)|not|text only|sem|sin|sans|ohne) (?:any |the |me |more )?$PHOTO\b|\btext only\b""")

        private val placeQuestion = Regex("""(?i)^(?:(?:tell me about|describe|what is) (?:the )?(.+?)|(?:what|how) does (?:the )?(.+?) look(?: like)?)[?.!]*$""")
        private val natural = Regex("""(?i)^(?:Mount .+|.+ (?:National Park|Falls|Island|Beach|Canyon|Mountain))$""")
        private val landmark = Regex("""(?i)^.+ (?:Tower|Castle|Cathedral|Bridge|Monument|Palace)$""")

        fun naturalLandmark(subject: String): Boolean = natural.matches(subject)

        fun namedLandmark(text: String): String? {
            val subject = placeQuestion.matchEntire(text)?.groupValues?.drop(1)?.firstOrNull { it.isNotBlank() } ?: return null
            return subject.takeIf { it.length <= 65 && it.first().isUpperCase() && (naturalLandmark(it) || landmark.matches(it)) }
        }

        fun of(prompt: String): PhotoIntent {
            val text = prompt.trim()
            // A long message is a document or a detailed task. The model can still discover the tool.
            if (text.length !in 2..MAX_LENGTH || "```" in text) return NONE
            if (declined.containsMatchIn(text) || technical.containsMatchIn(text)) return NONE
            if (photo.containsMatchIn(text)) {
                if (aboutPhotos.containsMatchIn(text) || ownPicture.containsMatchIn(text) || creation.containsMatchIn(text)) return NONE
                if (request.containsMatchIn(text) || terse.matches(text) || subjectFirst.containsMatchIn(text)) return REQUESTED
                return NONE
            }
            if (dev.chungjungsoo.gptmobile.data.agent.IntelligenceExecutionPolicy.statusSubject(text) != null ||
                Regex("""(?i)^(?:who (?:is|was)|biography of) [\p{L}’'-]+(?: [\p{L}’'-]+){1,4}\??$""").matches(text)
            ) {
                return HELPFUL
            }
            if (abstractSubject.containsMatchIn(text)) return NONE
            return if (appearance.containsMatchIn(text) || visualTopic.containsMatchIn(text) || namedLandmark(text) != null) HELPFUL else NONE
        }

        // Replies that only make sense while a request for photos is still open.
        private const val FOLLOW_UP_LENGTH = 160
        private const val OPEN_MESSAGES = 6
        private val showIt = Regex(
            """(?iu)^(?:(?:please|just|now|then|so|ok(?:ay)?|can you|could you|would you|i want to|i wanna|i['’]?d like to|let me)[, ]+)*(?:show|display|see|view|open|load|put|render)\b(?: me)?(?: (?:it|them|this|that|those|these|some|one|him|her|more))?(?: (?:again|here|inline|now|please|directly|in(?:side)?(?: (?:the|this|your))? (?:app|chat|here)))*[.!? ]*$"""
        )
        private const val NEGATED = """(?:(?:are|is|do|does|did|ca|could|wo|was|were)n['’]?t|not|nothing|never|cannot|none|no)"""
        private val notVisible = Regex(
            """(?iu)\b$NEGATED\b[^.!?\n]{0,30}\b(?:show(?:ing|n|s|ed)?|display(?:ing|ed|s)?|appear(?:ing|ed|s)?|load(?:ing|ed|s)?|render(?:ing|ed|s)?|visible)(?: (?:up|any|anything|them|it|here|yet|for me|at all|in(?: the)? (?:app|chat)))*[.!? ]*$""" +
                """|\b$NEGATED\b[^.!?\n]{0,20}\bsee(?:ing)?(?: (?:it|them|any|anything|a thing|those|these|that|him|her))?(?: (?:here|yet|at all|in(?: the)? (?:app|chat)))*[.!? ]*$""" +
                """|^nothing (?:there|here)[.!? ]*$|^(?:so )?where (?:are|is) (?:they|it)[.!? ]*$""" +
                """|^(?:they|it|that|those|all)(?:['’]?(?:re|s)| are| is| look| looks)? (?:all |just )?(?:blank|empty|missing|broken)\b"""
        )
        private val privatePicture = Regex("""(?iu)\b(?:my|our|attached|uploaded)\b""")
        private val again = Regex("""(?iu)^(?:(?:show|give|find) me )?(?:(?:some |a few )?more|another(?: one)?|again|try again|retry|others?|different ones)(?: (?:please|pls|of (?:them|those|it|him|her)))?[.!? ]*$""")
        private val agreed = Regex("""(?iu)^(?:yes|yeah|yep|sure|ok(?:ay)?|please|go ahead|do it|sim|s[ií]|oui|ja)(?:[, ]+(?:please|pls|go ahead|do it|show me|por favor))?[.!? ]*$""")
        private val sameForAnother = Regex("""(?iu)^(?:and|what about|how about|now|same for|the same for) (?!(?:its|their|his|her|the history|why|how|when|who)\b)\S.{1,60}$""")

        /**
         * The same question for a reply inside a conversation. "Display it in the app" asks for photos only because
         * the message before it did. [earlier] holds the user's previous messages in order, [reply] the last answer.
         */
        fun of(prompt: String, earlier: List<String>, reply: String = ""): PhotoIntent {
            val own = of(prompt)
            if (own != NONE) return own
            val kind = followUp(prompt, reply)
            if (kind == NONE) return NONE
            for (message in earlier.takeLast(OPEN_MESSAGES).asReversed()) {
                when (of(message)) {
                    REQUESTED -> return kind
                    HELPFUL -> return if (showIt.matches(prompt.trim())) REQUESTED else NONE
                    // A complaint about a complaint is still about the photos. Any other topic closes the request.
                    NONE -> if (followUp(message, "") == NONE) return NONE
                }
            }
            return NONE
        }

        private fun followUp(prompt: String, reply: String): PhotoIntent {
            val text = prompt.trim()
            if (text.length !in 2..FOLLOW_UP_LENGTH || "```" in text) return NONE
            if (declined.containsMatchIn(text) || technical.containsMatchIn(text)) return NONE
            if (photo.containsMatchIn(text) && (privatePicture.containsMatchIn(text) || creation.containsMatchIn(text) || !notVisible.containsMatchIn(text))) return NONE
            return when {
                text.startsWith(ClarificationAnswer.CHOICE) || text.startsWith(ClarificationAnswer.CUSTOM) -> REQUESTED
                notVisible.containsMatchIn(text) || showIt.matches(text) || again.matches(text) -> REQUESTED
                agreed.matches(text) && reply.trimEnd().endsWith('?') -> REQUESTED
                sameForAnother.matches(text) -> HELPFUL
                else -> NONE
            }
        }

        // One clause that asks for pictures and nothing else. "Explain Lisbon and include photos" is not one.
        private val onlyPhotos = Regex(
            """(?iu)^(?:please |hey |hi |ok(?:ay)? )?(?:(?:can|could|would|will) you (?:please )?)?(?:(?:show|give|find|get|send|display|look up|pull up|search(?: for)?|see|let me see|i (?:want|need|would like)(?: to see)?|any|some|more)(?: me)? )?(?:[^.!?\n;:]{0,60} )?$PHOTO(?: (?:of|from|showing|in|for|de|da|do|von|di) [^.!?\n;:]{1,80})?(?: please| pls)?[?.! ]*$"""
        )
        private val otherWork = Regex("""(?iu)\b(?:and|then|also) (?:explain|tell|write|list|describe|compare|summari[sz]e|why|how|what|give|make|translate)\b|\b(?:tell me about|explain|write|compare|summari[sz]e|history of)\b""")

        /** The photos are the whole answer, so a written plan or a second reading of the text adds nothing. */
        fun isOnlyPhotos(prompt: String, earlier: List<String> = emptyList(), reply: String = ""): Boolean {
            val text = prompt.trim()
            // A follow-up has no words of its own to answer.
            if (of(text) == NONE) return of(text, earlier, reply) == REQUESTED
            return of(text) == REQUESTED && onlyPhotos.matches(text) && !otherWork.containsMatchIn(text)
        }
    }

    @Suppress("UNUSED_PARAMETER")
    fun keepPhotoTool(ultra: Boolean, available: Boolean): Boolean =
        available && this != NONE

    /** Optional identification media must not disable the supported direct factual answer. */
    fun requiresVisualAnswer(task: String): Boolean = this == REQUESTED ||
        this == HELPFUL &&
        !dev.chungjungsoo.gptmobile.data.agent.IntelligenceExecutionPolicy.atomicLookup(task)

    fun guidance(effort: IntelligenceEffort?, task: String = ""): String {
        if (this != HELPFUL) return guidance()
        if (dev.chungjungsoo.gptmobile.data.agent.IntelligenceExecutionPolicy.atomicLookup(task)) {
            return "Answer the status question directly with the supported full event date and source. " +
                "An optional portrait may help identify a clearly established public figure, but do not delay the answer or repeat a photo search. " +
                "If needed, use one public-name portrait with per_subject set to 1; do not add career or reaction galleries. "
        }
        val selection = when (effort) {
            IntelligenceEffort.BALANCED -> "Choose one representative photo."
            IntelligenceEffort.DEEP -> "Choose one overview and up to one complementary detail."
            IntelligenceEffort.PRO -> "Choose one to three distinct views, ordered to match the answer."
            IntelligenceEffort.ULTRA -> "Choose up to eight distinct photos in related groups, with up to four per subject. For a public figure, lead with a portrait and order documented events chronologically."
            else -> return guidance()
        }
        return "If photos help and have not already been retrieved, call show_photos once before writing. $selection " +
            "Use only public subjects. Never search for private people or infer identities from pictures. "
    }

    /** Kept short because it travels with the request. Empty when the tool is not attached. */
    fun guidance(): String = when (this) {
        REQUESTED ->
            "The user asked to see photos and this chat can display them. Call show_photos before writing, taking the subject from the conversation when the message does not name one. " +
                "Then write a short answer around the photos. Never say that images cannot be shown here, and do not offer gallery links instead. "
        HELPFUL ->
            "For a clearly identified public figure, call show_photos with the public name followed by portrait, and per_subject set to 1. For other visual topics, call it once if a photo helps. Skip it for private people or when words are enough. "
        NONE -> ""
    }
}
