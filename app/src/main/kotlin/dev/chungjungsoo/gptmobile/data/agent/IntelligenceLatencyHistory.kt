package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Advisory range of observed completed runs, not a deadline, a promise, or an
 * estimate of provider reasoning tokens. Only the configured cohort is known.
 */
data class IntelligenceLatencyEstimate(val minimumMillis: Long, val maximumMillis: Long, val sampleCount: Int) {
    fun label(): String = "Recent comparable runs: ${rangeLabel(minimumMillis, maximumMillis)} ($sampleCount)"

    /** Historical bounds are advisory; never present an overdue run as about to finish. */
    fun liveLabel(elapsedMillis: Long): String {
        require(elapsedMillis >= 0)
        val elapsed = if (minimumMillis < 1000L && elapsedMillis < 1000L) "${elapsedMillis}ms" else "${elapsedMillis / 1000L}s"
        val remaining = when {
            elapsedMillis >= maximumMillis -> "At or beyond recent range; remaining time unknown"
            elapsedMillis >= minimumMillis -> "Within recent range; remaining time uncertain"
            else -> {
                "Indicative remaining: ${rangeLabel(minimumMillis - elapsedMillis, maximumMillis - elapsedMillis)}"
            }
        }
        return "${label()} · Elapsed: $elapsed · $remaining"
    }

    private fun rangeLabel(lowerMillis: Long, upperMillis: Long): String {
        if (upperMillis < 1000L) return "$lowerMillis–${upperMillis}ms"
        val upper = (upperMillis + 999L) / 1000L
        if (lowerMillis < 1000L) return "${lowerMillis}ms–${upper}s"
        return "${lowerMillis / 1000L}–${upper}s"
    }
}

/** A frozen advisory bound with live, process-local qualification; never serialized. */
class IntelligenceLatencyForecast internal constructor(
    internal val initialEstimate: IntelligenceLatencyEstimate,
    internal val consistentlySlow: Boolean = false,
    private val stillQualified: () -> Boolean
) {
    internal fun currentEstimate(): IntelligenceLatencyEstimate? = initialEstimate.takeIf { stillQualified() }
}

/** Scoped to the original privacy-eligible admission; invalidated forecasts are never used for allocation. */
internal class WriterLatencyHint(private val forecast: IntelligenceLatencyForecast) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<WriterLatencyHint>
    fun compactInstantLookup(): Boolean = forecast.currentEstimate()?.minimumMillis?.let {
        it > IntelligenceEffort.INSTANT.targetSeconds.last * 1000L || forecast.consistentlySlow
    } == true
}

