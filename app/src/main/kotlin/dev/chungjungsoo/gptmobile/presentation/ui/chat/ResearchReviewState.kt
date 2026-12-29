package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.model.ResearchContinuation
import dev.chungjungsoo.gptmobile.data.research.ResearchOutputFormat
import dev.chungjungsoo.gptmobile.data.research.ResearchQuestion
import dev.chungjungsoo.gptmobile.data.research.ReviewedResearchPlan
import dev.chungjungsoo.gptmobile.data.research.researchHash
import dev.chungjungsoo.gptmobile.data.research.suggestResearchQuestions
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The source chat owns the report. Only the destination draft can consume this pointer. */
@Serializable
internal data class PendingResearchRecheck(
    val origin: ResearchContinuation,
    val destinationChatId: Int,
    val revision: Long? = null,
    val reviewed: ReviewedResearchPlan? = null
) {
    fun matches(chatId: Int, prompt: String, restricted: Boolean): Boolean =
        !restricted &&
            chatId >= 0 &&
            chatId == destinationChatId &&
            origin.chatId > 0 &&
            origin.reportId.isNotBlank() &&
            origin.rootWorkId.isNotBlank() &&
            origin.questionDigest == researchHash(prompt.trim())

    fun allocated(previousId: Int, createdId: Int): PendingResearchRecheck? =
        if (previousId == 0 && destinationChatId == 0 && createdId > 0) copy(destinationChatId = createdId) else null

    fun draft(prompt: String): ResearchReviewDraft {
        val approved = reviewed?.takeIf { it.matches(prompt) }?.let { runCatching { it.contract(prompt) }.getOrNull() }
        return ResearchReviewDraft(
            prompt = prompt,
            rows = (approved?.questions ?: suggestResearchQuestions(prompt)).map { it.text },
            originalIds = approved?.questions.orEmpty().map { it.id },
            format = if (approved != null) requireNotNull(reviewed).format else ResearchOutputFormat.FULL_REPORT,
            sourceReportId = origin.reportId,
            sourceRevision = revision
        )
    }

    companion object {
        fun restore(saved: String): PendingResearchRecheck? =
            runCatching { Json.decodeFromString<PendingResearchRecheck>(saved) }.getOrNull()
                // An older pointer has no destination. Only its original chat may reclaim it.
                ?: runCatching {
                    val origin = Json.decodeFromString<ResearchContinuation>(saved)
                    PendingResearchRecheck(origin, origin.chatId)
                }.getOrNull()
    }
}

/** Keep unchecked rows in the draft. Only selected questions cross the acceptance boundary. */
internal data class ResearchReviewDraft(
    val prompt: String,
    val rows: List<String> = suggestResearchQuestions(prompt).map { it.text },
    val excluded: Set<Int> = emptySet(),
    val format: ResearchOutputFormat = ResearchOutputFormat.FULL_REPORT,
    val open: Boolean = true,
    val originalIds: List<String> = emptyList(),
    val sourceReportId: String? = null,
    val sourceRevision: Long? = null
) {
    fun matchesQuestion(value: String): Boolean = value.trim() == prompt

    private fun questionId(index: Int): String = originalIds.getOrNull(index)
        ?: generateSequence(originalIds.size + 1) { it + 1 }.map { "Q$it" }
            .filterNot { it in originalIds }.elementAt(index - originalIds.size)

    val selected: List<ResearchQuestion> get() = rows.mapIndexedNotNull { i, text ->
        if (i in excluded) null else ResearchQuestion(questionId(i), text.trim())
    }

    fun problem(index: Int): String? {
        if (index in excluded) return null
        val text = rows[index].trim()
        if (text.isEmpty()) return "Enter a question or uncheck this row."
        if (text.length > 500) return "Shorten this question to 500 characters."
        val duplicate = (0 until index).firstOrNull { it !in excluded && rows[it].trim().lowercase() == text.lowercase() }
        return duplicate?.let { "This repeats question ${it + 1}. Edit or uncheck one of them." }
    }

    val valid: Boolean get() = rows.size in 1..12 && rows.indices.any { it !in excluded } && rows.indices.none { problem(it) != null }

    fun save(chatId: Int, sensitive: Boolean): List<String> {
        if (sensitive || chatId < 0 || prompt.length > 12000) return emptyList()
        return listOf(
            "v2", chatId.toString(), prompt, format.name, open.toString(), excluded.joinToString(","),
            originalIds.joinToString(","), sourceReportId.orEmpty(), sourceRevision?.toString().orEmpty()
        ) + rows
    }

    companion object {
        fun restore(values: List<String>, chatId: Int, sensitive: Boolean): ResearchReviewDraft? {
            if (sensitive || chatId < 0 || values.size !in 10..21 || values[0] != "v2" || values[1] != chatId.toString()) return null
            val rows = values.drop(9)
            val ids = values[6].split(',').filter(String::isNotEmpty)
            if (ids.size > rows.size || ids.distinct().size != ids.size || ids.any { !it.matches(Regex("[A-Za-z0-9_-]{1,48}")) }) return null
            if (rows.any { it.length > 500 } || values[2].length > 12000) return null
            return ResearchReviewDraft(
                prompt = values[2],
                rows = rows,
                format = ResearchOutputFormat.entries.firstOrNull { it.name == values[3] } ?: return null,
                open = values[4].toBooleanStrictOrNull() ?: return null,
                excluded = values[5].split(",").filter(String::isNotEmpty).map { it.toIntOrNull()?.takeIf(rows.indices::contains) ?: return null }.toSet(),
                originalIds = ids,
                sourceReportId = values[7].ifEmpty { null },
                sourceRevision = values[8].toLongOrNull()
            )
        }
    }
}
