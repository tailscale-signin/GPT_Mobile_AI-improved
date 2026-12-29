package dev.chungjungsoo.gptmobile.studio.mesh

import dev.chungjungsoo.gptmobile.data.security.SecretVault
import dev.chungjungsoo.gptmobile.data.security.SecretVaultException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TripoProfileTest {
    private val fixture = "tsk_" + "Test-01_".repeat(4)
    private val vault = ProfileVault()
    private val profile = TripoProfile(vault)

    @Test
    fun keyValidationRejectsHeaderInjectionAndOtherCredentialsWithoutReplacingThePreviousKey() {
        assertTrue(validTripoKey(fixture))
        runBlocking { profile.save(fixture) }
        for (bad in listOf("", "tsk_", "sk-" + "a".repeat(32), "Bearer $fixture", "$fixture\n", "$fixture\r\nX: user", "$fixture,$fixture", "$fixture★", "tsk_" + "a".repeat(509))) {
            assertFalse(validTripoKey(bad))
            val exception = assertThrows(IllegalArgumentException::class.java) { runBlocking { profile.save(bad) } }
            assertFalse(exception.message.orEmpty().contains(fixture))
        }
        assertEquals(1, vault.writes)
        assertEquals(fixture, runBlocking { profile.key() })
    }

    @Test
    fun reopensOneCredentialTracksReplacementAndClearsOnlyThatRecord() = runBlocking {
        assertNull(profile.key())
        assertNull(profile.revision())
        profile.save(fixture)
        assertTrue(vault.lastWrite.all { it == 0.toByte() })
        val reopened = TripoProfile(vault)
        val reviewed = reopened.revision()
        assertNotNull(reviewed)
        assertEquals(fixture, reopened.key())
        assertTrue(vault.lastRead.all { it == 0.toByte() })
        reopened.save(fixture)
        assertNotEquals(reviewed, profile.revision())
        reopened.save(fixture + "2")
        assertEquals(fixture + "2", profile.key())
        assertEquals(2, vault.records.size)
        profile.clear()
        profile.clear()
        assertNull(reopened.key())
        assertNull(reopened.revision())
        assertEquals(setOf("unrelated"), vault.records.keys)
    }

    @Test
    fun bothSettingsAndStudioCanRecoverLegacyReceiptsWithoutAuthorizingADifferentKey() = runBlocking {
        val root = Files.createTempDirectory("tripo-recovery").toFile()
        try {
            val store = MeshLibrary(root)
            store.load()
            val local = TripoProfile(vault) { store }
            local.save(fixture)
            val reviewed = tripoEngine(requireNotNull(local.revision()))
            val row = MeshRecord(title = "Mug", operation = "generate", engine = reviewed, phase = "running", remote = "paid-123")
            store.insert(row)
            local.save(fixture)
            val reopened = MeshLibrary(root)
            reopened.load()
            val bound = reopened.records.value.single()
            assertTrue(bound.tripoKeyBinding.isNotEmpty())
            assertEquals(fixture, local.key(bound))
            local.save(fixture + "2")
            assertTrue(runCatching { local.key(bound) }.isFailure)
            local.clear()
            assertNull(local.key(bound))
            local.save(fixture)
            assertEquals(fixture, local.key(bound))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun malformedOrReplacedRecordsDoNotSupplyAnAuthorizationHeader() = runBlocking {
        profile.save(fixture)
        vault.replaceOnRead = true
        assertNull(profile.key())
        assertTrue(vault.lastRead.all { it == 0.toByte() })
        vault.replaceOnRead = false
        vault.records.getValue(vault.records.keys.single { it != "unrelated" }).fill(0)
        assertNull(profile.key())
        assertTrue(vault.lastRead.all { it == 0.toByte() })
    }

    @Test
    fun failedWritesWipeTheTemporaryBytesAndFailedDeletesAreReported() {
        vault.failWrite = true
        assertThrows(SecretVaultException::class.java) { runBlocking { profile.save(fixture) } }
        assertTrue(vault.lastWrite.all { it == 0.toByte() })
        vault.failWrite = false
        runBlocking { profile.save(fixture) }
        vault.ignoreDelete = true
        assertThrows(IllegalStateException::class.java) { runBlocking { profile.clear() } }
    }

    private class ProfileVault : SecretVault {
        val records = mutableMapOf("unrelated" to byteArrayOf(1))
        var writes = 0
        var replaceOnRead = false
        var failWrite = false
        var ignoreDelete = false
        lateinit var lastRead: ByteArray
        lateinit var lastWrite: ByteArray

        override suspend fun put(secretRef: String, secret: ByteArray) {
            lastWrite = secret
            if (failWrite) throw SecretVaultException("Storage unavailable")
            records[secretRef] = secret.copyOf()
            writes++
        }

        override suspend fun read(secretRef: String): ByteArray? {
            if (replaceOnRead) writes++
            return records[secretRef]?.copyOf()?.also { lastRead = it }
        }

        override suspend fun recordRevision(secretRef: String) = if (secretRef in records) "revision-$writes" else null

        override suspend fun delete(secretRef: String) {
            if (!ignoreDelete) records.remove(secretRef)
        }
    }
}
