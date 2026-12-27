package dev.chungjungsoo.gptmobile.presentation.ui.chat

/** Text evidence for a follow-up turn. Checkpoint recovery and approvals have their own controls. */
internal object ReplyContinuation {
    private const val MAX_SCAN = 65_536
    private const val MAX_CLOSING = 512
    private const val SUBJECT = """(?:the )?(?:next |remaining (?:\d{1,3} )?)?(?:parts?|sections?|steps?|chapters?|examples?|explanation|answer|list|code|rest(?: of the (?:guide|answer|list|code))?)(?: (?:\d{1,3}(?:(?: of | ?/ ?)\d{1,3})?|one|two|three|four|five))?"""
    private const val IF_REQUESTED = """if you(?:'d like| would like| want)"""
    private val softOffer = Regex("""(?:$IF_REQUESTED,? i can continue with $SUBJECT|i can continue with $SUBJECT $IF_REQUESTED)[.!]?""")
    private val yesNo = Regex("""(?<=\?)\s*\(yes\s*(?:or|/)\s*no\??\)$""")
    private val invitation = Regex(
        """(?:(?:would you like|do you want|want)(?: me)? to|(?:shall|should) (?:i|we)|can i) """ +
            """(?:continue|proceed|keep going|go on|move on)(?: (?:with|to) $SUBJECT)?\?"""
    )
    private val more = Regex(
        """(?:(?:would you like|do you want)(?: to see)? (?:more(?: details| information)?|the next (?:part|section|chapter))|(?:are you )?ready for $SUBJECT)\?"""
    )
    private val instruction = Regex(
        """(?:(?:(?:please|just) )?(?:reply(?: with)?|say|type) ['"`]?continue['"`]?(?: to (?:proceed|continue|see $SUBJECT)| for $SUBJECT)?""" +
            """|let me know if (?:you(?:'d like| would like| want) me to|i should) (?:continue|keep going)(?: with $SUBJECT)?|to be continued)[.!…]?"""
    )
    private val partEnd = Regex("""(?:end of |that's )?part (\d{1,3})(?: of | ?/ ?)(\d{1,3})[.!]?""")
    private val dangling = Regex("""\s(?:and|or|because|such as|which|including|the|to|with|by|for|of)(?:\.\.\.|…)?$""")
    private val clarification = Regex("""^(?:what|which|where|when|how|who|do you|can you|could you|would you|please)\b""")
    private val decision = Regex(
        """(?i)\b(?:consent|approval|authorization|your choice|confirm|your permission|(?:need|request|grant|give|wait(?:ing)? for)(?: me)? permission|permission (?:is )?(?:needed|required)|irreversible|cannot be undone)\b|""" +
            """\b(?:(?:i|we|will|ready to|want me to|like me to)\b[^.!?\n]{0,100}|(?:this|that)(?: action)? (?:permanently |immediately )?)\b""" +
            """(?:delete|erase|remove|wipe|reset|overwrite|restore|commit|merge|push|publish|deploy|purchase|buy|pay|send|transfer|install|uninstall|restart|reboot)s?\b|""" +
            """\b(?:will|would|could|may|going to) be (?:deleted|erased|removed|wiped|reset|overwritten|published|sent|transferred|restarted|rebooted)\b"""
    )
    private val title = Regex("""^#{1,6}\s+""")
    private val divider = Regex("""(?:-{3,}|\*{3,}|_{3,})""")
    private val choices = Regex("""(?i)\b(?:options|choices|choose one|select one)\b[^.!?\n]{0,80}\??\n(?:[-*•+]|(?:\d+|[a-z])[.):\-])\s+""")
    private val heading = Regex("""(?i)^(?:#{1,6}\s*)?(?:next questions|suggested questions|follow[- ]?up questions|quick replies|questions to explore)\s*:?$""")
    private val bullet = Regex("""^(?:[-*•+]|(?:\d+|[a-zA-Z])[.):\-])\s+""")
    private val example = Regex("""(?i)\b(?:example|sample|prompt|quote|dialogue|message|button)(?: text)?\s*:$""")
    private val review = Regex("""(?i)(?:^|[.!?,]\s+)(?:please |then )?choose Resume review\b""")
    private val recordedFailure = Regex("""Recorded failure: `[A-Z0-9_]{1,100}`\.""")
    private val sentenceBreak = Regex("""[.!?]\s+""")

