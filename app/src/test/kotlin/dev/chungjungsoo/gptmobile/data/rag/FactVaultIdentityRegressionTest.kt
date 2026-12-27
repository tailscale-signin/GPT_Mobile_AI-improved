package dev.chungjungsoo.gptmobile.data.rag

import dev.chungjungsoo.gptmobile.data.security.SecretVault
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FactVaultIdentityRegressionTest {
    @Test
    fun `adding a former value cannot overwrite an edited memory`() = runBlocking {
        val storage = MemoryVault()
        val repository = FactVaultRepository(storage, KnowledgeGraphEngine())
        repository.saveManual("I use Blender")
        val originalId = repository.state.value.facts.single().id
        repository.pin(originalId, true)
        repository.saveManual("I use Maya", originalId)
        val edited = repository.state.value.facts.single()

        repository.saveManual("I use Blender")

        val restored = FactVaultRepository(storage, KnowledgeGraphEngine())
        restored.load()
        val facts = restored.state.value.facts
        assertEquals(2, facts.size)
        assertEquals(2, facts.map { it.id }.toSet().size)
        assertEquals(edited, facts.single { it.id == originalId })
        assertTrue(facts.single { it.fact.target.name == "I use Blender" }.id != originalId)
        assertEquals(2, facts.single { it.id == originalId }.revision)
        assertEquals(listOf("I use Blender"), facts.single { it.id == originalId }.previousValues)
    }

    @Test
    fun `adding an edited current value rejects a case insensitive duplicate`() = runBlocking {
        val repository = FactVaultRepository(MemoryVault(), KnowledgeGraphEngine())
        repository.saveManual("I use Blender")
        val id = repository.state.value.facts.single().id
        repository.saveManual("I use Maya", id)
        val before = repository.state.value

        assertTrue(runCatching { repository.saveManual("  I USE MAYA  ") }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(before, repository.state.value)
    }

    @Test
    fun `duplicate addition cannot reenable or unpin an existing record`() = runBlocking {
        val repository = FactVaultRepository(MemoryVault(), KnowledgeGraphEngine())
        repository.saveManual("A saved preference")
        val id = repository.state.value.facts.single().id
        repository.pin(id, true)
        repository.setFactEnabled(id, false)
        val before = repository.state.value

        assertTrue(runCatching { repository.saveManual("A saved preference") }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(before, repository.state.value)
        assertFalse(repository.state.value.facts.single().enabled)
        assertTrue(repository.state.value.facts.single().pinned)
    }

    @Test
    fun `editing into another memory fails without changing either record`() = runBlocking {
        val repository = FactVaultRepository(MemoryVault(), KnowledgeGraphEngine())
        repository.saveManual("First memory")
        repository.saveManual("Second memory")
        val secondId = repository.state.value.facts.single { it.fact.target.name == "Second memory" }.id
        val before = repository.state.value

        assertTrue(runCatching { repository.saveManual("First memory", secondId) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(before, repository.state.value)
    }

    @Test
    fun `identical text remains independent across memory scopes`() = runBlocking {
        val repository = FactVaultRepository(MemoryVault(), KnowledgeGraphEngine())
        repository.saveManual("Shared wording", scope = "personal")
        repository.saveManual("Shared wording", scope = "project:one")
        repository.saveManual("Shared wording", scope = "personal:branch:two")

        assertEquals(3, repository.state.value.facts.size)
        assertEquals(3, repository.state.value.facts.map { it.id }.toSet().size)
        assertEquals(setOf("personal", "project:one", "personal:branch:two"), repository.state.value.facts.map { it.scope }.toSet())
    }

    @Test
    fun `ordinary memory scope edits persist without changing identity`() = runBlocking {
        val storage = MemoryVault()
        val repository = FactVaultRepository(storage, KnowledgeGraphEngine())
        repository.saveManual("A movable note", scope = "personal")
        val original = repository.state.value.facts.single()

        repository.saveManual("Updated project note", original.id, scope = "project:one", expectedRevision = original.revision)

        val moved = repository.state.value.facts.single()
        assertEquals(original.id, moved.id)
        assertEquals("project:one", moved.scope)
        assertEquals(original.revision + 1, moved.revision)
        assertFalse(moved.localOnly)
        val reopened = FactVaultRepository(storage, KnowledgeGraphEngine())
        reopened.load()
        assertEquals(moved, reopened.state.value.facts.single())

        reopened.saveManual("Updated project note", original.id, scope = "personal", expectedRevision = moved.revision)

        val restored = FactVaultRepository(storage, KnowledgeGraphEngine())
        restored.load()
        assertEquals(original.id, restored.state.value.facts.single().id)
        assertEquals("personal", restored.state.value.facts.single().scope)
        assertEquals(moved.revision + 1, restored.state.value.facts.single().revision)
    }

    @Test
    fun `private memory scope edits retain conversation or unshared restrictions`() = runBlocking {
        for (protectedScope in listOf("private:chat:11", "private:unshared")) {
            val storage = MemoryVault()
            val repository = FactVaultRepository(storage, KnowledgeGraphEngine())
            repository.saveManual("A private note", scope = protectedScope)
            val id = repository.state.value.facts.single().id
            for (requestedScope in listOf("personal", "project:one")) {
                repository.saveManual("Updated private note", id, scope = requestedScope, localOnly = false)

                val reopened = FactVaultRepository(storage, KnowledgeGraphEngine())
                reopened.load()
                val retained = reopened.state.value.facts.single()
                assertEquals(id, retained.id)
                assertEquals(protectedScope, retained.scope)
                assertTrue(retained.localOnly)
            }
        }
    }

    @Test
    fun `ordinary scope moves reject a duplicate in the destination without overwriting records`() = runBlocking {
        val storage = MemoryVault()
        val repository = FactVaultRepository(storage, KnowledgeGraphEngine())
        repository.saveManual("Shared wording", scope = "personal")
        repository.saveManual("Shared wording", scope = "project:one")
        val personal = repository.state.value.facts.single { it.scope == "personal" }
        val before = repository.state.value

        assertTrue(runCatching { repository.saveManual("Shared wording", personal.id, scope = "project:one") }.exceptionOrNull() is IllegalArgumentException)

        assertEquals(before, repository.state.value)
        val reopened = FactVaultRepository(storage, KnowledgeGraphEngine())
        reopened.load()
        assertEquals(before, reopened.state.value)
    }

    @Test
    fun `failed collision save leaves the edited record durable`() = runBlocking {
        val storage = MemoryVault()
        val repository = FactVaultRepository(storage, KnowledgeGraphEngine())
        repository.saveManual("Original wording")
        val id = repository.state.value.facts.single().id
        repository.saveManual("Corrected wording", id)
        val before = repository.state.value
        storage.failWrites = true

        assertTrue(runCatching { repository.saveManual("Original wording") }.isFailure)
        assertEquals(before, repository.state.value)
        storage.failWrites = false
        val restored = FactVaultRepository(storage, KnowledgeGraphEngine())
        restored.load()
        assertEquals(before, restored.state.value)
    }

    @Test
    fun `tool visibility excludes pending and superseded records even when enabled`() = runBlocking {
        val storage = MemoryVault()
        val repository = FactVaultRepository(storage, KnowledgeGraphEngine())
        repository.setEnabled(true)
        repository.saveManual("Retained fact")
        val active = repository.state.value.facts.single()
        val snapshot = repository.state.value.copy(
            facts = listOf(
                active,
                active.copy(id = "pending", awaitingReview = true),
                active.copy(id = "superseded", supersededBy = active.id)
            )
        )
        storage.put(FactVaultRepository.VAULT_REFERENCE, Json.encodeToString(FactVaultSnapshot.serializer(), snapshot).encodeToByteArray())

        val restored = FactVaultRepository(storage, KnowledgeGraphEngine())
        assertEquals(listOf(active.id), restored.visibleFacts(1, isLocal = true).map { it.id })
    }

    @Test
    fun editsStayScopedAndMovesKeepPhoneOnlyWithOptimisticRevision() = runBlocking {
        val storage = MemoryVault()
        val repo = FactVaultRepository(storage, KnowledgeGraphEngine())
        val deadline = System.currentTimeMillis() + 86_400_000L
        repo.saveManual("Demo takes 20 minutes", scope = "project:materials", localOnly = true, validUntilMillis = deadline)
        val before = repo.state.value.facts.single()
        repo.saveManual("Demo takes 10 minutes", before.id, expectedRevision = before.revision)
        val edited = repo.state.value.facts.single()
        assertEquals(before.scope, edited.scope)
        assertEquals(deadline, edited.validUntilMillis)
        assertTrue(runCatching { repo.moveFact(edited.id, before.revision, "personal") }.isFailure)
        repo.moveFact(edited.id, edited.revision, "project:lighting")
        val restored = FactVaultRepository(storage, KnowledgeGraphEngine())
        restored.load()
        val moved = restored.state.value.facts.single()
        assertEquals("project:lighting", moved.scope)
        assertTrue(moved.localOnly)
        restored.saveManual("Keep demo short", moved.id, clearExpiry = true)
        assertEquals(null, restored.state.value.facts.single().validUntilMillis)
        restored.saveManual("Private note", scope = "private:chat:4")
        val protectedNote = restored.state.value.facts.single { it.scope.startsWith("private:") }
        assertTrue(runCatching { restored.moveFact(protectedNote.id, protectedNote.revision, "personal") }.isFailure)
    }

    @Test
    fun scheduledChangeUsesOneBoundaryAndCanBeCancelled() = runBlocking {
        val storage = MemoryVault()
        val repo = FactVaultRepository(storage, KnowledgeGraphEngine())
        repo.setEnabled(true)
        repo.prepareTurn("My name is Alex", 1, 1, isLocal = true)
        repo.prepareTurn("My name is Sam", 1, 2, isLocal = true)
        val proposal = repo.state.value.facts.single { it.pendingReplacements.isNotEmpty() }
        val at = System.currentTimeMillis() + 86_400_000L
        assertTrue(runCatching { repo.scheduleChange(proposal.id, proposal.revision + 1, at) }.isFailure)
        repo.scheduleChange(proposal.id, proposal.revision, at)
        val restored = FactVaultRepository(storage, KnowledgeGraphEngine())
        restored.load()
        val entries = restored.state.value.facts
        val previous = entries.single { it.id in proposal.pendingReplacements }
        val replacement = entries.single { it.id == proposal.id }
        assertEquals(at, previous.validUntilMillis)
        assertEquals(at, replacement.validFromMillis)
        assertEquals(LibrarySection.SCHEDULED, replacement.librarySection(at - 1))
        assertEquals(LibrarySection.HISTORY, previous.librarySection(at))
        assertEquals(listOf(previous), entries.filter { it.inPeriod(at - 1) })
        assertEquals(listOf(replacement), entries.filter { it.inPeriod(at) })
        restored.deleteFact(replacement.id, eraseHistory = true)
        assertTrue(restored.state.value.facts.single().inPeriod(at))
        restored.prepareTurn("My name is Sam", 1, 2, isLocal = true)
        assertEquals(previous.id, restored.state.value.facts.single().id)
    }

    @Test
    fun independentLearningPoliciesAndLegacyChoicesArePreserved() {
        val controls = FactVaultSettings().copy(learnRelationships = false, learnFailures = false)
        assertTrue(controls.acceptsCapture("DISCUSSES", null))
        assertTrue(controls.acceptsCapture("CONSTRAINT", null))
        assertTrue(controls.acceptsCapture("MEMORY_EPISODE", "DECISION"))
        assertFalse(controls.acceptsCapture("MEMORY_EPISODE", "FAILURE"))
        assertFalse(controls.acceptsCapture("WORKS_WITH", null))
        val legacy = Json.decodeFromString(FactVaultSettings.serializer(), """{"learnRelationships":false}""")
        assertFalse(legacy.learnProfileFacts)
        assertFalse(legacy.learnFailures)
        assertFalse(legacy.learnDecisions)
    }

    private class MemoryVault : SecretVault {
        private val values = mutableMapOf<String, ByteArray>()
        var failWrites = false

        override suspend fun put(secretRef: String, secret: ByteArray) {
            check(!failWrites) { "Storage unavailable" }
            values[secretRef] = secret.copyOf()
        }

        override suspend fun read(secretRef: String) = values[secretRef]?.copyOf()

        override suspend fun delete(secretRef: String) {
            values.remove(secretRef)
        }
    }
}
