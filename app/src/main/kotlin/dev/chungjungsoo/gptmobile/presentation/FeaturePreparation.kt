package dev.chungjungsoo.gptmobile.presentation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class StartupFeature { LOCAL_MODELS, DOWNLOADS }
enum class PreparationStatus { WAITING, PREPARING, READY, FAILED }
data class FeaturePreparationState(val feature: StartupFeature, val status: PreparationStatus, val failure: String? = null)

/** Optional work may wait for core recovery, but core recovery never waits for it.
 * Consumers await only their feature; a failed preparation has an explicit retry. */
internal class FeaturePreparationCoordinator(
    private val scope: CoroutineScope,
    private val coreReady: suspend () -> Unit
) {
    private data class Entry(val action: suspend () -> Unit, var job: Deferred<Unit>? = null)
    private val entries = linkedMapOf<StartupFeature, Entry>()
    private val mutable = MutableStateFlow<List<FeaturePreparationState>>(emptyList())
    val states = mutable.asStateFlow()

    @Synchronized
    fun register(feature: StartupFeature, action: suspend () -> Unit) {
        check(feature !in entries)
        entries[feature] = Entry(action)
        mutable.update { it + FeaturePreparationState(feature, PreparationStatus.WAITING) }
    }

    @Synchronized
    fun start() {
        // An early consumer may already have completed or failed. Only an
        // explicit retry should restart work after an observed failure.
        entries.forEach { (feature, entry) -> if (entry.job == null) retry(feature) }
    }

    @Synchronized
    fun retry(feature: StartupFeature) {
        val entry = entries[feature] ?: return
        if (entry.job?.let { it.isActive || (it.isCompleted && !it.isCancelled) } == true) return
        state(feature, PreparationStatus.WAITING)
        val job = scope.async(start = CoroutineStart.LAZY) {
            try {
                coreReady()
                state(feature, PreparationStatus.PREPARING)
                entry.action()
                state(feature, PreparationStatus.READY)
            } catch (cancelled: CancellationException) {
                state(feature, PreparationStatus.FAILED, "Preparation interrupted")
                throw cancelled
            } catch (failure: Exception) {
                // Raw provider/filesystem exceptions can contain personal paths or credentials.
                state(feature, PreparationStatus.FAILED, failure.javaClass.simpleName)
                throw failure
            }
        }
        entry.job = job
        job.start()
    }

    suspend fun await(feature: StartupFeature) {
        val job = synchronized(this) {
            if (entries[feature]?.job == null) retry(feature)
            entries[feature]?.job
        }
        job?.await()
    }

    private fun state(feature: StartupFeature, status: PreparationStatus, failure: String? = null) {
        mutable.update { values -> values.map { if (it.feature == feature) FeaturePreparationState(feature, status, failure) else it } }
    }
}

object FeaturePreparation {
    @Volatile private var coordinator: FeaturePreparationCoordinator? = null
    private val empty = MutableStateFlow<List<FeaturePreparationState>>(emptyList()).asStateFlow()
    val states get() = coordinator?.states ?: empty

    internal fun configure(scope: CoroutineScope, localModels: suspend () -> Unit, downloads: suspend () -> Unit) {
        check(coordinator == null) { "Feature preparation already configured" }
        coordinator = FeaturePreparationCoordinator(scope, StartupRecoveryGate::awaitReady).also {
            it.register(StartupFeature.LOCAL_MODELS, localModels)
            it.register(StartupFeature.DOWNLOADS) {
                it.await(StartupFeature.LOCAL_MODELS)
                downloads()
            }
        }
    }

    internal fun start() {
        coordinator?.start()
    }
    fun retry(feature: StartupFeature) {
        coordinator?.retry(feature)
        if (feature == StartupFeature.LOCAL_MODELS) coordinator?.retry(StartupFeature.DOWNLOADS)
    }
    suspend fun await(feature: StartupFeature) {
        coordinator?.await(feature)
    }
}
