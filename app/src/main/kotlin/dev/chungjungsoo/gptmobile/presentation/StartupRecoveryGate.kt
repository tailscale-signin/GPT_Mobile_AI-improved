package dev.chungjungsoo.gptmobile.presentation

import dev.chungjungsoo.gptmobile.data.repository.SecretMigrationError

/** Source compatibility for existing UI callers; recovery has one shared data owner. */
typealias StartupRecoveryGate = dev.chungjungsoo.gptmobile.data.readiness.StartupRecoveryGate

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
