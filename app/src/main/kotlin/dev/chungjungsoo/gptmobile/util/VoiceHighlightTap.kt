package dev.chungjungsoo.gptmobile.util

import android.os.SystemClock
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** An exported Activity intent alone can never request speech. A real overlay tap arms a one-use nonce. */
internal object VoiceHighlightTap {
    data class Tap(val delivery: String, val at: Long)

    private val requests = MutableStateFlow<Tap?>(null)
    val pending = requests.asStateFlow()
    private var armed: Pair<String, Tap>? = null

    fun arm(delivery: String, now: Long = SystemClock.elapsedRealtime()): String {
        val token = UUID.randomUUID().toString()
        armed = token to Tap(delivery, now)
        return token
    }

    fun accept(token: String, now: Long = SystemClock.elapsedRealtime()) {
        val offer = armed?.takeIf { it.first == token } ?: return
        armed = null
        if (fresh(offer.second, now)) requests.value = offer.second
    }

    fun fresh(tap: Tap?, now: Long = SystemClock.elapsedRealtime()) = tap != null && now - tap.at in 0L..15_000L

    fun consume(tap: Tap, now: Long = SystemClock.elapsedRealtime()) = requests.compareAndSet(tap, null) && fresh(tap, now)
}
