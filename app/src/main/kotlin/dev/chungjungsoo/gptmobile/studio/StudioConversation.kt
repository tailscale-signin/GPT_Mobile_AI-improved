package dev.chungjungsoo.gptmobile.studio

/** This plan is never a permission to render. A visual job still goes through the normal review. */
internal data class StudioBrief(val question: String, val illustration: String, val ambiguous: Boolean = false) {
    fun prompt(): String = buildString {
        append(illustration)
        append("\nUse the subject of this question, preserving names and identities exactly. ")
        append(question)
        append("\nCreate an original illustration. Keep all lettering and factual claims out of the artwork.")
    }

    fun answerRequest() = question + dev.chungjungsoo.gptmobile.data.agent.StudioLookup.INSTRUCTION
}

internal object StudioConversation {
    private val split = Regex("""(?i)(?<=[?!;。！？])\s*|(?<=\.)\s+|[\r\n]+|(?:,|(?<=\S))\s++(?:and(?:\s+then)?|then|also)\s+(?=(?:please\s+)?(?:make|draw|create|generate|render|illustrate|design|paint|sketch)\b)""")
    private val question = Regex("""(?i)^(?:is|are|was|were|has|have|do|does|did|where|when|who|what|which|why|how|tell me|check|verify|explain)\b""")
    private val instruction = Regex("""(?i)^(?:please\s+|can you\s+|could you\s+|would you\s+)*(?:create|make|draw|generate|render|illustrate|design|paint|sketch|give me|show me)\b""")
    private val suppress = Regex("""(?i)\b(?:do not|don't|don’t|never|without|no need to)\s+(?:create|make|draw|generate|render|illustrate|design|paint|sketch)\b""")
    private val visualTest = Regex("""(?i)\b(?:(?:visual\s+)?test\s+(?:image|picture)|(?:image|picture)\s+test)\b""")
    private val choice = Regex("""(?i)^(?:visual test image|(?:create|generate|make|draw)(?: an?| the)? (?:image|picture|illustration)|image studio)[.!]?$""")
    private val bareImage = Regex("""(?i)^(?:image|picture|photo)[.!]?$""")
    private val codeOrLink = Regex("""(?i)https?://\S+|data:image/\S+|\[([^]]{1,160})]\([^)]*\)|[\x00-\x1f]""")

    fun textOnly(text: String): Boolean = suppress.containsMatchIn(text) || text.contains("```")

    fun normalizedTest(text: String): String = visualTest.replace(text, "image")

    fun mixed(text: String): StudioBrief? {
        val draft = text.trim()
        if (draft.length !in 4..4000 || textOnly(draft) || draft.startsWith('/') || (!draft.contains('?') && !question.containsMatchIn(draft))) return null
        for (boundary in split.findAll(draft).take(48)) {
            val first = draft.substring(0, boundary.range.first).trim()
            val second = draft.substring(boundary.range.last + 1).trim()
            if (first.isEmpty() || second.isEmpty()) continue
            if (first.endsWith('?') || question.containsMatchIn(first)) {
                if (bareImage.matches(second)) return StudioBrief(first, "Make an illustration.", true)
                if (instruction.containsMatchIn(second) && StudioPolicy.singleIntent(second, false) == StudioOperation.CREATE) {
                    return StudioBrief(first, second)
                }
            }
            if (second.endsWith('?') &&
                question.containsMatchIn(second) &&
                instruction.containsMatchIn(first) &&
                StudioPolicy.singleIntent(first, false) == StudioOperation.CREATE
            ) {
                return StudioBrief(second, first)
            }
        }
        return null
    }

    fun clarification(original: String, selected: String): String? {
        if (!choice.matches(selected.lineSequence().firstOrNull()?.trim().orEmpty()) || textOnly(original)) return null
        if (!StudioPolicy.showImageSettings(original)) return null
        return listOf(original.trim(), selected.trim()).joinToString("\n").takeIf { it.length <= 4000 }
    }

    /** Never include an answer, private tool result or link in a cloud prompt without explicit review. */
    fun caption(answer: String): String {
        val leading = answer.take(1024)
        if (leading.contains("data:", true) || leading.contains('<') || leading.contains("```")) return ""
        return codeOrLink.replace(leading) { it.groupValues[1].ifEmpty { " " } }
            .replace(Regex("""[\s*#]+"""), " ").trim().take(240)
    }

    fun reusable(brief: StudioBrief, previous: String, answer: String, ageSeconds: Long): Boolean {
        if (ageSeconds !in 0..300 || answer.isBlank() || !answer.contains("https://", true)) return false
        return previous.trim() == brief.answerRequest() || previous.trim() == brief.question
    }
}
