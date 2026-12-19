package dev.chungjungsoo.gptmobile.data.agent.tool

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore
import dev.chungjungsoo.gptmobile.data.security.EncryptedChatDatabase
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Two independently checksummed generations. A source publishes only after its final discovery page. */
@Singleton
class ProfileToolRegistry internal constructor(
    private val helper: SupportSQLiteOpenHelper,
    private val recovery: SupportSQLiteOpenHelper? = null,
    internal val work: ProfileInventoryWork = ProfileInventoryWork(),
    maxAuthoritiesPerSource: Int = 8,
    maxDeclarationBytes: Long = 64L * 1024 * 1024
) {
    @Inject constructor(@ApplicationContext context: Context) : this(open(context, encryptedFactory(context)), open(context, encryptedFactory(context), "profile-tool-recovery.db"))

    private val primaryStore = ProfileToolInventoryStorage(helper, work, maxAuthoritiesPerSource, maxDeclarationBytes)
    private val recoveryStore = recovery?.let { ProfileToolInventoryStorage(it, work, maxAuthoritiesPerSource, maxDeclarationBytes) }
    private val active = java.util.concurrent.ConcurrentHashMap<ProfileInventoryKey, java.util.concurrent.atomic.AtomicInteger>()
    private val sourceEpochs = java.util.concurrent.ConcurrentHashMap<String, Any>()
    private val discovery = ProfileDiscoveryCoordinator<ProfileInventoryKey>(classify = { failure ->
        val presentation = mcpFailurePresentation(failure, McpConnectionHealth())
        ProfileDiscoveryFailurePolicy(
            presentation.errorCode ?: "PROFILE_CATALOG_DISCOVERY_FAILED",
            presentation.retryable != false,
            (failure as? McpBackoffException)?.retryAtMs
        )
    })
    private val mutation = Mutex()
    private val profileLifetimes = java.util.concurrent.ConcurrentHashMap<String, Any>()

    internal suspend fun read(key: ProfileInventoryKey): ProfileInventory? =
        inventoryMetadata { primaryStore.read(key) } ?: recoveryStore?.let { backup ->
            inventoryMetadata { backup.read(key)?.copy(recovered = true) }
        }

    /** Recheck freshness under a per-source lock. Never publish a subset from a timed-out or failed producer. */
    internal suspend fun reconcile(
        key: ProfileInventoryKey,
        force: Boolean,
        autoUpdate: Boolean,
        current: suspend () -> Boolean,
        providerVersion: () -> String? = { null },
        probeVersion: (suspend () -> String?)? = null,
        discover: suspend () -> List<ProfileToolEntry>
    ): ProfileInventory {
        active.compute(key) { _, count -> (count ?: java.util.concurrent.atomic.AtomicInteger()).also { it.incrementAndGet() } }
        try {
            return reconcileActive(key, force, autoUpdate, current, providerVersion, probeVersion, discover)
        } finally {
            active.computeIfPresent(key) { _, count -> count.takeIf { it.decrementAndGet() > 0 } }
        }
    }

    private suspend fun reconcileActive(
        key: ProfileInventoryKey,
        force: Boolean,
        autoUpdate: Boolean,
        current: suspend () -> Boolean,
        providerVersion: () -> String?,
        probeVersion: (suspend () -> String?)?,
        discover: suspend () -> List<ProfileToolEntry>
    ): ProfileInventory {
        val lifetime = profileLifetimes.computeIfAbsent(key.profile) { Any() }
        val requestedAt = System.currentTimeMillis()
        suspend fun requireAuthority() {
            check(profileLifetimes[key.profile] === lifetime && current() && profileLifetimes[key.profile] === lifetime) { "Profile inventory authority changed" }
        }
        requireAuthority()
        return discovery.refresh(key, force) { coalesced ->
            val sourceEpoch = sourceEpochs.computeIfAbsent(key.source) { Any() }
            suspend fun requireCurrent() {
                check(sourceEpochs[key.source] === sourceEpoch) { "Profile inventory source changed" }
                requireAuthority()
                check(sourceEpochs[key.source] === sourceEpoch) { "Profile inventory source changed" }
            }
            requireCurrent()
            val previous = read(key)
            requireCurrent()
            if (previous != null && !previous.recovered) {
                if (coalesced && previous.checkedAt >= requestedAt || !force && !autoUpdate && previous.observedAt > 0 && previous.checkedAt >= 0) return@refresh previous
                if (!force && previous.fresh(requestedAt)) {
                    if (previous.providerVersion == null || probeVersion == null || requestedAt - previous.checkedAt in 0 until 15 * 60_000L) return@refresh previous
                    val version = probeVersion()
                    requireCurrent()
                    if (version == previous.providerVersion) {
                        mutation.withLock {
                            requireCurrent()
                            for (storage in listOfNotNull(helper, recovery)) {
                                inventoryMetadata { withContext(Dispatchers.IO) { storage.writableDatabase.execSQL("UPDATE snapshot SET checked=? WHERE profile=? AND source=? AND authority=? AND observed=?", arrayOf<Any>(requestedAt, key.profile, key.source, key.authority, previous.observedAt)) } }
                            }
                        }
                        requireCurrent()
                        return@refresh previous.copy(checkedAt = requestedAt)
                    }
                }
            }
            requireCurrent()
            val discovered = discover()
            requireCurrent()
            val tools = dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkGate.run("profile_inventory_contracts") {
                discovered.groupBy { it.name }.values.map { group ->
                    require(group.all { it == group.first() }) { "Conflicting tool definitions" }
                    val entry = group.first().also { it.validate() }
                    if (key.source == "native") entry else entry.copy(schemaDialectVersion = 0).compileAdmission { work.compiledEntries.incrementAndGet() }
                }.sortedBy { it.name }
            }
            require(tools.map { it.alias }.distinct().size == tools.size) { "Ambiguous model tool name" }
            val prepared = ProfileToolInventoryStorage.prepare(tools)
            val observed = System.currentTimeMillis()
            val version = providerVersion()
            val saved = mutation.withLock {
                requireCurrent()
                inventoryMetadata { publish(key, prepared, observed, version) } != null
            }
            requireCurrent()
            ProfileInventory(prepared.entries, observed, providerVersion = version, persisted = saved)
        }
    }

    private suspend fun publish(key: ProfileInventoryKey, prepared: ProfileToolInventoryStorage.Prepared, observed: Long, version: String?) {
        val protected = active.keys.toSet()
        try {
            primaryStore.publish(key, prepared, observed, version, protected)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (dev.chungjungsoo.gptmobile.data.agent.memoryDeferred(failure) != null) throw failure
            val backup = recoveryStore ?: throw failure
            backup.publish(key, prepared, observed, version, protected)
            return
        }
        recoveryStore?.let { inventoryMetadata { it.publish(key, prepared, observed, version, protected) } }
    }

    internal suspend fun observe(key: ProfileInventoryKey, tool: ProfileToolEntry, callId: String, error: String?, at: Long = System.currentTimeMillis(), action: String? = null, dispatched: Boolean = true) = io { db ->
        val id = GitHubRepositoryStateStore.digest(callId)
        val code = error?.takeIf { it.matches(Regex("[A-Z0-9_]{1,96}")) } ?: error?.let { "TOOL_FAILURE" }
        if (!dispatched && ProfileToolFailureKnowledge.remedy(code) == null) return@io
        val actionSchema = (tool.input["properties"] as? kotlinx.serialization.json.JsonObject)?.get("action") as? kotlinx.serialization.json.JsonObject
        val safeAction = action?.takeIf { value ->
            value.matches(Regex("[a-z][a-z0-9_]{0,63}")) &&
                (actionSchema?.get("enum") as? kotlinx.serialization.json.JsonArray)?.contains(kotlinx.serialization.json.JsonPrimitive(value)) == true
        }
        // Unknown action identity cannot clear a different action's retained failure.
        val policy = if (code == null && actionSchema != null && safeAction == null) 0 else ProfileToolFailureKnowledge.VERSION
        db.transaction {
            db.execSQL(
                "INSERT OR IGNORE INTO event(profile,source,authority,fingerprint,name,call,error,at,action,dispatched,policy) SELECT ?,?,?,?,?,?,?,?,?,?,? WHERE EXISTS(SELECT 1 FROM snapshot WHERE profile=? AND source=? AND authority=?)",
                arrayOf<Any?>(key.profile, key.source, key.authority, tool.fingerprint, tool.name, id, code, at, safeAction, if (dispatched) 1 else 0, policy, key.profile, key.source, key.authority)
            )
            db.execSQL("DELETE FROM event WHERE rowid IN (SELECT rowid FROM event WHERE profile=? AND source=? ORDER BY at DESC,rowid DESC LIMIT -1 OFFSET 2048)", arrayOf(key.profile, key.source))
        }
    }

    internal suspend fun health(key: ProfileInventoryKey, now: Long? = null): Map<String, ProfileToolHealth> = io { db ->
        val results = mutableMapOf<String, ProfileToolHealth>()
        val window = if (now == null) "" else " AND at>? AND at<=?"
        val arguments = if (now == null) key.args() else arrayOf<Any>(key.profile, key.source, key.authority, now - ProfileToolFailureKnowledge.MAX_AGE_MS, now)
        db.query("SELECT fingerprint, error, at FROM event WHERE profile=? AND source=? AND authority=? AND dispatched=1$window ORDER BY at,rowid", arguments).use { rows ->
            while (rows.moveToNext()) {
                val fingerprint = rows.getString(0)
                val error = rows.getString(1)
                val old = results[fingerprint]
                results[fingerprint] = ProfileToolHealth.observe(old, error, rows.getLong(2))
            }
        }
        results
    }

    /** Current source/model/authority and schema only. Old policy, expired and future-dated rows stay inert. */
    internal suspend fun failureLessons(key: ProfileInventoryKey, tools: List<ProfileToolEntry>, now: Long = System.currentTimeMillis()): List<ProfileToolFailureKnowledge.Lesson> = io { db ->
        val observations = mutableListOf<ProfileToolFailureKnowledge.Observation>()
        db.query(
            "SELECT fingerprint,action,error,at,policy,rowid FROM event WHERE profile=? AND source=? AND authority=? AND policy=? AND at>? AND at<=? ORDER BY at DESC,rowid DESC LIMIT 2048",
            arrayOf<Any>(key.profile, key.source, key.authority, ProfileToolFailureKnowledge.VERSION, now - ProfileToolFailureKnowledge.MAX_AGE_MS, now)
        ).use { rows ->
            while (rows.moveToNext()) observations += ProfileToolFailureKnowledge.Observation(rows.getString(0), rows.getString(1), rows.getString(2), rows.getLong(3), rows.getInt(4), rows.getLong(5))
        }
        ProfileToolFailureKnowledge.lessons(observations, tools.mapTo(mutableSetOf()) { it.fingerprint }, now)
    }

    /** Bounded execution metadata only; arguments, results and original call IDs are never returned. */
    internal suspend fun recentHistory(key: ProfileInventoryKey, limit: Int = 20): List<ProfileToolObservation> = io { db ->
        val results = mutableListOf<ProfileToolObservation>()
        db.query("SELECT fingerprint,name,error,at FROM event WHERE profile=? AND source=? AND authority=? ORDER BY at DESC,rowid DESC LIMIT ?", key.args() + limit.coerceIn(1, 64)).use { rows ->
            while (rows.moveToNext()) results += ProfileToolObservation(rows.getString(0), rows.getString(1), rows.getString(2), rows.getLong(3))
        }
        results
    }

    /** Compare only two intact generations under the same authority. Unknown history stays unknown. */
    internal suspend fun changes(key: ProfileInventoryKey): ProfileToolInventoryChanges? = primaryStore.changes(key)

    private val recoveryAttempts = linkedMapOf<ProfileInventoryKey, Long>()

    /** A bad call can refresh its own source once per minute. A superseded contract cannot expire a newer one. */
    internal suspend fun beginRecovery(key: ProfileInventoryKey, entry: ProfileToolEntry): Boolean {
        val now = System.currentTimeMillis()
        val admitted = synchronized(recoveryAttempts) {
            recoveryAttempts.entries.removeAll { now - it.value !in 0 until 60_000L }
            if (key in recoveryAttempts) {
                false
            } else {
                if (recoveryAttempts.size >= 256) recoveryAttempts.remove(recoveryAttempts.keys.first())
                recoveryAttempts[key] = now
                true
            }
        }
        if (!admitted) return false
        return mutation.withLock {
            val snapshot = read(key) ?: return@withLock false
            if (snapshot.tools.none { it.name == entry.name && it.recordDigest == entry.recordDigest }) return@withLock false
            expire(key)
            true
        }
    }

    internal suspend fun expire(key: ProfileInventoryKey) {
        for (storage in listOfNotNull(helper, recovery)) {
            inventoryMetadata { withContext(Dispatchers.IO) { storage.writableDatabase.execSQL("UPDATE snapshot SET checked=-1 WHERE profile=? AND source=? AND authority=?", key.args()) } }
        }
    }

    /** Notifications expire metadata only. They never supply a schema or authorize a tool. */
    internal suspend fun invalidateSource(source: String) = mutation.withLock {
        sourceEpochs[source] = Any()
        discovery.forget { it.source == source }
        for (storage in listOfNotNull(helper, recovery)) {
            inventoryMetadata {
                withContext(Dispatchers.IO) {
                    storage.writableDatabase.execSQL("UPDATE snapshot SET checked=-1 WHERE source=? AND checked>=0", arrayOf(source))
                }
            }
        }
    }

    internal suspend fun forget(profile: String) = mutation.withLock {
        profileLifetimes.remove(profile)
        discovery.forget { it.profile == profile }
        synchronized(recoveryAttempts) { recoveryAttempts.keys.removeAll { it.profile == profile } }
        var failure: Exception? = null
        for (store in listOfNotNull(primaryStore, recoveryStore)) {
            try {
                store.forget(profile)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failure = error
            }
        }
        failure?.let { throw it }
        Unit
    }

    private suspend fun <T> io(block: (SupportSQLiteDatabase) -> T): T = withContext(Dispatchers.IO) { block(helper.writableDatabase) }

    companion object {
        private fun encryptedFactory(context: Context) = EncryptedChatDatabase(context, dev.chungjungsoo.gptmobile.data.security.AndroidSecretVault(context, "gptmobile_profile_tool_database_v1", "profile-tool-database-keys"))

        private fun ProfileInventoryKey.args(): Array<Any> = arrayOf(profile, source, authority)

        internal fun open(context: Context, factory: SupportSQLiteOpenHelper.Factory, name: String = "profile-tool-inventory.db"): SupportSQLiteOpenHelper =
            factory.create(
                SupportSQLiteOpenHelper.Configuration.builder(context).name(name).callback(
                    object : SupportSQLiteOpenHelper.Callback(3) {
                        override fun onConfigure(db: SupportSQLiteDatabase) = db.setForeignKeyConstraintsEnabled(true)
                        override fun onCreate(db: SupportSQLiteDatabase) = ProfileToolInventoryStorage.create(db)
                        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = ProfileToolInventoryStorage.migrate(db, oldVersion, newVersion)
                    }
                ).build()
            )

        private inline fun <T> SupportSQLiteDatabase.transaction(block: () -> T): T {
            beginTransaction()
            return try {
                block().also { setTransactionSuccessful() }
            } finally {
                endTransaction()
            }
        }
    }
}

internal suspend fun <T> inventoryMetadata(block: suspend () -> T): T? = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: Exception) {
    if (dev.chungjungsoo.gptmobile.data.agent.memoryDeferred(failure) != null) throw failure
    null
}
