package dev.chungjungsoo.gptmobile.data.agent.tool

import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ProfileToolRegistryTest {
    private val key = ProfileInventoryKey("profile", "mcp/connection", "provider-model-grant")
    private val dbName = "inventory-test-" + UUID.randomUUID()
    private lateinit var primary: SupportSQLiteOpenHelper
    private lateinit var backup: SupportSQLiteOpenHelper
    private lateinit var registry: ProfileToolRegistry

    private fun open(name: String): SupportSQLiteOpenHelper =
        ProfileToolRegistry.open(InstrumentationRegistry.getInstrumentation().targetContext, FrameworkSQLiteOpenHelperFactory(), name)

    @Before fun start() {
        primary = open(dbName)
        backup = open("$dbName.recovery")
        registry = ProfileToolRegistry(primary, backup)
    }

    @After fun stop() {
        primary.close()
        backup.close()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.deleteDatabase(dbName)
        context.deleteDatabase("$dbName.recovery")
    }

    private fun tool(name: String, version: Int = 1) = ProfileToolEntry(
        name,
        "alias__$name",
        "Description for $name",
        "Repository",
        buildJsonObject {
            put("type", "object")
            put("version", version)
        },
        buildJsonObject { put("type", "boolean") },
        permission = "ASK_WRITES",
        assigned = name != "unassigned"
    )

    private suspend fun save(vararg entries: ProfileToolEntry, target: ProfileInventoryKey = key) =
        registry.reconcile(target, true, true, { true }) { entries.toList() }

    @Test fun restartRestoresFullSchemaWithZeroDiscoveryCalls() = runBlocking {
        val tools = (1..129).map { tool("read_$it") } + tool("unassigned")
        save(*tools.toTypedArray())
        primary.close()
        backup.close()
        start()
        val restored = registry.reconcile(key, false, true, { true }) { error("Unexpected discovery on warm start") }
        assertEquals(tools.toSet(), restored.tools.toSet())
        assertEquals(false, restored.tools.single { it.name == "unassigned" }.assigned)
    }

    @Test fun incompleteFailedAndCancelledListingsPreserveLastCompleteInventory() = runBlocking {
        val original = save(tool("read"))
        val entered = CompletableDeferred<Unit>()
        val pending = launch {
            registry.reconcile(key, true, true, { true }) {
                entered.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }
        }
        entered.await()
        pending.cancelAndJoin()
        val failure = runCatching {
            registry.reconcile(key, true, true, { true }) { throw IOException("second page disconnected") }
        }
        assertTrue(failure.isFailure)
        assertEquals(original, registry.read(key))
        assertEquals(listOf("new"), save(tool("new")).tools.map { it.name })
    }

    @Test fun concurrentWarmReadersShareOneCompleteRefresh() = runBlocking {
        val calls = AtomicInteger()
        val rows = (1..10).map {
            async {
                registry.reconcile(key, false, true, { true }) {
                    calls.incrementAndGet()
                    kotlinx.coroutines.delay(15)
                    listOf(tool("read"), tool("read"))
                }
            }
        }.awaitAll()
        assertEquals(1, calls.get())
        assertTrue(rows.all { it.tools.size == 1 })
    }

    @Test fun profileProviderConnectionAndGrantsIsolateMetadataAndOutcomes() = runBlocking {
        val entry = tool("read")
        val alternatives = listOf(key.copy(profile = "other"), key.copy(source = "gateway"), key.copy(authority = "new-model"), key.copy(authority = "new-grant"))
        save(entry)
        registry.observe(key, entry, "call", null)
        alternatives.map { other ->
            async {
                assertNull(registry.read(other))
                save(entry.copy(description = other.toString()), target = other)
                assertTrue(registry.health(other).isEmpty())
            }
        }.awaitAll()
        assertEquals(listOf(entry), registry.read(key)?.tools)
        assertEquals(1, registry.health(key)[entry.fingerprint]?.successes)
    }

    @Test fun revokedGrantAndDeletedProfileFenceInFlightRefresh() = runBlocking {
        save(tool("old"))
        val entered = CompletableDeferred<Unit>()
        val released = CompletableDeferred<Unit>()
        val work = async {
            runCatching {
                registry.reconcile(key, true, true, { true }) {
                    entered.complete(Unit)
                    released.await()
                    listOf(tool("new"))
                }
            }
        }
        entered.await()
        registry.forget(key.profile)
        released.complete(Unit)
        assertTrue(work.await().isFailure)
        assertNull(registry.read(key))
        assertTrue(runCatching { registry.reconcile(key, true, true, { false }) { listOf(tool("stale")) } }.isFailure)
        assertNull(registry.read(key))
    }

    @Test fun removingAnotherProfileDoesNotInterruptActiveDiscovery() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val active = async {
            registry.reconcile(key, true, true, { true }) {
                entered.complete(Unit)
                resume.await()
                listOf(tool("read"))
            }
        }
        entered.await()
        registry.forget("unrelated")
        resume.complete(Unit)
        assertEquals(active.await(), registry.read(key))
    }

    @Test fun forgettingDuringSuspendedAuthorityCheckCannotReturnCachedInventory() = runBlocking {
        save(tool("old"))
        val checking = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        var checks = 0
        val cached = async {
            runCatching {
                registry.reconcile(key, false, false, {
                    checks++
                    if (checks == 3) {
                        checking.complete(Unit)
                        resume.await()
                    }
                    true
                }) { error("A cached read must not rediscover") }
            }
        }
        checking.await()
        registry.forget(key.profile)
        resume.complete(Unit)
        assertTrue(cached.await().isFailure)
        assertNull(registry.read(key))
        assertEquals("new", save(tool("new")).tools.single().name)
    }

    @Test fun completeReconciliationReplacesChangedAndRemovedContracts() = runBlocking {
        val old = tool("read")
        save(old, tool("removed"))
        registry.observe(key, old, "call", null)
        val replacement = tool("read", 2)
        save(replacement)
        assertEquals(listOf(replacement), registry.read(key)?.tools)
        assertFalse(old.fingerprint == replacement.fingerprint)
        assertNull(registry.health(key)[replacement.fingerprint])
        assertTrue(runCatching { save(old, replacement) }.isFailure)
        assertEquals(listOf(replacement), registry.read(key)?.tools)
        save()
        assertEquals(emptyList<ProfileToolEntry>(), registry.read(key)?.tools)
    }

    @Test fun healthHistoryAndChangesRemainBoundToTheObservedContractAndAuthority() = runBlocking {
        val initial = tool("read")
        save(initial, tool("removed"))
        registry.observe(key, initial, "failed", "INVALID_ARGUMENTS", 10)
        registry.observe(key, initial, "success", null, 20)
        registry.observe(key, initial, "success", null, 20)
        val health = requireNotNull(registry.health(key)[initial.fingerprint])
        assertEquals(1, health.successes)
        assertEquals(1, health.failures)
        assertEquals(0, health.consecutiveFailures)
        assertEquals(20L, health.lastSuccessAt)
        assertEquals(10L, health.lastFailureAt)
        assertEquals(listOf(20L, 10L), registry.recentHistory(key).map { it.at })
        save(tool("read", 2), tool("added"))
        val changes = requireNotNull(registry.changes(key))
        assertEquals(listOf("added"), changes.added)
        assertEquals(listOf("removed"), changes.removed)
        assertEquals(listOf("read"), changes.contractsChanged)
        assertNull(registry.health(key)[tool("read", 2).fingerprint])
        val changedAuthority = key.copy(authority = "different-grant")
        assertNull(registry.changes(changedAuthority))
        assertTrue(registry.recentHistory(changedAuthority).isEmpty())
    }

    @Test fun corruptGenerationCannotSupplyAChangeComparison() = runBlocking {
        save(tool("read"))
        save(tool("read", 2))
        primary.writableDatabase.execSQL("UPDATE entry SET body='{}' WHERE slot=0")
        assertNull(registry.changes(key))
        assertNotNull(registry.read(key))
    }

    @Test fun repeatedSchemaErrorsOnlyExpireTheMatchingConnectionOnce() = runBlocking {
        val entry = tool("read")
        save(entry)
        val calls = (1..6).map { async { registry.beginRecovery(key, entry) } }.awaitAll()
        assertEquals(1, calls.count { it })
        assertEquals(-1L, registry.read(key)?.checkedAt)
        assertTrue(requireNotNull(registry.read(key)).observedAt > 0)
        val other = key.copy(source = "second")
        save(tool("read", 2), target = other)
        assertFalse(registry.beginRecovery(other, entry))
        assertTrue(requireNotNull(registry.read(other)).observedAt > 0)
    }

    @Test fun malformedRequiredFieldsCannotReplaceVerifiedSchema() = runBlocking {
        val complete = save(tool("read"))
        val broken = tool("read").copy(input = buildJsonObject { put("required", "path") })
        assertTrue(runCatching { save(broken) }.isFailure)
        assertEquals(complete, registry.read(key))
    }

    @Test fun corruptCurrentSnapshotRecoversFromPreviousAndIndependentCopy() = runBlocking {
        save(tool("old"))
        save(tool("new"))
        primary.writableDatabase.execSQL("UPDATE entry SET body='{}' WHERE slot=1")
        val previous = registry.read(key)
        assertEquals("old", previous?.tools?.single()?.name)
        assertTrue(previous?.recovered == true)
        primary.writableDatabase.execSQL("DROP TABLE entry")
        assertEquals("new", registry.read(key)?.tools?.single()?.name)
        assertTrue(registry.read(key)?.recovered == true)
    }

    @Test fun unchangedLightweightProbeAvoidsListingAndChangedVersionReconciles() = runBlocking {
        var version = "one"
        var discoveries = 0
        var probes = 0
        suspend fun acquire() = registry.reconcile(key, false, true, { true }, { version }, {
            probes++
            version
        }) {
            discoveries++
            listOf(tool(version))
        }
        acquire()
        primary.writableDatabase.execSQL("UPDATE snapshot SET checked=0")
        acquire()
        acquire()
        assertEquals(1, probes)
        assertEquals(1, discoveries)
        primary.writableDatabase.execSQL("UPDATE snapshot SET checked=0")
        version = "two"
        assertEquals("two", acquire().tools.single().name)
        assertEquals(2, discoveries)
        registry.expire(key)
        acquire()
        assertEquals(3, discoveries)
    }

    @Test fun retryingAReceiptIsIdempotentAndDiscoveryNeverCountsAsExecution() = runBlocking {
        val entry = tool("read")
        save(entry)
        assertTrue(registry.health(key).isEmpty())
        repeat(2) { registry.observe(key, entry, "run-1/call-1", null) }
        registry.observe(key, entry, "run-2/call-1", "TIMEOUT")
        val observed = registry.health(key)[entry.fingerprint]
        assertNotNull(observed)
        assertEquals(1, observed?.successes)
        assertEquals(1, observed?.failures)
        assertEquals("TIMEOUT", observed?.lastError)
    }
}
