package dev.chungjungsoo.gptmobile.data.photos

import java.net.URI
import java.net.URLDecoder

/**
 * A model that writes picture addresses is guessing, and the chat does not load them. The words around each link
 * still name what the user should see, so the app can look those subjects up itself.
 */
internal object PhotoLinks {
    private const val MAX_SUBJECTS = 6
    private val image = Regex("""!\[([^\]\n]{0,200})]\(\s*<?([^)\s>]{1,2000})>?[^)\n]{0,200}\)""")
    private val link = Regex("""(?<!!)\[([^\]\n]{2,200})]\(\s*<?https?://[^)\s>]{1,2000}>?[^)\n]{0,200}\)""")
    private val galleryOf = Regex("""(?iu)\b(?:photos?|photographs?|pictures?|pics|images?|(?:photo |picture |image )?gallery) (?:of|from) (?:the )?(.{2,80})$""")
    private val namedGallery = Regex("""(?iu)^(?:(?:view|see|browse|open|more|find) )*(?:the )?(.{2,80}?) (?:photo|photos|photographs?|picture|pictures|pics|images?)\b""")
    private val site = Regex("""(?iu) (?:on|at|via|by|from) \S.*$""")
    private val extension = Regex("""(?i)\.(?:jpe?g|png|webp|gif|svg)$""")
    private val unreadable = Regex("""[^\p{L}\p{M}\p{N} '’&,-]+""")
    private val spaces = Regex("""\s+""")
    private val placeholder = Regex("""(?iu)^(?:photo|picture|image|pic|thumbnail|preview|screenshot|alt text)?(?: ?\d+)?$""")

    fun containsImage(text: String): Boolean = image.containsMatchIn(withoutCode(text))

    /** Short public subjects in the order the answer names them. Empty when the answer links to no pictures. */
    fun subjects(answer: String): List<String> {
        val text = withoutCode(answer)
        val pictures = image.findAll(text).map { subject(it.groupValues[1]) ?: subject(fileName(it.groupValues[2])) }
        val named = pictures.filterNotNull().distinctBy { it.lowercase() }.take(MAX_SUBJECTS).toList()
        if (named.isNotEmpty()) return named
        return link.findAll(text).mapNotNull { match ->
            val label = match.groupValues[1]
            val gallery = galleryOf.find(label) ?: namedGallery.find(label) ?: return@mapNotNull null
            subject(gallery.groupValues[1].replace(site, ""))
        }.distinctBy { it.lowercase() }.take(MAX_SUBJECTS).toList()
    }

    private fun subject(value: String): String? = value.takeUnless { '@' in it || "://" in it }
        ?.replace(unreadable, " ")?.replace(spaces, " ")?.trim(' ', ',', '-', '\'', '’')?.take(80)?.trim()
        ?.takeIf { it.length >= 2 && it.any(Char::isLetter) && !placeholder.matches(it) && FreePhotoPlan.approved(it).isNotEmpty() }

    private fun fileName(url: String): String = runCatching {
        val path = URI(url).rawPath.orEmpty().substringAfterLast('/')
        URLDecoder.decode(path, "UTF-8").replace(extension, "").replace('_', ' ')
    }.getOrDefault("")

    private val fenced = Regex("""(?s)(`{3,}|~{3,}).*?(?:\1|$)""")
    private val inlineCode = Regex("""`[^`\n]*`""")
    private fun withoutCode(text: String) = text.replace(fenced, " ").replace(inlineCode, " ")
}
