package dev.chungjungsoo.gptmobile.data.workspace

import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.Serializable

/** Opaque receipts live inside the same encrypted commit as the cards. Old installations start empty. */
@Serializable
data class AssistAlert(val delivery: String, val queuedAt: Long, val policy: Long)

internal fun AssistFeedState.queueAlerts(previous: AssistFeedState, now: Long, policy: Long): List<AssistAlert> {
    val known = previous.highlights.mapTo(hashSetOf()) { it.id }
    val added = highlights.filter { it.id !in known && it.deliveryId.isNotBlank() }
    return previous.pendingAlerts + added.map { AssistAlert(it.deliveryId, now, policy) }
}

internal fun AssistFeedState.retainedAlerts(options: AssistOptions, now: Long, policy: Long): List<AssistAlert> {
    if (pendingAlerts.isEmpty() || !options.enabled || !options.notifications || !preferences.publicChecks || !preferences.showHighlights) return emptyList()
    val eligible = highlights.filter { card ->
        !card.savedOnly &&
            card.deliveryId.isNotBlank() &&
            card.expires > now &&
            card.id !in dismissed &&
            card.deliveryKey !in opened &&
            voiceHistory.none { it.key == card.deliveryKey && it.shownAt > 0L } &&
            when (card.kind) {
                "opening" -> hasLocalSource && preferences.stores
                "deal" -> hasLocalSource && preferences.deals
                else -> follows.any { it.id == card.followId && !it.paused && it.snoozedUntil <= now }
            }
    }.mapTo(hashSetOf()) { it.deliveryId }
    return pendingAlerts.filter { it.policy == policy && now - it.queuedAt in 0 until ASSIST_DAY && it.delivery in eligible }
        .distinctBy { it.delivery }.takeLast(24)
}

/** Quiet hours use the device's local calendar, including overnight daylight saving changes. */
internal fun AssistFeedState.nextAlert(options: AssistOptions, now: Long, policy: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
    val pending = retainedAlerts(options, now, policy)
    if (pending.isEmpty()) return null
    val local = Instant.ofEpochMilli(now).atZone(zone)
    if (!options.quietAt(now, zone)) return now
    val morning = local.toLocalDate().plusDays(if (local.hour >= 21) 1L else 0L)
        .atTime(8, 0).atZone(zone).toInstant().toEpochMilli()
    return morning.takeIf {
        pending.any { alert ->
            morning - alert.queuedAt < ASSIST_DAY && highlights.any { it.deliveryId == alert.delivery && it.expires > morning }
        }
    }
}
