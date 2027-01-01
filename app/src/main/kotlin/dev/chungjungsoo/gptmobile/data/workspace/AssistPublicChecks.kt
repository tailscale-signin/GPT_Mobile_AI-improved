package dev.chungjungsoo.gptmobile.data.workspace

import java.text.DateFormat
import java.util.Date

/** The preview and worker share the exact query, source gate and public-check clock. */
internal object AssistPublicChecks {
    const val TEAM_INTERVAL = 3 * 3_600_000L
    const val TOPIC_INTERVAL = 7 * ASSIST_DAY

    fun interval(follow: AssistFollow): Long = when {
        follow.team -> TEAM_INTERVAL
        follow.learned -> TOPIC_INTERVAL
        follow.intervalHours in setOf(6, 24) -> follow.intervalHours * 3_600_000L
        else -> TOPIC_INTERVAL
    }

    fun cadence(follow: AssistFollow) = when (interval(follow)) {
        TEAM_INTERVAL -> "Every 3 hours"
        TOPIC_INTERVAL -> "Weekly"
        ASSIST_DAY -> "Daily"
        else -> "Every 6 hours"
    }

    fun next(follow: AssistFollow): Long {
        val nextCheck = when {
            follow.retryAt > 0 -> follow.retryAt
            follow.lastCheck <= 0 -> follow.started
            follow.scheduledAt > 0 -> follow.scheduledAt
            else -> follow.lastCheck + interval(follow)
        }
        return maxOf(nextCheck, follow.snoozedUntil)
    }

    data class Retry(val at: Long, val quick: Boolean)

    fun afterFailure(team: Boolean, now: Long, attempt: Int, cooldownUntil: Long?): Retry {
        // WorkManager applies its own exponential backoff. A short retry must never
        // be queued ahead of the source's published cooldown.
        if (attempt < 2 && cooldownUntil != null && cooldownUntil <= now) return Retry(now, quick = true)
        val interval = if (team) TEAM_INTERVAL else ASSIST_DAY
        return Retry(maxOf(now + interval, cooldownUntil ?: 0L), quick = false)
    }

    fun taskQuery(subject: String) = subject.trim() + " latest updates"

    fun taskPreview(subject: String, hours: Long, minutes: String): String {
        val cadence = when (hours) {
            0L -> "Once in ${minutes.toLongOrNull() ?: 0} min · Ends after one check"
            24L -> "Now and daily · Until you stop"
            168L -> "Now and weekly · Until you stop"
            else -> "Now and every $hours hours · Until you stop"
        }
        return "Web Search · “${taskQuery(subject)}”\n$cadence"
    }

    fun preview(follow: AssistFollow, p: AssistPreferences, now: Long): String {
        if (!follow.team) {
            val query = AssistStories.query(follow, null, now)
            val expiry = if (follow.pinned) "Until you stop" else "Ends ${date(follow.started + 30 * ASSIST_DAY)}"
            return "Web Search · “$query”\n${cadence(follow)} · $expiry"
        }
        val team = AssistSports.find(follow.id) ?: return "This team is unavailable."
        val news = if (p.news) "\nWeb Search · ${AssistStories.query(follow, team, now)}" else ""
        val expiry = if (follow.pinned) {
            "Until you stop"
        } else {
            val left = (follow.limit - follow.finals.size).coerceAtLeast(0)
            "Ends after $left more ${if (left == 1) "game" else "games"} or 30 inactive days"
        }
        return "ESPN · ${team.name} · ${team.league}$news\nAbout every 3 hours · $expiry"
    }

    fun date(time: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(time))
}
