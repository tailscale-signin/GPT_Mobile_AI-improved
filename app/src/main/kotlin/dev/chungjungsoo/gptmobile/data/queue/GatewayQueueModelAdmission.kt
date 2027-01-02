package dev.chungjungsoo.gptmobile.data.queue

import dev.chungjungsoo.gptmobile.data.context.GatewayModelPreparationPhase
import dev.chungjungsoo.gptmobile.data.context.GatewayModelPreparationRepository
import dev.chungjungsoo.gptmobile.data.context.GatewayModelPreparationState
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailability
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailabilityStatus
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

/** Loading belongs to an accepted, undispatched queue lease, never a passive readiness probe. */
internal object GatewayQueueModelAdmission {
    /**
     * A photo lookup needs the selected Gateway and conversation, but has no inference step.
     * The web client independently verifies the owner and photo capability before sending a query.
     */
    fun maySearchPhotos(observation: GatewayAvailability?, profileUid: String, now: Long): Boolean {
        if (profileUid.isBlank() ||
            observation == null ||
            observation.gatewayProfileUid != profileUid ||
            !observation.conversationSyncSupported ||
            observation.freshnessRemainingMillis(now) == 0L
        ) {
            return false
        }
        return when (observation.status) {
            GatewayAvailabilityStatus.ONLINE, GatewayAvailabilityStatus.BUSY_QUEUE, GatewayAvailabilityStatus.MODEL_LOADING, GatewayAvailabilityStatus.MODEL_UNAVAILABLE -> true
            GatewayAvailabilityStatus.NOT_READY ->
                observation.failureCode in setOf("SELECTED_MODEL_NOT_LOADED", "SELECTED_MODEL_LOADING", "SELECTED_MODEL_NOT_AVAILABLE")
            else -> false
        }
    }

    /** Only fresh, exact-route evidence can distinguish missing from sleeping. */
    fun selectedModelMissing(observation: GatewayAvailability?, profileUid: String, now: Long): Boolean = observation != null &&
        profileUid.isNotBlank() &&
        observation.gatewayProfileUid == profileUid &&
        observation.conversationSyncSupported &&
        observation.freshnessRemainingMillis(now) > 0 &&
        observation.status in setOf(GatewayAvailabilityStatus.MODEL_UNAVAILABLE, GatewayAvailabilityStatus.NOT_READY) &&
        observation.failureCode == "SELECTED_MODEL_NOT_AVAILABLE"

    fun maySubmit(observation: GatewayAvailability?, now: Long): Boolean = observation != null &&
        observation.conversationSyncSupported &&
        observation.freshnessRemainingMillis(now) > 0 &&
        (observation.isOnline || observation.canQueueSelectedModel)

    fun mayPrepare(observation: GatewayAvailability?, now: Long): Boolean = observation != null &&
        observation.conversationSyncSupported &&
        observation.freshnessRemainingMillis(now) > 0 &&
        (
            observation.isOnline ||
                observation.status in setOf(GatewayAvailabilityStatus.MODEL_LOADING, GatewayAvailabilityStatus.MODEL_UNAVAILABLE, GatewayAvailabilityStatus.NOT_READY) &&
                observation.failureCode in setOf("SELECTED_MODEL_NOT_LOADED", "SELECTED_MODEL_LOADING")
            )

    suspend fun prepareAndStart(
        repository: GatewayModelPreparationRepository,
        profile: PlatformV2,
        mode: ReasoningMode,
        observation: GatewayAvailability?,
        now: () -> Long,
        validate: suspend () -> Unit,
        onState: (GatewayModelPreparationState?) -> Unit,
        start: () -> Unit
    ): Boolean {
        if (!mayPrepare(observation, now()) || observation?.gatewayProfileUid != profile.uid) return false
        val inherited = currentCoroutineContext()[RequestAuthorizationGuard]
        val guard = RequestAuthorizationGuard("gateway-queued-model:${profile.uid}") {
            inherited?.validate?.invoke()
            validate()
        }
        return withContext(guard) {
            guard.validate()
            val prepared = repository.prepareSelected(profile, mode, forceRefresh = true, onState = onState)
            guard.validate()
            val modelReady = if (profile.compatibleType == ClientType.LLAMA) {
                prepared?.phase == GatewayModelPreparationPhase.READY &&
                    prepared.profileUid == profile.uid &&
                    prepared.model == profile.model &&
                    prepared.observation?.requested == mode &&
                    prepared.observation.permitsRequest
            } else {
                true
            }
            // Preparation proves the model, not capacity or conversation admission.
            // A formerly sleeping route waits for its next fresh online observation.
            if (!modelReady || observation?.isOnline != true || observation.freshnessRemainingMillis(now()) == 0L) return@withContext false
            start()
            true
        }
    }
}
