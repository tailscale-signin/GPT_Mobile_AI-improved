package dev.chungjungsoo.gptmobile.data.chat.search

import dev.chungjungsoo.gptmobile.data.chat.ArchivedTextCodec
import dev.chungjungsoo.gptmobile.data.database.entity.ACTIVE_REVISION_LATEST
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantRevision
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedManifestReference
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2

/** Current and historical versions share an identity when a new answer moves a hit into history. */
internal fun conversationRevisionKey(revision: AssistantRevision): String = answerKey(revision.content, revision.combinedManifest, revision.runId)
internal fun conversationMessageKey(message: MessageV2): String = answerKey(message.content, message.combinedManifest, message.currentRunId)

private fun answerKey(content: String, manifest: CombinedManifestReference?, runId: String?): String {
    val body = manifest?.bodyDigest ?: ArchivedTextCodec.searchContentDigest(content)
    require(body.length == 64 && body.all { it in '0'..'9' || it in 'a'..'f' }) { "SEARCH_ANSWER_IDENTITY" }
    return answerRunKey(runId) + body
}

private fun answerRunKey(runId: String?): String = "answer-v2:" + ArchivedTextCodec.searchContentDigest("run:${runId.orEmpty()}") + ":"

data class ConversationSearchTarget(val messageId: Int = -1, val revisionKey: String = "", val documentId: String = "", val block: Int = 0, val sourceUid: String = "") {
    /** A missing/duplicate identity is unavailable; it must never silently select another answer. */
    fun revision(message: MessageV2): Int? {
        if (message.id != messageId || revisionKey.isEmpty()) return null
        val matches = buildList {
            if (revisionKey.startsWith(answerRunKey(message.currentRunId)) && conversationMessageKey(message) == revisionKey) add(ACTIVE_REVISION_LATEST)
            message.revisions.forEachIndexed { index, revision -> if (revisionKey.startsWith(answerRunKey(revision.runId)) && conversationRevisionKey(revision) == revisionKey) add(index) }
        }
        return matches.singleOrNull()
    }
}
