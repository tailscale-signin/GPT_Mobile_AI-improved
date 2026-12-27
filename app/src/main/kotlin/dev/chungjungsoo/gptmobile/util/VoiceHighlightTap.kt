package dev.chungjungsoo.gptmobile.util

import android.os.SystemClock
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** An exported Activity intent alone can never request speech. A real overlay tap arms a one-use nonce. */
internal object VoiceHighlightTap {
    data class Tap(val delivery: String, val at: Long, val overlay: Boolean = true)

    fun inApp(delivery: String, now: Long = SystemClock.elapsedRealtime()) = Tap(delivery, now, overlay = false)

    private val requests = MutableStateFlow<Tap?>(null)
    val pending = requests.asStateFlow()
    private var armed: Pair<String, Tap>? = null

    fun arm(delivery: String, now: Long = SystemClock.elapsedRealtime()): String {
        val token = UUID.randomUUID().toString()
        requests.value = null
        armed = token to Tap(delivery, now)
        return token
    }

    fun revoke(token: String) {
        if (armed?.first == token) armed = null
    }

    fun accept(token: String, now: Long = SystemClock.elapsedRealtime()) {
        val offer = armed?.takeIf { it.first == token } ?: return
        armed = null
        if (fresh(offer.second, now)) requests.value = offer.second
    }

    fun fresh(tap: Tap?, now: Long = SystemClock.elapsedRealtime()) = tap != null && now - tap.at in 0L..15_000L

    fun consume(tap: Tap, now: Long = SystemClock.elapsedRealtime()) = requests.compareAndSet(tap, null) && fresh(tap, now)
}

/** A drag must never become consent to play speech, even if it ends back over the icon. */
internal class VoiceOverlayTouch(private val slop: Float, private val swipe: Float) {
    enum class Result { TAP, DISMISS, MOVE, CANCEL }

    private var x = 0f
    private var y = 0f
    private var origin = 0
    private var active = false
    private var moved = false
    private var vertical = false

    fun begin(rawX: Float, rawY: Float, top: Int) {
        x = rawX
        y = rawY
        origin = top
        active = true
        moved = false
        vertical = false
    }

    fun move(rawX: Float, rawY: Float, minY: Int, maxY: Int): Int? {
        if (!active) return null
        val dx = kotlin.math.abs(rawX - x)
        val dy = kotlin.math.abs(rawY - y)
        if (!moved && (dx > slop || dy > slop)) {
            moved = true
            vertical = dy > dx
        }
        return if (vertical) (origin + rawY - y).toInt().coerceIn(minY, maxY) else null
    }

    fun finish(rawX: Float, rawY: Float): Result {
        if (!active) return Result.CANCEL
        move(rawX, rawY, Int.MIN_VALUE, Int.MAX_VALUE)
        active = false
        return when {
            !moved -> Result.TAP
            vertical -> Result.MOVE
            rawX - x >= swipe && rawX - x > kotlin.math.abs(rawY - y) -> Result.DISMISS
            else -> Result.CANCEL
        }
    }

    fun cancel() {
        active = false
    }
}
