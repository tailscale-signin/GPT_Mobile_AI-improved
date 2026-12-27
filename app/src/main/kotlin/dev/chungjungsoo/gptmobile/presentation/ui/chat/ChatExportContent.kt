package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveCombinedSources
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveContent
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveRunId
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveTimeline
import dev.chungjungsoo.gptmobile.data.model.UiDemoProjection
import dev.chungjungsoo.gptmobile.presentation.ui.thinking.ThinkingParser

enum class ChatExportFormat(val extension: String, val mimeType: String) {
    MARKDOWN("md", "text/markdown"),
    PLAIN_TEXT("txt", "text/plain"),
    DEBUG("debug.zip", "application/zip")
}

/** Only the selected AI response revision is exported. Activity and prompts are separate data. */
internal fun assistantExportText(message: MessageV2, format: ChatExportFormat, debugMode: Boolean = false): String {
    val text = message.effectiveContent().ifBlank {
        message.effectiveTimeline().filter { it.type == AssistantTimelineItemType.TEXT }.joinToString("") { it.content }
    }
    val response = dev.chungjungsoo.gptmobile.data.conversation.ConversationSubject.withoutMetadata(ThinkingParser.extractThinking(text).response).trim()
    val visible = dev.chungjungsoo.gptmobile.data.model.AnswerDatasetProjection.markdown(
        if (message.effectiveRunId()?.startsWith("combined-synthesis:") == true || message.effectiveCombinedSources().isNotEmpty()) combinedVisibleAnswer(response, debugMode = false) else response
    )
    if (format == ChatExportFormat.MARKDOWN) return UiDemoProjection.readable(visible)
    return plainChatExportText(visible)
}

internal fun plainChatExportText(text: String): String = dev.chungjungsoo.gptmobile.data.model.AnswerDatasetProjection.markdown(UiDemoProjection.readable(text))
    .replace(Regex("(?m)^\\s*```[^\\n]*$"), "")
    .replace(Regex("(?m)^\\s*#{1,6}\\s+"), "")
    .replace(Regex("!?\\[([^\\]]+)]\\(([^)]+)\\)")) { "${it.groupValues[1]} (${it.groupValues[2]})" }
    .replace(Regex("\\*\\*(.+?)\\*\\*"), "$1")
    .replace(Regex("__(.+?)__"), "$1")
    .replace(Regex("(?<!\\w)\\*([^*\\n]+)\\*(?!\\w)"), "$1")
    .replace(Regex("(?<!\\w)_([^_\\n]+)_(?!\\w)"), "$1")
    .replace(Regex("~~(.+?)~~"), "$1")
    .replace(Regex("`([^`\\n]+)`"), "$1")
    .replace(Regex("(?m)^>\\s?"), "")
    .replace(Regex("\\n{3,}"), "\n\n")
    .trim()
