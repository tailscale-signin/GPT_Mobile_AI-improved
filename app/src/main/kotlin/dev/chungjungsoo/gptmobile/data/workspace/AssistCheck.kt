package dev.chungjungsoo.gptmobile.data.workspace

import kotlinx.serialization.Serializable

/** Only opaque IDs, outcomes, times and counts go into the bounded encrypted history. */
@Serializable
data class AssistCheck(
    val source: String,
    val at: Long,
    val outcome: AssistOutcome,
    val candidates: Int = 0,
    val accepted: Int = 0,
    val retryAt: Long = 0L,
    val highlightId: String = ""
)

@Serializable
enum class AssistOutcome(val label: String) {
    UPDATED("New highlight"),
    UNCHANGED("No change"),
    FILTERED("No eligible stories"),
    EMPTY("No results"),
    PARTIAL("Some sources unavailable"),
    FAILED("Couldn’t reach this source"),
    BLOCKED("Review access"),
    CANCELLED("Check cancelled")
}

internal data class AssistCheckProgress(val source: String, val position: Int, val total: Int)

internal const val LOCAL_CHECK = "nearby"
internal const val ACCESS_CHECK = "access"

internal val AssistFeedState.hasLocalSource: Boolean
    get() = preferences.nearby && preferences.area.isNotBlank() && (preferences.stores || preferences.deals)

internal fun AssistFeedState.cancelRequests(now: Long): AssistFeedState =
    copy(requested = emptyList(), automaticResumeAt = now + 3_600_000L)
        .record(AssistCheck(ACCESS_CHECK, now, AssistOutcome.CANCELLED))

/** A cancellation survives WorkManager restart, Home resume and a periodic tick.
 * A deliberate per-source check can still run without waking unrelated sources. */
internal fun AssistFeedState.nextFor(follow: AssistFollow, now: Long): Long =
    if (follow.id in requested) {
        maxOf(now, follow.snoozedUntil, follow.retryAt)
    } else {
        maxOf(automaticResumeAt, AssistPublicChecks.next(follow))
    }

internal fun AssistFeedState.nextLocal() = when {
    LOCAL_CHECK in requested -> localRetryAt
    localRetryAt > 0 -> maxOf(localRetryAt, automaticResumeAt)
    lastLocal == 0L -> automaticResumeAt
    else -> maxOf(lastLocal + ASSIST_DAY, automaticResumeAt)
}

internal fun AssistFeedState.nextWake(now: Long): Long? {
    if (!preferences.publicChecks) return null
    val next = follows.filter { it.eligible(preferences, maxOf(now, it.snoozedUntil)) }.minOfOrNull {
        nextFor(it, now)
    }
    return if (hasLocalSource) minOf(next ?: Long.MAX_VALUE, nextLocal()) else next
}

internal fun AssistFeedState.requestChecks(now: Long, only: String? = null): AssistFeedState {
    if (!preferences.publicChecks) return this
    val ids = follows.filter { it.eligible(preferences, now) && (only == null || it.id == only) }.map { it.id }
    val local = if (hasLocalSource && (only == null || only == LOCAL_CHECK)) listOf(LOCAL_CHECK) else emptyList()
    return copy(requested = (ids + local + requested).distinct().take(21))
}

internal fun AssistFeedState.due(now: Long, limit: Int): List<AssistFollow> =
    follows.asSequence().filter {
        preferences.publicChecks &&
            it.eligible(preferences, now) &&
            now >= nextFor(it, now)
    }.sortedWith(
        compareBy<AssistFollow> { requested.indexOf(it.id).takeIf { i -> i >= 0 } ?: Int.MAX_VALUE }
            .thenBy { AssistPublicChecks.next(it) }
    ).take(limit).toList()

internal fun AssistCheck.visibleHighlight(cards: List<AssistHighlight>): AssistHighlight? {
    if (highlightId.isEmpty() || accepted == 0) return null
    return cards.singleOrNull { item ->
        item.id == highlightId && (if (source == LOCAL_CHECK) item.kind in setOf("deal", "opening") else item.followId == source)
    }
}

internal fun AssistFeedState.record(check: AssistCheck) = copy(
    requested = requested - check.source,
    activity = (listOf(check) + activity).take(32),
    status = check.outcome.label
)

internal fun assistOutcome(failed: Boolean, changed: Boolean, count: Int, repeat: Boolean): AssistOutcome = when {
    changed && failed -> AssistOutcome.PARTIAL
    failed -> AssistOutcome.FAILED
    changed -> AssistOutcome.UPDATED
    repeat -> AssistOutcome.UNCHANGED
    count > 0 -> AssistOutcome.FILTERED
    else -> AssistOutcome.EMPTY
}

internal fun AssistFollow.success(now: Long): AssistFollow {
    val previous = if (scheduledAt > 0) {
        scheduledAt
    } else if (lastCheck > 0) {
        lastCheck + AssistPublicChecks.interval(this)
    } else {
        0L
    }
    return copy(
        lastCheck = now,
        scheduledAt = if (previous > now) previous else now + AssistPublicChecks.interval(this),
        retryAt = 0L,
        failures = 0
    )
}

internal fun AssistFollow.missed(now: Long, cooldownUntil: Long?): AssistFollow {
    val retry = AssistPublicChecks.afterFailure(team, now, failures, cooldownUntil)
    val next = if (retry.quick) maxOf(retry.at, now + (failures + 1) * 60_000L) else retry.at
    return copy(retryAt = next, failures = if (retry.quick) failures + 1 else 0)
}
