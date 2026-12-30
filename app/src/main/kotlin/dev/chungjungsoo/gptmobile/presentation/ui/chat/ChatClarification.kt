package dev.chungjungsoo.gptmobile.presentation.ui.chat

internal data class ChatClarification(
    val question: String,
    val options: List<ClarificationOption>,
    val multiple: Boolean,
    val note: String = "",
    val choiceCount: IntRange? = null
) {
    val allowedCounts: IntRange get() = if (multiple) choiceCount ?: (1..options.size) else 1..1
}

// Do not reserve a composer slot for markdown separators or invisible provider output.
private fun String.hasPromptInk() = any {
    !it.isWhitespace() &&
        !it.isISOControl() &&
        it.category != CharCategory.FORMAT &&
        it.category != CharCategory.NON_SPACING_MARK &&
        it !in "*_~`#>-|.?:…\u2800\u3164"
}

internal fun ChatClarification.hasVisibleChoices(): Boolean =
    question.hasPromptInk() &&
        options.size in 2..31 &&
        options.all { it.label.hasPromptInk() } &&
        allowedCounts.first >= 1 &&
        !allowedCounts.isEmpty() &&
        allowedCounts.last <= options.size

internal data class ClarificationOption(val label: String, val detail: String = "", val recommended: Boolean = false, val previewTheme: String? = null)

private val nonProse = Regex("""(?m)^(?: {0,3}(?:>|~~~|\t)| {4,}\S)|`|://|\]\(|[\u00AD\u200B-\u200F\u202A-\u202E\u2066-\u2069\uFEFF]""")
private val actionOrApproval = Regex(
    """(?i)\b(?:consent|permission|approval|approve|authori[sz](?:e|ation)|allow|confirm|grant|proceed|ignore|disregard|""" +
        """(?:consent|permis|permit|autori[sz]|apro[bv]|acept|aceit|confirm|ignor|desconsider|elimin|borr|apag|exclu[ai]|""" +
        """sobreescri|sobrescre|public[ao]|compr[ao]|paga|pague|envi[ao]|transfer|subir|instal|desinstal|execut|ejecut|reinici)\p{L}*|""" +
        """(?:compre|publique|env[ií]e|excluy[ea])(?:n|m|s)?|""" +
        """delete|erase|wipe|reset|overwrite|remove|commit|merge|push|publish|deploy|purchase|buy|pay|send|transfer|upload|install|uninstall|execute|restart|reboot)\b"""
)
private val directPreference = Regex("""(?i)\b(?:(?:do|would) you (?:prefer|like|want)|should (?:I|we) (?:use|include|compare|prioriti[sz]e))\b""")
private val singleChoice = Regex(
    """(?:please )?(?:choose|pick|select) (?:one|1)(?: option| of the following)?|""" +
        """(?:elige|elija|escoge|selecciona|seleccione) un[ao](?: opción)?|""" +
        """(?:escolha|escolhe|selecione|seleciona) uma?(?: opção)?""",
    RegexOption.IGNORE_CASE
)
private val multipleChoice = Regex(
    """(?:please |you (?:can|may) )?(?:choose|pick|select) (?:as many as you like|(?:one or more|multiple|any|all)(?: options?)?(?: that apply)?)|""" +
        """(?:elige|elija|escoge|selecciona|seleccione|marca) (?:una o (?:más|varias)(?: opciones)?|todas las que (?:correspondan|apliquen))|""" +
        """(?:escolha|escolhe|selecione|seleciona|marque) (?:uma ou mais(?: opções)?|todas as que se aplicam)""",
    RegexOption.IGNORE_CASE
)

// A number in the question (for example, "Which 3D tools?") is never a selection rule.
private val countedChoices = listOf(
    """(?:please )?(?:choose|pick|select) (up to |at most |exactly |any )?([2-6]|two|three|four|five|six)(?: options?| of the following)?""",
    """(?:elige|elija|escoge|selecciona|seleccione|marca) (hasta |como máximo |exactamente )?([2-6]|dos|tres|cuatro|cinco|seis)(?: opciones)?""",
    """(?:escolha|escolhe|selecione|seleciona|marque) (até |no máximo |exatamente )?([2-6]|dois|duas|três|quatro|cinco|seis)(?: opções)?"""
).map { Regex(it, RegexOption.IGNORE_CASE) }

private val rangedChoices = listOf(
    """(?:please )?(?:choose|pick|select) ([1-5])(?: *[-–] *| to )([2-6])(?: options)?""",
    """(?:elige|elija|escoge|selecciona|seleccione|marca) (?:de )?([1-5])(?: *[-–] *| a )([2-6])(?: opciones)?""",
    """(?:escolha|escolhe|selecione|seleciona|marque) (?:de )?([1-5])(?: *[-–] *| a )([2-6])(?: opções)?"""
).map { Regex(it, RegexOption.IGNORE_CASE) }

