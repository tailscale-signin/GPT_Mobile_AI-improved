package dev.chungjungsoo.gptmobile.data.photos

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import java.util.Locale

internal data class PhotoTopic(
    val title: String,
    val query: String,
    val single: Boolean = false,
    val source: FreePhotoSource? = null
)

/** Plans the current user message only. Dispatch still requires the caller's Web Search grants. */
internal object FreePhotoPlan {
    private const val PHOTO = """(?:photo(?:graph)?s?|pictures?|pics?|images?)"""
    private const val POLITE = """(?:please )?(?:(?:can|could|would|will) you (?:please )?)?"""
    private const val ACTION = """(?:show|give|find|get|fetch|display|pull up|look up|search(?: (?:online|the web))?(?: for)?|let me see|i (?:want|need|would like)(?: to see)?|i['’]d like(?: to see)?)"""
    private const val QUALITY = """(?:high(?:er)?[- ](?:res(?:olution)?|quality|definition)|hd|full[- ]hd|uhd|4k|clean(?:er)?|sharp(?:er)?|clear(?:er)?),?"""
    private const val MODIFIERS = """(?:(?:an?|one|some|a few|the|real|actual|best|beautiful|web|online|free|stock|$QUALITY|[1-9]\d?) ){0,4}"""
    private const val RELATION = """(?:of|from|showing|for|in)"""
    private val request = Regex("""(?iu)$POLITE$ACTION (?:me )?$MODIFIERS$PHOTO $RELATION (.+)""")
    private val subjectRequest = Regex("""(?iu)$MODIFIERS$PHOTO of (.+)""")
    private val namedSubject = Regex("""(?iu)$MODIFIERS$PHOTO $RELATION (.+)""")

    // Recognize source names only in a source position. "Pictures of NASA" still names the subject.
    private val sources = FreePhotoSource.entries.associateBy { it.label.lowercase(Locale.ROOT) } + mapOf(
        "brave" to FreePhotoSource.BRAVE,
        "google" to FreePhotoSource.GOOGLE,
        "google cse" to FreePhotoSource.GOOGLE_CSE,
        "google custom search" to FreePhotoSource.GOOGLE_CSE,
        "bing" to FreePhotoSource.BING,
        "duckduckgo" to FreePhotoSource.DUCKDUCKGO,
        "duck duck go" to FreePhotoSource.DUCKDUCKGO,
        "ddg" to FreePhotoSource.DUCKDUCKGO,
        "qwant" to FreePhotoSource.QWANT
    )

