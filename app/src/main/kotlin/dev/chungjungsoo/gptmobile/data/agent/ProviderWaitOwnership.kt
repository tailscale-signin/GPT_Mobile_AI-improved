package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

internal enum class ProviderWaitOwnerState { ENQUEUED, RUNNING, BLOCKED, NOT_SCHEDULED, UNKNOWN }

/** This is an observation of Android's scheduler, not permission to dispatch a saved request. */
internal data class ProviderWaitOwnership(
    val runId: String,
    val fence: Long,
    val retryAt: Long,
    val state: ProviderWaitOwnerState
) {
    fun matches(deadline: ProviderWaitDeadline) = runId == deadline.runId && fence == deadline.fence && retryAt == deadline.retryAt

    companion object {
        fun state(workStates: List<String>): ProviderWaitOwnerState = when {
            "RUNNING" in workStates -> ProviderWaitOwnerState.RUNNING
            "ENQUEUED" in workStates -> ProviderWaitOwnerState.ENQUEUED
            "BLOCKED" in workStates -> ProviderWaitOwnerState.BLOCKED
            workStates.all { it in setOf("SUCCEEDED", "FAILED", "CANCELLED") } -> ProviderWaitOwnerState.NOT_SCHEDULED
            else -> ProviderWaitOwnerState.UNKNOWN
        }
    }
}

/** No checkpoint bodies or credential scopes leave this boundary. Unobserved scopes stay unknown. */
internal fun observeProviderWaitOwners(
    rows: List<ProviderWait>,
    observe: (String) -> Flow<List<String>>
): Flow<List<ProviderWaitOwnership>> {
    val owned = rows.distinctBy { it.runId }
    if (owned.isEmpty()) return flowOf(emptyList())
    val scopes = owned.map { it.scope }.distinct().take(64)
    val streams = scopes.map { scope ->
        flow { emitAll(observe(scope)) }.map { states -> scope to ProviderWaitOwnership.state(states) }
            .onStart { emit(scope to ProviderWaitOwnerState.UNKNOWN) }
            .catch { failure ->
                if (failure is CancellationException) throw failure
                emit(scope to ProviderWaitOwnerState.UNKNOWN)
            }
    }
    return combine(streams) { observations ->
        val states = observations.toMap()
        owned.map { row -> ProviderWaitOwnership(row.runId, row.fence, row.retryAt, states[row.scope] ?: ProviderWaitOwnerState.UNKNOWN) }
    }
}