    fun canResumeReview(text: String): Boolean {
        if (text.startsWith("**Task paused.** REASONING_CAPABILITY_UNVERIFIED")) return true
        if (!text.takeLast(MAX_CLOSING).contains("choose Resume review", ignoreCase = true)) return false
        return review.containsMatchIn(ending(text).prose)
    }

    fun shouldContinue(text: String, isLoading: Boolean, isLastMessage: Boolean): Boolean {
        if (isLoading || !isLastMessage || text.isEmpty()) return false
        val (line, openFence, context) = ending(text)
        // Never interpret a decision as permission, even when it ends mid-clause.
        if (decision.containsMatchIn(context) || choices.containsMatchIn(context)) return false
        if (openFence) return true
        if (bullet.containsMatchIn(line)) return false
        val closing = title.replaceFirst(line, "").lowercase().replace(yesNo, "")
        val boundary = sentenceBreak.findAll(closing).lastOrNull()?.range?.last ?: -1
        val last = closing.substring(boundary + 1).trim().removeSurrounding("*").removeSurrounding("_")
            .replace('’', '\'').replace('‘', '\'').replace('“', '"').replace('”', '"')
        val part = partEnd.matchEntire(last)
        if (part != null && part.groupValues[1].toInt() !in 1 until part.groupValues[2].toInt()) return false
        if (part != null || last == "continue?" || more.matches(last) || invitation.matches(last) || instruction.matches(last) || softOffer.matches(last)) return true
        // A title or option can end in a preposition without being cut off.
        return !title.containsMatchIn(line) && !clarification.containsMatchIn(last) && last.count { it.isWhitespace() } >= 3 && dangling.containsMatchIn(last)
    }

    private data class Ending(val prose: String, val openFence: Boolean, val context: CharSequence)

    private fun ending(text: String): Ending {
        val clipped = text.length > MAX_SCAN
        var fence: String? = null
        var last = ""
        var questions = false
        var afterExample = false
        val context = StringBuilder(MAX_CLOSING)
        for (raw in text.takeLast(MAX_SCAN).lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val open = fence
            if (open != null) {
                if (line.length >= open.length && line.all { it == open.first() }) fence = null
                continue
            }
            if (line.startsWith('>') || raw.startsWith("    ") || raw.startsWith('\t')) {
                last = ""
                afterExample = false
                continue
            }
            if (divider.matches(line)) continue
            if (line.startsWith("```") || line.startsWith("~~~")) {
                val marker = line.takeWhile { it == line.first() }
                if (line.indexOf(marker.first(), marker.length) < 0) fence = marker
                last = ""
                continue
            }
            val prose = line.takeLast(MAX_CLOSING).replace("**", "").replace("__", "")
            if (heading.matches(prose)) {
                questions = true
                continue
            }
            if (questions && bullet.containsMatchIn(prose)) continue
            questions = false
            // GitHubVerifiedSession appends a diagnostic line after the recovery action.
            if (recordedFailure.matches(prose) && review.containsMatchIn(last)) continue
            last = if (afterExample) "" else prose
            afterExample = example.containsMatchIn(prose)
            // Trailing question chips must neither hide a pending decision nor invent one.
            if (context.length > MAX_CLOSING * 2) context.delete(0, context.length - MAX_CLOSING)
            context.append('\n').append(prose)
        }
        // A closing fence can look like an opener when its matching line falls outside the window.
        return Ending(last, openFence = fence != null && !clipped, context = context.takeLast(MAX_CLOSING))
    }
}
