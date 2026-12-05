package dev.chungjungsoo.gptmobile.data.agent.tool

import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkGate
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Work counters contain no tool names, schemas, profile IDs or credentials. */
internal class ProfileInventoryWork {
    val warmReads = AtomicLong()
    val decodedEntries = AtomicLong()
    val compiledEntries = AtomicLong()
    val writtenDeclarations = AtomicLong()
    val retiredAuthorities = AtomicLong()
}

/**
 * Disposable full declarations shared by two verified generation manifests.
 * A database epoch invalidates the bounded warm cache even for writes made by
 * another connection; a schema cookie also detects missing/dropped tables.
 */
internal class ProfileToolInventoryStorage(
    private val helper: SupportSQLiteOpenHelper,
    private val work: ProfileInventoryWork,
    private val maxAuthoritiesPerSource: Int = 8,
    private val maxDeclarationBytes: Long = 64L * 1024 * 1024
) : dev.chungjungsoo.gptmobile.data.diagnostics.IntelligenceMemoryOwner {
    private data class Stamp(val epoch: String, val schema: Long)
    private data class Verified(val slot: Int, val digest: String, val inventory: ProfileInventory, val bytes: Long)
    private data class Warm(val stamp: Stamp, val verified: Verified)
    private val warm = LinkedHashMap<ProfileInventoryKey, Warm>(16, 0.75f, true)

    init {
        dev.chungjungsoo.gptmobile.data.diagnostics.IntelligenceMemoryPressure.register(this)
    }

    override fun releaseOptionalMemory(): Long = synchronized(warm) {
        val weight = warm.values.sumOf { it.verified.bytes * 8 + it.verified.inventory.tools.size * 256L }
        warm.clear()
        weight
    }

    suspend fun read(key: ProfileInventoryKey): ProfileInventory? = withContext(Dispatchers.IO) {
        val cached = helper.readableDatabase.transaction { cached(this, key) }
        if (cached != null) return@withContext cached.inventory
        val bytes = helper.readableDatabase.query(
            "SELECT COALESCE(SUM(d.bytes),0) FROM entry e JOIN declaration d ON d.profile=e.profile AND d.source=e.source AND d.digest=e.digest WHERE e.profile=? AND e.source=? AND e.authority=?",
            key.args()
        ).use {
            it.moveToFirst()
            it.getLong(0).coerceIn(0, MAX_CATALOGUE_BYTES * 2)
        }
        JavaHeapWorkGate.run("profile_inventory_decode", estimatedAllocationBytes = bytes * 8 + 1024 * 1024) {
            withContext(Dispatchers.IO) {
                helper.readableDatabase.transaction { verified(this, key)?.inventory }
            }
        }
    }

    private fun cached(db: SupportSQLiteDatabase, key: ProfileInventoryKey): Verified? {
        val stamp = stamp(db, key)
        return synchronized(warm) {
            warm[key]?.takeIf { it.stamp == stamp }?.verified?.also { work.warmReads.incrementAndGet() }
        }
    }

    private fun retain(db: SupportSQLiteDatabase, key: ProfileInventoryKey, value: Verified) {
        val weight = value.bytes * 8 + value.inventory.tools.size * 256L
        synchronized(warm) {
            warm.remove(key)
            if (weight > WARM_BYTES) return
            warm[key] = Warm(stamp(db, key), value)
            while (warm.size > 16 || warm.values.sumOf { it.verified.bytes * 8 + it.verified.inventory.tools.size * 256L } > WARM_BYTES) {
                warm.remove(warm.keys.first())
            }
        }
    }

    private fun stamp(db: SupportSQLiteDatabase, key: ProfileInventoryKey): Stamp {
        val epoch = db.query("SELECT value FROM inventory_epoch WHERE profile=? AND source=?", arrayOf<Any?>(key.profile, key.source)).use { if (it.moveToFirst()) it.getString(0) else "missing" }
        val schema = db.query("PRAGMA schema_version").use {
            it.moveToFirst()
            it.getLong(0)
        }
        return Stamp(epoch, schema)
    }

    private fun verified(db: SupportSQLiteDatabase, key: ProfileInventoryKey): Verified? {
        cached(db, key)?.let { return it }
        db.query("SELECT slot,observed,digest,version,checked FROM snapshot WHERE profile=? AND source=? AND authority=? ORDER BY serial DESC", key.args()).use { rows ->
            var recovered = false
            while (rows.moveToNext()) {
                val decoded = decode(db, key, rows.getInt(0), rows.getString(2))
                if (decoded != null) {
                    return Verified(rows.getInt(0), rows.getString(2), ProfileInventory(decoded.first, rows.getLong(1), recovered, rows.getString(3), rows.getLong(4)), decoded.second).also { retain(db, key, it) }
                }
                recovered = true
            }
        }
        return null
    }

    private fun decode(db: SupportSQLiteDatabase, key: ProfileInventoryKey, slot: Int, expected: String): Pair<List<ProfileToolEntry>, Long>? = try {
        val entries = mutableListOf<ProfileToolEntry>()
        val hashes = mutableListOf<String>()
        var bytes = 0L
        db.query(
            "SELECT e.ordinal,e.digest,d.body FROM entry e LEFT JOIN declaration d ON d.profile=e.profile AND d.source=e.source AND d.digest=e.digest WHERE e.profile=? AND e.source=? AND e.authority=? AND e.slot=? ORDER BY e.ordinal",
            key.args() + slot
        ).use { rows ->
            while (rows.moveToNext()) {
                require(rows.getInt(0) == entries.size && entries.size < MAX_ENTRIES)
                require(!rows.isNull(2))
                val body = rows.getString(2)
                bytes += body.toByteArray().size
                require(bytes <= MAX_CATALOGUE_BYTES)
                val hash = GitHubRepositoryStateStore.digest(body)
                require(hash == rows.getString(1))
                hashes += hash
                val entry = Json.decodeFromString<ProfileToolEntry>(body).also { it.validate() }
                entries += if (key.source == "native") entry else entry.compileAdmission { work.compiledEntries.incrementAndGet() }
                work.decodedEntries.incrementAndGet()
            }
        }
        require(GitHubRepositoryStateStore.digest(hashes.joinToString()) == expected)
        entries.toList() to bytes
    } catch (_: IllegalArgumentException) {
        null
    }

    suspend fun publish(key: ProfileInventoryKey, prepared: Prepared, observed: Long, version: String?, protected: Set<ProfileInventoryKey>) =
        JavaHeapWorkGate.run("profile_inventory_publish", estimatedAllocationBytes = prepared.bytes * 8 + 1024 * 1024) {
            withContext(Dispatchers.IO) {
                helper.writableDatabase.transaction {
                    val db = this
                    val previous = verified(db, key)
                    if (previous?.digest == prepared.digest) {
                        db.execSQL("UPDATE snapshot SET observed=?,checked=?,version=? WHERE profile=? AND source=? AND authority=? AND slot=?", arrayOf<Any?>(observed, observed, version, key.profile, key.source, key.authority, previous.slot))
                        db.execSQL("DELETE FROM snapshot WHERE profile=? AND source=? AND authority=? AND serial>(SELECT serial FROM snapshot WHERE profile=? AND source=? AND authority=? AND slot=?)", arrayOf<Any>(key.profile, key.source, key.authority, key.profile, key.source, key.authority, previous.slot))
                        trim(db, key, protected)
                        retain(db, key, previous.copy(inventory = previous.inventory.copy(observedAt = observed, checkedAt = observed, recovered = false, providerVersion = version)))
                        return@transaction
                    }
                    val serial = db.query("SELECT COALESCE(MAX(serial),0)+1 FROM snapshot WHERE profile=? AND source=? AND authority=?", key.args()).use {
                        it.moveToFirst()
                        it.getLong(0)
                    }
                    val slot = if (previous?.slot == 0) 1 else 0
                    db.execSQL("DELETE FROM snapshot WHERE profile=? AND source=? AND authority=? AND slot=?", key.args() + slot)
                    db.execSQL("INSERT INTO snapshot VALUES(?,?,?,?,?,?,?,?,?)", arrayOf<Any?>(key.profile, key.source, key.authority, slot, serial, observed, prepared.digest, version, observed))
                    db.compileStatement("INSERT INTO declaration(profile,source,digest,body,bytes) VALUES(?,?,?,?,?) ON CONFLICT(profile,source,digest) DO UPDATE SET body=excluded.body,bytes=excluded.bytes WHERE declaration.body<>excluded.body OR declaration.bytes<>excluded.bytes").use { declaration ->
                        db.compileStatement("INSERT INTO entry VALUES(?,?,?,?,?,?)").use { entry ->
                            prepared.records.forEachIndexed { ordinal, record ->
                                declaration.bindString(1, key.profile)
                                declaration.bindString(2, key.source)
                                declaration.bindString(3, record.digest)
                                declaration.bindString(4, record.body)
                                declaration.bindLong(5, record.bytes)
                                work.writtenDeclarations.addAndGet(declaration.executeUpdateDelete().toLong())
                                entry.bindString(1, key.profile)
                                entry.bindString(2, key.source)
                                entry.bindString(3, key.authority)
                                entry.bindLong(4, slot.toLong())
                                entry.bindLong(5, ordinal.toLong())
                                entry.bindString(6, record.digest)
                                entry.executeInsert()
                            }
                        }
                    }
                    trim(db, key, protected)
                    retain(db, key, Verified(slot, prepared.digest, ProfileInventory(prepared.entries, observed, providerVersion = version), prepared.bytes))
                }
            }
        }

    /** Current publication and active refreshes cannot be selected for metadata eviction. */
    private fun trim(db: SupportSQLiteDatabase, current: ProfileInventoryKey, protected: Set<ProfileInventoryKey>) {
        val authorities = mutableListOf<ProfileInventoryKey>()
        db.query("SELECT profile,source,authority,MAX(observed) AS recent FROM snapshot GROUP BY profile,source,authority ORDER BY recent DESC,profile,source,authority").use { rows ->
            while (rows.moveToNext()) authorities += ProfileInventoryKey(rows.getString(0), rows.getString(1), rows.getString(2))
        }
        val retained = authorities.filter { it.profile == current.profile && it.source == current.source }
        val removed = mutableSetOf<ProfileInventoryKey>()
        fun retire(key: ProfileInventoryKey) {
            if (key == current || key in protected || !removed.add(key)) return
            db.execSQL("DELETE FROM snapshot WHERE profile=? AND source=? AND authority=?", key.args())
            db.execSQL("DELETE FROM event WHERE profile=? AND source=? AND authority=?", key.args())
            synchronized(warm) { warm.remove(key) }
            work.retiredAuthorities.incrementAndGet()
        }
        var remaining = maxAuthoritiesPerSource.coerceAtLeast(1) - retained.count { it == current || it in protected }
        for (key in retained) {
            if (key == current || key in protected) continue
            if (remaining-- <= 0) retire(key)
        }
        fun collect() {
            db.execSQL("DELETE FROM declaration WHERE NOT EXISTS(SELECT 1 FROM entry e WHERE e.profile=declaration.profile AND e.source=declaration.source AND e.digest=declaration.digest)")
        }
        collect()
        fun storedBytes() = db.query("SELECT COALESCE(SUM(bytes),0) FROM declaration").use {
            it.moveToFirst()
            it.getLong(0)
        }
        if (storedBytes() > maxDeclarationBytes) {
            for (key in authorities.asReversed()) {
                retire(key)
                collect()
                if (storedBytes() <= maxDeclarationBytes) break
            }
        }
        db.execSQL("DELETE FROM inventory_epoch WHERE NOT EXISTS(SELECT 1 FROM snapshot s WHERE s.profile=inventory_epoch.profile AND s.source=inventory_epoch.source)")
    }

    suspend fun changes(key: ProfileInventoryKey): ProfileToolInventoryChanges? = JavaHeapWorkGate.run("profile_inventory_changes") {
        withContext(Dispatchers.IO) {
            helper.readableDatabase.transaction {
                val generations = mutableListOf<Pair<Long, List<ProfileToolEntry>>>()
                query("SELECT slot,observed,digest FROM snapshot WHERE profile=? AND source=? AND authority=? ORDER BY serial DESC LIMIT 2", key.args()).use { rows ->
                    while (rows.moveToNext()) {
                        val decoded = decode(this, key, rows.getInt(0), rows.getString(2)) ?: return@transaction null
                        generations += rows.getLong(1) to decoded.first
                    }
                }
                if (generations.size != 2) return@transaction null
                ProfileToolInventoryChanges.compare(generations[1].second, generations[0].second, generations[1].first, generations[0].first)
            }
        }
    }

    suspend fun forget(profile: String) = withContext(Dispatchers.IO) {
        helper.writableDatabase.transaction {
            execSQL("DELETE FROM snapshot WHERE profile=?", arrayOf<Any?>(profile))
            execSQL("DELETE FROM declaration WHERE profile=?", arrayOf<Any?>(profile))
            execSQL("DELETE FROM event WHERE profile=?", arrayOf<Any?>(profile))
            execSQL("DELETE FROM inventory_epoch WHERE profile=?", arrayOf<Any?>(profile))
        }
        synchronized(warm) { warm.keys.removeAll { it.profile == profile } }
    }

    internal data class Record(val digest: String, val body: String, val bytes: Long)
    internal data class Prepared(val entries: List<ProfileToolEntry>, val records: List<Record>, val digest: String, val bytes: Long)

    companion object {
        private const val MAX_ENTRIES = 4096
        private const val MAX_CATALOGUE_BYTES = 16L * 1024 * 1024
        private const val WARM_BYTES = 8L * 1024 * 1024

        suspend fun prepare(entries: List<ProfileToolEntry>): Prepared {
            require(entries.size <= MAX_ENTRIES) { "Tool inventory exceeds metadata bounds" }
            val chars = entries.sumOf { it.name.length + it.alias.length + it.description.length + it.family.length + it.permission.length + it.dependencies.sumOf(String::length) + estimate(it.input) + estimate(it.output) + estimate(it.remote) + estimate(it.declaration) }
            require(chars <= MAX_CATALOGUE_BYTES) { "Tool inventory exceeds metadata bounds" }
            return JavaHeapWorkGate.run("profile_inventory_encode", estimatedAllocationBytes = chars * 8 + 1024 * 1024) {
                val records = entries.map {
                    val body = Json.encodeToString(ProfileToolEntry.serializer(), it)
                    Record(GitHubRepositoryStateStore.digest(body), body, body.toByteArray().size.toLong())
                }
                val bytes = records.sumOf { it.bytes }
                require(bytes <= MAX_CATALOGUE_BYTES) { "Tool inventory exceeds metadata bounds" }
                // A shallow list copy retains caller-owned JSON maps and dependency
                // lists. Own the exact persisted declarations once, so later caller
                // mutation cannot diverge warm reads from their verified digests.
                val owned = records.map { Json.decodeFromString<ProfileToolEntry>(it.body) }
                Prepared(owned, records, GitHubRepositoryStateStore.digest(records.joinToString { it.digest }), bytes)
            }
        }

        private fun estimate(value: JsonElement?): Long = when (value) {
            null -> 0
            is JsonPrimitive -> value.content.length.toLong() + 2
            is JsonArray -> 2 + value.sumOf { estimate(it) + 1 }
            is JsonObject -> 2 + value.entries.sumOf { it.key.length + 4 + estimate(it.value) }
        }

        fun create(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE TABLE snapshot(profile TEXT, source TEXT, authority TEXT NOT NULL, slot INTEGER, serial INTEGER NOT NULL, observed INTEGER NOT NULL, digest TEXT NOT NULL, version TEXT, checked INTEGER NOT NULL, PRIMARY KEY(profile,source,authority,slot))")
            declarations(db)
            db.execSQL("CREATE TABLE event(profile TEXT, source TEXT, authority TEXT, fingerprint TEXT, name TEXT, call TEXT, error TEXT, at INTEGER NOT NULL, action TEXT, dispatched INTEGER NOT NULL DEFAULT 1, policy INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(profile,source,authority,call,name))")
            epochs(db)
        }

        /** v1 full bodies are preserved verbatim: corrupt legacy generations stay invalid. */
        fun migrate(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
            check(oldVersion in 1..2 && newVersion in 2..3 && oldVersion < newVersion) { "Unsupported tool inventory version" }
            if (oldVersion == 1) migrateDeclarations(db)
            if (newVersion >= 3) {
                db.execSQL("ALTER TABLE event ADD COLUMN action TEXT")
                db.execSQL("ALTER TABLE event ADD COLUMN dispatched INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE event ADD COLUMN policy INTEGER NOT NULL DEFAULT 0")
            }
        }

        private fun migrateDeclarations(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE entry RENAME TO legacy_entry")
            declarations(db)
            db.query("SELECT profile,source,authority,slot,ordinal,body FROM legacy_entry").use { rows ->
                while (rows.moveToNext()) {
                    val body = rows.getString(5)
                    val digest = GitHubRepositoryStateStore.digest(body)
                    db.execSQL("INSERT OR IGNORE INTO declaration VALUES(?,?,?,?,?)", arrayOf<Any?>(rows.getString(0), rows.getString(1), digest, body, body.toByteArray().size))
                    db.execSQL("INSERT INTO entry VALUES(?,?,?,?,?,?)", arrayOf<Any?>(rows.getString(0), rows.getString(1), rows.getString(2), rows.getInt(3), rows.getInt(4), digest))
                }
            }
            db.execSQL("DROP TABLE legacy_entry")
            epochs(db)
            db.execSQL("INSERT INTO inventory_epoch SELECT DISTINCT profile,source,lower(hex(randomblob(16))) FROM snapshot GROUP BY profile,source")
        }

        private fun declarations(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE TABLE declaration(profile TEXT NOT NULL,source TEXT NOT NULL,digest TEXT NOT NULL,body TEXT NOT NULL,bytes INTEGER NOT NULL,PRIMARY KEY(profile,source,digest))")
            db.execSQL("CREATE TABLE entry(profile TEXT,source TEXT,authority TEXT,slot INTEGER,ordinal INTEGER,digest TEXT NOT NULL,PRIMARY KEY(profile,source,authority,slot,ordinal),FOREIGN KEY(profile,source,authority,slot) REFERENCES snapshot(profile,source,authority,slot) ON DELETE CASCADE,FOREIGN KEY(profile,source,digest) REFERENCES declaration(profile,source,digest))")
            db.execSQL("CREATE INDEX entry_declaration ON entry(profile,source,digest)")
        }

        private fun epochs(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE TABLE inventory_epoch(profile TEXT NOT NULL,source TEXT NOT NULL,value TEXT NOT NULL,PRIMARY KEY(profile,source))")
            for (table in listOf("snapshot", "entry", "declaration")) {
                for (action in listOf("INSERT", "UPDATE", "DELETE")) {
                    val row = if (action == "DELETE") "old" else "new"
                    val previous = if (action == "UPDATE") "INSERT OR REPLACE INTO inventory_epoch SELECT old.profile,old.source,lower(hex(randomblob(16))) WHERE old.profile<>new.profile OR old.source<>new.source;" else ""
                    db.execSQL("CREATE TRIGGER epoch_${table}_${action.lowercase()} AFTER $action ON $table BEGIN $previous INSERT OR REPLACE INTO inventory_epoch VALUES($row.profile,$row.source,lower(hex(randomblob(16)))); END")
                }
            }
        }

        private fun ProfileInventoryKey.args(): Array<Any> = arrayOf(profile, source, authority)

        private inline fun <T> SupportSQLiteDatabase.transaction(block: SupportSQLiteDatabase.() -> T): T {
            beginTransaction()
            return try {
                block().also { setTransactionSuccessful() }
            } finally {
                endTransaction()
            }
        }
    }
}
