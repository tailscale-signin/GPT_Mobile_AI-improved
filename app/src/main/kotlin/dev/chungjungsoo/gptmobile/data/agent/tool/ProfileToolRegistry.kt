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
import kotlinx.serialization.json.Json

/** Two independently checksummed generations. A source publishes only after its final discovery page. */
@Singleton
class ProfileToolRegistry internal constructor(private val helper: SupportSQLiteOpenHelper, private val recovery: SupportSQLiteOpenHelper? = null) {
    @Inject constructor(@ApplicationContext context: Context) : this(open(context, encryptedFactory(context)), open(context, encryptedFactory(context), "profile-tool-recovery.db"))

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
        inventoryMetadata { readFrom(helper, key) } ?: recovery?.let { backup ->
            inventoryMetadata { readFrom(backup, key)?.copy(recovered = true) }
        }

    private suspend fun readFrom(storage: SupportSQLiteOpenHelper, key: ProfileInventoryKey): ProfileInventory? = withContext(Dispatchers.IO) {
        val db = storage.readableDatabase
        db.transaction {
            db.query("SELECT slot, observed, digest, version, checked FROM snapshot WHERE profile=? AND source=? AND authority=? ORDER BY serial DESC", key.args()).use { rows ->
                var recovered = false
                while (rows.moveToNext()) {
                    val slot = rows.getInt(0)
                    val expected = rows.getString(2)
                    val entries = mutableListOf<ProfileToolEntry>()
                    val valid = try {
                        db.query("SELECT body FROM entry WHERE profile=? AND source=? AND authority=? AND slot=? ORDER BY ordinal", arrayOf<Any>(key.profile, key.source, key.authority, slot)).use { items ->
                            while (items.moveToNext()) entries += Json.decodeFromString<ProfileToolEntry>(items.getString(0))
                        }
                        digest(entries) == expected
                    } catch (_: IllegalArgumentException) {
                        false
                    }
                    if (valid) return@transaction ProfileInventory(entries, rows.getLong(1), recovered, rows.getString(3), rows.getLong(4))
                    recovered = true
                }
                null
            }
        }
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
        val lifetime = profileLifetimes.computeIfAbsent(key.profile) { Any() }
        val requestedAt = System.currentTimeMillis()
        suspend fun requireCurrent() {
            check(profileLifetimes[key.profile] === lifetime && current() && profileLifetimes[key.profile] === lifetime) { "Profile inventory authority changed" }
        }
        requireCurrent()
        return discovery.refresh(key, force) { coalesced ->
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
                            io { db -> db.execSQL("UPDATE snapshot SET checked=? WHERE profile=? AND source=? AND authority=? AND observed=?", arrayOf<Any>(requestedAt, key.profile, key.source, key.authority, previous.observedAt)) }
                        }
                        requireCurrent()
                        return@refresh previous.copy(checkedAt = requestedAt)
                    }
                }
            }
            requireCurrent()
            val tools = discover().groupBy { it.name }.values.map { group ->
                require(group.all { it == group.first() }) { "Conflicting tool definitions" }
                group.first().also { it.validate() }
            }.sortedBy { it.name }
            require(tools.map { it.alias }.distinct().size == tools.size) { "Ambiguous model tool name" }
            val observed = System.currentTimeMillis()
            val version = providerVersion()
            val saved = mutation.withLock {
                requireCurrent()
                inventoryMetadata { publish(key, tools, observed, version) } != null
            }
            requireCurrent()
            ProfileInventory(tools, observed, providerVersion = version, persisted = saved)
        }
    }

    private suspend fun publish(key: ProfileInventoryKey, entries: List<ProfileToolEntry>, observed: Long, version: String?) {
        try {
            publishTo(helper, key, entries, observed, version)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            val backup = recovery ?: throw failure
            publishTo(backup, key, entries, observed, version)
            return
        }
        recovery?.let { inventoryMetadata { publishTo(it, key, entries, observed, version) } }
    }

    private suspend fun publishTo(storage: SupportSQLiteOpenHelper, key: ProfileInventoryKey, entries: List<ProfileToolEntry>, observed: Long, version: String?) = withContext(Dispatchers.IO) {
        val db = storage.writableDatabase
        val digest = digest(entries)
        db.transaction {
            val serial = db.query("SELECT COALESCE(MAX(serial),0) FROM snapshot WHERE profile=? AND source=? AND authority=?", key.args()).use {
                it.moveToFirst()
                it.getLong(0) + 1
            }
            // Keep the verified generation when repairing a corrupt current one.
            val retained = readValidSlot(db, key)
            if (retained != null) {
                val updated = db.compileStatement("UPDATE snapshot SET observed=?,checked=?,version=? WHERE profile=? AND source=? AND authority=? AND slot=? AND digest=?").use { update ->
                    update.bindLong(1, observed)
                    update.bindLong(2, observed)
                    if (version == null) update.bindNull(3) else update.bindString(3, version)
                    update.bindString(4, key.profile)
                    update.bindString(5, key.source)
                    update.bindString(6, key.authority)
                    update.bindLong(7, retained.toLong())
                    update.bindString(8, digest)
                    update.executeUpdateDelete()
                }
                if (updated > 0) {
                    db.execSQL("DELETE FROM snapshot WHERE profile=? AND source=? AND authority=? AND serial>? AND slot<>?", arrayOf<Any>(key.profile, key.source, key.authority, serialOf(db, key, retained), retained))
                    return@transaction
                }
            }
            val slot = if (retained == 0) 1 else 0
            db.execSQL("DELETE FROM snapshot WHERE profile=? AND source=? AND authority=? AND slot=?", arrayOf<Any>(key.profile, key.source, key.authority, slot))
            db.execSQL("INSERT INTO snapshot VALUES(?,?,?,?,?,?,?,?,?)", arrayOf<Any?>(key.profile, key.source, key.authority, slot, serial, observed, digest, version, observed))
            db.compileStatement("INSERT INTO entry VALUES(?,?,?,?,?,?)").use { insert ->
                entries.forEachIndexed { ordinal, entry ->
                    insert.bindString(1, key.profile)
                    insert.bindString(2, key.source)
                    insert.bindString(3, key.authority)
                    insert.bindLong(4, slot.toLong())
                    insert.bindLong(5, ordinal.toLong())
                    insert.bindString(6, Json.encodeToString(ProfileToolEntry.serializer(), entry))
                    insert.executeInsert()
                }
            }
        }
    }

    private fun serialOf(db: SupportSQLiteDatabase, key: ProfileInventoryKey, slot: Int): Long =
        db.query("SELECT serial FROM snapshot WHERE profile=? AND source=? AND authority=? AND slot=?", arrayOf<Any>(key.profile, key.source, key.authority, slot)).use {
            check(it.moveToFirst())
            it.getLong(0)
        }

    private fun readValidSlot(db: SupportSQLiteDatabase, key: ProfileInventoryKey): Int? =
        db.query("SELECT slot,digest FROM snapshot WHERE profile=? AND source=? AND authority=? ORDER BY serial DESC", key.args()).use { rows ->
            while (rows.moveToNext()) {
                val slot = rows.getInt(0)
                val hashes = mutableListOf<String>()
                db.query("SELECT body FROM entry WHERE profile=? AND source=? AND authority=? AND slot=? ORDER BY ordinal", arrayOf<Any>(key.profile, key.source, key.authority, slot)).use { items ->
                    while (items.moveToNext()) hashes += GitHubRepositoryStateStore.digest(items.getString(0))
                }
                if (GitHubRepositoryStateStore.digest(hashes.joinToString()) == rows.getString(1)) return slot
            }
            null
        }

    internal suspend fun observe(key: ProfileInventoryKey, tool: ProfileToolEntry, callId: String, error: String?, at: Long = System.currentTimeMillis()) = io { db ->
        val id = GitHubRepositoryStateStore.digest(callId)
        val code = error?.takeIf { it.matches(Regex("[A-Z0-9_]{1,96}")) } ?: error?.let { "TOOL_FAILURE" }
        db.transaction {
            db.execSQL(
                "INSERT OR IGNORE INTO event SELECT ?,?,?,?,?,?,?,? WHERE EXISTS(SELECT 1 FROM snapshot WHERE profile=? AND source=? AND authority=?)",
                arrayOf<Any?>(key.profile, key.source, key.authority, tool.fingerprint, tool.name, id, code, at, key.profile, key.source, key.authority)
            )
            db.execSQL("DELETE FROM event WHERE rowid IN (SELECT rowid FROM event WHERE profile=? AND source=? ORDER BY at DESC,rowid DESC LIMIT -1 OFFSET 2048)", arrayOf(key.profile, key.source))
        }
    }

    internal suspend fun health(key: ProfileInventoryKey): Map<String, ProfileToolHealth> = io { db ->
        val results = mutableMapOf<String, ProfileToolHealth>()
        db.query("SELECT fingerprint, error, at FROM event WHERE profile=? AND source=? AND authority=? ORDER BY at,rowid", key.args()).use { rows ->
            while (rows.moveToNext()) {
                val fingerprint = rows.getString(0)
                val error = rows.getString(1)
                val old = results[fingerprint]
                results[fingerprint] = ProfileToolHealth.observe(old, error, rows.getLong(2))
            }
        }
        results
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
    internal suspend fun changes(key: ProfileInventoryKey): ProfileToolInventoryChanges? = withContext(Dispatchers.IO) {
        val db = helper.readableDatabase
        db.transaction {
            val generations = mutableListOf<Pair<Long, List<ProfileToolEntry>>>()
            db.query("SELECT slot,observed,digest FROM snapshot WHERE profile=? AND source=? AND authority=? ORDER BY serial DESC LIMIT 2", key.args()).use { snapshots ->
                while (snapshots.moveToNext()) {
                    val entries = mutableListOf<ProfileToolEntry>()
                    val slot = snapshots.getInt(0)
                    val valid = try {
                        db.query("SELECT body FROM entry WHERE profile=? AND source=? AND authority=? AND slot=? ORDER BY ordinal", arrayOf<Any>(key.profile, key.source, key.authority, slot)).use { items ->
                            while (items.moveToNext()) entries += Json.decodeFromString<ProfileToolEntry>(items.getString(0))
                        }
                        digest(entries) == snapshots.getString(2)
                    } catch (_: IllegalArgumentException) {
                        false
                    }
                    if (!valid) return@transaction null
                    generations += snapshots.getLong(1) to entries
                }
            }
            if (generations.size != 2) return@transaction null
            ProfileToolInventoryChanges.compare(generations[1].second, generations[0].second, generations[1].first, generations[0].first)
        }
    }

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

    internal suspend fun expire(key: ProfileInventoryKey) = io { db ->
        db.execSQL("UPDATE snapshot SET checked=-1 WHERE profile=? AND source=? AND authority=?", key.args())
    }

    internal suspend fun forget(profile: String) = mutation.withLock {
        profileLifetimes.remove(profile)
        discovery.forget { it.profile == profile }
        synchronized(recoveryAttempts) { recoveryAttempts.keys.removeAll { it.profile == profile } }
        withContext(Dispatchers.IO) {
            var failure: Exception? = null
            for (store in listOfNotNull(helper, recovery)) {
                try {
                    val db = store.writableDatabase
                    db.transaction {
                        db.execSQL("DELETE FROM snapshot WHERE profile=?", arrayOf(profile))
                        db.execSQL("DELETE FROM event WHERE profile=?", arrayOf(profile))
                    }
                } catch (error: Exception) {
                    failure = error
                }
            }
            failure?.let { throw it }
            Unit
        }
    }

    private suspend fun <T> io(block: (SupportSQLiteDatabase) -> T): T = withContext(Dispatchers.IO) { block(helper.writableDatabase) }

    companion object {
        private fun encryptedFactory(context: Context) = EncryptedChatDatabase(context, dev.chungjungsoo.gptmobile.data.security.AndroidSecretVault(context, "gptmobile_profile_tool_database_v1", "profile-tool-database-keys"))

        private fun digest(entries: List<ProfileToolEntry>) = GitHubRepositoryStateStore.digest(entries.joinToString { it.recordDigest })
        private fun ProfileInventoryKey.args(): Array<Any> = arrayOf(profile, source, authority)

        internal fun open(context: Context, factory: SupportSQLiteOpenHelper.Factory, name: String = "profile-tool-inventory.db"): SupportSQLiteOpenHelper =
            factory.create(
                SupportSQLiteOpenHelper.Configuration.builder(context).name(name).callback(
                    object : SupportSQLiteOpenHelper.Callback(1) {
                        override fun onConfigure(db: SupportSQLiteDatabase) = db.setForeignKeyConstraintsEnabled(true)
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            db.execSQL("CREATE TABLE snapshot(profile TEXT, source TEXT, authority TEXT NOT NULL, slot INTEGER, serial INTEGER NOT NULL, observed INTEGER NOT NULL, digest TEXT NOT NULL, version TEXT, checked INTEGER NOT NULL, PRIMARY KEY(profile,source,authority,slot))")
                            db.execSQL("CREATE TABLE entry(profile TEXT, source TEXT, authority TEXT, slot INTEGER, ordinal INTEGER, body TEXT NOT NULL, PRIMARY KEY(profile,source,authority,slot,ordinal), FOREIGN KEY(profile,source,authority,slot) REFERENCES snapshot(profile,source,authority,slot) ON DELETE CASCADE)")
                            db.execSQL("CREATE TABLE event(profile TEXT, source TEXT, authority TEXT, fingerprint TEXT, name TEXT, call TEXT, error TEXT, at INTEGER NOT NULL, PRIMARY KEY(profile,source,authority,call,name))")
                        }
                        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Unsupported tool inventory version")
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
} catch (_: Exception) {
    null
}
