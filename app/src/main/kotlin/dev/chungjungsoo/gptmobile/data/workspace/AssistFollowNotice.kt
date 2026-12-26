package dev.chungjungsoo.gptmobile.data.workspace

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.mapNotNull

/** Briefly bridge first-message chat creation without persisting notices, team names or message text. */
internal object AssistFollowNotice {
    internal data class Event(val chat: Int, val message: Int, val started: Long, val created: Long) {
        fun fresh(now: Long = System.nanoTime()) = now - created in 0L..12_000_000_000L

        fun followIn(feed: AssistFeedState): AssistFollow? {
            if (!feed.preferences.learning || !feed.preferences.autoTeams) return null
            return feed.follows.singleOrNull {
                it.sourceChat == chat &&
                    it.sourceMessage == message &&
                    it.started == started &&
                    it.team &&
                    it.learned &&
                    !it.paused &&
                    !it.finished
            }
        }
    }

    private val pending = MutableStateFlow<Event?>(null)

    fun added(follow: AssistFollow) {
        if (!follow.learned || !follow.team || follow.sourceMessage <= 0) return
        pending.value = Event(follow.sourceChat, follow.sourceMessage, follow.started, System.nanoTime())
    }

    fun forChat(chat: Int) = pending.mapNotNull { event ->
        event?.takeIf { it.chat == chat && pending.compareAndSet(it, null) && it.fresh() }
    }
}
