package dev.chungjungsoo.gptmobile.data.photos

import java.net.URLDecoder
import java.text.Normalizer
import java.util.Locale

/**
 * Tells an answer to the question from an unrelated page of results. An image index sometimes replies with
 * pictures about something else entirely. Subject matching uses titles and addresses. Local quality scoring runs separately.
 *
 * The whole reply is judged first. A page about the subject keeps its loosely described pictures. A page about
 * something else keeps only pictures that clearly name the subject, and the next engine gets its turn.
 */
internal object PhotoRelevance {
    /** [doubtful] shares some wording with the subject. It is used only when no engine offers anything better. */
    internal data class Selection(val relevant: List<PhotoHit>, val doubtful: List<PhotoHit> = emptyList())

    private enum class Grade { NAMED, UNDESCRIBED, PARTIAL, UNRELATED }

    private val words = Regex("""[\p{L}\p{N}]+""")
    private val marks = Regex("""\p{M}+""")
    private val digits = Regex("""\p{N}+""")

    // Words that describe a picture or its page, never its subject.
    private val generic = setOf(
        "photo", "photos", "photograph", "photographs", "photography", "picture", "pictures", "pic", "pics", "image", "images", "stock",
        "foto", "fotos", "imagen", "imagenes", "imagem", "imagens", "bild", "bilder", "immagini", "wallpaper", "wallpapers", "gallery",
        "the", "and", "for", "with", "from", "of", "in", "on", "at", "an", "to", "by", "is",
        "de", "da", "do", "das", "dos", "del", "della", "di", "du", "des", "la", "le", "les", "el", "los", "las", "der", "die", "das", "von",
        "html", "htm", "php", "aspx", "jpg", "jpeg", "png", "webp", "www", "com", "org", "net", "index", "en"
    )

    // Stock agencies often supply marked previews. Prefer a clean alternative for the same
    // subject, retaining the attributed agency image if that is all the search returned.
    private val stock = Regex("""(?i)\b(?:getty[ -]?images|istockphoto|istock|shutterstock|alamy|dreamstime|depositphotos|stock\.adobe|stock[ -]?(?:photos?|images?)|watermark(?:ed)?|collage|meme|montage)\b""")

    fun likelyMarked(hit: PhotoHit): Boolean =
        hit.markedPreview ||
            stock.containsMatchIn(hit.title) ||
            stock.containsMatchIn(hit.creator) ||
            stock.containsMatchIn(hit.page.substringBefore('?')) ||
            stock.containsMatchIn(hit.original.substringBefore('?'))

    private val composition = Regex("""(?i)\b(?:portrait|headshot|close[- ]up)\b""")

    /** Do not promote a cleaner picture of a different person just because its title says "portrait". */
    fun subjectMatches(query: String): (PhotoHit) -> Int {
        val subject = terms(composition.replace(query, " ")).ifEmpty { terms(query) }
        return { hit ->
            val described = terms(hit.title) + terms(address(hit.page))
            subject.count { term -> term in described || term.any { it.code > 0x2E7F } && described.any { term in it } }
        }
    }

    fun select(query: String, hits: List<PhotoHit>): Selection {
        val subject = terms(query)
        if (subject.isEmpty() || hits.isEmpty()) return Selection(hits)
        val needed = if (subject.size <= 2) subject.size else (subject.size + 1) / 2
        val graded = hits.groupBy { grade(it, subject, needed) }
        val named = graded[Grade.NAMED].orEmpty()
        val partial = graded[Grade.PARTIAL].orEmpty()
        val described = hits.size - graded[Grade.UNDESCRIBED].orEmpty().size
        val clear = hits.filter { it in named || it in graded[Grade.UNDESCRIBED].orEmpty() }
        return when {
            named.size * 3 >= described -> Selection(clear + partial)
            // Every engine can agree on part of a name when the request spells it differently.
            partial.size * 3 >= described * 2 -> Selection(clear, partial)
            else -> Selection(clear)
        }
    }

    private fun grade(hit: PhotoHit, subject: Set<String>, needed: Int): Grade {
        // A result without a title repeats its host, which says nothing about the picture.
        val title = if (hit.title == hit.creator) emptySet() else terms(hit.title)
        val address = terms(address(hit.page))
        if (title.isEmpty() && address.isEmpty()) return Grade.UNDESCRIBED
        val present = title + address + terms(address(hit.original)) + terms(hit.creator)
        val matched = subject.count { term -> present.any { same(term, it) } }
        return when {
            matched >= needed -> Grade.NAMED
            title.isEmpty() -> Grade.UNDESCRIBED
            matched > 0 -> Grade.PARTIAL
            else -> Grade.UNRELATED
        }
    }

    private fun address(url: String): String {
        val path = url.substringAfter("://", "").substringAfter('/', "").take(400)
        return runCatching { URLDecoder.decode(path, "UTF-8") }.getOrDefault(path)
    }

    private fun terms(value: String): Set<String> = words
        .findAll(marks.replace(Normalizer.normalize(value, Normalizer.Form.NFKD), "").lowercase(Locale.ROOT))
        .map { it.value }
        .filterNot { it.length < 2 || it in generic || digits.matches(it) }
        .toCollection(linkedSetOf())

    /** "landmark" and "landmarks", "Pitt" and "Pit", "Açores" and "Azores", but never "art" and "party". */
    private fun same(term: String, word: String): Boolean {
        if (term == word) return true
        val (short, long) = if (term.length <= word.length) term to word else word to term
        // Languages written without spaces keep a whole phrase in one word.
        if (short.any { it.code > 0x2E7F }) return short in long
        if (short.length >= 5 && short in long) return true
        if (short.length >= 3 && long.startsWith(short) && long.length - short.length <= 2) return true
        val allowed = when {
            short.length >= 8 -> 2
            short.length >= 5 -> 1
            else -> return false
        }
        return long.length - short.length <= allowed && term.first() == word.first() && distance(term, word, allowed) <= allowed
    }

    private fun distance(left: String, right: String, limit: Int): Int {
        var previous = IntArray(right.length + 1) { it }
        for (i in 1..left.length) {
            val current = IntArray(right.length + 1)
            current[0] = i
            for (j in 1..right.length) {
                val changed = previous[j - 1] + if (left[i - 1] == right[j - 1]) 0 else 1
                current[j] = minOf(changed, previous[j] + 1, current[j - 1] + 1)
            }
            if (current.min() > limit) return limit + 1
            previous = current
        }
        return previous[right.length]
    }
}
