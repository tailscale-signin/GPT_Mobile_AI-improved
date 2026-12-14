package dev.chungjungsoo.gptmobile.data.retrieval

import dev.chungjungsoo.gptmobile.data.accounting.ModelPrice
import dev.chungjungsoo.gptmobile.data.context.CapacityProvenance
import dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptBoundary
import dev.chungjungsoo.gptmobile.data.context.RequestAdmissionReceipt
import dev.chungjungsoo.gptmobile.data.context.RuntimeFingerprint
import dev.chungjungsoo.gptmobile.data.context.TokenMeasurementKind
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RetrievalRunStoreTest {
    private class Vault : SecretVault {
        val records = linkedMapOf<String, ByteArray>()
        var reads = 0
        var writes = 0
        var failAfterWrite = false
        var beforeWrite: suspend () -> Unit = {}
        override suspend fun put(secretRef: String, secret: ByteArray) {
            beforeWrite()
            writes++
            records[secretRef] = secret.copyOf()
            if (failAfterWrite) throw IllegalStateException("Uncertain persisted write")
        }
        override suspend fun read(secretRef: String): ByteArray? {
            reads++
            return records[secretRef]?.copyOf()
        }
        override suspend fun delete(secretRef: String) {
            records.remove(secretRef)
        }
        override suspend fun references(): Set<String> = records.keys.toSet()
    }

    private val price = ModelPrice("fixture", 1_000_000, 1_000_000, "Fixture rates", 1)
    private fun receipt() = RequestAdmissionReceipt(
        "retrieval-extract", "fixture-v1", RuntimeFingerprint("profile", "fixture", "credential", "fixture", "fixture", "runtime", "template", "allocation"),
        "permission", 10, 20, 2, 128, CapacityProvenance.DECLARED, TokenMeasurementKind.UTF8_ESTIMATE, true
    )
    private fun payload(text: String = "bounded evidence") = buildJsonObject { put("text", text) }

    @Test
    fun multiplePluginsReopenOneBudgetAndCanOnlyNarrowIt() = runBlocking {
        val vault = Vault()
        val store = RetrievalRunStore(vault)
        val first = store.open(1, "turn", true, 64, 3, 3)
        assertTrue(first.reserveQuery())
        assertTrue(first.reservePage())
        val second = store.open(1, "turn", true, 32, 1, 1)
        assertSame(first, second)
        assertFalse(second.reserveQuery())
        assertFalse(second.reservePage())
        assertSame(first, store.open(1, "turn", true, 1000, 100, 100))
        assertEquals(32L, first.snapshot().cloudLimitMicros)
        assertEquals(1, first.snapshot().queryLimit)
    }

    @Test
    fun persistedReservationsSurviveAStoreRestartWithoutRefund() = runBlocking {
        val vault = Vault()
        val first = RetrievalRunStore(vault).open(1, "turn", true, 64, 3, 3)
        first.reserve("attempt", receipt(), price, false)
        first.unknown("attempt")
        assertTrue(first.reservePage())
        val reopened = RetrievalRunStore(vault).open(1, "turn", true, 64, 3, 3)
        assertEquals(32L, reopened.snapshot().chargedCloudMicros)
        assertEquals(1, reopened.snapshot().pagesReserved)
        assertNull(reopened.snapshot().measuredCloudMicros)
        assertEquals(1, vault.records.size)
    }

    @Test
    fun temporaryTurnsNeverTouchVaultAndCannotBePromotedToPersistence() = runBlocking {
        val vault = Vault()
        val store = RetrievalRunStore(vault)
        val budget = store.open(1, "private-turn", false, 64, 3, 3)
        budget.reserve("attempt", receipt(), price, false)
        assertTrue(budget.reserveQuery())
        try {
            store.open(1, "private-turn", true, 64, 3, 3)
            fail("A plugin cannot change persistence authority")
        } catch (_: IllegalStateException) {
            assertEquals(0, vault.reads)
            assertEquals(0, vault.writes)
        }
        assertSame(budget, store.open(1, "private-turn", false, 64, 3, 3))
    }

    @Test
    fun persistentTurnsCannotBeReopenedAsFreshTemporaryAllowances() = runBlocking {
        val store = RetrievalRunStore(Vault())
        val budget = store.open(1, "turn", true, 64, 3, 3)
        budget.reserve("attempt", receipt(), price, false)
        try {
            store.open(1, "turn", false, 64, 3, 3)
            fail("Changing mode must not reset accounting")
        } catch (_: IllegalStateException) {
            assertEquals(32L, budget.snapshot().chargedCloudMicros)
        }
    }

    @Test
    fun uncertainPersistFailurePoisonsLiveBudgetAndReloadKeepsPersistedReservation() = runBlocking {
        val vault = Vault()
        val store = RetrievalRunStore(vault)
        val budget = store.open(1, "turn", true, 64, 3, 3)
        vault.failAfterWrite = true
        try {
            budget.reserve("attempt", receipt(), price, false)
            fail("Uncertain persistence cannot authorize dispatch")
        } catch (error: RetrievalBudgetRejected) {
            assertEquals("RETRIEVAL_LEDGER_UNAVAILABLE", error.code)
        }
        vault.failAfterWrite = false
        try {
            store.open(1, "turn", true, 64, 3, 3)
            fail("The poisoned live owner cannot be reused")
        } catch (error: RetrievalBudgetRejected) {
            assertEquals("RETRIEVAL_LEDGER_UNAVAILABLE", error.code)
        }
        val reopened = RetrievalRunStore(vault).open(1, "turn", true, 64, 3, 3)
        assertEquals(32L, reopened.snapshot().chargedCloudMicros)
    }

    @Test
    fun cancellationAtVaultAdmissionPersistsTheProvenUnsentOutcome() = runBlocking {
        val vault = Vault()
        val budget = RetrievalRunStore(vault).open(1, "turn", true, 64, 3, 3)
        val saving = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var first = true
        vault.beforeWrite = {
            if (first) {
                first = false
                saving.complete(Unit)
                release.await()
            }
        }
        var sent = false
        val request = launch(RetrievalDispatchScope(budget, price, false) { true }) {
            PhysicalAttemptBoundary.dispatch(receipt())
            sent = true
        }
        saving.await()
        request.cancel()
        release.complete(Unit)
        request.join()
        val restored = RetrievalRunStore(vault).open(1, "turn", true, 64, 3, 3)
        assertFalse(sent)
        assertEquals(0L, restored.snapshot().chargedCloudMicros)
        assertEquals(RetrievalAttemptStatus.NOT_DISPATCHED, restored.snapshot().attempts.single().status)
    }

    @Test
    fun malformedPersistedBudgetFailsClosedInsteadOfOpeningNewAllowance() = runBlocking {
        val vault = Vault()
        val budget = RetrievalRunStore(vault).open(1, "turn", true, 64, 3, 3)
        budget.reserveQuery()
        vault.records[vault.records.keys.single()] = "invalid json".toByteArray()
        try {
            RetrievalRunStore(vault).open(1, "turn", true, 64, 3, 3)
            fail("A malformed journal must not reset spend")
        } catch (_: IllegalArgumentException) {
            assertEquals(1, vault.writes)
        }
    }

    @Test
    fun cacheIsBoundToChatConfigurationAndExactContentIdentityWithoutConcatenationCollisions() = runBlocking {
        val vault = Vault()
        val store = RetrievalRunStore(vault) { 1_000_000 }
        val expected = payload()
        store.saveCached(1, "a", "bc", expected, true)
        assertEquals(expected, store.loadCached(1, "a", "bc", true))
        assertNull(store.loadCached(1, "ab", "c", true))
        assertNull(store.loadCached(2, "a", "bc", true))
        assertNull(store.loadCached(1, "a", "changed-source-content", true))
        assertNull(store.loadCached(1, "changed-profile-revision", "bc", true))
    }

    @Test
    fun expiredAndFutureDatedCacheEntriesAreRemoved() = runBlocking {
        val vault = Vault()
        var now = 1_000_000L
        val store = RetrievalRunStore(vault) { now }
        store.saveCached(1, "identity", "key", payload(), true)
        now += 300_000
        assertEquals(payload(), store.loadCached(1, "identity", "key", true))
        now++
        assertNull(store.loadCached(1, "identity", "key", true))
        assertTrue(vault.records.isEmpty())
        store.saveCached(1, "identity", "key", payload(), true)
        now--
        assertNull(store.loadCached(1, "identity", "key", true))
        assertTrue(vault.records.isEmpty())
    }

    @Test
    fun changedCachedContentCannotReuseAnEarlierDigest() = runBlocking {
        val vault = Vault()
        val store = RetrievalRunStore(vault) { 1_000_000 }
        store.saveCached(1, "identity", "key", payload(), true)
        val reference = vault.records.keys.single()
        val record = Json.parseToJsonElement(vault.records.getValue(reference).decodeToString()).jsonObject
        vault.records[reference] = JsonObject(record + ("result" to payload("changed content"))).toString().toByteArray()
        assertNull(store.loadCached(1, "identity", "key", true))
        assertTrue(vault.records.isEmpty())
    }

    @Test
    fun changedCachedAuthorityCannotReuseAnEarlierReference() = runBlocking {
        val vault = Vault()
        val store = RetrievalRunStore(vault) { 1_000_000 }
        store.saveCached(1, "identity", "key", payload(), true)
        val reference = vault.records.keys.single()
        val record = Json.parseToJsonElement(vault.records.getValue(reference).decodeToString()).jsonObject
        vault.records[reference] = JsonObject(record + ("identityHash" to JsonPrimitive("different"))).toString().toByteArray()
        assertNull(store.loadCached(1, "identity", "key", true))
        assertTrue(vault.records.isEmpty())
    }

    @Test
    fun temporaryCacheIsMemoryOnlyAndOversizeUtf8PayloadIsNotStored() = runBlocking {
        val vault = Vault()
        val store = RetrievalRunStore(vault) { 1_000_000 }
        store.saveCached(1, "private", "key", payload(), false)
        assertEquals(payload(), store.loadCached(1, "private", "key", false))
        assertNull(RetrievalRunStore(vault) { 1_000_000 }.loadCached(1, "private", "key", false))
        store.saveCached(1, "private", "large", payload("😀".repeat(30_000)), false)
        assertNull(store.loadCached(1, "private", "large", false))
        assertEquals(0, vault.reads)
        assertEquals(0, vault.writes)
    }

    @Test
    fun deletionPurgesRamAndVaultNamespacesAndRevokesHeldBudgetOwners() = runBlocking {
        val vault = Vault()
        val store = RetrievalRunStore(vault) { 1_000_000 }
        val budget = store.open(1, "persistent", true, 64, 3, 3)
        val temporary = store.open(1, "temporary", false, 64, 3, 3)
        budget.reserve("attempt", receipt(), price, false)
        temporary.reserveQuery()
        store.saveCached(1, "identity", "persistent", payload(), true)
        store.saveCached(1, "identity", "temporary", payload(), false)
        store.saveCached(10, "identity", "other-chat", payload(), true)
        store.deleteChat(1)
        assertTrue(vault.records.keys.none { it.startsWith("retrieval-budget-1-") || it.startsWith("retrieval-evidence-1-") })
        assertEquals(payload(), store.loadCached(10, "identity", "other-chat", true))
        assertNull(store.loadCached(1, "identity", "temporary", false))
        for (held in listOf(budget, temporary)) {
            try {
                held.reserveQuery()
                fail("Deleted chat owners cannot renew admission")
            } catch (error: RetrievalBudgetRejected) {
                assertEquals("RETRIEVAL_RUN_REVOKED", error.code)
            }
        }
        try {
            store.open(1, "persistent", true, 64, 3, 3)
            fail("Stale callers cannot reopen a deleted chat")
        } catch (error: RetrievalBudgetRejected) {
            assertEquals("RETRIEVAL_RUN_REVOKED", error.code)
        }
        try {
            store.saveCached(1, "identity", "temporary", payload(), false)
            fail("Stale callers cannot recreate a deleted cache")
        } catch (error: RetrievalBudgetRejected) {
            assertEquals("RETRIEVAL_RUN_REVOKED", error.code)
        }
        val fresh = store.open(2, "persistent", true, 64, 3, 3)
        assertEquals(0L, fresh.snapshot().chargedCloudMicros)
        assertTrue(fresh.reserveQuery())
    }

    @Test
    fun deletionDrainsAnInFlightPersistBeforeRemovingTheJournalAndPreventsDispatch() = runBlocking {
        val vault = Vault()
        val store = RetrievalRunStore(vault)
        val budget = store.open(1, "turn", true, 64, 3, 3)
        val saving = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        vault.beforeWrite = {
            saving.complete(Unit)
            release.await()
        }
        var sent = false
        val request = launch(RetrievalDispatchScope(budget, price, false) { true }) {
            try {
                PhysicalAttemptBoundary.dispatch(receipt())
                sent = true
            } catch (error: RetrievalBudgetRejected) {
                assertEquals("RETRIEVAL_RUN_REVOKED", error.code)
            }
        }
        saving.await()
        val deletion = launch(start = CoroutineStart.UNDISPATCHED) { store.deleteChat(1) }
        release.complete(Unit)
        request.join()
        deletion.join()
        assertFalse(sent)
        assertTrue(vault.records.isEmpty())
    }
}
