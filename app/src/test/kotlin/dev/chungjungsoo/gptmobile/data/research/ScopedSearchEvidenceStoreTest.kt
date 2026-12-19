package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.security.SecretVault
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScopedSearchEvidenceStoreTest {
    private class Vault : SecretVault {
        private val values = mutableMapOf<String, ByteArray>()
        override suspend fun put(secretRef: String, secret: ByteArray) {
            values[secretRef] = secret.copyOf()
        }
        override suspend fun read(secretRef: String) = values[secretRef]?.copyOf()
        override suspend fun delete(secretRef: String) {
            values.remove(secretRef)
        }
    }

    @Test fun restartFreshnessAuthorizationAndDeletion() = runBlocking {
        val vault = Vault()
        val store = ScopedSearchEvidenceStore(vault)
        val entry = ScopedSearchEvidenceStore.Entry(
            "key",
            System.currentTimeMillis(),
            listOf(buildJsonObject { put("url", "https://example.org/a") }),
            2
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

    @Test fun restrictiveReplacementInvalidatesOnlyItsOwnKey() = runBlocking {
        val vault = Vault()
        val store = ScopedSearchEvidenceStore(vault)
        val entry = ScopedSearchEvidenceStore.Entry(
            "one",
            System.currentTimeMillis(),
            listOf(buildJsonObject { put("url", "https://example.org/a") }),
            1
        )
        store.save(7, entry) { true }
        store.save(7, entry.copy(key = "two")) { true }
        store.save(7, entry.copy(sources = listOf(buildJsonObject { put("Cache-Control", "no-store") }))) { true }
        val restarted = ScopedSearchEvidenceStore(vault)
        assertNull(restarted.read(7, "one", 30_000) { true })
        assertEquals(entry.copy(key = "two"), restarted.read(7, "two", 30_000) { true })
    }

    @Test fun revokedAuthorityCannotPersistOrRead() = runBlocking {
        val store = ScopedSearchEvidenceStore(Vault())
        val entry = ScopedSearchEvidenceStore.Entry("key", System.currentTimeMillis(), emptyList(), 0)
        store.save(1, entry) { false }
        assertNull(store.read(1, "key", 30_000) { true })
    }

    private val topic = "ceramic turbine manufacturing"
    private val origin = UniversalEvidenceMemory.Owner(7, 12, "instant", "source-revision")
    private val recipient = UniversalEvidenceMemory.Owner(8, 21, "gateway", "target-revision")
    private val write = UniversalEvidenceMemory.Access(origin, "project:7:web-safe") { true }
    private val read = UniversalEvidenceMemory.Access(recipient, write.scope) { true }

    private fun entry(at: Long = System.currentTimeMillis(), date: String = "", extra: String = "") =
        ScopedSearchEvidenceStore.Entry(
            "per-conversation-key",
            at,
            listOf("first", "second").mapIndexed { index, publisher ->
                buildJsonObject {
                    put("url", "https://$publisher.example/report")
                    put("title", "Ceramic turbine manufacturing")
                    put("snippet", if (index == 0) "Ceramic turbine manufacturing uses controlled sintering and precision finishing processes.$extra" else "Ceramic turbine manufacturing requires specialized tooling and temperature monitoring during production.")
                    if (date.isNotBlank()) put("publishedDate", date)
                    put("debug", "unrelated tool details")
                }
            },
            2
        )

    @Test fun equivalentRequestsSharePublicCitationsAcrossProfilesAndRestarts() = runBlocking {
        val vault = Vault()
        val entry = entry()
        ScopedSearchEvidenceStore(vault).shared.save(write, "Please search the web for $topic", entry)
        val store = ScopedSearchEvidenceStore(vault)
        val replay = requireNotNull(store.shared.read(read, "What is $topic?"))
        assertEquals(entry.capturedAt, replay.capturedAt)
        assertEquals(origin, replay.owner)
        assertEquals(entry.sources.map { it["url"] }, replay.sources.map { it["url"] })
        assertEquals(entry.sources.map { it["snippet"] }, replay.sources.map { it["snippet"] })
        assertTrue(replay.sources.all { it.keys == setOf("url", "title", "snippet") })
        assertEquals(2, replay.dispatches)
        assertTrue(store.shared.valid(read, replay))
        val wrongProject = UniversalEvidenceMemory.Access(recipient, "different-project") { true }
        assertNull(store.shared.read(wrongProject, topic))
        assertFalse(store.shared.valid(wrongProject, replay))
        assertNull(store.shared.read(UniversalEvidenceMemory.Access(recipient, write.scope) { it != origin }, topic))
        assertNull(store.shared.read(UniversalEvidenceMemory.Access(recipient, write.scope) { it != recipient }, topic))
        store.forgetChat(origin.chatId)
        assertFalse(store.shared.valid(read, replay))
        assertNull(ScopedSearchEvidenceStore(vault).shared.read(read, topic))
    }

    @Test fun changedMeaningSecretsAndVolatileRequestsDoNotHitTheSemanticIndex() {
        assertEquals(topic, UniversalEvidenceMemory.topic("Look up $topic"))
        assertEquals(topic, UniversalEvidenceMemory.topic("Explain $topic?"))
        assertNotEquals(UniversalEvidenceMemory.topic("Mars influences Venus"), UniversalEvidenceMemory.topic("Venus influences Mars"))
        assertNotEquals(UniversalEvidenceMemory.topic("$topic 2024"), UniversalEvidenceMemory.topic("$topic 2025"))
        assertNotEquals(UniversalEvidenceMemory.topic("not $topic"), UniversalEvidenceMemory.topic(topic))
        assertNotEquals(UniversalEvidenceMemory.topic("Java syntax"), UniversalEvidenceMemory.topic("java syntax"))
        listOf("Latest $topic", "Verify $topic", "my $topic", "nearby places", "stock prices", "private research summary", "forecast for Toronto", "Weather today", "api key request", "a@example.com", "review the attached file").forEach {
            assertNull(it, UniversalEvidenceMemory.topic(it))
        }
        assertTrue(UniversalEvidenceMemory.mustRefresh("What is the current weather?"))
    }

    @Test fun staleDatesClockReversalAndRevocationAfterQueueingDenyReplay() = runBlocking {
        val vault = Vault()
        val captured = java.time.Instant.parse("2026-12-19T10:00:00Z").toEpochMilli()
        var now = captured
        val memory = UniversalEvidenceMemory(vault, kotlinx.coroutines.sync.Mutex(), emptySet()) { now }
        listOf("2023-12-19", "2027-01-01", "unknown", "2026-12-19T15:00:00Z").forEach { date ->
            memory.save(write, topic, entry(captured, date))
            assertNull(date, memory.read(read, topic))
        }
        memory.save(write, topic, entry(captured, "2026-12-01"))
        val lease = requireNotNull(memory.read(read, topic))
        assertFalse(memory.valid(UniversalEvidenceMemory.Access(recipient, write.scope) { it != origin }, lease))
        now = captured - 1
        assertNull(memory.read(read, topic))
        now = captured + UniversalEvidenceMemory.TTL_MILLIS
        assertNull(memory.read(read, topic))
        assertFalse(memory.valid(read, lease))
    }

    @Test fun restrictiveHeadersSensitiveUrlsAndDisputedNumbersInvalidatePriorResults() = runBlocking {
        val memory = ScopedSearchEvidenceStore(Vault()).shared
        val clean = entry()
        val disputed = clean.sources.mapIndexed { index, source ->
            kotlinx.serialization.json.JsonObject(source + ("snippet" to kotlinx.serialization.json.JsonPrimitive("Ceramic turbine manufacturing reduced energy consumption by ${index + 1} percent in controlled laboratory tests.")))
        }
        for (bad in listOf(
            clean.copy(sources = disputed),
            entry(extra = " Contact a@example.org."),
            entry(extra = " A correction was published."),
            *listOf("url" to "https://127.0.0.1/private", "url" to "https://host.example/report?token=a", "url" to "https://host.local/report", "Cache-Control" to "no-store").map { (key, value) ->
                clean.copy(sources = clean.sources.map { source -> kotlinx.serialization.json.JsonObject(source + (key to kotlinx.serialization.json.JsonPrimitive(value))) })
            }.toTypedArray()
        )) {
            memory.save(write, topic, clean)
            assertTrue(memory.read(read, topic) != null)
            memory.save(write, topic, bad)
            assertNull(memory.read(read, topic))
        }
    }

    @Test fun noOptInNoReadAndErasureRemovesTheLease() = runBlocking {
        val vault = Vault()
        val memory = ScopedSearchEvidenceStore(vault).shared
        memory.save(UniversalEvidenceMemory.Access(origin, write.scope) { false }, topic, entry())
        assertNull(memory.read(read, topic))
        memory.save(write, topic, entry())
        val lease = requireNotNull(memory.read(read, topic))
        memory.clear()
        assertFalse(memory.valid(read, lease))
        assertNull(ScopedSearchEvidenceStore(vault).shared.read(read, topic))
    }

    @Test fun anOlderWriteCannotReplaceNewerEvidenceAndNoReadRenewsItsClock() = runBlocking {
        val vault = Vault()
        val store = ScopedSearchEvidenceStore(vault)
        val next = entry()
        store.shared.save(write, topic, next)
        store.shared.save(read, topic, next.copy(capturedAt = next.capturedAt - 1))
        repeat(3) {
            val row = requireNotNull(store.shared.read(read, "Explain $topic"))
            assertEquals(origin, row.owner)
            assertEquals(next.capturedAt, row.capturedAt)
        }
        assertNull(store.shared.read(read, "Explain сeramic turbine manufacturing")) // Cyrillic initial
        assertNull(store.shared.read(read, "$topic safety"))
        store.shared.invalidate(read, "Tell me about $topic")
        assertNull(ScopedSearchEvidenceStore(vault).shared.read(write, topic))
    }

    @Test fun replacingOversizedOrExpiredLocalRowsRetiresOnlyTheMatchingSnapshot() = runBlocking {
        val store = ScopedSearchEvidenceStore(Vault())
        val fresh = entry()
        val other = fresh.copy(key = "other")
        store.save(7, fresh) { true }
        store.save(7, other) { true }
        store.save(7, fresh.copy(sources = listOf(buildJsonObject { put("snippet", "x".repeat(61_000)) }))) { true }
        assertNull(store.read(7, fresh.key, 30_000) { true })
        assertEquals(other, store.read(7, other.key, 30_000) { true })
        store.save(7, other.copy(capturedAt = other.capturedAt - 300_001)) { true }
        assertNull(store.read(7, other.key, 30_000) { true })
    }
}
