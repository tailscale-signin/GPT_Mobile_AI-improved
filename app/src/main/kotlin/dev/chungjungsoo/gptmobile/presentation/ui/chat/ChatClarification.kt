package dev.chungjungsoo.gptmobile.presentation.ui.chat

internal data class ChatClarification(
    val question: String,
    val options: List<ClarificationOption>,
    val multiple: Boolean,
    val note: String = ""
)

internal data class ClarificationOption(val label: String, val detail: String = "", val recommended: Boolean = false)

private val nonProse = Regex("""(?m)^(?: {0,3}(?:>|~~~|\t)| {4,}\S)|`|://|\]\(|[\u200B\u202A-\u202E\u2066-\u2069]""")
private val actionOrApproval = Regex(
    """(?i)\b(?:consent|permission|approval|approve|authori[sz](?:e|ation)|allow|confirm|grant|proceed|ignore|disregard|""" +
        """delete|erase|wipe|reset|overwrite|remove|commit|merge|push|publish|deploy|purchase|buy|pay|send|transfer|upload|install|uninstall|execute|restart|reboot)\b"""
)
private val directPreference = Regex("""(?i)\b(?:(?:do|would) you (?:prefer|like|want)|should (?:I|we) (?:use|include|compare|prioriti[sz]e))\b""")
private val singleChoice = Regex("""(?i)(?:please )?(?:choose|pick|select) (?:one|1)(?: option)?""")
private val multipleChoice = Regex("""(?i)(?:please |you can )?(?:choose|pick|select) (?:one or more|multiple|any|all)(?: options?)?(?: that apply)?""")
private val choiceRow = Regex("""([1-9A-Za-z][.)]|[-*•+])\s+(.+)""")
private val choiceDetail = Regex("""\s+[—–-]\s+|:\s+""")
private val recommendedTag = Regex("""(?i)\(recommended\)|\[recommended]""")

/** Only a standalone, complete preference question can replace prose with a picker. Never salvage a partial list. */
internal fun parseChatClarification(text: String): ChatClarification? {
    if (text.length !in 10..4096 || text.count { it == '?' } != 1 || nonProse.containsMatchIn(text)) return null
    val plain = text.replace("**", "").replace("__", "")
    if (actionOrApproval.containsMatchIn(recommendedTag.replace(plain, ""))) return null
    val lines = plain.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
    val header = lines.first().removePrefix("### ").removePrefix("## ").removePrefix("# ")
    if ('?' !in header || lines.size !in 3..9) return null
    val question = header.substringBefore('?').trim() + "?"
    if (question.length !in 4..240 || !question.removePrefix("¿").first().isLetter() || ". " in question || ": " in question || "! " in question) return null

    var index = 1
    val inline = header.substringAfter('?').trim()
    val cue = when {
        inline.isNotEmpty() -> inline
        !choiceRow.matches(lines[index]) -> lines[index++]
        else -> ""
    }.trimEnd(':', '.').removeSurrounding("(", ")").trimEnd(':')
    val multiple = when {
        multipleChoice.matches(cue) -> true
        singleChoice.matches(cue) -> false
        cue.isEmpty() && directPreference.containsMatchIn(question) -> false
        else -> return null
    }

    val options = mutableListOf<ClarificationOption>()
    var firstMarker = ""
    while (index < lines.size) {
        val (marker, raw) = choiceRow.matchEntire(lines[index])?.destructured ?: break
        if (options.isEmpty()) firstMarker = marker
        val expected = if (firstMarker.length == 1) {
            firstMarker
        } else {
            if (firstMarker.first() !in "1aA") return null
            (firstMarker.first() + options.size).toString() + firstMarker.last()
        }
        if (marker != expected || options.size == 6) return null
        val fields = recommendedTag.replace(raw, "").trim().split(choiceDetail, limit = 2)
        val label = fields.first().trim()
        val detail = fields.getOrNull(1)?.trim().orEmpty()
        if (label.length !in 1..120 || detail.length > 280 || options.any { it.label.equals(label, ignoreCase = true) }) return null
        options += ClarificationOption(label, detail, recommendedTag.containsMatchIn(raw))
        index++
    }
    if (options.size < 2 || (!multiple && options.count { it.recommended } > 1)) return null
    // One short caveat is common for comparisons. Never fold another list or question into it.
    val note = lines.getOrNull(index).orEmpty()
    if (lines.size - index > 1 || note.length > 360 || (note.isNotEmpty() && !note.first().isLetter()) || note.endsWith(':')) return null
    return ChatClarification(question, options, multiple, note)
}