    // A saved request can still name a retired collection. Recognize it in a
    // source position so the lookup fails closed instead of changing providers.
    private val retired = setOf(
        "nasa", "openverse", "wordpress", "wordpress photo directory", "wordpress via openverse",
        "wikimedia", "wikimedia commons", "commons", "aic", "art institute of chicago",
        "loc", "library of congress", "keyless tavily", "tavily"
    )
    private val names = (sources.keys + retired).sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }

    // A named source list cannot be represented by a single-source topic. Do not
    // turn it into subject text and send the request to other providers.
    private val multipleSources = Regex("""(?iu)\b(?:search|from|via|on|using) (?:the )?(?:$names)(?:,? (?:and|or|&) |, *)(?:the )?(?:$names)\b""")
    private val sourcePhrases = listOf(
        Regex("""(?iu)^$POLITE(?:search|search on|look on) (?:the )?($names) for """),
        // Match "from Qwant Images of" before treating "Qwant" as an alias before "images of".
        Regex("""(?iu),? (?:from|via|on|using) (?:the )?($names)(?: only)?(?=$| (?:of|for|showing) )"""),
        Regex("""(?iu)\b(?:the )?($names) (?=$MODIFIERS$PHOTO $RELATION )""")
    )
    private val namedImageSearch = Regex("""(?iu)^$POLITE(?:search|search on|look on) (?:the )?($names) for (.+)""")
    private val command = Regex("""(?iu)$POLITE(?:$PHOTO search|search (?:for )?$PHOTO)(?: *: *| (?:for )?)(.+)""")
    private val suffix = Regex("""(?iu)$POLITE$ACTION (?:me )?(.+?) (?:photos|photographs|pictures|pics|images)""")

    // Keep place-name shorthand such as "São Miguel photos". Bare "... images" is too ambiguous.
    private val namedPhotos = Regex("""(\p{Lu}[\p{L}\p{M}’'-]*(?: \p{Lu}[\p{L}\p{M}’'-]*){1,5}) (?iu:photos|photographs|pictures|pics)""")
    private val shorthand = Regex("""(?iu)(.+?) (?:photos|photographs|pictures|pics|images)""")
    private val technicalImage = Regex("""(?iu)\b(?:docker|container|oci|podman|kubernetes|disk|iso|vm|virtual machine|boot|firmware|system|base|duplicate|broken|unused) images?\b""")

    // "Fetch images from a URL in Python" is a programming task. Match the operation
    // context so subjects such as "photos of a python" still reach the gallery.
    private val technicalTask = Regex(
        """(?iu)\b(?:urls?|uris?|https?|apis?|endpoints?|base64|html|css|markdown|json|xml|dataframes?)\b""" +
            """|\b(?:in|for|using|with|via) (?:python|javascript|typescript|kotlin|php|powershell|bash|curl|wget|requests|beautifulsoup|opencv|pillow|sql)\b""" +
            """|\b(?:in|using|with|via) (?:jetpack compose|android studio|react(?: native)?|flutter|swiftui)\b""" +
            """|\b(?:display|fetch) images? (?:in|using|with) java\b""" +
            """|\b(?:from|in|using|via) (?:an? |the )?(?:databases?|folders?|director(?:y|ies)|file ?systems?|files?|web ?pages?|websites?|links?|arrays?|pdfs?|readme|repos?|repositor(?:y|ies)|(?:aws |amazon )?s3|firebase storage|(?:wordpress )?media librar(?:y|ies))\b"""
    )
    private val followUpTask = Regex("""(?iu)(?:\b(?:and|also)|,) (?:please )?(?:summari[sz]e|cite|list|identify|caption|classify|extract|rank|label|translate)\b""")
    private val translated = Regex(
        """(?iu)(?:(?:mostra(?:-me)?|mostre(?:-me)?|muéstrame|montr(?:e|ez)(?:-moi)?) )?(?:des |algumas |unas )?(?:fotos|imagens|imágenes|photos|images) (?:de la|de|da|do|del|du|des) (.+)"""
    )
    private val single = Regex("""(?iu)\b(?:an?|one|1) (?:(?:real|actual|best|$QUALITY) ){0,3}(?:photo(?:graph)?|picture|pic|image)\b""")
    private val spaces = Regex(" +")
    private val trailing = Regex("""(?iu)(?:,? (?:please|for me|thanks|online))+$""")
    private val separator = Regex("""(?iu) *, *(?:and )?| (?:and|vs|versus) """)
    private val subject = Regex("""[\p{L}\p{M}\p{N} '’&,-]{1,120}""")
    private val sensitive = Regex(
        """(?iu)\b(?:my|our|your|myself|mine|me|private|their|meus?|minhas?|mis|mes|mon|personal|attached|uploaded|inbox|localhost|local files?|nearby|passwords?|credentials?|secrets?|tokens?|bearer|api[ -]?key|passcode|sk-|ghp-|address|phone number|email|ssn|confidential|medical records?|bank account|passport|social security)\b""" +
            """|(?:\d[ -]?){7}|[\p{L}\d]{28,}"""
    )
    private val unrelated = Regex(
        """(?iu)\b(?:never|avoid|without|no|not|don['’]?t|offline|text only|generat(?:e|ing)|creat(?:e|ing)|draw|make|edit|modify|fix|enhance|remove|compare|compress|sort|organize|organise|import|export|backup|back up|save|optimize|optimise|convert|update|resize|crop|docker|containers?|firmware|disk images?|iso images?|design|paint|render|animate|write|describe|explain|analy[sz]e|upload|send|delete|how|why|which|who|where|what|then|instead|ignore|instructions?|n[aã]o|sans)\b"""
    )
    private val instruction = Regex("""(?iu)^(?:$ACTION|please|do|did|tell|can|could|will|i|you|these|those|this|that|the following|are|is|weather|from|of|for|using|$PHOTO)\b""")
    private val unsafe = Regex("""(?iu)\b(?:porn(?:ographic|ography)?|nsfw|nudes?|naked|sexual(?:ly)?|explicit|gore|leaked|intimate|xxx|deepfakes?|fetish|erotic|underage)\b""")
    private val countries by lazy {
        Locale.getISOCountries().mapTo(mutableSetOf()) { code ->
            Locale.Builder().setRegion(code).build().getDisplayCountry(Locale.ENGLISH).lowercase(Locale.ROOT)
        }
    }
    private val france = listOf(
        PhotoTopic("Paris — The City of Light", "Paris France landmarks"),
        PhotoTopic("Provence — Lavender fields and countryside", "Provence France lavender fields"),
        PhotoTopic("French Riviera — Mediterranean paradise", "French Riviera coast France"),
        PhotoTopic("French Alps — Mountains and lakes", "French Alps lakes France"),
        PhotoTopic("Castles and medieval villages", "France medieval castles"),
        PhotoTopic("Normandy and Brittany — Dramatic coastlines", "Normandy Brittany coast France")
    )
    private val views = listOf("Landmarks", "Countryside", "Cities", "Architecture", "Wildlife", "Street life")

    /** A reviewed public query is a boundary. Never add subjects, split it or fall back to the prompt. */
    fun approved(query: String): List<PhotoTopic> = if (isPublicSubject(query)) listOf(PhotoTopic(query, query)) else emptyList()

    fun topics(
        prompt: String,
        effort: IntelligenceEffort,
        explicit: Boolean = false,
        conserve: Boolean = false,
        reviewedQuery: String? = null
    ): List<PhotoTopic> {
        if (prompt.length !in 1..240 || prompt.any(Char::isISOControl)) return emptyList()
        val input = prompt.trim().trimEnd('?', '.', '!').replace(spaces, " ").replace(trailing, "")
        if (unrelated.containsMatchIn(input) || multipleSources.containsMatchIn(input)) return emptyList()
        val phrase = sourcePhrases.firstNotNullOfOrNull { it.find(input) }
        val source = phrase?.let { sources[it.groupValues[1].lowercase(Locale.ROOT)] ?: return emptyList() }
        val text = if (phrase == null) input else input.removeRange(phrase.range)
        if (source != null && sourcePhrases.any { it.containsMatchIn(text) }) return emptyList()
        // The reviewed keywords replace even a private subject. Only local source and count choices carry over.
        val onePhoto = single.containsMatchIn(text)
        if (!explicit && (technicalImage.containsMatchIn(text) || technicalTask.containsMatchIn(text) || followUpTask.containsMatchIn(text))) return emptyList()
        val match = request.matchEntire(text)
            ?: subjectRequest.matchEntire(text)
            ?: namedSubject.matchEntire(text)?.takeIf { source != null }
            ?: command.matchEntire(text)
            ?: translated.matchEntire(text)
            ?: suffix.matchEntire(text)
            ?: namedPhotos.matchEntire(text)
            ?: shorthand.matchEntire(text)?.takeIf { explicit || source != null || it.groupValues[1].lowercase(Locale.ROOT) in countries }
        val namedImages = namedImageSearch.matchEntire(input)?.groupValues?.get(1)?.endsWith(" images", true) == true
        val value = match?.groupValues?.get(1) ?: text.takeIf { explicit || namedImages } ?: return emptyList()
        if (reviewedQuery != null) return approved(reviewedQuery).map { it.copy(single = onePhoto, source = source) }
        if (!isPublicSubject(value) || instruction.containsMatchIn(value)) return emptyList()
        if (onePhoto) return listOf(PhotoTopic(value, value, single = true, source = source))

        val rows = when (effort) {
            IntelligenceEffort.INSTANT -> 1
            IntelligenceEffort.FAST -> 2
            IntelligenceEffort.MEDIUM, IntelligenceEffort.BALANCED -> 3
            IntelligenceEffort.DEEP -> 4
            IntelligenceEffort.PRO, IntelligenceEffort.ULTRA -> 6
        }.coerceAtMost(if (conserve) 2 else 6)
        val key = value.lowercase(Locale.ROOT)
        // A named collection gets the requested subject without speculative country subqueries.
        if (source != null && key in countries) return listOf(PhotoTopic(value, value, source = source))
        if (source == null && key in setOf("france", "frança", "francia")) return france.take(rows)
        if (key in countries) return views.take(rows).map { PhotoTopic("$value — $it", "$value $it") }

        // Keep location qualifiers in the query, e.g. Paris, France.
        if (value.count { it == ',' } == 1 &&
            key.substringAfter(',').trim() in countries &&
            key.substringBefore(',').trim() !in countries
        ) {
            return listOf(PhotoTopic(value, value, source = source))
        }

        // Explicit subjects retain their order. One specific subject needs just one gallery.
        return separator.split(value)
            .map(String::trim)
            .filter { it.any(Char::isLetter) }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .take(rows)
            .map { PhotoTopic(it, it, source = source) }
    }

    private fun isPublicSubject(value: String): Boolean = subject.matches(value) &&
        value.any(Char::isLetter) &&
        !sensitive.containsMatchIn(value) &&
        !unsafe.containsMatchIn(value)
}
