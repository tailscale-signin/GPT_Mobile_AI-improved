package dev.chungjungsoo.gptmobile.data.workspace

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtectedCheckpointBodyStoreTest {
    private class Storage {
        val bodies = mutableMapOf<String, ByteArray>()
        val published = mutableSetOf<String>()
        var writes = 0
        var reads = 0
        var indexAvailable = true
        var afterRead: () -> Unit = {}
        var afterRevision: () -> Unit = {}
        val leases = ProtectedCheckpointBodyStore.Leases()
        fun store() = ProtectedCheckpointBodyStore(
            leases,
            read = { name ->
                reads++
                bodies[name]?.copyOf()
            },
            write = { name, bytes ->
                writes++
                bodies[name] = bytes.copyOf()
            },
            delete = { name ->
                bodies.remove(name)
                Unit
            },
            referenced = { _, name ->
                check(indexAvailable)
                name in published
            }
        )
        fun reader(cache: ProtectedCheckpointReadCache = ProtectedCheckpointReadCache()) = ProtectedCheckpointReader(
            cache,
            read = { name ->
                reads++
                bodies[name]?.copyOf().also { afterRead() }
            },
            revision = { name -> bodies[name]?.let(ProtectedCheckpointBodies::hash).also { afterRevision() } }
        )
        fun metadata(reference: String, source: JsonObject) = buildJsonObject {
            put("protectedChunks", JsonArray(listOf(JsonPrimitive(reference))))
            put("digest", ProtectedCheckpointBodies.hash(source.toString().encodeToByteArray()))
        }
    }

    @Test fun concurrentlyReservedBodySurvivesAbortedPublisherAndIsCollectedOnlyAfterLastOwnerLeaves() = runBlocking {
        val storage = Storage()
        val one = storage.store()
        val two = storage.store()
        val bytes = "shared immutable body".encodeToByteArray()
        val a = one.acquire(1, "github-evidence:task:current", bytes, 0)
        val b = two.acquire(1, "github-evidence:task:answer", bytes, 0)
        assertEquals(a, b)
        assertEquals(1, storage.writes)
        one.release(1, a) // First publication rejected; second writer still owns its in-flight body.
        one.prune(1, a)
        assertTrue(a in storage.bodies)
        storage.published += b
        two.release(1, b)
        one.prune(1, a)
        assertTrue(a in storage.bodies)
        storage.published -= b
        two.prune(1, b)
        assertFalse(a in storage.bodies)
    }

    @Test fun rejectionCannotDeleteAnotherPublishedOwnerAndUnavailableReferenceIndexFailsClosed() = runBlocking {
        val storage = Storage()
        val store = storage.store()
        val a = store.acquire(3, "github-evidence:task:current", byteArrayOf(1, 2), 0)
        storage.published += a
        store.release(3, a)
        val rejected = store.acquire(3, "github-evidence:task:answer", byteArrayOf(1, 2), 0)
        store.release(3, rejected)
        assertTrue(a in storage.bodies)
        storage.published.clear()
        storage.indexAvailable = false
        store.prune(3, a)
        assertTrue(a in storage.bodies)
        storage.indexAvailable = true
        store.prune(4, a) // Wrong chat cannot collect a body.
        assertTrue(a in storage.bodies)
        store.prune(3, a)
        assertFalse(a in storage.bodies)
    }

    @Test fun corruptBodyIsNotOverwrittenOrConvertedIntoAnIdempotentSuccess() = runBlocking {
        val storage = Storage()
        val store = storage.store()
        val original = "exact source".encodeToByteArray()
        val reference = store.acquire(2, "github-evidence:task:current", original, 0)
        storage.published += reference
        store.release(2, reference)
        storage.bodies[reference] = "corrupt".encodeToByteArray()
        assertTrue(runCatching { store.acquire(2, "github-evidence:task:answer", original, 0) }.isFailure)
        assertArrayEquals("corrupt".encodeToByteArray(), storage.bodies[reference])
        assertEquals(1, storage.writes)
    }

    @Test fun cancellationAfterVaultWriteReleasesOnlyUnpublishedBodies() = runBlocking {
        val storage = Storage()
        val store = ProtectedCheckpointBodyStore(
            storage.leases,
            read = { null },
            write = { name, bytes ->
                storage.bodies[name] = bytes.copyOf()
                throw CancellationException("cancel after IO")
            },
            delete = {
                storage.bodies.remove(it)
                Unit
            },
            referenced = { _, name -> name in storage.published }
        )
        assertTrue(runCatching { store.acquire(3, "record", byteArrayOf(1), 0) }.exceptionOrNull() is CancellationException)
        assertTrue(storage.bodies.isEmpty())
        assertTrue(storage.leases.references.isEmpty())
    }

    @Test fun legacyAndNormalizedManifestsReopenWhileChangedSourceMissingBodyAndScopeFailClosed() = runBlocking {
        val storage = Storage()
        val source = buildJsonObject {
            put("state", "PASS")
            put("text", "unicode π✓")
        }
        val legacy = "workspace-memory-7-281c7ef9-3288-42a6-989d-9994382ffb4a"
        storage.bodies[legacy] = source.toString().encodeToByteArray()
        val metadata = storage.metadata(legacy, source)
        assertEquals(source, storage.reader().read(7, "legacy", metadata) { true })
        assertNull(storage.reader().read(8, "legacy", metadata) { true })
        val reader = storage.reader()
        assertEquals(source, reader.read(7, "legacy", metadata) { true })
        val reads = storage.reads
        assertEquals(source, reader.read(7, "legacy", metadata) { true })
        assertEquals(reads, storage.reads)
        storage.bodies[legacy] = "{}".encodeToByteArray()
        assertNull(reader.read(7, "legacy", metadata) { true })
        storage.bodies.remove(legacy)
        assertNull(reader.read(7, "legacy", metadata) { true })
        val store = storage.store()
        val normalized = store.acquire(7, "github-evidence:task:current", source.toString().encodeToByteArray(), 0)
        storage.published += normalized
        store.release(7, normalized)
        val normalizedManifest = storage.metadata(normalized, source).let { legacy -> JsonObject(legacy - "protectedChunks" + mapOf("protectedBodyChunks" to legacy.getValue("protectedChunks"), "bodyFormat" to JsonPrimitive("CONTENT_ADDRESSED_SCOPED_V1"))) }
        assertNull(normalizedManifest["protectedChunks"]) // Older blind cleanup cannot delete shared bodies.
        assertEquals(source, storage.reader().read(7, "normalized", normalizedManifest) { true })
        assertNull(storage.reader().read(7, "normalized", JsonObject(normalizedManifest - "bodyFormat")) { true })
        assertNull(storage.reader().read(7, "normalized", JsonObject(normalizedManifest + ("protectedChunks" to metadata.getValue("protectedChunks")))) { true })
    }

    @Test fun revocationWhileCheckingACachedCiphertextRevisionCannotReturnPlaintext() = runBlocking {
        val storage = Storage()
        val source = buildJsonObject { put("state", "protected") }
        val ref = "workspace-memory-7-legacy"
        storage.bodies[ref] = source.toString().encodeToByteArray()
        val reader = storage.reader()
        val metadata = storage.metadata(ref, source)
        var authorized = true
        assertEquals(source, reader.read(7, "row", metadata) { authorized })
        var revisions = 0
        storage.afterRevision = { if (++revisions == 2) authorized = false }
        assertNull(reader.read(7, "row", metadata) { authorized })
    }

    @Test fun currentAuthorizationIsRecheckedAfterDecryptAndOnEveryCachedRead() = runBlocking {
        val storage = Storage()
        val source = buildJsonObject { put("secret", "protected source") }
        val ref = "workspace-memory-7-legacy"
        storage.bodies[ref] = source.toString().encodeToByteArray()
        val metadata = storage.metadata(ref, source)
        var authorized = true
        val reader = storage.reader()
        storage.afterRead = { authorized = false }
        assertNull(reader.read(7, "row", metadata) { authorized })
        authorized = true
        storage.afterRead = {}
        assertEquals(source, reader.read(7, "row", metadata) { authorized })
        authorized = false
        assertNull(reader.read(7, "row", metadata) { authorized })
    }

    @Test fun concurrentReadersHydrateOneGenerationWhileEveryCallerChecksCurrentAuthority() = runBlocking {
        val storage = Storage()
        val source = buildJsonObject { put("state", "protected") }
        val ref = "workspace-memory-7-generation"
        val bytes = source.toString().encodeToByteArray()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var reads = 0
        var cacheHits = 0
        val authorityChecks = IntArray(32)
        val reader = ProtectedCheckpointReader(
            ProtectedCheckpointReadCache(),
            read = {
                reads++
                entered.complete(Unit)
                release.await()
                bytes.copyOf()
            },
            revision = { ProtectedCheckpointBodies.hash(bytes) }
        )
        val metadata = storage.metadata(ref, source)
        val first = async {
            reader.read(7, "row", metadata, cacheHit = { cacheHits++ }) {
                authorityChecks[0]++
                true
            }
        }
        entered.await()
        val waiting = (1 until 32).map { caller ->
            async(start = CoroutineStart.UNDISPATCHED) {
                reader.read(7, "row", metadata, cacheHit = { cacheHits++ }) {
                    authorityChecks[caller]++
                    true
                }
            }
        }
        assertEquals(1, reads)
        release.complete(Unit)
        assertTrue((listOf(first) + waiting).awaitAll().all { it == source })
        assertEquals(1, reads)
        assertEquals(31, cacheHits)
        assertTrue(authorityChecks.all { it >= 2 })
    }

    @Test fun queuedReaderCannotInheritAnotherReadersAuthorization() = runBlocking {
        val storage = Storage()
        val source = buildJsonObject { put("state", "protected") }
        val ref = "workspace-memory-7-generation"
        val bytes = source.toString().encodeToByteArray()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var authorized = true
        var cacheHits = 0
        val reader = ProtectedCheckpointReader(
            ProtectedCheckpointReadCache(),
            read = {
                entered.complete(Unit)
                release.await()
                bytes.copyOf()
            },
            revision = { ProtectedCheckpointBodies.hash(bytes) }
        )
        val metadata = storage.metadata(ref, source)
        val owner = async { reader.read(7, "row", metadata) { true } }
        entered.await()
        val waiting = async(start = CoroutineStart.UNDISPATCHED) {
            reader.read(7, "row", metadata, cacheHit = { cacheHits++ }) { authorized }
        }
        authorized = false
        release.complete(Unit)
        assertEquals(source, owner.await())
        assertNull(waiting.await())
        assertEquals(0, cacheHits)
    }

    @Test fun cancelledHydrationReleasesWaitingReaderAndNeverPublishesPartialBody() = runBlocking {
        val storage = Storage()
        val source = buildJsonObject { put("state", "protected") }
        val ref = "workspace-memory-7-generation"
        val bytes = source.toString().encodeToByteArray()
        val entered = CompletableDeferred<Unit>()
        var reads = 0
        var cacheHits = 0
        val reader = ProtectedCheckpointReader(
            ProtectedCheckpointReadCache(),
            read = {
                if (++reads == 1) {
                    entered.complete(Unit)
                    awaitCancellation()
                }
                bytes.copyOf()
            },
            revision = { ProtectedCheckpointBodies.hash(bytes) }
        )
        val metadata = storage.metadata(ref, source)
        val cancelled = async { reader.read(7, "row", metadata) { true } }
        entered.await()
        val waiting = async(start = CoroutineStart.UNDISPATCHED) {
            reader.read(7, "row", metadata, cacheHit = { cacheHits++ }) { true }
        }
        cancelled.cancelAndJoin()
        assertEquals(source, waiting.await())
        assertEquals(2, reads)
        assertEquals(0, cacheHits)
        assertEquals(source, reader.read(7, "row", metadata, cacheHit = { cacheHits++ }) { true })
        assertEquals(1, cacheHits)
    }

    @Test fun splitUtf8BodyRetainsExactDigestAndInvalidContinuationNeverReturnsPlaintext() = runBlocking {
        val storage = Storage()
        val source = buildJsonObject { put("text", "π✓") }
        val raw = source.toString().encodeToByteArray()
        val split = raw.indexOf(0xcf.toByte()) + 1
        assertTrue(split > 0)
        val first = "workspace-memory-7-first"
        val second = "workspace-memory-7-second"
        storage.bodies[first] = raw.copyOfRange(0, split)
        storage.bodies[second] = raw.copyOfRange(split, raw.size)
        val metadata = buildJsonObject {
            put("protectedChunks", JsonArray(listOf(JsonPrimitive(first), JsonPrimitive(second))))
            put("digest", ProtectedCheckpointBodies.hash(raw))
        }
        val reader = storage.reader()
        assertEquals(source, reader.read(7, "row", metadata) { true })
        storage.bodies[second] = byteArrayOf(0x28) + raw.copyOfRange(split + 1, raw.size)
        assertNull(reader.read(7, "row", metadata) { true })
        val corrupt = storage.bodies.getValue(first) + storage.bodies.getValue(second)
        val matchingCorruptDigest = JsonObject(metadata + ("digest" to JsonPrimitive(ProtectedCheckpointBodies.hash(corrupt))))
        assertNull(reader.read(7, "row", matchingCorruptDigest) { true })
        storage.bodies.remove(second)
        assertNull(reader.read(7, "row", metadata) { true })
    }
}
