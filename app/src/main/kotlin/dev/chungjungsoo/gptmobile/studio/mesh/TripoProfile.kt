package dev.chungjungsoo.gptmobile.studio.mesh

import android.content.Context
import dev.chungjungsoo.gptmobile.data.security.AndroidSecretVault
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val tripoKeyShape = Regex("tsk_[A-Za-z0-9_-]{16,508}")

/** Local input check only. Tripo determines whether the key is active. */
internal fun validTripoKey(value: String): Boolean = tripoKeyShape.matches(value)

/** A single device-only credential, separate from chat profiles and portable credential backups. */
internal class TripoProfile(private val vault: SecretVault) {
    constructor(context: Context) : this(AndroidSecretVault(context.applicationContext, "nexus_tripo_v1", "mesh-tripo-vault"))

    suspend fun revision(): String? = lock.withLock { vault.recordRevision(REFERENCE) }

    suspend fun key(): String? = lock.withLock {
        val before = vault.recordRevision(REFERENCE) ?: return@withLock null
        val bytes = vault.read(REFERENCE) ?: return@withLock null
        try {
            if (vault.recordRevision(REFERENCE) != before) return@withLock null
            bytes.decodeToString().takeIf(::validTripoKey)
        } finally {
            bytes.fill(0)
        }
    }

    suspend fun save(key: String) {
        require(validTripoKey(key)) { "3D · Enter a valid Tripo API key." }
        lock.withLock {
            val bytes = key.encodeToByteArray()
            try {
                vault.put(REFERENCE, bytes)
            } finally {
                bytes.fill(0)
            }
        }
    }

    suspend fun clear() = lock.withLock {
        vault.delete(REFERENCE)
        check(vault.recordRevision(REFERENCE) == null) { "3D · Could not remove the Tripo API key." }
    }

    private companion object {
        const val REFERENCE = "tripo_key"

        // The settings panel and WorkManager can hold different instances of the vault.
        val lock = Mutex()
    }
}
