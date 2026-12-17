package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.security.SecretVault
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScopedSearchEvidenceStoreTest {
    private class Vault : SecretVault {
        private val values = mutableMapOf<String, ByteArray>()
        override suspend fun put(secretRef: String, secret: ByteArray) { values[secretRef] = secret.copyOf() }
        override suspend fun read(secretRef: String) = values[secretRef]?.copyOf()
        override suspend fun delete(secretRef: String) { values.remove(secretRef) }
    }

    @Test fun restartFreshnessAuthorizationAndDeletion() = runBlocking {
        val vault = Vault()
        val store = ScopedSearchEvidenceStore(vault)
        val entry = ScopedSearchEvidenceStore.Entry(
            "key", System.currentTimeMillis(),
            listOf(buildJsonObject { put("url", "https://example.org/a") }), 2
        )
        store.save(7, entry) { true }
        val restarted = ScopedSearchEvidenceStore(vault)
        assertEquals(entry, restarted.read(7, "key", 30_000) { true })
        assertNull(restarted.read(8, "key", 30_000) { true })
        assertNull(restarted.read(7, "key", 30_000) { false })
        assertNull(restarted.read(7, "key", 0) { true })
        restarted.forgetChat(7)
        restarted.save(7, entry) { true }
        assertNull(restarted.read(7, "key", 30_000) { true })
        restarted.allowChat(7)
        restarted.save(7, entry) { true }
        assertEquals(entry, restarted.read(7, "key", 30_000) { true })
    }

    @Test fun revokedAuthorityCannotPersistOrRead() = runBlocking {
        val store = ScopedSearchEvidenceStore(Vault())
        val entry = ScopedSearchEvidenceStore.Entry("key", System.currentTimeMillis(), emptyList(), 0)
        store.save(1, entry) { false }
        assertNull(store.read(1, "key", 30_000) { true })
    }
}
