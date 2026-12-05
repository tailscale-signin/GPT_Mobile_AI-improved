package dev.chungjungsoo.gptmobile.data.agent.tool

import androidx.sqlite.db.SupportSQLiteDatabase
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
            put("properties", buildJsonObject { put("version", buildJsonObject { put("const", version) }) })
        },
        buildJsonObject { put("type", "boolean") },
        permission = "ASK_WRITES",
        assigned = name != "unassigned",
        schemaDialectVersion = 1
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

    @Test fun warmReadsDoNotDecodeSchemasAndOneChangedContractWritesOnlyItsDeclaration() = runBlocking {
        val tools = (1..2048).map { tool("read_$it") }
        save(*tools.toTypedArray())
        primary.close()
        backup.close()
        start()
        assertEquals(2048, registry.read(key)?.tools?.size)
        val decoded = registry.work.decodedEntries.get()
        val compiled = registry.work.compiledEntries.get()
        repeat(32) { assertEquals(2048, registry.read(key)?.tools?.size) }
        registry.observe(key, tools.first(), "warm-health", null)
        save(tool("unrelated"), target = key.copy(source = "mcp/unrelated"))
        assertEquals(2048, registry.read(key)?.tools?.size)
        assertEquals(decoded, registry.work.decodedEntries.get())
        assertEquals(compiled + 1, registry.work.compiledEntries.get())
        assertTrue(registry.work.warmReads.get() >= 32)
        val before = registry.work.writtenDeclarations.get()
        val changed = tools.map { if (it.name == "read_42") tool(it.name, 2) else it }
        save(*changed.toTypedArray())
        assertEquals(2L, registry.work.writtenDeclarations.get() - before)
        assertEquals(changed.toSet(), registry.read(key)?.tools?.toSet())
        primary.readableDatabase.query("SELECT COUNT(*) FROM declaration WHERE profile=? AND source=?", arrayOf(key.profile, key.source)).use {
            it.moveToFirst()
            assertEquals(2049, it.getInt(0))
        }
        val unchanged = registry.work.writtenDeclarations.get()
        save(*changed.toTypedArray())
        assertEquals(unchanged, registry.work.writtenDeclarations.get())
    }

    @Test fun publishedAndWarmInventoriesOwnTheExactPersistedDeclaration() = runBlocking {
        val properties = linkedMapOf<String, JsonElement>("version" to buildJsonObject { put("const", 1) })
        val required = mutableListOf<JsonElement>(JsonPrimitive("version"))
        val input = linkedMapOf<String, JsonElement>(
            "type" to JsonPrimitive("object"),
            "properties" to JsonObject(properties),
            "required" to JsonArray(required)
        )
        val dependencies = mutableListOf("original")
        val remote = linkedMapOf<String, JsonElement>("endpoint" to JsonPrimitive("original"))
        val declaration = linkedMapOf<String, JsonElement>("description" to JsonPrimitive("original"))
        val supplied = tool("owned").copy(input = JsonObject(input), dependencies = dependencies, remote = JsonObject(remote), declaration = JsonObject(declaration))
        val published = save(supplied).tools.single()
        val expected = Json.decodeFromString<ProfileToolEntry>(Json.encodeToString(ProfileToolEntry.serializer(), published))
        val fingerprint = published.fingerprint
        val recordDigest = published.recordDigest

        properties["version"] = buildJsonObject { put("const", 2) }
        required += JsonPrimitive("unpublished")
        input["additionalProperties"] = JsonPrimitive(false)
        dependencies += "unpublished"
        remote["endpoint"] = JsonPrimitive("unpublished")
        declaration["description"] = JsonPrimitive("unpublished")

        assertEquals(expected, published)
        val decoded = registry.work.decodedEntries.get()
        repeat(8) {
            val warm = requireNotNull(registry.read(key)).tools.single()
            assertEquals(expected, warm)
            assertEquals(fingerprint, warm.fingerprint)
            assertEquals(recordDigest, warm.recordDigest)
        }
        assertEquals(decoded, registry.work.decodedEntries.get())
        primary.close()
        backup.close()
        start()
        assertEquals(expected, registry.read(key)?.tools?.single())
    }

    @Test fun connectionInvalidationIsDurableScopedAndFencesPendingDiscovery() = runBlocking {
        save(tool("old"))
        val other = key.copy(source = "mcp/other")
        save(tool("other"), target = other)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val pending = async {
            runCatching {
                registry.reconcile(key, true, true, { true }) {
                    entered.complete(Unit)
                    release.await()
                    listOf(tool("stale"))
                }
            }
        }
        entered.await()
        registry.invalidateSource(key.source)
        release.complete(Unit)
        assertTrue(pending.await().isFailure)
        assertEquals("old", registry.read(key)?.tools?.single()?.name)
        assertEquals(-1L, registry.read(key)?.checkedAt)
        assertTrue(requireNotNull(registry.read(other)).checkedAt >= 0)
        primary.close()
        backup.close()
        start()
        assertEquals(-1L, registry.read(key)?.checkedAt)
        var discoveries = 0
        val result = registry.reconcile(key, false, false, { true }) {
            discoveries++
            listOf(tool("fresh"))
        }
        assertEquals(1, discoveries)
        assertEquals("fresh", result.tools.single().name)
        assertTrue(requireNotNull(registry.read(other)).checkedAt >= 0)
    }

    @Test fun unsupportedExternalSchemaRetainsFullInventoryWithExplicitAvailabilityReason() = runBlocking {
        val unsupported = tool("unsupported").copy(
            input = buildJsonObject {
                put("type", "object")
                put("dependentRequired", buildJsonObject { put("name", kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive("version")))) })
            }
        )
        val saved = save(tool("supported"), unsupported)
        assertEquals(2, saved.tools.size)
        assertNull(saved.tools.first { it.name == "supported" }.unavailableReason)
        val unavailable = saved.tools.first { it.name == "unsupported" }
        assertEquals(unsupported.input, unavailable.input)
        assertTrue(unavailable.unavailableReason.orEmpty().startsWith("UNSUPPORTED_TOOL_SCHEMA:"))
        primary.close()
        backup.close()
        start()
        assertEquals(unavailable, registry.read(key)?.tools?.first { it.name == "unsupported" })
        assertEquals(0L, registry.work.compiledEntries.get())
        repeat(8) { registry.read(key) }
        assertEquals(0L, registry.work.compiledEntries.get())
    }

    @Test fun retiredAuthorityQuotaCollectsUnreferencedBodiesAndPreservesActiveRefresh() = runBlocking {
        registry = ProfileToolRegistry(primary, backup, maxAuthoritiesPerSource = 3)
        save(tool("active"))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val pending = async {
            registry.reconcile(key, true, true, { true }) {
                entered.complete(Unit)
                release.await()
                listOf(tool("active_new"))
            }
        }
        entered.await()
        // Avoid the active refresh's stripe; it deliberately owns its source slot.
        val stripe = (key.hashCode() and Int.MAX_VALUE) % 32
        val authorities = (1..40).map { key.copy(authority = "retired_$it") }.filter { (it.hashCode() and Int.MAX_VALUE) % 32 != stripe }
        for (target in authorities) save(tool("retained"), target = target)
        assertEquals("active", registry.read(key)?.tools?.single()?.name)
        release.complete(Unit)
        pending.await()
        primary.readableDatabase.query("SELECT COUNT(DISTINCT authority) FROM snapshot WHERE profile=? AND source=?", arrayOf(key.profile, key.source)).use {
            it.moveToFirst()
            assertEquals(3, it.getInt(0))
        }
        primary.readableDatabase.query("SELECT COUNT(*) FROM declaration").use {
            it.moveToFirst()
            assertEquals(3, it.getInt(0))
        }
        assertTrue(registry.work.retiredAuthorities.get() > 40)
        assertEquals("active_new", registry.read(key)?.tools?.single()?.name)
        registry.forget(key.profile)
        primary.readableDatabase.query("SELECT COUNT(*) FROM declaration").use {
            it.moveToFirst()
            assertEquals(0, it.getInt(0))
        }
    }

    @Test fun v1MigrationPreservesCompleteGenerationsAndFullContracts() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "$dbName.legacy"
        val old = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(name).callback(
                object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE snapshot(profile TEXT,source TEXT,authority TEXT NOT NULL,slot INTEGER,serial INTEGER NOT NULL,observed INTEGER NOT NULL,digest TEXT NOT NULL,version TEXT,checked INTEGER NOT NULL,PRIMARY KEY(profile,source,authority,slot))")
                        db.execSQL("CREATE TABLE entry(profile TEXT,source TEXT,authority TEXT,slot INTEGER,ordinal INTEGER,body TEXT NOT NULL,PRIMARY KEY(profile,source,authority,slot,ordinal),FOREIGN KEY(profile,source,authority,slot) REFERENCES snapshot(profile,source,authority,slot) ON DELETE CASCADE)")
                        db.execSQL("CREATE TABLE event(profile TEXT,source TEXT,authority TEXT,fingerprint TEXT,name TEXT,call TEXT,error TEXT,at INTEGER NOT NULL,PRIMARY KEY(profile,source,authority,call,name))")
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Unexpected")
                }
            ).build()
        )
        val shared = tool("shared")
        val generations = listOf(listOf(tool("old"), shared), listOf(tool("new", 2), shared))
        for ((slot, tools) in generations.withIndex()) {
            val legacyTools = tools.map { it.copy(schemaDialectVersion = 0) }
            val digest = dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest(legacyTools.joinToString { it.recordDigest })
            old.writableDatabase.execSQL("INSERT INTO snapshot VALUES(?,?,?,?,?,?,?,?,?)", arrayOf<Any>(key.profile, key.source, key.authority, slot, slot + 1, 100L, digest, "legacy", 100L))
            legacyTools.forEachIndexed { ordinal, entry ->
                old.writableDatabase.execSQL("INSERT INTO entry VALUES(?,?,?,?,?,?)", arrayOf<Any>(key.profile, key.source, key.authority, slot, ordinal, Json.encodeToString(ProfileToolEntry.serializer(), entry)))
            }
        }
        old.close()
        val migrated = open(name)
        try {
            val reader = ProfileToolRegistry(migrated)
            assertEquals(generations.last(), reader.read(key)?.tools)
            assertEquals(2L, reader.work.compiledEntries.get())
            assertEquals(listOf("new"), reader.changes(key)?.added)
            migrated.readableDatabase.query("SELECT COUNT(*) FROM declaration").use {
                it.moveToFirst()
                assertEquals(3, it.getInt(0))
            }
            migrated.writableDatabase.execSQL("UPDATE declaration SET body='{}' WHERE digest=?", arrayOf(generations.last().first().copy(schemaDialectVersion = 0).recordDigest))
            assertEquals(generations.first(), reader.read(key)?.tools)
            assertTrue(reader.read(key)?.recovered == true)
        } finally {
            migrated.close()
            context.deleteDatabase(name)
        }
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
        primary.writableDatabase.execSQL("UPDATE declaration SET body='{}' WHERE digest IN (SELECT digest FROM entry WHERE slot=0)")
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
        primary.writableDatabase.execSQL("UPDATE declaration SET body='{}' WHERE digest IN (SELECT digest FROM entry WHERE slot=1)")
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

    @Test fun failureKnowledgeSurvivesRestartWithoutCountingPrechecksAsExecution() = runBlocking {
        val entry = tool("ci").copy(
            input = buildJsonObject {
                put("type", "object")
                put(
                    "properties",
                    buildJsonObject {
                        put(
                            "action",
                            buildJsonObject {
                                put("type", "string")
                                put("enum", kotlinx.serialization.json.JsonArray(listOf("jobs", "logs").map(::JsonPrimitive)))
                            }
                        )
                    }
                )
            }
        )
        save(entry)
        registry.observe(key, entry, "success", null, 100, action = "jobs")
        repeat(2) { registry.observe(key, entry, "rejected", "INVALID_ARGUMENTS", 200, action = "jobs", dispatched = false) }
        primary.close()
        primary = open(dbName)
        registry = ProfileToolRegistry(primary, backup)
        val restored = requireNotNull(registry.read(key))
        val lesson = registry.failureLessons(key, restored.tools, 300).single()
        assertEquals("jobs", lesson.action)
        assertEquals(1, lesson.failures)
        assertEquals(1, registry.health(key)[entry.fingerprint]?.successes)
        assertEquals(0, registry.health(key)[entry.fingerprint]?.failures)
        assertTrue(registry.failureLessons(key.copy(authority = "changed-model-or-grant"), restored.tools, 300).isEmpty())
        assertTrue(registry.failureLessons(key, listOf(tool("ci", 2)), 300).isEmpty())
        assertTrue(registry.failureLessons(key, restored.tools, 200 + ProfileToolFailureKnowledge.MAX_AGE_MS).isEmpty())
        registry.observe(key, entry, "other-action", null, 201, action = "logs")
        assertEquals(1, registry.failureLessons(key, restored.tools, 300).size)
        registry.observe(key, entry, "corrected", null, 202, action = "jobs")
        assertTrue(registry.failureLessons(key, restored.tools, 300).isEmpty())
        registry.observe(key, entry, "unknown-action-failure", "INVALID_ARGUMENTS", 203, dispatched = false)
        registry.observe(key, entry, "unbound-success", null, 204)
        assertNull(registry.failureLessons(key, restored.tools, 300).single().action)
    }

    @Test fun operationalQualificationCountsOnlyCurrentWindowWithoutLosingHistoricalHealth() = runBlocking {
        val successful = tool("successful")
        val failed = tool("failed")
        save(successful, failed)
        val now = ProfileToolFailureKnowledge.MAX_AGE_MS + 1_000
        registry.observe(key, successful, "old-one", null, 10)
        registry.observe(key, successful, "old-two", null, 20)
        registry.observe(key, successful, "fresh-success", null, now - 1)
        registry.observe(key, failed, "old-failure", "INVALID_ARGUMENTS", 10)
        registry.observe(key, failed, "fresh-failure", "INVALID_ARGUMENTS", now - 1)
        val historical = registry.health(key)
        val recent = registry.health(key, now)
        assertEquals(3, historical[successful.fingerprint]?.successes)
        assertEquals(1, recent[successful.fingerprint]?.successes)
        assertEquals(2, historical[failed.fingerprint]?.consecutiveFailures)
        assertEquals(1, recent[failed.fingerprint]?.consecutiveFailures)
        assertEquals(ProfileOperationalQualification.State.INSUFFICIENT_EVIDENCE, ProfileOperationalQualification.evaluate(true, recent[successful.fingerprint], now).state)
        assertEquals(ProfileOperationalQualification.State.INSUFFICIENT_EVIDENCE, ProfileOperationalQualification.evaluate(true, recent[failed.fingerprint], now).state)
    }

    @Test fun v2MigrationPreservesHealthWithoutInventingVersionedFailureKnowledge() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "$dbName.v2"
        val old = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(name).callback(
                object : SupportSQLiteOpenHelper.Callback(2) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        ProfileToolInventoryStorage.create(db)
                        db.execSQL("DROP TABLE event")
                        db.execSQL("CREATE TABLE event(profile TEXT,source TEXT,authority TEXT,fingerprint TEXT,name TEXT,call TEXT,error TEXT,at INTEGER NOT NULL,PRIMARY KEY(profile,source,authority,call,name))")
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Unexpected")
                }
            ).build()
        )
        val entry = tool("read")
        old.writableDatabase.execSQL("INSERT INTO event VALUES(?,?,?,?,?,?,?,?)", arrayOf<Any>(key.profile, key.source, key.authority, entry.fingerprint, entry.name, "original", "INVALID_ARGUMENTS", 100L))
        old.close()
        val migrated = open(name)
        try {
            val reader = ProfileToolRegistry(migrated)
            assertEquals(1, reader.health(key)[entry.fingerprint]?.failures)
            assertTrue(reader.failureLessons(key, listOf(entry), 200).isEmpty())
            migrated.readableDatabase.query("SELECT dispatched,policy FROM event").use {
                assertTrue(it.moveToFirst())
                assertEquals(1, it.getInt(0))
                assertEquals(0, it.getInt(1))
            }
        } finally {
            migrated.close()
            context.deleteDatabase(name)
        }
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
