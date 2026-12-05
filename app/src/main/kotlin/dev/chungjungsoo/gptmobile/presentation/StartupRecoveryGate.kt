package dev.chungjungsoo.gptmobile.presentation

import dev.chungjungsoo.gptmobile.data.repository.SecretMigrationError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first

/** Required storage and journal recovery. Optional preparation has its own owner. */
object StartupRecoveryGate {
    @Volatile private var job: kotlinx.coroutines.Deferred<Unit>? = null
    private var recoveryScope: CoroutineScope? = null
    private var recoveryBlock: (suspend () -> Unit)? = null
    private val completedSteps = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val successful = kotlinx.coroutines.flow.MutableStateFlow(false)

    @Synchronized
    fun start(scope: CoroutineScope, block: suspend () -> Unit) {
        completedSteps.clear()
        successful.value = false
        recoveryScope = scope
        recoveryBlock = block
        launchRecovery()
    }

    private fun launchRecovery() {
        val scope = checkNotNull(recoveryScope)
        val block = checkNotNull(recoveryBlock)
        val recovery = scope.async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            block()
            successful.value = true
        }
        job = recovery
        recovery.start()
    }

    @Synchronized
    fun retry() {
        if (job?.isActive == true || ready) return
        launchRecovery()
    }

    /** Completed migration phases are not repeated after a later phase fails. Individual
     * interrupted phases retain their existing transactional journals for process recovery. */
    suspend fun step(name: String, block: suspend () -> Unit) {
        if (name in completedSteps) return
        block()
        completedSteps.add(name)
    }

    val ready: Boolean get() = job?.let { it.isCompleted && !it.isCancelled } == true
    suspend fun await() {
        job?.await()
    }
    suspend fun awaitReady() {
        successful.first { it }
    }
}

internal suspend fun runStartupMaintenance(
    interruptPersistedWork: suspend () -> Unit,
    migrateSecrets: suspend () -> List<SecretMigrationError>
): List<SecretMigrationError> {
    interruptPersistedWork()
    return try {
        migrateSecrets()
    } catch (error: Exception) {
        listOf(SecretMigrationError("startup", error.message ?: "Credential migration failed."))
    }
}
