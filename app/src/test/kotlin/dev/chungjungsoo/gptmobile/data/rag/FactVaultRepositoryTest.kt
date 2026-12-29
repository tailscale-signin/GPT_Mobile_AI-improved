package dev.chungjungsoo.gptmobile.data.rag

import dev.chungjungsoo.gptmobile.data.security.SecretVault
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FactVaultRepositoryTest {
    @Test
    fun editedQuestionContributesOnlyItsCurrentTopicAndCanBeReverted() = runBlocking {
        val repository = FactVaultRepository(MemoryVault(), KnowledgeGraphEngine())
        repository.setEnabled(true)
        repository.updateSettings(FactVaultSettings(topicRepetitions = 3))
        suspend fun capture(id: Int, text: String) {
            repository.prepareTurn(text, 7, id, isLocal = true, recall = false)
        }
        val question = "How does machine learning work?"
        capture(1, question)
        capture(1, "What is new in astrophotography?")
        capture(2, question)
        capture(3, question)
        val edited = repository.state.value
        assertEquals(setOf("7:2", "7:3"), edited.topics.single { it.label == "machine learning" }.messageKeys)
        assertTrue(edited.facts.none { it.source == "recurring_topic" })
        capture(1, question)
        capture(1, question)
        val reverted = repository.state.value
        assertTrue(reverted.topics.none { it.label == "astrophotography" })
        assertEquals(setOf("7:1", "7:2", "7:3"), reverted.topics.single { it.label == "machine learning" }.messageKeys)
        assertEquals(1, reverted.facts.count { it.source == "recurring_topic" && it.fact.target.name.endsWith("machine learning") })
    }

    @Test
    fun editingAnAlreadyPromotedTopicRechecksEvidenceAcrossRestarts() = runBlocking {
        val storage = MemoryVault()
        val original = FactVaultRepository(storage, KnowledgeGraphEngine())
        original.setEnabled(true)
        original.updateSettings(FactVaultSettings(topicRepetitions = 3))
        val question = "How does machine learning work?"
        for (id in 1..4) original.prepareTurn(question, 7, id, recall = false)
        val promoted = original.state.value.facts.single()
        assertEquals(3, promoted.sourceMessageId)
        val repository = FactVaultRepository(storage, KnowledgeGraphEngine())
        repository.prepareTurn("What is new in astrophotography?", 7, 3, recall = false)
        val retained = repository.state.value.facts.single()
        assertEquals(promoted.id, retained.id)
        assertEquals(4, retained.sourceMessageId)
        assertFalse("7:3" in retained.evidenceSources)
        repository.prepareTurn("What is new in astrophotography?", 7, 1, recall = false)
        assertTrue(repository.state.value.facts.none { it.source == "recurring_topic" })
        repository.prepareTurn(question, 7, 1, recall = false)
        val restored = repository.state.value.facts.single()
        assertEquals(promoted.id, restored.id)
        repository.pin(restored.id, true)
        repository.prepareTurn("Never remember this", 7, 2, recall = false)
        assertTrue(repository.state.value.facts.single().pinned)
    }

    @Test
    fun editingOlderQuestionsRetractsPromotedSourcesAfterTopicVotesRotate() = runBlocking {
        val storage = MemoryVault()
        val repository = FactVaultRepository(storage, KnowledgeGraphEngine())
        repository.setEnabled(true)
        repository.updateSettings(FactVaultSettings(topicRepetitions = 3))
        val question = "How does machine learning work?"
        for (id in 1..20) repository.prepareTurn(question, 7, id, recall = false)
        val snapshot = repository.state.value
        val votes = snapshot.topics.single { it.label == "machine learning" }.messageKeys
        val promoted = snapshot.facts.single()
        assertEquals(3, promoted.sourceMessageId)
        assertTrue("7:4" in promoted.evidenceSources)
        assertFalse("7:3" in votes || "7:4" in votes)

        val restored = FactVaultRepository(storage, KnowledgeGraphEngine())
        for (id in listOf(4, 3)) restored.prepareTurn("What is new in astrophotography?", 7, id, recall = false)
        val retained = restored.state.value.facts.single()
        assertEquals(promoted.id, retained.id)
        assertEquals(promoted.occurrences - 2, retained.occurrences)
        assertTrue(retained.sourceMessageId in 5..20)
        assertFalse("7:3" in retained.evidenceSources || "7:4" in retained.evidenceSources)
        assertEquals(votes, restored.state.value.topics.single { it.label == "machine learning" }.messageKeys)
        restored.prepareTurn(question, 7, 3, recall = false)
        assertTrue("7:3" in restored.state.value.facts.single().evidenceSources)
    }

    @Test
    fun deletedSourceCannotReinforceOtherVoiceTopicsAfterRestart() = runBlocking {
        val storage = MemoryVault()
        val repository = FactVaultRepository(storage, KnowledgeGraphEngine())
        repository.setEnabled(true)
        repository.updateSettings(FactVaultSettings(topicRepetitions = 3))
        val query = "I prefer Kotlin. What is new in machine learning?"
        repository.prepareTurn(query, 7, 1, isLocal = true)
        assertTrue(repository.state.value.topics.any { it.label == "machine learning" })
        repository.deleteFact(repository.state.value.facts.first { it.fact.target.name.contains("Kotlin") }.id)
        val restored = FactVaultRepository(storage, KnowledgeGraphEngine())
        restored.prepareTurn("What is new in A.I.?", 7, 1, isLocal = true)
        restored.prepareTurn("Explain machine learning", 7, 2, isLocal = true)
        restored.prepareTurn("More machine learning tips", 7, 3, isLocal = true)
        val snapshot = restored.state.value
        assertTrue(snapshot.topics.none { it.label == "artificial intelligence" })
        assertEquals(setOf("7:2", "7:3"), snapshot.topics.single { it.label == "machine learning" }.messageKeys)
        assertTrue(snapshot.facts.none { it.source == "recurring_topic" })
    }

    @Test
    fun `read only warmup and draft recall create no writes or captures`() = runBlocking {
        val storage = MemoryVault()
        val fresh = FactVaultRepository(storage, KnowledgeGraphEngine())
        fresh.ensureLoadedReadOnly()
        assertTrue(storage.values.isEmpty())
        fresh.setEnabled(true)
        fresh.saveManual("I prefer Kotlin")
        val restored = FactVaultRepository(storage, KnowledgeGraphEngine())
        val saved = storage.values.mapValues { it.value.toList() }
        restored.ensureLoadedReadOnly()
        val snapshot = restored.state.value
        assertTrue(restored.recallReadOnly("What language do I prefer?", 1, isLocal = true).facts.isNotEmpty())
        assertEquals(snapshot, restored.state.value)
        assertEquals(saved, storage.values.mapValues { it.value.toList() })
        restored.recallReadOnly("I prefer Java", 1, isLocal = true)
        assertEquals(snapshot, restored.state.value)
    }

    @Test
    fun `enrichment preflight rejects disabled learning assistant and question candidates`() = runBlocking {
        val repository = FactVaultRepository(MemoryVault(), KnowledgeGraphEngine())
        repository.setEnabled(true)
        val message = dev.chungjungsoo.gptmobile.data.database.entity.MessageV2(id = 1, chatId = 1, content = "I prefer Kotlin", platformType = null)
        assertTrue(repository.canEnrich(message))
        assertFalse(repository.canEnrich(message.copy(platformType = "assistant")))
        assertFalse(repository.canEnrich(message.copy(content = "What is Kotlin?")))
        assertFalse(repository.canEnrich(message.copy(content = "Do not remember that I prefer Kotlin")))
        repository.updateSettings(FactVaultSettings(localModelLearning = false))
        assertFalse(repository.canEnrich(message))
        repository.updateSettings(FactVaultSettings())
        repository.setEnabled(false)
        assertFalse(repository.canEnrich(message))
    }

    @Test
    fun `recall bookkeeping can change but content privacy and revisions cannot`() {
        val original = VaultFact("id", MemoryLearning.observation("I prefer Kotlin"))
        assertTrue(original.copy(occurrences = 2, lastSeenMillis = 500).hasSameRecallContent(original))
        assertFalse(original.copy(revision = 2).hasSameRecallContent(original))
        assertFalse(original.copy(localOnly = true).hasSameRecallContent(original))
        assertFalse(original.copy(scope = "project").hasSameRecallContent(original))
        assertFalse(original.copy(enabled = false).hasSameRecallContent(original))
        assertFalse(original.copy(fact = MemoryLearning.observation("I prefer Java")).hasSameRecallContent(original))
    }

    @Test
    fun `editing preserves reference identity and advances revision after reload`() = runBlocking {
        val storage = MemoryVault()
        val repository = FactVaultRepository(storage, KnowledgeGraphEngine())
        repository.saveManual("I use Blender")
        val original = repository.state.value.facts.single()
        repository.saveManual("I use Maya", original.id)
        val restored = FactVaultRepository(storage, KnowledgeGraphEngine())
        restored.load()
        val edited = restored.state.value.facts.single()
        assertEquals(original.id, edited.id)
        assertEquals(2, edited.revision)
        assertEquals("I use Maya", edited.fact.target.name)
        assertEquals(listOf("I use Blender"), edited.previousValues)
    }

    @Test
    fun `editing a deleted record fails instead of resurrecting it`() = runBlocking {
        val repository = FactVaultRepository(MemoryVault(), KnowledgeGraphEngine())
        repository.saveManual("A useful fact")
        val id = repository.state.value.facts.single().id
        repository.deleteFact(id)
        var rejected = false
        try {
            repository.saveManual("A changed fact", id)
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        assertTrue(rejected)
        assertTrue(repository.state.value.facts.isEmpty())
    }

    @Test
    fun `accepted suggestions become disabled records without returning to review`() = runBlocking {
        val repository = FactVaultRepository(MemoryVault(), KnowledgeGraphEngine())
        repository.setEnabled(true)
        repository.updateSettings(FactVaultSettings(reviewBeforeRecall = true))
        repository.prepareTurn("I prefer Kotlin", 1, 1, isLocal = true)
        val suggestion = repository.state.value.facts.single()
        assertTrue(suggestion.awaitingReview)
        repository.setFactEnabled(suggestion.id, true)
        assertFalse(repository.state.value.facts.single().awaitingReview)
        repository.setFactEnabled(suggestion.id, false)
        assertFalse(repository.state.value.facts.single().awaitingReview)
        assertFalse(repository.state.value.facts.single().enabled)
    }

    @Test
    fun `new capture recall and connected memory controls persist with normalized budgets`() = runBlocking {
        val storage = MemoryVault()
        val repository = FactVaultRepository(storage, KnowledgeGraphEngine())
        repository.updateSettings(FactVaultSettings(localModelLearning = false, rotateAutomaticFacts = false, maxCapturePerMessage = 100, recallTokens = 1, maxRecall = 30, externalRecallEnabled = true, externalMemoryConnections = setOf("memory-server"), externalMemoryScopes = mapOf("memory-server" to "personal-space")))
        val restored = FactVaultRepository(storage, KnowledgeGraphEngine())
        restored.load()
        val settings = restored.state.value.settings
        assertFalse(settings.localModelLearning)
        assertFalse(settings.rotateAutomaticFacts)
        assertEquals(16, settings.maxCapturePerMessage)
        assertEquals(128, settings.recallTokens)
        assertEquals(30, settings.maxRecall)
        assertTrue(settings.externalRecallEnabled)
        assertEquals(setOf("memory-server"), settings.externalMemoryConnections)
        assertEquals("personal-space", settings.externalMemoryScopes["memory-server"])
    }

    @Test
    fun `sensitivity persists and changes capture without removing saved facts`() = runBlocking {
        val storage = MemoryVault()
        val repository = FactVaultRepository(storage, KnowledgeGraphEngine())
        repository.load()
        repository.updateSettings(repository.state.value.settings.copy(captureSensitivity = 0))
        repository.prepareTurn("I prefer Kotlin. I am learning Blender. I want a new workstation.", 1, 1, isLocal = true)
        assertTrue(repository.state.value.facts.isEmpty())
        repository.updateSettings(repository.state.value.settings.copy(captureSensitivity = 50))
        repository.prepareTurn("I prefer Kotlin. I am learning Blender. I want a new workstation.", 1, 2, isLocal = true)
        assertEquals(setOf("PREFERS", "WORKING_ON"), repository.state.value.facts.map { it.fact.relation.relationType }.toSet())
        repository.updateSettings(repository.state.value.settings.copy(captureSensitivity = 100, reviewBeforeRecall = true))
        repository.prepareTurn("I am learning Blender. I want a new workstation. Do I need a car? I do not want a boat.", 1, 3, isLocal = true)
        assertEquals(3, repository.state.value.facts.size)
        assertEquals(1, repository.state.value.facts.count { !it.enabled })
        val restored = FactVaultRepository(storage, KnowledgeGraphEngine())
        restored.load()
        assertEquals(100, restored.state.value.settings.captureSensitivity)
        restored.updateSettings(restored.state.value.settings.copy(captureSensitivity = 0))
        assertEquals(3, restored.state.value.facts.size)
    }

    @Test
    fun `large memory shards survive reload and failed manifest publish keeps the old snapshot`() = runBlocking {
        val storage = MemoryVault()
        val repository = FactVaultRepository(storage, KnowledgeGraphEngine())
        repository.load()
        repeat(70) { repository.saveManual("Memory $it " + "a".repeat(890)) }
        assertTrue(storage.values.keys.any { it.startsWith("memory-part-") })
        assertTrue(storage.values.values.all { it.size <= 64 * 1024 })
        val restored = FactVaultRepository(storage, KnowledgeGraphEngine())
        restored.load()
        assertEquals(70, restored.state.value.facts.size)
        val before = storage.values.keys.toSet()
        storage.failManifest = true
        assertTrue(runCatching { restored.saveManual("New memory") }.isFailure)
        assertEquals(before, storage.values.keys)
        storage.failManifest = false
        restored.load()
        assertEquals(70, restored.state.value.facts.size)
    }

    @Test
    fun `memory tools only store user quotes and honor review cloud and tombstone controls`() = runBlocking {
        val storage = MemoryVault()
        val repository = FactVaultRepository(storage, KnowledgeGraphEngine())
        repository.load()
        repository.updateSettings(repository.state.value.settings.copy(reviewBeforeRecall = true, allowCloudRecall = false))
        val message = dev.chungjungsoo.gptmobile.data.database.entity.MessageV2(id = 11, chatId = 7, content = "Remember that I am allergic to peanuts", platformType = null)
        val id = repository.rememberUserText("I am allergic to peanuts", message)
        assertTrue(repository.visibleFacts(7, true).isEmpty())
        assertTrue(runCatching { repository.rememberUserText("I am allergic to shellfish", message) }.isFailure)
        repository.setFactEnabled(id, true)
        repository.pin(id, true)
        val restored = FactVaultRepository(storage, KnowledgeGraphEngine())
        assertEquals(1, restored.visibleFacts(7, true).size)
        assertTrue(restored.state.value.facts.single().pinned)
        assertTrue(restored.visibleFacts(7, false).isEmpty())
        restored.deleteFact(id)
        assertTrue(runCatching { restored.rememberUserText("I am allergic to peanuts", message) }.isFailure)
        assertTrue(restored.state.value.facts.isEmpty())
    }

    @Test
    fun `same fact has independent identity and forgetting in each project`() = runBlocking {
        val repository = FactVaultRepository(MemoryVault(), KnowledgeGraphEngine())
        repository.prepareTurn("I prefer Kotlin", 1, 1, scope = "project:one", isLocal = true)
        repository.prepareTurn("I prefer Kotlin", 2, 2, scope = "project:two", isLocal = true)
        assertEquals(2, repository.state.value.facts.size)
        repository.deleteFact(repository.state.value.facts.first { it.scope == "project:one" }.id)
        repository.prepareTurn("I prefer Kotlin", 1, 3, scope = "project:one", isLocal = true)
        assertEquals(1, repository.state.value.facts.size)
        assertTrue(repository.prepareTurn("Kotlin", 1, 4, capture = false, scope = "project:one", isLocal = true).facts.isEmpty())
        assertEquals(1, repository.prepareTurn("Kotlin", 2, 4, capture = false, scope = "project:two", isLocal = true).facts.size)
    }

    @Test
    fun `cloud and chat scope are enforced after settings reload`() = runBlocking {
        val storage = MemoryVault()
        val repository = FactVaultRepository(storage, KnowledgeGraphEngine())
        repository.setEnabled(true)
        repository.prepareTurn("I prefer Kotlin", 1, 1, isLocal = true)
        repository.updateSettings(FactVaultSettings(allowCloudRecall = false, sameChatOnly = true))
        val restored = FactVaultRepository(storage, KnowledgeGraphEngine())
        assertTrue(restored.prepareTurn("Kotlin", 1, 2).facts.isEmpty())
        assertTrue(restored.prepareTurn("Kotlin", 2, 2, isLocal = true).facts.isEmpty())
        assertEquals(1, restored.prepareTurn("Kotlin", 1, 2, isLocal = true).facts.size)
    }

    @Test
    fun `learning and recall switches work independently`() = runBlocking {
        val repository = FactVaultRepository(MemoryVault(), KnowledgeGraphEngine())
        repository.setEnabled(true)
        repository.updateSettings(FactVaultSettings(recallEnabled = false))
        repository.prepareTurn("I prefer Kotlin", 1, 1, isLocal = true)
        assertTrue(repository.prepareTurn("Kotlin", 1, 2, isLocal = true).facts.isEmpty())
        repository.updateSettings(FactVaultSettings(learningEnabled = false))
        repository.prepareTurn("I prefer Java", 1, 3, isLocal = true)
        assertEquals(1, repository.state.value.facts.size)
        assertEquals(1, repository.prepareTurn("Kotlin", 1, 4, isLocal = true).facts.size)
    }

    @Test
    fun `review requirement prevents new facts being recalled before approval`() = runBlocking {
        val repository = FactVaultRepository(MemoryVault(), KnowledgeGraphEngine())
        repository.setEnabled(true)
        repository.updateSettings(FactVaultSettings(reviewBeforeRecall = true, maxRecall = 1))
        repository.prepareTurn("I prefer Kotlin", 1, 1, isLocal = true)
        assertTrue(repository.prepareTurn("Kotlin", 1, 2, isLocal = true).facts.isEmpty())
        val fact = repository.state.value.facts.single()
        assertTrue(fact.savedAtMillis > 0)
        assertFalse(fact.enabled)
        repository.setFactEnabled(fact.id, true)
        assertEquals(1, repository.prepareTurn("Kotlin", 1, 3, isLocal = true).facts.size)
    }

    @Test
    fun `expired dated facts are removed without expiring legacy facts`() = runBlocking {
        val storage = MemoryVault()
        val repository = FactVaultRepository(storage, KnowledgeGraphEngine())
        repository.setEnabled(true)
        repository.prepareTurn("I prefer Kotlin\nI prefer Java", 1, 1, isLocal = true)
        val old = repository.state.value.copy(
            settings = FactVaultSettings(retentionDays = 30),
            facts = repository.state.value.facts.mapIndexed { i, fact ->
                val timestamp = if (i == 0) 1L else 0L
                fact.copy(savedAtMillis = timestamp, lastSeenMillis = timestamp)
            }
        )
        storage.values[FactVaultRepository.VAULT_REFERENCE] = kotlinx.serialization.json.Json.encodeToString(FactVaultSnapshot.serializer(), old).encodeToByteArray()
        repository.prepareTurn("What do I prefer?", 1, 2, isLocal = true)
        assertEquals(1, repository.state.value.facts.size)
        assertEquals(0L, repository.state.value.facts.single().savedAtMillis)
    }

    @Test
    fun `same turn exclusions do not consume the recall limit`() = runBlocking {
        val repository = FactVaultRepository(MemoryVault(), KnowledgeGraphEngine())
        repository.setEnabled(true)
        repository.prepareTurn((1..5).joinToString("\n") { "I prefer Item$it" }, 1, 1, isLocal = true)
        repository.prepareTurn("I prefer Kotlin", 1, 2, isLocal = true)
        val recall = repository.prepareTurn("What are my preferences?", 1, 1, isLocal = true)
        assertEquals(listOf("Kotlin"), recall.facts.map { it.fact.target.name })
    }

    @Test
    fun `clear recovers an unreadable vault`() = runBlocking {
        val storage = MemoryVault()
        storage.values[FactVaultRepository.VAULT_REFERENCE] = "broken json".encodeToByteArray()
        val repository = FactVaultRepository(storage, KnowledgeGraphEngine())
        assertTrue(runCatching { repository.load() }.isFailure)
        repository.clear()
        repository.load()
        assertTrue(repository.state.value.facts.isEmpty())
        assertFalse(repository.state.value.enabled)
    }

    @Test
    fun `specific recall is not crowded out by unrelated personal facts`() = runBlocking {
        val repository = FactVaultRepository(MemoryVault(), KnowledgeGraphEngine())
        repository.setEnabled(true)
        repository.prepareTurn((1..6).joinToString("\n") { "I prefer Item$it" }, 1, 1, isLocal = true)
        repository.prepareTurn("I prefer Kotlin", 1, 2, isLocal = true)
        val recall = repository.prepareTurn("Help me with Kotlin", 1, 3, isLocal = true)
        assertEquals(listOf("Kotlin"), recall.facts.map { it.fact.target.name })
        assertTrue(repository.prepareTurn("Tell me the weather", 1, 4, isLocal = true).facts.isEmpty())
    }

    @Test
    fun `questions negation and quoted statements are not learned as facts`() = runBlocking {
        val repository = FactVaultRepository(MemoryVault(), KnowledgeGraphEngine())
        repository.setEnabled(true)
        for (text in listOf("Do I prefer Kotlin?", "I do not like Kotlin", "I don't like Kotlin", "Someone said I prefer Kotlin", "My friend claims I prefer Kotlin", "\"I prefer Kotlin\"")) {
            repository.prepareTurn(text, 1, 1, isLocal = true)
        }
        assertTrue(repository.state.value.facts.isEmpty())
        repository.prepareTurn("I prefer Kotlin", 1, 2, isLocal = true)
        assertEquals(1, repository.state.value.facts.size)
    }

    @Test
    fun `multiword location correction preserves old value until approval`() = runBlocking {
        val repository = FactVaultRepository(MemoryVault(), KnowledgeGraphEngine())
        repository.setEnabled(true)
        repository.prepareTurn("I live in New York", 1, 1, isLocal = true)
        assertTrue(repository.state.value.facts.any { it.fact.target.name == "New York" })
        repository.prepareTurn("I live in San Francisco", 1, 2, isLocal = true)
        val proposal = repository.state.value.facts.single { it.fact.target.name == "San Francisco" }
        assertFalse(proposal.enabled)
        assertTrue(repository.state.value.facts.single { it.fact.target.name == "New York" }.enabled)
        assertTrue(proposal.pendingReplacements.isNotEmpty())
        repository.setFactEnabled(proposal.id, true)
        assertTrue(repository.state.value.facts.any { it.fact.target.name == "San Francisco" && it.enabled })
        assertFalse(repository.state.value.facts.any { it.fact.target.name == "New York" && it.enabled })
    }

    @Test
    fun `pending conflict survives process restart and cannot overwrite a changed original`() = runBlocking {
        val storage = MemoryVault()
        val repository = FactVaultRepository(storage, KnowledgeGraphEngine())
        repository.setEnabled(true)
        repository.prepareTurn("I live in Toronto", 1, 1, isLocal = true)
        repository.prepareTurn("I live in Montreal", 1, 2, isLocal = true)
        val original = repository.state.value.facts.single { it.enabled }
        val proposal = repository.state.value.facts.single { !it.enabled }
        val restarted = FactVaultRepository(storage, KnowledgeGraphEngine())
        restarted.load()
        assertEquals(proposal.pendingReplacements, restarted.state.value.facts.single { it.id == proposal.id }.pendingReplacements)
        restarted.pin(original.id, true)
        var rejected = false
        try {
            restarted.setFactEnabled(proposal.id, true)
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        assertTrue(rejected)
        assertTrue(restarted.state.value.facts.single { it.id == original.id }.enabled)
        assertFalse(restarted.state.value.facts.single { it.id == proposal.id }.enabled)
    }

    @Test
    fun `keep both requires distinct validity before enabling contradictions`() = runBlocking {
        val repository = FactVaultRepository(MemoryVault(), KnowledgeGraphEngine())
        repository.setEnabled(true)
        repository.prepareTurn("I prefer coffee", 1, 1, isLocal = true)
        repository.prepareTurn("I avoid coffee", 1, 2, isLocal = true)
        assertTrue(runCatching { repository.keepBoth(repository.state.value.facts.single { !it.enabled }.id) }.isFailure)
        assertEquals(1, repository.state.value.facts.count { it.enabled && it.supersededBy == null })
    }

    @Test
    fun `native graph writes stay grounded in the current user message`() = runBlocking {
        val repository = FactVaultRepository(MemoryVault(), KnowledgeGraphEngine())
        repository.setEnabled(true)
        val message = dev.chungjungsoo.gptmobile.data.database.entity.MessageV2(
            id = 77,
            chatId = 12,
            content = "I own a Pixel 8 and prefer concise answers",
            platformType = null
        )

        val relationId = repository.rememberGraphFact(
            entityName = "User",
            entityType = "PERSON",
            relationType = "OWNS",
            targetName = "Pixel 8",
            targetType = "DEVICE",
            message = message
        )
        val observationId = repository.rememberGraphFact(
            entityName = "User",
            entityType = "PERSON",
            relationType = "OBSERVATION",
            targetName = "prefer concise answers",
            targetType = "OBSERVATION",
            message = message
        )

        assertTrue(repository.state.value.facts.any { it.id == relationId && it.fact.relation.relationType == "OWNS" })
        assertTrue(repository.state.value.facts.any { it.id == observationId && it.fact.target.name == "prefer concise answers" })
        assertTrue(
            runCatching {
                repository.rememberGraphFact("User", "PERSON", "OWNS", "MacBook", "DEVICE", message)
            }.isFailure
        )
    }

    private class MemoryVault : SecretVault {
        val values = mutableMapOf<String, ByteArray>()
        var failWrites = false
        var failManifest = false
        override suspend fun put(secretRef: String, secret: ByteArray) {
            check(!failWrites && !(failManifest && secretRef == FactVaultRepository.VAULT_REFERENCE)) { "Storage unavailable" }
            check(secret.size <= 64 * 1024) { "Oversize secret" }
            values[secretRef] = secret.copyOf()
        }
        override suspend fun read(secretRef: String) = values[secretRef]?.copyOf()
        override suspend fun delete(secretRef: String) {
            values.remove(secretRef)
        }
    }

    @Test
    fun `default learning persists through vault reload`() = runBlocking {
        val storage = MemoryVault()
        val repository = FactVaultRepository(storage, KnowledgeGraphEngine())
        assertTrue(repository.prepareTurn("I prefer Kotlin", 1, 1, isLocal = true).facts.isEmpty())
        assertEquals(1, repository.state.value.facts.size)
        repository.setEnabled(true)
        assertTrue(repository.prepareTurn("I prefer Kotlin", 1, 1, isLocal = true).facts.isEmpty())
        val restored = FactVaultRepository(storage, KnowledgeGraphEngine())
        val recalled = restored.prepareTurn("Help me with Kotlin", 2, 2, isLocal = true)
        assertEquals(1, recalled.facts.size)
        assertEquals("User", recalled.facts.single().fact.entity.name)
        assertTrue(recalled.prefix().contains("Kotlin"))
        assertEquals("User preference", recalled.references.single().label)
        assertFalse(recalled.references.toString().contains("Kotlin"))
    }

    @Test
    fun `disabled and deleted facts stay excluded across retries`() = runBlocking {
        val repository = FactVaultRepository(MemoryVault(), KnowledgeGraphEngine())
        repository.setEnabled(true)
        repository.prepareTurn("I prefer Kotlin", 1, 1, isLocal = true)
        val id = repository.state.value.facts.single().id
        repository.setFactEnabled(id, false)
        repository.prepareTurn("I prefer Kotlin", 1, 1, isLocal = true)
        assertTrue(repository.prepareTurn("Kotlin", 1, 2, isLocal = true).facts.isEmpty())
        assertFalse(repository.state.value.facts.single().enabled)
        repository.setFactEnabled(id, true)
        assertEquals(1, repository.prepareTurn("What are my preferences?", 1, 3, isLocal = true).facts.size)
        repository.deleteFact(id)
        repository.prepareTurn("I prefer Kotlin", 1, 1, isLocal = true)
        assertTrue(repository.state.value.facts.isEmpty())
        assertTrue(repository.prepareTurn("Kotlin", 1, 4, isLocal = true).facts.isEmpty())
    }

    @Test
    fun `parallel profiles do not recall facts learned in the same turn`() = runBlocking {
        val repository = FactVaultRepository(MemoryVault(), KnowledgeGraphEngine())
        repository.setEnabled(true)
        val recalls = (1..8).map { async { repository.prepareTurn("I prefer Kotlin", 5, 8, isLocal = true) } }.awaitAll()
        assertTrue(recalls.all { it.facts.isEmpty() })
        assertEquals(1, repository.state.value.facts.size)
        assertEquals(1, repository.prepareTurn("Kotlin", 5, 9, isLocal = true).facts.size)
        assertTrue(repository.prepareTurn("Weather in Paris", 5, 10, isLocal = true).facts.isEmpty())
    }

    @Test
    fun `turn reload observes restored vault and clear disables learning`() = runBlocking {
        val storage = MemoryVault()
        val repository = FactVaultRepository(storage, KnowledgeGraphEngine())
        repository.setEnabled(true)
        repository.prepareTurn("I prefer Kotlin", 1, 1, isLocal = true)
        storage.values.clear()
        assertTrue(repository.prepareTurn("Kotlin", 1, 2, isLocal = true).facts.isEmpty())
        assertFalse(repository.state.value.enabled)
        repository.setEnabled(true)
        repository.prepareTurn("I use Android", 1, 3, isLocal = true)
        repository.clear()
        repository.prepareTurn("I use Android", 1, 3, isLocal = true)
        assertTrue(repository.state.value.facts.isEmpty())
        assertFalse(repository.state.value.enabled)
    }

    @Test
    fun `failed storage mutation preserves the last saved state`() = runBlocking {
        val storage = MemoryVault()
        val repository = FactVaultRepository(storage, KnowledgeGraphEngine())
        repository.setEnabled(true)
        repository.prepareTurn("I prefer Kotlin", 1, 1, isLocal = true)
        storage.failWrites = true
        var failed = false
        try {
            repository.deleteFact(repository.state.value.facts.single().id)
        } catch (_: IllegalStateException) {
            failed = true
        }
        assertTrue(failed)
        assertEquals(1, repository.state.value.facts.size)
        assertEquals(1, repository.prepareTurn("Kotlin", 1, 2, capture = false, isLocal = true).facts.size)
    }

    @Test
    fun `recall and storage remain bounded`() = runBlocking {
        val repository = FactVaultRepository(MemoryVault(), KnowledgeGraphEngine())
        repository.setEnabled(true)
        repository.updateSettings(repository.state.value.settings.copy(maxFacts = 64))
        (1..80).chunked(8).forEachIndexed { index, items ->
            repository.prepareTurn(items.joinToString("\n") { "I prefer Item$it" }, 1, index + 1, isLocal = true)
        }
        assertEquals(64, repository.state.value.facts.size)
        assertEquals(12, repository.prepareTurn("What do I prefer?", 1, 2, isLocal = true).facts.size)
        repository.setEnabled(false)
        assertTrue(repository.prepareTurn("What do I prefer?", 1, 3, capture = false, isLocal = true).facts.isEmpty())
        assertEquals(64, repository.state.value.facts.size)
    }

    @Test
    fun `new vault defaults on but saved legacy off and explicit off survive reload`() = runBlocking {
        val storage = MemoryVault()
        val fresh = FactVaultRepository(storage, KnowledgeGraphEngine())
        fresh.load()
        assertTrue(fresh.state.value.enabled)
        fresh.load()
        assertTrue(fresh.state.value.enabled)
        fresh.setEnabled(false)
        val restored = FactVaultRepository(storage, KnowledgeGraphEngine())
        restored.load()
        assertFalse(restored.state.value.enabled)
        storage.values[FactVaultRepository.VAULT_REFERENCE] = "{}".encodeToByteArray()
        restored.load()
        assertFalse(restored.state.value.enabled)
    }

    @Test
    fun `recall tool never learns model provided queries`() = runBlocking {
        val repository = FactVaultRepository(MemoryVault(), KnowledgeGraphEngine())
        repository.prepareTurn("I prefer Kotlin", 1, 1, isLocal = true)
        repository.prepareTurn("I prefer Java", 1, 2, capture = false, isLocal = true)
        assertEquals(listOf("Kotlin"), repository.state.value.facts.map { it.fact.target.name })
    }
}