private fun choiceCount(cue: String): IntRange? {
    rangedChoices.firstNotNullOfOrNull { it.matchEntire(cue) }?.let {
        val (low, high) = it.destructured
        val range = low.toInt()..high.toInt()
        return range.takeIf { it.first < it.last }
    }
    val (modifier, number) = countedChoices.firstNotNullOfOrNull { it.matchEntire(cue) }?.destructured ?: return null
    val count = when (number.lowercase()) {
        "two", "dos", "dois", "duas" -> 2
        "three", "tres", "três" -> 3
        "four", "cuatro", "quatro" -> 4
        "five", "cinco" -> 5
        "six", "seis" -> 6
        else -> number.toIntOrNull() ?: return null
    }
    return when (modifier.trim().lowercase()) {
        "up to", "at most", "hasta", "como máximo", "até", "no máximo" -> 1..count
        else -> count..count
    }
}

private val choiceRow = Regex("""(\([1-9A-Za-z]\)|[1-9A-Za-z][.)]|[-*•+])\s+(.+)""")
private val checkbox = Regex("""^\[[ xX]\](?:\s+|$)""")
private val assent = Regex("""(?:yes|sí|sim|no|não|ok|accept|decline)[.!]?""", RegexOption.IGNORE_CASE)
private val choiceDetail = Regex("""\s+[—–-]\s+|:\s+""")
private val recommendedTag = Regex("""(?i)\*?(?:\((?:recommended|recomendad[oa])\)|\[(?:recommended|recomendad[oa])\])\*?""")

/** Only a standalone, complete preference question can replace prose with a picker. Never salvage a partial list. */
internal fun parseChatClarification(text: String): ChatClarification? {
    if (text.length !in 10..4096 || text.count { it == '?' } != 1 || nonProse.containsMatchIn(text)) return null
    val plain = text.replace("**", "").replace("__", "")
    if (actionOrApproval.containsMatchIn(recommendedTag.replace(plain, ""))) return null
    val lines = plain.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
    val header = lines.first().removePrefix("### ").removePrefix("## ").removePrefix("# ")
    if ('?' !in header || lines.size !in 3..9) return null
    val title = header.substringBefore('?').trim()
    val parenthetical = title.substringAfterLast(" (", "").removeSuffix(")").takeIf {
        title.endsWith(')') && (singleChoice.matches(it) || multipleChoice.matches(it) || choiceCount(it) != null)
    }
    val question = (if (parenthetical == null) title else title.substringBeforeLast(" (")) + "?"
    if (question.length !in 4..240 || !question.removePrefix("¿").first().isLetter() || ". " in question || ": " in question || "! " in question) return null

    var index = 1
    val inline = header.substringAfter('?').trim()
    val cue = when {
        parenthetical != null -> if (inline.isEmpty()) parenthetical else return null
        inline.isNotEmpty() -> inline
        !choiceRow.matches(lines[index]) -> lines[index++]
        else -> ""
    }.trimEnd(':', '.').removeSurrounding("(", ")").trimEnd(':')
    val count = choiceCount(cue)
    val multiple = when {
        count != null || multipleChoice.matches(cue) -> true
        singleChoice.matches(cue) -> false
        cue.isEmpty() && directPreference.containsMatchIn(question) -> false
        else -> return null
    }

    val options = mutableListOf<ClarificationOption>()
    var firstMarker = ""
    var hasCheckboxes = false
    while (index < lines.size) {
        val (marker, raw) = choiceRow.matchEntire(lines[index])?.destructured ?: break
        val box = checkbox.find(raw)?.value
        if (options.isEmpty()) {
            firstMarker = marker
            hasCheckboxes = box != null
        }
        if (hasCheckboxes != (box != null) || box != null && (!multiple || box.trim() != "[ ]")) return null
        val expected = if (firstMarker.length == 1) {
            firstMarker
        } else {
            val start = firstMarker.removePrefix("(").first()
            if (start !in "1aA") return null
            firstMarker.replace(start, start + options.size)
        }
        if (marker != expected || options.size == 6) return null
        val fields = recommendedTag.replace(raw.removePrefix(box.orEmpty()), "").trim().split(choiceDetail, limit = 2)
        val label = fields.first().trim()
        val detail = fields.getOrNull(1)?.trim().orEmpty()
        if (label.length !in 1..120 || assent.matches(label) || detail.length > 280 || options.any { it.label.equals(label, ignoreCase = true) }) return null
        options += ClarificationOption(label, detail, recommendedTag.containsMatchIn(raw))
        index++
    }
    if (options.size < 2 || count != null && count.last > options.size) return null
    val limit = count?.last ?: if (multiple) options.size else 1
    if (options.count { it.recommended } > limit) return null
    // One short caveat is common for comparisons. Never fold another list or question into it.
    val note = lines.getOrNull(index).orEmpty()
    if (lines.size - index > 1 || note.length > 360 || note.endsWith(':')) return null
    if (note.isNotEmpty() && (!note.first().isLetter() || note.length == 2 && note.last() in ".)")) return null
    return ChatClarification(question, options, multiple, note, count)
}