/** Process-local, bounded history. No prompt text, credentials or message identifiers are retained. */
internal class IntelligenceLatencyHistory(
    private val clockMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    private val lifetimeMillis: Long = 3_600_000L,
    private val minimumSamples: Int = 5,
    private val maximumSamples: Int = 16,
    private val maximumCohorts: Int = 64
) {
    init {
        require(lifetimeMillis > 0 && minimumSamples >= 3 && maximumSamples >= minimumSamples && maximumCohorts > 0)
    }

    private data class Observation(val observedAtMillis: Long, val durationMillis: Long)

    /** Opaque process-local cohort admission; never retained in a conversation or serialized. */
    internal class Admission internal constructor(
        internal val key: String,
        internal val identity: Any,
        internal val admittedAtMillis: Long
    ) {
        // Accessed only while the owning history is synchronized.
        internal var settled = false
        internal var privacyReadsInFlight = 0
        internal var forecastEvaluated = false
        internal var frozenForecast: IntelligenceLatencyForecast? = null
    }

    private class Cohort(var lastActivityMillis: Long) {
        val identity = Any()
        val observations = ArrayDeque<Observation>()
    }

    private val cohorts = linkedMapOf<String, Cohort>()

    @Synchronized
    fun begin(key: String): Admission {
        require(key.isNotBlank())
        val now = clockMillis()
        prune(now)
        val cohort = cohorts.remove(key) ?: Cohort(now)
        cohort.lastActivityMillis = now
        cohorts[key] = cohort
        trimCohorts()
        return Admission(key, cohort.identity, now)
    }

    /**
     * Admit only after local ownership is resolved and live privacy is eligible.
     * A remote or rejected route must not allocate, refresh or evict a timing cohort.
     */
    suspend fun beginLocalExecution(
        localExecutionOwned: Boolean,
        allowed: suspend () -> Boolean,
        cohortKey: () -> String?
    ): Admission? {
        if (!localExecutionOwned) return null
        return try {
            val context = currentCoroutineContext()
            context.ensureActive()
            val permitted = allowed()
            context.ensureActive()
            if (!permitted) return null
            val key = cohortKey()
            context.ensureActive()
            key?.let { beginWithFrozenForecast(it, context) }
        } catch (cancelled: kotlin.coroutines.cancellation.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    /** Freeze the first forecast decision atomically at actual local execution admission. */
    @Synchronized
    private fun beginWithFrozenForecast(key: String, context: kotlin.coroutines.CoroutineContext): Admission {
        context.ensureActive()
        return begin(key).also { forecast(it) }
    }

    /** Immediate observation; executions spanning time must retain their original admission. */
    @Synchronized
    fun record(key: String, durationMillis: Long) {
        require(key.isNotBlank())
        if (durationMillis !in 1L..86_400_000L) return
        record(begin(key), durationMillis)
    }

    @Synchronized
    fun record(admission: Admission, durationMillis: Long) {
        val now = clockMillis()
        val cohort = claimOutcome(admission, now) ?: return
        if (durationMillis !in 1L..86_400_000L) return
        cohort.observations.add(Observation(now, durationMillis))
        while (cohort.observations.size > maximumSamples) cohort.observations.removeFirst()
        cohort.lastActivityMillis = now
        cohorts.remove(admission.key)
        cohorts[admission.key] = cohort
    }

    /** Invalidate only the cohort that admitted this incomplete run, not a newer cohort with the same key. */
    @Synchronized
    fun discard(admission: Admission) {
        if (claimOutcome(admission, clockMillis()) != null) cohorts.remove(admission.key)
    }

    /** Release a forecast without interpreting an unobserved or user-paused outcome as a failure. */
    @Synchronized
    fun abandon(admission: Admission) {
        claimOutcome(admission, clockMillis())
    }

    /** Revalidate live privacy before using an admission after a suspended operation. */
    suspend fun revalidatePrivacy(admission: Admission, allowed: suspend () -> Boolean): Boolean {
        if (!startPrivacyRead(admission)) return false
        val context = currentCoroutineContext()
        var permitted = false
        val active: Boolean
        try {
            context.ensureActive()
            val result = allowed()
            context.ensureActive()
            permitted = result
        } catch (cancelled: kotlin.coroutines.cancellation.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Unreadable policy is not permission.
        } finally {
            active = finishPrivacyRead(admission, permitted, context)
        }
        return active
    }

    /**
     * A coordinator that drops an admission on a failed revalidation must also
     * retire its retained forecast, even if another privacy read is still pending.
     */
    suspend fun revalidateOwnedPrivacy(admission: Admission, allowed: suspend () -> Boolean): Boolean {
        var retained = false
        try {
            retained = revalidatePrivacy(admission, allowed)
            return retained
        } finally {
            if (!retained) abandon(admission)
        }
    }

    @Synchronized
    private fun startPrivacyRead(admission: Admission): Boolean {
        if (!isActiveAdmission(admission)) return false
        admission.privacyReadsInFlight++
        return true
    }

    @Synchronized
    private fun finishPrivacyRead(admission: Admission, permitted: Boolean, context: kotlin.coroutines.CoroutineContext): Boolean {
        check(admission.privacyReadsInFlight > 0)
        admission.privacyReadsInFlight--
        if (!permitted) {
            abandon(admission)
            return false
        }
        // A cancellation can arrive while the worker waits to reacquire this monitor.
        // Retire the original admission before propagating it, without touching other forecasts.
        try {
            context.ensureActive()
        } catch (cancelled: kotlin.coroutines.cancellation.CancellationException) {
            abandon(admission)
            throw cancelled
        }
        // No unresolved concurrent read, settled admission or replaced cohort can authorize reuse.
        return admission.privacyReadsInFlight == 0 && isActiveAdmission(admission)
    }

    @Synchronized
    private fun isActiveAdmission(admission: Admission): Boolean {
        val now = clockMillis()
        prune(now)
        return !admission.settled &&
            admissionIsFresh(admission, now) &&
            cohorts[admission.key]?.identity === admission.identity
    }

    /** Only a committed, useful completion is a successful timing sample. */
    @Synchronized
    fun recordCommittedOutcome(admission: Admission, status: String, usefulCompletion: Boolean, durationMillis: Long) {
        when (status) {
            AgentRunStatus.COMPLETED -> if (usefulCompletion && durationMillis in 1L..86_400_000L) {
                record(admission, durationMillis)
            } else {
                // A committed completion without a valid timing sample is not evidence that the old bounds still apply.
                discard(admission)
            }
            AgentRunStatus.FAILED, AgentRunStatus.BLOCKED, AgentRunStatus.PARTIAL,
            AgentRunStatus.EVIDENCE_MISSING, AgentRunStatus.INTERRUPTED -> discard(admission)
            else -> abandon(admission)
        }
    }

    private fun claimOutcome(admission: Admission, now: Long): Cohort? {
        prune(now)
        val cohort = cohorts[admission.key] ?: return null
        // An old or duplicate terminal receipt cannot count as a new observation or invalidate fresh evidence.
        if (cohort.identity !== admission.identity || admission.settled || !admissionIsFresh(admission, now)) return null
        admission.settled = true
        // An outcome racing unresolved privacy cannot update or invalidate shared evidence.
        return cohort.takeIf { admission.privacyReadsInFlight == 0 }
    }

    // Activity from another run may refresh a cohort, but never the age of this admission.
    private fun admissionIsFresh(admission: Admission, now: Long): Boolean =
        now >= admission.admittedAtMillis && now - admission.admittedAtMillis < lifetimeMillis

    @Synchronized
    fun estimate(admission: Admission): IntelligenceLatencyEstimate? {
        if (cohorts[admission.key]?.identity !== admission.identity) return null
        if (admission.forecastEvaluated) return admission.frozenForecast?.currentEstimate()
        return currentCohortEstimate(admission)
    }

    private fun currentCohortEstimate(admission: Admission): IntelligenceLatencyEstimate? {
        val now = clockMillis()
        prune(now)
        val cohort = cohorts[admission.key] ?: return null
        if (admission.settled || admission.privacyReadsInFlight > 0 || cohort.identity !== admission.identity || !admissionIsFresh(admission, now)) return null
        return estimateCohort(cohort)
    }

    @Synchronized
    fun estimate(key: String): IntelligenceLatencyEstimate? {
        prune(clockMillis())
        val cohort = cohorts[key] ?: return null
        return estimateCohort(cohort)
    }

    private fun estimateCohort(cohort: Cohort): IntelligenceLatencyEstimate? {
        val observations = cohort.observations
        if (observations.size < minimumSamples) return null
        val minimum = observations.minOf { it.durationMillis }
        val maximum = observations.maxOf { it.durationMillis }
        // Refuse an unstable cohort instead of presenting a misleading forecast.
        if (maximum > minimum * 8L) return null
        return IntelligenceLatencyEstimate(minimum, maximum, observations.size)
    }

    /** Retain exactly the evidence used at admission, not a replacement cohort or a moving estimate. */
    @Synchronized
    fun forecast(admission: Admission): IntelligenceLatencyForecast? {
        if (cohorts[admission.key]?.identity !== admission.identity) return null
        if (admission.settled || admission.privacyReadsInFlight > 0) return null
        // The UI and writer may ask separately, after suspending preparation. Never
        // replace the first decision with samples that arrived between those callers.
        if (admission.forecastEvaluated) {
            return admission.frozenForecast?.takeIf { it.currentEstimate() != null }
        }
        admission.forecastEvaluated = true
        val original = currentCohortEstimate(admission) ?: return null
        val samples = cohorts[admission.key]?.observations?.toList() ?: return null
        // Tune only the existing 256→192 optional writer cap on an eligible Instant lookup.
        // One outlier cannot trigger compaction. Freeze the vote with the samples so later
        // failures, evictions or revoked privacy invalidate it just like the forecast.
        val slow = samples.size >= 5 && samples.count { it.durationMillis > 3_000L } * 5 >= samples.size * 4
        return IntelligenceLatencyForecast(original, slow) { qualifiesForecast(admission, original, samples) }.also {
            admission.frozenForecast = it
        }
    }

    @Synchronized
    private fun qualifiesForecast(admission: Admission, original: IntelligenceLatencyEstimate, samples: List<Observation>): Boolean {
        if (admission.settled || admission.privacyReadsInFlight > 0) return false
        val current = currentCohortEstimate(admission) ?: return false
        if (current.minimumMillis < original.minimumMillis || current.maximumMillis > original.maximumMillis) return false
        val observations = cohorts[admission.key]?.observations ?: return false
        return samples.all { sample -> observations.any { it === sample } }
    }

    private fun trimCohorts() {
        while (cohorts.size > maximumCohorts) cohorts.remove(cohorts.keys.first())
    }

    private fun prune(now: Long) {
        val iterator = cohorts.iterator()
        while (iterator.hasNext()) {
            val cohort = iterator.next().value
            if (now < cohort.lastActivityMillis || now - cohort.lastActivityMillis >= lifetimeMillis) {
                iterator.remove()
            } else {
                cohort.observations.removeAll { now < it.observedAtMillis || now - it.observedAtMillis >= lifetimeMillis }
            }
        }
    }

    companion object {
        val shared = IntelligenceLatencyHistory()

        fun sizeBucket(characters: Long): Int = when {
            characters <= 512L -> 0
            characters <= 2_048L -> 1
            characters <= 8_192L -> 2
            characters <= 32_768L -> 3
            else -> 4
        }
    }
}
