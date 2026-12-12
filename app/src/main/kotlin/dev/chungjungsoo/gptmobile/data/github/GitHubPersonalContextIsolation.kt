package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.permissions.PersonalDataProvenance

/** Never remove a privacy label while leaving its text (or later derived replies) in the request. */
internal object GitHubPersonalContextIsolation {
    data class RequestHistory(val users: List<MessageV2>, val assistants: List<List<MessageV2>>, val fresh: Boolean)

    fun project(users: List<MessageV2>, history: List<List<MessageV2>>, connectionUid: String, retained: List<PersonalDataProvenance>, privateDestination: Boolean = true): RequestHistory {
        val chatId = users.lastOrNull()?.chatId
        val fresh = requiresFreshTurn(history, connectionUid, chatId, privateDestination) ||
            retained.any { it.localOnly && (!privateDestination || !repositoryMemory(it, connectionUid, chatId)) }
        return if (fresh) RequestHistory(users.takeLast(1), emptyList(), true) else RequestHistory(users, history, false)
    }

    fun requiresFreshTurn(history: List<List<MessageV2>>, connectionUid: String, chatId: Int?, privateDestination: Boolean = true): Boolean {
        fun restricted(item: AssistantTimelineItem): Boolean =
            item.recalledFacts.any { it.localOnly } ||
                item.personalData.any { label ->
                    label.localOnly && (!privateDestination || !repositoryMemory(label, connectionUid, chatId))
                }

        // Inspect every retained revision, not only the currently displayed answer.
        // Stop at the first restriction without flattening the entire history.
        return history.any { turn ->
            turn.any { message ->
                message.combinedSources.any { it.localOnly } ||
                    message.timeline.any(::restricted) ||
                    message.revisions.any { revision ->
                        revision.combinedSources.any { it.localOnly } || revision.timeline.any(::restricted)
                    }
            }
        }
    }

    fun repositoryMemory(label: PersonalDataProvenance, connectionUid: String, chatId: Int?): Boolean =
        label.sourceToolId == "github_engineering_memory" &&
            label.sourceConnectionUid == connectionUid &&
            chatId != null &&
            label.retentionChatId == chatId
}
