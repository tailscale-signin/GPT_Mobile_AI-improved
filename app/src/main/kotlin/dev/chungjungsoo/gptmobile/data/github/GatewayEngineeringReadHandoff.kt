package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayReadRouteHandoff
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayReadRouteScope
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayReadRouteSelection
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val routeIdentityJson = Json { encodeDefaults = true }

/** Derive the handoff from the retained original task, never from a new request or model suggestion. */
internal fun GatewayEngineeringBinding.readRouteScope(): GatewayReadRouteScope {
    val accepted = requireNotNull(job) { "An accepted Gateway job is required before moving its reads." }
    val execution = requireNotNull(executionAdmission?.binding) { "Restore the original execution binding before moving reads." }
    check(
        accepted.executionBinding == execution &&
            accepted.executionBindingId == request.executionBindingId &&
            accepted.principalId == principalId &&
            accepted.gatewayId == gatewayId
    ) { "The accepted task's execution identity changed." }
    return GatewayReadRouteScope(
        profileUid, endpoint, requireNotNull(gatewayId), requireNotNull(principalId), request.requestId,
        accepted.id, requireNotNull(request.executionBindingId), gatewayIdentityKey(routeIdentityJson.encodeToString(execution)),
        gatewayIdentityKey(routeIdentityJson.encodeToString(request)), request.repository, request.branch, request.taskScope,
        request.sourceBranch, request.sourceSha, accepted.conversationId
    ).also { it.validate() }
}

internal fun GatewayEngineeringBinding.readRouteSelection(): GatewayReadRouteSelection? = readRouteHandoffs.lastOrNull()?.let { latest ->
    latest.validate()
    check(latest.selection.scope == readRouteScope()) { "The read-route receipt belongs to a different original task." }
    latest.selection
}

internal fun GatewayEngineeringBinding.withObservedReadRoute(now: Long = System.currentTimeMillis()): GatewayEngineeringBinding {
    val last = readRouteHandoffs.lastOrNull() ?: return this
    readRouteSelection()
    if (last.state == "OBSERVED") return this
    val observed = last.observed(requireNotNull(job).revision, syncedRevision, now)
    return copy(readRouteHandoffs = readRouteHandoffs.dropLast(1) + observed)
}

internal fun requireGatewayReadHandoffHistory(previous: GatewayEngineeringBinding, next: GatewayEngineeringBinding) {
    GatewayReadRouteHandoff.requireHistory(previous.readRouteHandoffs, next.readRouteHandoffs)
    if (next.readRouteHandoffs.isNotEmpty()) {
        val scope = next.readRouteScope()
        require(previous.readRouteScope() == scope) { "The retained execution changed before the handoff could be saved." }
        val old = previous.readRouteHandoffs
        val updated = next.readRouteHandoffs
        val last = updated.last()
        if (updated.size > old.size) {
            // Re-read the stored position inside the transaction. A delayed address selection
            // must never overwrite a newer page or create a pre-observed read receipt.
            require(updated.dropLast(1) == old && last.state == "PREPARED")
            require(last.selection.startingRevision == requireNotNull(previous.job).revision)
            require(last.selection.startingCursor == previous.syncedRevision)
            require(next.job == previous.job && next.syncedRevision == previous.syncedRevision)
        } else if (updated != old) {
            require(updated.dropLast(1) == old.dropLast(1) && last.state == "OBSERVED")
            require(last.observedRevision == requireNotNull(next.job).revision && last.observedCursor == next.syncedRevision)
        }
        require(requireNotNull(next.job).revision >= requireNotNull(previous.job).revision && next.syncedRevision >= previous.syncedRevision)
        require(next.readRouteHandoffs.all { it.selection.scope == scope }) { "Read-route handoffs must preserve the original task and execution binding." }
        require(next.readRouteHandoffs.all { it.selection.startingRevision <= requireNotNull(next.job).revision && it.selection.startingCursor <= next.syncedRevision })
        next.readRouteHandoffs.filter { it.state == "OBSERVED" }.forEach {
            require(requireNotNull(it.observedRevision) <= requireNotNull(next.job).revision && requireNotNull(it.observedCursor) <= next.syncedRevision)
        }
    }
}
