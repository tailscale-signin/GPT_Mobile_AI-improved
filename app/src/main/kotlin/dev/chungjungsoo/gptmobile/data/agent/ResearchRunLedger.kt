package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.model.ResearchUserLimits
import dev.chungjungsoo.gptmobile.data.model.RetrievalStrategy
import kotlinx.serialization.Serializable

/** Long accounting with absent limits represented explicitly, never by a numeric sentinel. */
class ResearchRunLedger(
    val fingerprint: String,
    val limits: ResearchUserLimits,
    private val persist: (State) -> Unit = {}
) {
    @Serializable
    data class State(
        val version: Int = 6,
        val fingerprint: String,
        val limits: ResearchUserLimits,
        val logical: Long = 0,
        val physical: Long = 0,
        val downloaded: Long = 0,
        val activeMillis: Long = 0,
        val limitReason: String? = null,
        val delegationLimits: Map<String, Int> = emptyMap(),
        val delegationReservations: Map<String, Set<String>> = emptyMap(),
        val readingReservation: Long = 0,
        val metadataReservation: Long = 0,
        val acquisitionConfigured: Boolean = false,
        val acquisitionUsed: Map<String, Long> = emptyMap(),
        val acquisitionReservations: Map<String, Pair<String, Long>> = emptyMap(),
        val intelligenceEffortBound: Boolean = false,
        val intelligenceEffort: IntelligenceEffort? = null,
        val optionalPlanningAttempts: Set<String> = emptySet(),
        val legacyOptionalPlanningClosed: Boolean = false,
        val planningStrategy: RetrievalStrategy? = null
    )
    private var state = State(fingerprint = fingerprint, limits = limits)
    private var durable = state
    private var activeUsers = 0
    private var lastTick: Long? = null

    @Synchronized fun beginActive(now: Long) {
        if (activeUsers++ == 0) lastTick = now
    }

    @Synchronized fun endActive(now: Long) {
        try {
            tick(now)
        } finally {
            activeUsers = (activeUsers - 1).coerceAtLeast(0)
            if (activeUsers == 0) lastTick = null
        }
    }

    @Synchronized fun tick(now: Long): Boolean {
        val previous = lastTick
        if (activeUsers == 0 || previous == null) return state.limitReason == null
        val elapsed = (now - previous).coerceAtLeast(0)
        val allowed = charge(activeMillis = elapsed)
        if (now > previous) lastTick = now
        return allowed
    }
    private fun reserve(value: Long, chunk: Long, limit: Long?): Long {
        val extra = (chunk - value % chunk) % chunk
        return minOf(if (value > Long.MAX_VALUE - extra) Long.MAX_VALUE else value + extra, limit ?: Long.MAX_VALUE)
    }

    init {
        limits.validate()
    }

    @Synchronized
    fun charge(logical: Long = 0, physical: Long = 0, downloaded: Long = 0, activeMillis: Long = 0, acquisitionLane: AcquisitionLane? = null, reservationId: String? = null): Boolean {
        require(listOf(logical, physical, downloaded, activeMillis).all { it >= 0 })
        if (state.limitReason != null) return false
        val nextLogical = Math.addExact(state.logical, logical)
        // Compare remaining allowance before addition so an overflowing charge still durably stops.
        val reason = when {
            limits.maxRequests?.let { physical > it - state.physical } == true -> "user_request_limit"
            limits.maxDownloadedBytes?.let { downloaded > it - state.downloaded } == true -> "user_download_limit"
            limits.maxActiveMillis?.let { activeMillis > it - state.activeMillis } == true -> "user_time_limit"
            physical > SAFETY_REQUESTS - state.physical -> "safety_request_limit"
            downloaded > SAFETY_BYTES - state.downloaded -> "safety_download_limit"
            activeMillis > SAFETY_MILLIS - state.activeMillis -> "safety_time_limit"
            else -> null
        }
        if (reason != null) {
            val stopped = state.copy(limitReason = reason)
            val stoppedReservation = durable.copy(limitReason = reason)
            persist(stoppedReservation)
            durable = stoppedReservation
            state = stopped
            return false
        }
        val next = state.copy(
            logical = nextLogical,
            physical = Math.addExact(state.physical, physical),
            downloaded = Math.addExact(state.downloaded, downloaded),
            activeMillis = Math.addExact(state.activeMillis, activeMillis),
            acquisitionUsed = if (acquisitionLane == null) state.acquisitionUsed else state.acquisitionUsed + (acquisitionLane.name to Math.addExact(state.acquisitionUsed[acquisitionLane.name] ?: 0, physical)),
            acquisitionReservations = if (reservationId == null || acquisitionLane == null) state.acquisitionReservations else state.acquisitionReservations + (reservationId to (acquisitionLane.name to physical))
        )
        // Persist the reservation before dispatch; a crash cannot refund dispatched work.
        if (next.logical > durable.logical || next.physical > durable.physical || next.downloaded > durable.downloaded || next.activeMillis > durable.activeMillis) {
            val reservation = next.copy(
                downloaded = maxOf(durable.downloaded, reserve(next.downloaded, 256 * 1024, limits.maxDownloadedBytes)),
                activeMillis = maxOf(durable.activeMillis, reserve(next.activeMillis, 1000, limits.maxActiveMillis))
            )
            persist(reservation)
            durable = reservation
        }
        state = next
        return true
    }

    /** Distinct logical operations, model sessions and HTTP attempts share the root owner. */
    fun reserveDelegation(dimension: String, reservationId: String, limit: Int, reserveForReview: Int = 0): Boolean =
        reserveDelegationBatch(listOf(DelegationReservation(dimension, reservationId, limit, reserveForReview)))

    data class DelegationReservation(val dimension: String, val id: String, val limit: Int, val reserveForReview: Int = 0)

    /** A finite work package reserves its workers and independent verifier together, before dispatch. */
    @Synchronized fun reserveDelegationBatch(reservations: List<DelegationReservation>): Boolean {
        require(reservations.size in 1..48)
        if (state.limitReason != null) return false
        var next = state
        for ((dimension, id, limit, reserveForReview) in reservations) {
            require(dimension in DELEGATION_DIMENSIONS && id.length in 1..128 && limit in 1..48 && reserveForReview >= 0)
            val originalLimit = minOf(next.delegationLimits[dimension] ?: limit, limit)
            val used = next.delegationReservations[dimension].orEmpty()
            if (id in used) continue
            if (used.size >= (originalLimit - reserveForReview).coerceAtLeast(0)) return false
            next = next.copy(
                delegationLimits = next.delegationLimits + (dimension to originalLimit),
                delegationReservations = next.delegationReservations + (dimension to (used + id))
            )
        }
        if (next == state) return true
        val reserved = durable.copy(delegationLimits = next.delegationLimits, delegationReservations = next.delegationReservations)
        persist(reserved)
        durable = reserved
        state = next
        return true
    }

    @Synchronized
    fun restore(saved: State) {
        require(saved.limitReason == null || saved.limitReason in setOf("user_request_limit", "user_download_limit", "user_time_limit", "safety_request_limit", "safety_download_limit", "safety_time_limit"))
        require(saved.version in 3..6 && saved.fingerprint == fingerprint && saved.limits == limits)
        require(listOf(saved.logical, saved.physical, saved.downloaded, saved.activeMillis).all { it >= 0 })
        val physicalCap = minOf(limits.maxRequests ?: SAFETY_REQUESTS, SAFETY_REQUESTS)
        require(saved.physical <= physicalCap)
        require(saved.downloaded <= minOf(limits.maxDownloadedBytes ?: SAFETY_BYTES, SAFETY_BYTES))
        require(saved.activeMillis <= minOf(limits.maxActiveMillis ?: SAFETY_MILLIS, SAFETY_MILLIS))
        require(saved.delegationLimits.keys.all { it in DELEGATION_DIMENSIONS })
        require(saved.delegationLimits.values.all { it in 1..48 })
        require(saved.delegationReservations.all { (key, ids) -> key in DELEGATION_DIMENSIONS && ids.size <= (saved.delegationLimits[key] ?: 0) && ids.all { it.length in 1..128 } })
        require(saved.acquisitionReservations.all { (id, reservation) -> id.length in 1..256 && reservation.first in AcquisitionLane.entries.map { it.name } && reservation.second > 0 })
        require(saved.readingReservation >= 0 && saved.metadataReservation >= 0 && saved.acquisitionUsed.all { (lane, used) -> lane in AcquisitionLane.entries.map { it.name } && used >= 0 })
        require(saved.readingReservation <= physicalCap && saved.metadataReservation <= physicalCap - saved.readingReservation) {
            "Research protected acquisition exceeds the hard request cap"
        }
        require(saved.acquisitionConfigured || saved.readingReservation == 0L && saved.metadataReservation == 0L) {
            "Research protected acquisition requires configuration"
        }
        if (durable.acquisitionConfigured) {
            require(
                saved.acquisitionConfigured &&
                    saved.readingReservation == durable.readingReservation &&
                    saved.metadataReservation == durable.metadataReservation
            ) { "Research restore cannot replace configured acquisition protection" }
        }
        // Subtract only from validated nonnegative balances; summing untrusted counters can overflow.
        var unallocatedPhysical = saved.physical
        for (used in saved.acquisitionUsed.values) {
            require(used <= unallocatedPhysical) { "Research acquisition exceeds physical accounting" }
            unallocatedPhysical -= used
        }
        // Outstanding reservations are a subset of their lane's charged work, not additional credit.
        val unsettledByLane = saved.acquisitionUsed.toMutableMap()
        for ((lane, reserved) in saved.acquisitionReservations.values) {
            val available = unsettledByLane[lane] ?: 0
            require(reserved <= available) { "Research acquisition reservations exceed lane accounting" }
            unsettledByLane[lane] = available - reserved
        }
        require(saved.intelligenceEffortBound || saved.intelligenceEffort == null && saved.optionalPlanningAttempts.isEmpty() && saved.planningStrategy == null)
        val optionalLimit = ResearchEffortAllocation.forEffort(saved.intelligenceEffort, 1).withStrategy(saved.planningStrategy).gapAnalysisCalls
        // Earlier version-six PRO runs admitted eight adaptive passes. Preserve the
        // charged IDs on restore. New reservations still use the current policy.
        val earlierPro = saved.version == 6 &&
            saved.intelligenceEffort == IntelligenceEffort.PRO &&
            (saved.planningStrategy == null || saved.planningStrategy == RetrievalStrategy.ADAPTIVE)
        val retainedLimit = if (earlierPro) 8 else optionalLimit ?: 0
        require(saved.optionalPlanningAttempts.size <= retainedLimit)
        require(saved.optionalPlanningAttempts.all { it.matches(Regex("[a-f0-9]{64}")) })
        require(saved.version >= 6 || !saved.intelligenceEffortBound && saved.intelligenceEffort == null && saved.optionalPlanningAttempts.isEmpty())
        require(durable.limitReason == null || saved.limitReason == durable.limitReason) {
            "Research restore cannot reopen a stopped execution"
        }
        // Physical charges are refundable only through the owned settlement path, not a restore.
        require(saved.physical >= durable.physical) { "Research restore cannot refund physical work" }
        require(durable.acquisitionUsed.all { (lane, used) -> saved.acquisitionUsed[lane]?.let { it >= used } == true }) {
            "Research restore cannot refund or reclassify acquisition work"
        }
        val durableUnallocatedPhysical = durable.acquisitionUsed.values.fold(durable.physical) { remaining, used ->
            remaining - used
        }
        require(unallocatedPhysical >= durableUnallocatedPhysical) { "Research restore cannot reclassify non-acquisition work" }
        // Once acquisition has been tracked, an unversioned checkpoint cannot prove that a changed
        // reservation set represents a newer settlement rather than resurrected or unknown work.
        // Retain zero-valued lane entries as evidence of prior settlements.
        if (durable.acquisitionUsed.isNotEmpty() || durable.acquisitionReservations.isNotEmpty()) {
            require(saved.acquisitionReservations == durable.acquisitionReservations) {
                "Research restore cannot replace acquisition reservations without settlement evidence"
            }
        }
        // Delegated operations and logical charges are not refundable on restore.
        require(saved.logical >= durable.logical) { "Research restore cannot refund logical work" }
        // Byte and active-time chunks are durably reserved before work; a live snapshot can lag them.
        require(saved.downloaded >= durable.downloaded) { "Research restore cannot refund reserved download work" }
        require(saved.activeMillis >= durable.activeMillis) { "Research restore cannot refund reserved active time" }
        require(
            durable.delegationLimits.all { (dimension, limit) ->
                saved.delegationLimits[dimension]?.let { it <= limit } == true
            }
        ) { "Research restore cannot expand delegation limits" }
        require(
            durable.delegationReservations.all { (dimension, ids) ->
                saved.delegationReservations[dimension].orEmpty().containsAll(ids)
            }
        ) { "Research restore cannot refund delegated work" }
        // Rehydrating an existing owner must never refund its accepted optional work.
        if (state.intelligenceEffortBound) {
            require(saved.intelligenceEffortBound && saved.intelligenceEffort == state.intelligenceEffort && saved.planningStrategy == state.planningStrategy) {
                "Research restore cannot replace the accepted effort"
            }
            require(saved.optionalPlanningAttempts.containsAll(state.optionalPlanningAttempts)) {
                "Research restore cannot refund optional planning"
            }
        }
        require(!state.legacyOptionalPlanningClosed || saved.legacyOptionalPlanningClosed || saved.version < 6) {
            "Research restore cannot reopen legacy optional planning"
        }
        state = saved.copy(version = 6, legacyOptionalPlanningClosed = saved.legacyOptionalPlanningClosed || saved.version < 6)
        durable = state
    }

    /** Bind once to the accepted root's effort; a resumed composer cannot grant another allowance. */
    @Synchronized fun bindIntelligenceEffort(effort: IntelligenceEffort?, strategy: RetrievalStrategy? = null) {
        if (state.intelligenceEffortBound) {
            check(state.intelligenceEffort == effort) { "Research effort changed; resume requires the original accepted effort" }
            // Previously saved runs without a strategy retain their original allowance.
            check(state.planningStrategy == null || strategy == null || state.planningStrategy == strategy) { "Research planning strategy changed" }
            return
        }
        val reserved = durable.copy(intelligenceEffortBound = true, intelligenceEffort = effort, planningStrategy = strategy)
        persist(reserved)
        durable = reserved
        state = state.copy(intelligenceEffortBound = true, intelligenceEffort = effort, planningStrategy = strategy)
    }

    /**
     * Reserve optional gap-planning before a model request. Required acquisition
     * and verification never use this counter. A reserved ID cannot be dispatched
     * again after a crash; the exact deferred stage owns its separate resume proof.
     */
    @Synchronized fun reserveOptionalPlanning(attemptId: String): Boolean {
        require(attemptId.matches(Regex("[a-f0-9]{64}")))
        check(state.intelligenceEffortBound) { "Research optional effort has not been accepted" }
        if (state.limitReason != null) return false
        val limit = ResearchEffortAllocation.forEffort(state.intelligenceEffort, 1).withStrategy(state.planningStrategy).gapAnalysisCalls ?: return true
        if (state.legacyOptionalPlanningClosed || attemptId in state.optionalPlanningAttempts || state.optionalPlanningAttempts.size >= limit) return false
        val attempts = state.optionalPlanningAttempts + attemptId
        val reserved = durable.copy(optionalPlanningAttempts = attempts)
        persist(reserved)
        durable = reserved
        state = state.copy(optionalPlanningAttempts = attempts)
        return true
    }

    enum class AcquisitionLane { SEARCH, METADATA, READ }

    /** Protected allocations are planned once per accepted task and survive process restart. */
    @Synchronized fun configureAcquisition(sourceGoal: Int) {
        require(sourceGoal >= 0)
        if (state.acquisitionConfigured) return
        val remaining = (minOf(limits.maxRequests ?: SAFETY_REQUESTS, SAFETY_REQUESTS) - state.physical).coerceAtLeast(0)
        val read = minOf(sourceGoal.toLong() * 2, remaining * 3 / 5)
        val metadata = minOf(sourceGoal.toLong(), remaining / 5)
        val next = state.copy(acquisitionConfigured = true, readingReservation = read, metadataReservation = metadata)
        persist(durable.copy(acquisitionConfigured = true, readingReservation = read, metadataReservation = metadata))
        state = next
        durable = durable.copy(acquisitionConfigured = true, readingReservation = read, metadataReservation = metadata)
    }

    @Synchronized fun acquisitionAvailable(lane: AcquisitionLane): Long {
        if (state.limitReason != null) return 0
        val remaining = (minOf(limits.maxRequests ?: SAFETY_REQUESTS, SAFETY_REQUESTS) - state.physical).coerceAtLeast(0)
        if (!state.acquisitionConfigured) return remaining
        val protectedReads = (state.readingReservation - (state.acquisitionUsed[AcquisitionLane.READ.name] ?: 0)).coerceAtLeast(0)
        val protectedMetadata = (state.metadataReservation - (state.acquisitionUsed[AcquisitionLane.METADATA.name] ?: 0)).coerceAtLeast(0)
        return (
            remaining - when (lane) {
                AcquisitionLane.SEARCH -> protectedReads + protectedMetadata
                AcquisitionLane.METADATA -> protectedReads
                AcquisitionLane.READ -> protectedMetadata
            }
            ).coerceAtLeast(0)
    }

    /** A denied lane is not a sent request or a permanent hard-limit failure. */
    @Synchronized fun chargeAcquisition(lane: AcquisitionLane, count: Long): Boolean {
        require(count > 0)
        if (count > acquisitionAvailable(lane)) return false
        return charge(physical = count, acquisitionLane = lane)
    }

    @Synchronized fun reserveAcquisition(id: String, lane: AcquisitionLane, upper: Long): Boolean {
        require(id.length in 1..256 && upper > 0)
        if (state.limitReason != null) return false
        state.acquisitionReservations[id]?.let { return it == (lane.name to upper) }
        if (upper > acquisitionAvailable(lane)) return false
        return charge(physical = upper, acquisitionLane = lane, reservationId = id)
    }

    /** Reserve the complete remote read atomically. A lost receipt keeps both upper bounds charged. */
    @Synchronized internal fun reserveGatewayRead(id: String, requests: Long, bytes: Long): ((Long, Long) -> Unit)? {
        require(id.length in 1..256 && requests > 0 && bytes > 0)
        if (id in state.acquisitionReservations || requests > acquisitionAvailable(AcquisitionLane.READ)) return null
        if (bytes > minOf(limits.maxDownloadedBytes ?: SAFETY_BYTES, SAFETY_BYTES) - state.downloaded) return null
        if (!charge(physical = requests, downloaded = bytes, acquisitionLane = AcquisitionLane.READ, reservationId = id)) return null
        return { used, downloaded ->
            require(downloaded in 0..bytes)
            settleAcquisition(id, used, bytes - downloaded)
        }
    }

    /** Unknown outcomes retain their upper reservation. Known pre-dispatch denials settle to zero. */
    fun settleAcquisition(id: String, actual: Long?) = settleAcquisition(id, actual, 0)

    @Synchronized private fun settleAcquisition(id: String, actual: Long?, unusedBytes: Long) {
        val reservation = state.acquisitionReservations[id] ?: return
        if (actual == null) return
        require(actual in 0..reservation.second) { "GATEWAY_ACCOUNTING_EXCEEDS_RESERVATION" }
        val refund = reservation.second - actual
        require(unusedBytes in 0..state.downloaded)
        val next = state.copy(downloaded = state.downloaded - unusedBytes, physical = state.physical - refund, acquisitionUsed = state.acquisitionUsed + (reservation.first to ((state.acquisitionUsed[reservation.first] ?: 0) - refund)), acquisitionReservations = state.acquisitionReservations - id)
        val reserved = durable.copy(downloaded = durable.downloaded - unusedBytes, physical = durable.physical - refund, acquisitionUsed = next.acquisitionUsed, acquisitionReservations = next.acquisitionReservations)
        persist(reserved)
        durable = reserved
        state = next
    }

    @Synchronized fun snapshot() = state

    /** Required source acquisition may use its protected lane after optional discovery stops. */
    @Synchronized fun acquisitionAllowed(): Boolean = state.limitReason == null &&
        state.downloaded < minOf(limits.maxDownloadedBytes ?: SAFETY_BYTES, SAFETY_BYTES) &&
        state.activeMillis < minOf(limits.maxActiveMillis ?: SAFETY_MILLIS, SAFETY_MILLIS) &&
        AcquisitionLane.entries.any { acquisitionAvailable(it) > 0 }

    @Synchronized fun discoveryAllowed(): Boolean = state.limitReason == null &&
        state.physical < minOf(limits.maxRequests ?: SAFETY_REQUESTS, SAFETY_REQUESTS) * 3 / 4 &&
        state.downloaded < minOf(limits.maxDownloadedBytes ?: SAFETY_BYTES, SAFETY_BYTES) * 3 / 4 &&
        state.activeMillis < minOf(limits.maxActiveMillis ?: SAFETY_MILLIS, SAFETY_MILLIS) * 3 / 4

    companion object {
        const val SAFETY_REQUESTS = 2400L
        const val SAFETY_BYTES = 512L * 1024 * 1024
        const val SAFETY_MILLIS = 3_600_000L
        val DELEGATION_DIMENSIONS = setOf("research_operations", "worker_calls", "model_invocations", "http_attempts")
    }
}
