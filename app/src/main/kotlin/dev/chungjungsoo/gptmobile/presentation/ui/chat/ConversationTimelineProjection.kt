package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2

/** Stored grouping changes rebuild the slot index; tokens touch only owned live slots. */
internal class ConversationLiveOverlay {
    private var stored: ChatViewModel.GroupedMessages? = null
    private var slots = emptyMap<Int, Pair<Int, Int>>()
    private var previousLive = emptyMap<Int, MessageV2>()
    private var previous = ChatViewModel.GroupedMessages()

    fun project(base: ChatViewModel.GroupedMessages, live: Map<Int, MessageV2>): ChatViewModel.GroupedMessages {
        val replaced = stored !== base
        if (replaced) {
            stored = base
            slots = buildMap {
                base.assistantMessages.forEachIndexed { row, messages -> messages.forEachIndexed { slot, message -> if (message.id > 0) put(message.id, row to slot) } }
            }
        }
        val owned = buildMap {
            for ((id, message) in live) {
                val (row, slot) = slots[id] ?: continue
                val persisted = base.assistantMessages[row][slot]
                if (message.chatId == persisted.chatId && message.currentRunId == persisted.currentRunId && message.ownershipFence == persisted.ownershipFence && message != persisted) put(id, message)
            }
        }
        if (!replaced && owned == previousLive) return previous
        val changed = linkedMapOf<Int, MutableList<MessageV2>>()
        for ((id, message) in owned) {
            val (row, slot) = slots.getValue(id)
            changed.getOrPut(row) { base.assistantMessages[row].toMutableList() }[slot] = message
        }
        previous = if (changed.isEmpty()) base else base.copy(assistantMessages = base.assistantMessages.toMutableList().also { rows -> changed.forEach { (row, messages) -> rows[row] = messages } })
        previousLive = owned
        return previous
    }
}

/** Root layout sees structural/terminal changes; visible reply items subscribe to their own text. */
internal class ConversationStructureProjection {
    private var previous = ChatViewModel.GroupedMessages()
    private var retained = emptyMap<Int, MessageV2>()
    private var lastInput: ChatViewModel.GroupedMessages? = null
    private var lastActive = emptySet<String>()

    fun project(messages: ChatViewModel.GroupedMessages, activeRuns: Set<String>): ChatViewModel.GroupedMessages {
        if (messages === lastInput && activeRuns == lastActive) return previous
        lastInput = messages
        lastActive = activeRuns
        var changed: MutableList<List<MessageV2>>? = null
        for ((rowIndex, row) in messages.assistantMessages.withIndex()) {
            val oldRow = previous.assistantMessages.getOrNull(rowIndex)
            if (row === oldRow) continue
            val projected = row.map { message ->
                val old = retained[message.id]
                if (message.id > 0 && message.currentRunId in activeRuns && old != null && old.currentRunId == message.currentRunId && old.ownershipFence == message.ownershipFence && old.chatId == message.chatId) {
                    message.copy(content = old.content, thoughts = old.thoughts, timeline = old.timeline, timestamp = old.timestamp)
                } else {
                    message
                }
            }
            val stable = when {
                projected == oldRow -> oldRow
                projected == row -> row
                else -> projected
            }
            if (stable !== row) {
                if (changed == null) changed = messages.assistantMessages.toMutableList()
                changed[rowIndex] = requireNotNull(stable)
            }
        }
        val rows = changed ?: messages.assistantMessages
        if (messages.userMessages == previous.userMessages && rows == previous.assistantMessages) return previous
        previous = messages.copy(assistantMessages = rows)
        retained = buildMap { rows.forEach { row -> row.forEach { if (it.id > 0) put(it.id, it) } } }
        return previous
    }
}

/** Visible subscribers look up a turn without scanning stored history on every token. */
internal class ConversationTurnIndex {
    private var users: List<MessageV2>? = null
    private var positions = emptyMap<Int, Int>()
    fun replies(messages: ChatViewModel.GroupedMessages, userId: Int): List<MessageV2> {
        if (users !== messages.userMessages) {
            users = messages.userMessages
            positions = buildMap { messages.userMessages.forEachIndexed { index, user -> put(user.id, index) } }
        }
        return positions[userId]?.let(messages.assistantMessages::getOrNull).orEmpty()
    }
}
