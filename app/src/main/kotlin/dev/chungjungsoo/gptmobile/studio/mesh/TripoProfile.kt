package dev.chungjungsoo.gptmobile.studio.mesh

import android.content.Context
import dev.chungjungsoo.gptmobile.data.security.AndroidSecretVault
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private val tripoKeyShape = Regex("tsk_[A-Za-z0-9_-]{16,508}")

/** Local input check only. Tripo determines whether the key is active. */
internal fun validTripoKey(value: String): Boolean = tripoKeyShape.matches(value)

/** A single device-only credential, separate from chat profiles and portable credential backups. */
internal class TripoProfile(private val vault: SecretVault, private val library: (() -> MeshLibrary)? = null) {
    constructor(context: Context) : this(
        AndroidSecretVault(context.applicationContext, "nexus_tripo_v1", "mesh-tripo-vault"),
        { MeshLibrary.open(context.applicationContext) }
    )

    suspend fun revision(): String? = lock.withLock { vault.recordRevision(REFERENCE) }

    suspend fun key(row: MeshRecord? = null): String? = lock.withLock {
        val before = vault.recordRevision(REFERENCE) ?: return@withLock null
        val bytes = vault.read(REFERENCE) ?: return@withLock null
        try {
            if (vault.recordRevision(REFERENCE) != before) return@withLock null
            bytes.decodeToString().takeIf(::validTripoKey)?.also { row?.checkTripo(before, it) }
        } finally {
            bytes.fill(0)
        }
    }

    // Both Studio and Plugin settings replace credentials. Migrate old paid receipts under
    // the same lock as the vault change while the previous revision can still be verified.
    private suspend fun bindLegacyReceipts() {
        if (library == null) return
        withContext(Dispatchers.IO) {
            val revision = vault.recordRevision(REFERENCE) ?: return@withContext
            val store = library()
            store.load()
            val legacy = store.records.value.filter {
                it.engine?.tripo == true && it.engine.authority == revision && it.tripoKeyBinding.isBlank() && it.remote.isNotBlank()
            }
            if (legacy.isEmpty()) return@withContext
            val bytes = vault.read(REFERENCE) ?: return@withContext
            try {
                if (vault.recordRevision(REFERENCE) != revision) return@withContext
                val previous = bytes.decodeToString().takeIf(::validTripoKey) ?: return@withContext
                legacy.forEach { row ->
                    store.change(row.id) {
                        if (it.engine == row.engine && it.remote == row.remote && it.tripoKeyBinding.isBlank()) {
                            it.copy(tripoKeyBinding = it.bindTripoKey(previous))
                        } else {
                            it
                        }
                    }
                }
            } finally {
                bytes.fill(0)
            }
        }
    }

    suspend fun save(key: String) {
        require(validTripoKey(key)) { "3D · Enter a valid Tripo API key." }
        lock.withLock {
            bindLegacyReceipts()
            val bytes = key.encodeToByteArray()
            try {
                vault.put(REFERENCE, bytes)
            } finally {
                bytes.fill(0)
            }
        }
    }

    suspend fun clear() = lock.withLock {
        try {
            bindLegacyReceipts()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Broken library storage must never prevent the user from deleting their credential.
        }
        vault.delete(REFERENCE)
        check(vault.recordRevision(REFERENCE) == null) { "3D · Could not remove the Tripo API key." }
    }

    private companion object {
        const val REFERENCE = "tripo_key"

        // The settings panel and WorkManager can hold different instances of the vault.
        val lock = Mutex()
    }
}
