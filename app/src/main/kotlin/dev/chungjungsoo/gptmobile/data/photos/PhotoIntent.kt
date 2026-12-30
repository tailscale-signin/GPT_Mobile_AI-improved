package dev.chungjungsoo.gptmobile.data.photos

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
            return if (appearance.containsMatchIn(text) || visualTopic.containsMatchIn(text)) HELPFUL else NONE
        }
    }

    fun keepPhotoTool(ultra: Boolean, available: Boolean): Boolean =
        available && (this == REQUESTED || ultra && this == HELPFUL)

    fun guidance(ultra: Boolean): String {
        if (this != HELPFUL || !ultra) return guidance()
        return "For a clearly identified public figure, call show_photos once before writing with the public name and one or two distinct career events as subjects. " +
            "Prefer a portrait first, then documentary photographs in chronological order. Request two photos per subject. " +
            "Never search for private people or infer identities from pictures. For other visual topics use show_photos only when useful. "
    }

    /** Kept short because it travels with the request. Empty when the tool is not attached. */
    fun guidance(): String = when (this) {
        REQUESTED ->
            "The user asked to see photos and this chat can display them. Call show_photos before writing, taking the subject from the conversation when the message does not name one. " +
                "Then write a short answer around the photos. Never say that images cannot be shown here, and do not offer gallery links instead. "
        HELPFUL ->
            "This chat can display real photos beside your text. If seeing the subject would help, call show_photos once before writing. Skip it when words are enough. "
        NONE -> ""
    }
}
