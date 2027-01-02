package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * A question that waits for the person.
 *
 * A paused reply said "select an option in the saved question" without saying what the question was. Typing
 * Continue started another run that stopped at the same question.
 */
internal object GitHubPendingChoice {
    private const val PENDING = "GITHUB_CHOICE_PENDING"
    private val number = Regex("""(?i)^(?:option\s*)?#?([1-4])$""")
    private val reference = Regex("""#?(\d{2,7})""")
    private val proceed = setOf("continue", "continue run", "continue response", "continue research", "resume", "proceed")
    private val agree = setOf("yes", "ok", "okay", "go ahead", "go on", "recommended", "use the recommended option", "your recommendation")

    /** The newest open question of this task, with its options and how to answer it. */
    fun describe(receipts: Map<String, JsonObject>): String {
        val arguments = receipts.values.lastOrNull {
            it["trusted"] == JsonPrimitive(true) && it["tool"] == JsonPrimitive("github_decide") && it["error_code"] == JsonPrimitive(PENDING)
        }?.get("arguments") as? JsonObject ?: return ""
        val question = line(arguments["question"], 400).ifBlank { return "" }
        val options = (arguments["options"] as? JsonArray).orEmpty().map { line((it as? JsonObject)?.get("label"), 80) }
        if (options.size !in 2..4 || options.any(String::isBlank)) return ""
        val recommended = (arguments["recommended"] as? JsonPrimitive)?.intOrNull?.takeIf { it in options.indices }
        return render(question, options, recommended, canType = true)
    }

    /** A host-owned question can be shown without treating its tool receipt as repository evidence. */
    fun describeSaved(decision: GitHubChatDecision): String {
        if (!decision.requiresAnswer) return ""
        val question = line(JsonPrimitive(decision.question), 400)
        val labels = decision.options.map { line(JsonPrimitive(it.label), 80) }
        if (question.isEmpty() || labels.any(String::isBlank) || labels.distinct().size != labels.size) return ""
        return render(question, labels, decision.recommended, decision.fixturePlan == null && decision.options.none { it.enterValue })
    }

    private fun render(question: String, options: List<String>, recommended: Int?, canType: Boolean): String =
        buildString {
            append("**").append(question).append("**\n\n")
            options.forEachIndexed { index, label ->
                append(index + 1).append(". ").append(label)
                if (index == recommended) append(" (recommended)")
                append('\n')
            }
            if (canType) {
                append("\nChoose an option and tap Send, or reply with its number.")
                if (recommended != null) append(" “Continue” uses the recommended option.")
            } else {
                append("\nReview and answer this question on its card.")
            }
        }

    /** Never send a typed answer to a different turn than the one on display. */
    fun unambiguous(decisions: List<GitHubChatDecision>, chatId: Int, workspace: String, identity: String?): GitHubChatDecision? =
        decisions.singleOrNull { it.requiresAnswer && it.belongsToConversation(chatId, workspace, identity) }

    /** The question that the newest paused reply shows. Two questions of one message need their own cards. */
    fun open(decisions: List<GitHubChatDecision>, chatId: Int, workspace: String): GitHubChatDecision? {
        val waiting = decisions.filter { it.chatId == chatId && it.workspace == workspace && it.requiresAnswer }
        val newest = waiting.maxOfOrNull { it.sourceMessageId } ?: return null
        return waiting.singleOrNull { it.sourceMessageId == newest }
    }

    sealed interface Reply {
        data class Option(val index: Int) : Reply

        /** "Continue" cannot answer a question without a recommendation. */
        data object NeedsChoice : Reply

        /** Anything else is a new message. */
        data object Unrelated : Reply
    }

    fun reply(decision: GitHubChatDecision, text: String): Reply {
        val typed = text.trim().trimEnd('.', '!').trim()
        // A fixture plan authorizes one exact write, so it is only accepted on its own card.
        if (!decision.requiresAnswer || decision.fixturePlan != null || typed.isEmpty() || typed.length > 120 || '\n' in typed) return Reply.Unrelated
        fun selectable(index: Int?): Reply = if (index != null && decision.options.getOrNull(index)?.enterValue == false) Reply.Option(index) else Reply.NeedsChoice
        number.matchEntire(typed)?.let { match ->
            val index = match.groupValues[1].toInt() - 1
            return if (index in decision.options.indices) selectable(index) else Reply.Unrelated
        }
        decision.options.indexOfFirst { it.label.equals(typed, ignoreCase = true) }.takeIf { it >= 0 }?.let { return selectable(it) }
        if (typed.lowercase() in proceed || typed.lowercase() in agree) return selectable(decision.recommended)
        // "PR #4375" or "use 4375" names one option only when exactly one option contains that number.
        if (typed.length <= 40) {
            val cited = reference.findAll(typed).map { it.groupValues[1] }.distinct().singleOrNull()
            if (cited != null) {
                decision.options.indices.filter { index -> reference.findAll(decision.options[index].label).any { it.groupValues[1] == cited } }.singleOrNull()?.let { return selectable(it) }
            }
        }
        return Reply.Unrelated
    }

    private fun line(value: Any?, limit: Int): String = (value as? JsonPrimitive)?.contentOrNull.orEmpty()
        .replace(Regex("[\\p{Cntrl}<>\\[\\]|*]"), " ").replace(Regex("\\s+"), " ").trim().take(limit)
}
