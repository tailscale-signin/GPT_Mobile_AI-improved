package dev.chungjungsoo.gptmobile.data.backup

import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.chungjungsoo.gptmobile.data.database.RunPolicySnapshotDatabase
import dev.chungjungsoo.gptmobile.data.privacy.TemporaryConversationSql
import java.io.File

/** Copies logical rows under the caller's Room transaction, including data still in the WAL. */
internal object CompleteBackupDatabase {
    private const val PAGE_ROWS = BackupRows.PAGE_ROWS

    // Debug Mode copies the messages and tools of every request into one record. Those
    // observations belong to this device. The messages themselves are always in the backup.
    private const val PORTABLE_WORKSPACE = "kind <> 'debug_request'"

    /** [portable] leaves captured debug requests on this device, so a backup is the same with Debug Mode on or off. */
    fun snapshot(source: SupportSQLiteDatabase, target: File, selection: CompleteBackupSelection? = null, portable: Boolean = false) {
        // Retain the full schema but avoid copying heavy rows just to delete them in retainSections.
        // Standalone snapshots still receive the full database.
        val selectedTables = selection?.let { tablesFor(it) + setOf("android_metadata", "room_master_table") }
        // Profile/settings-only merges must not scan every conversation and its revision history.
        if (selectedTables == null || "agent_runs" in selectedTables) RunPolicySnapshotDatabase.validateReferences(source)
        if (selectedTables == null || "messages_v2" in selectedTables) dev.chungjungsoo.gptmobile.data.database.CombinedDocumentDatabase.validateReferences(source)
        SQLiteDatabase.openOrCreateDatabase(target, null).use { copy ->
            copy.execSQL("DROP TABLE IF EXISTS android_metadata")
            copy.beginTransaction()
            val rows = BackupRows.target(copy)
            try {
                // Conversation search is a rebuildable cache. Its FTS shadow tables must
                // never be recreated/copied as ordinary application tables.
                source.query("SELECT sql FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'gpt_internal_%' AND name NOT LIKE 'messages_search_%' AND name NOT LIKE 'knowledge_chunks_fts%' AND name NOT LIKE 'memory_graph_fts%' AND name NOT GLOB 'conversation_search_*'").use { cursor ->
                    while (cursor.moveToNext()) copy.execSQL(cursor.getString(0))
                }
                tables(source, includeMetadata = true).filterNot { it in AMAZON_OPERATIONAL }.forEach { table ->
                    if (selectedTables != null && table !in selectedTables) return@forEach
                    // Never copy excluded local paths into pages of the portable SQLite file.
                    val excluded = excludedAttachmentColumn(table, selection)
                    val projection = columns(source, table).keys.map { name ->
                        if (name == excluded) BackupRows.Column(name, "'[]'") else BackupRows.Column(name)
                    }
                    BackupRows.copy(source, table, projection, target = rows, where = PORTABLE_WORKSPACE.takeIf { portable && table == "workspace_records" })
                }
                source.query("SELECT sql FROM sqlite_master WHERE type = 'index' AND sql IS NOT NULL AND tbl_name NOT GLOB 'conversation_search_*'").use { cursor ->
                    while (cursor.moveToNext()) copy.execSQL(cursor.getString(0))
                }
                copy.execSQL("DELETE FROM sqlite_sequence")
                copySequences(source, rows)
                copy.version = source.version
                copy.setTransactionSuccessful()
            } finally {
                copy.endTransaction()
            }
            // Work on the copy only. FK cascades remove messages, queues, evidence and project links.
            // The database file itself is exported. Clear deleted payloads from its pages as well as its logical rows.
            copy.rawQuery("PRAGMA secure_delete = ON", null).use { check(it.moveToFirst() && it.getInt(0) == 1) }
            copy.setForeignKeyConstraintsEnabled(true)
            copy.beginTransaction()
            try {
                if (copy.rawQuery("PRAGMA table_info(chats_v2)", null).use { rows -> generateSequence { if (rows.moveToNext()) rows.getString(1) else null }.any { it == "is_temporary" } }) {
                    copy.execSQL("DELETE FROM tool_approvals WHERE runId IN (SELECT run_id FROM agent_runs WHERE chat_id IN (SELECT chat_id FROM chats_v2 WHERE is_temporary = 1))")
                    copy.execSQL(TemporaryConversationSql.BACKUP_INVOCATIONS)
                    copy.execSQL(TemporaryConversationSql.BACKUP_RUN_WORKSPACE)
                    if (copy.rawQuery("SELECT name FROM sqlite_master WHERE name='gateway_conversations'", null).use { it.moveToFirst() }) {
                        val includeParts = copy.rawQuery("SELECT name FROM sqlite_master WHERE name='gateway_message_parts'", null).use { it.moveToFirst() }
                        TemporaryConversationSql.gateway(backup = true, includeParts = includeParts).forEach { copy.execSQL(it) }
                    }
                    copy.execSQL("DELETE FROM chats_v2 WHERE is_temporary = 1")
                    copy.execSQL("UPDATE chats_v2 SET last_share_token = NULL")
                }
                // Section exports rebuild once after pruning. Indexing temporary messages here is wasteful.
                if (selection == null && copy.rawQuery("SELECT name FROM sqlite_master WHERE name='messages_search'", null).use { it.moveToFirst() }) {
                    copy.execSQL("INSERT INTO messages_search(messages_search) VALUES('rebuild')")
                }
                copy.setTransactionSuccessful()
            } finally {
                copy.endTransaction()
            }
        }
    }

    /**
     * Removes only captured debug requests that exceed the existing single-value import limit.
     * Ordinary debug history, conversation data and all other workspace records stay intact.
     * Measure stored bytes in SQLite without loading the payload into an Android cursor.
     * Only call this on a disposable staged database, never the live database or original backup.
     */
    fun removeOversizedDebugRequests(copy: SupportSQLiteDatabase, checkActive: () -> Unit = {}): Int {
        checkActive()
        val hasWorkspace = copy.query("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'workspace_records'").use { it.moveToFirst() }
        if (!hasWorkspace) return 0
        checkActive()
        val removed = copy.compileStatement("DELETE FROM workspace_records WHERE kind = 'debug_request' AND LENGTH(CAST(payload AS BLOB)) > ?").use { statement ->
            statement.bindLong(1, BackupRows.MAX_VALUE_BYTES)
            statement.executeUpdateDelete()
        }
        checkActive()
        return removed
    }

    /**
     * Leaves out rows whose owner no longer exists, such as a reply without its chat. Nothing in
     * the app can show them, and one of them must not make the rest of a backup unusable.
     * Only call this on a disposable copy.
     */
    fun removeOrphans(copy: SupportSQLiteDatabase, checkActive: () -> Unit = {}): Int {
        var removed = 0
        while (true) {
            checkActive()
            val orphans = copy.query("PRAGMA foreign_key_check").use { rows ->
                buildSet { while (rows.moveToNext()) if (!rows.isNull(1)) add(rows.getString(0) to rows.getLong(1)) }
            }
            if (orphans.isEmpty()) return removed
            orphans.groupBy({ it.first }, { it.second }).forEach { (table, ids) ->
                ids.chunked(500).forEach { page ->
                    checkActive()
                    copy.execSQL("DELETE FROM ${quote(table)} WHERE rowid IN (${page.joinToString()})")
                }
            }
            removed += orphans.size
        }
    }

    fun validate(source: SupportSQLiteDatabase, destination: SupportSQLiteDatabase, checkActive: () -> Unit = {}) {
        checkActive()
        require(source.version == destination.version) { "Unsupported backup database version." }
        val sourceTables = tables(source).toSet()
        val destinationTables = tables(destination)

        // The alternate v50 migration creates these side tables even on phones that
        // never used Gateway. Only an empty side table can be absent at either end.
        fun emptyRetainedTable(db: SupportSQLiteDatabase, name: String): Boolean =
            name.startsWith("retained_v50_gateway_") && db.query("SELECT 1 FROM ${quote(name)} LIMIT 1").use { !it.moveToFirst() }
        require(sourceTables.none { it.startsWith("retained_v50_gateway_") && it !in destinationTables && !emptyRetainedTable(source, it) }) { "This backup includes retained gateway evidence from an earlier database format. Its archive schema is unavailable in this installation, so restoration was stopped before changing any data. Keep the complete backup and reconnect to the original gateway to recover its canonical transcript." }
        val missingTables = destinationTables.filterNot { it in sourceTables || emptyRetainedTable(destination, it) }
        require(missingTables.isEmpty()) {
            "The backup is missing required records (${missingTables.joinToString()}). Your current data has not been changed."
        }
        destinationTables.filter { it in sourceTables }.forEach { table ->
            checkActive()
            val incoming = columns(source, table)
            val target = columns(destination, table)
            val hasRows = source.query("SELECT 1 FROM ${quote(table)} LIMIT 1").use { it.moveToFirst() }
            target.forEach { (name, column) ->
                val saved = incoming[name]
                require(saved == null || saved.affinity == column.affinity) {
                    "The backup contains an unsupported value type in $table.$name. Update the app before restoring."
                }
                require(!hasRows || saved != null || (!column.required && column.primaryKeyPosition == 0) || column.defaultValue != null) {
                    "The backup is missing required data in $table.$name. Your current data has not been changed."
                }
            }
        }
        checkActive()
        source.query("PRAGMA integrity_check").use { require(it.moveToFirst() && it.getString(0) == "ok") { "Damaged backup database." } }
        checkActive()
        source.query("PRAGMA foreign_key_check").use { require(!it.moveToFirst()) { "Backup contains broken data relationships." } }
        checkActive()
        RunPolicySnapshotDatabase.validateReferences(source)
        checkActive()
        dev.chungjungsoo.gptmobile.data.database.CombinedDocumentDatabase.validateReferences(source, checkActive)
        checkActive()
    }

    fun restore(
        source: SupportSQLiteDatabase,
        destination: SupportSQLiteDatabase,
        selection: CompleteBackupSelection? = null,
        checkActive: () -> Unit = {}
    ) {
        // Build the fresh Room database from the requested sections only. Reuse
        // section ownership and dependency rules, including Combined/Gateway runs.
        if (selection != null) return restoreSections(source, destination, selection, checkActive)
        validate(source, destination, checkActive)
        val protectedChatIds = lockedConversationIds(destination)
        val order = dependencyOrder(destination).filterNot { it in AMAZON_OPERATIONAL }
        order.asReversed().forEach { destination.execSQL("DELETE FROM ${quote(it)}") }
        order.forEach { table ->
            copyCompatibleRows(source, destination, table, null, checkActive)
        }
        preserveConversationPrivacy(destination, protectedChatIds)
        destination.execSQL("DELETE FROM sqlite_sequence WHERE name NOT GLOB 'conversation_search_*'")
        copySequences(source, BackupRows.target(destination))
        RunPolicySnapshotDatabase.normalizeInlineRecords(destination)
        if ("amazon_check_events" in tables(destination)) destination.execSQL("DELETE FROM amazon_check_events")
        pauseRestoredAmazon(destination)
        // History is portable; active jobs must never be replayed by service recovery.
        if ("agent_runs" in tables(destination)) destination.execSQL("UPDATE agent_runs SET status = 'INTERRUPTED', terminal_error = 'BACKUP_RESTORED' WHERE status IN ('QUEUED', 'RUNNING', 'WAITING_PROVIDER_LIMIT','WAITING_MEMORY', 'WAITING_REMOTE_JOB')")
        if ("tool_events" in tables(destination)) destination.execSQL("UPDATE tool_events SET status = 'CANCELED', error = 'BACKUP_RESTORED' WHERE status IN ('PENDING', 'RUNNING')")
        quarantineRestoredGatewayQueue(destination)
    }

    fun retainSections(database: SupportSQLiteDatabase, selection: CompleteBackupSelection) {
        val selected = selection.normalized()
        val selectedTables = tablesFor(selected)
        if (selected.includes(CompleteBackupSection.CONVERSATIONS) && !selected.includes(CompleteBackupSection.AGENT_HISTORY)) {
            dev.chungjungsoo.gptmobile.data.database.CombinedDocumentDatabase.retainPublishedOnly(database)
        }
        database.execSQL("UPDATE pending_prompts SET paused = 1 WHERE userMessageId IS NULL")
        database.execSQL("UPDATE tool_approvals SET state = 'INTERRUPTED' WHERE state IN ('PENDING', 'APPROVED', 'EXECUTING')")
        database.execSQL("UPDATE model_invocations SET status = 'INTERRUPTED' WHERE status = 'RUNNING'")
        val order = dependencyOrder(database)
        order.asReversed()
            .filterNot { it in selectedTables }
            .forEach { database.execSQL("DELETE FROM ${quote(it)}") }
        if (selectedTables.isEmpty()) {
            database.execSQL("DELETE FROM sqlite_sequence WHERE name NOT GLOB 'conversation_search_*'")
        } else {
            database.execSQL(
                "DELETE FROM sqlite_sequence WHERE name NOT GLOB 'conversation_search_*' AND name NOT IN (" +
                    selectedTables.joinToString(",") { "'${it.replace("'", "''")}'" } +
                    ")"
            )
        }
        rebuildSearch(database)
    }

    fun restoreSections(
        source: SupportSQLiteDatabase,
        destination: SupportSQLiteDatabase,
        selection: CompleteBackupSelection,
        checkActive: () -> Unit = {}
    ) {
        prepareSectionRestore(source, destination, selection, checkActive).copy(checkActive) {}
    }

    fun interface SectionRestore {
        fun copy(checkActive: () -> Unit, onRowsCopied: (Int) -> Unit)
    }

    // Bind validation to this isolated snapshot and this destination. The manager
    // finishes all staging edits first. No second full integrity scan in the live writer.
    fun prepareSectionRestore(
        source: SupportSQLiteDatabase,
        destination: SupportSQLiteDatabase,
        selection: CompleteBackupSelection,
        checkActive: () -> Unit,
        sourceAlreadyNormalized: Boolean = false,
        onMessagesCleared: (Long) -> Unit = {}
    ): SectionRestore {
        validate(source, destination, checkActive)
        return SectionRestore { check, progress ->
            copySections(source, destination, selection, check, progress, sourceAlreadyNormalized, onMessagesCleared)
        }
    }

    private fun copySections(
        source: SupportSQLiteDatabase,
        destination: SupportSQLiteDatabase,
        selection: CompleteBackupSelection,
        checkActive: () -> Unit,
        onRowsCopied: (Int) -> Unit,
        sourceAlreadyNormalized: Boolean,
        onMessagesCleared: (Long) -> Unit
    ) {
        checkActive()
        val normalized = selection.normalized()
        val selectedTables = tablesFor(normalized)
        if (selectedTables.isEmpty()) return
        val protectedChatIds = if ("chats_v2" in selectedTables) lockedConversationIds(destination) else emptyList()

        val order = dependencyOrder(destination)
        order.asReversed().filter { it in selectedTables }.forEach { table ->
            checkActive()
            if (table == "messages_v2" && destination.inTransaction()) {
                clearMessages(destination, checkActive, onMessagesCleared)
            } else {
                destination.execSQL("DELETE FROM ${quote(table)}")
            }
        }

        order.filter { it in selectedTables }.forEach { table ->
            copyCompatibleRows(source, destination, table, selection, checkActive, onRowsCopied)
        }
        checkActive()
        preserveConversationPrivacy(destination, protectedChatIds)

        selectedTables.forEach { table ->
            destination.execSQL("DELETE FROM sqlite_sequence WHERE name = ?", arrayOf<Any>(table))
        }
        source.query("SELECT name, seq FROM sqlite_sequence").use { rows ->
            while (rows.moveToNext()) {
                val name = rows.getString(0)
                if (name in selectedTables) {
                    destination.execSQL(
                        "INSERT INTO sqlite_sequence(name, seq) VALUES (?, ?)",
                        arrayOf<Any>(name, rows.getLong(1))
                    )
                }
            }
        }

        // A modern archive already passed through this same selection in the isolated
        // Room database. Do not decode every revision again under the live write lock.
        checkActive()
        if (normalized.includes(CompleteBackupSection.CONVERSATIONS) && !normalized.includes(CompleteBackupSection.AGENT_HISTORY)) {
            if (!sourceAlreadyNormalized) dev.chungjungsoo.gptmobile.data.database.CombinedDocumentDatabase.retainPublishedOnly(destination, checkActive)
            destination.execSQL("UPDATE agent_runs SET status='INTERRUPTED', terminal_error='BACKUP_RESTORED' WHERE status IN ('QUEUED', 'RUNNING', 'WAITING_PROVIDER_LIMIT','WAITING_MEMORY', 'WAITING_REMOTE_JOB')")
        }
        if (normalized.includes(CompleteBackupSection.AGENT_HISTORY)) {
            if (!sourceAlreadyNormalized) RunPolicySnapshotDatabase.normalizeInlineRecords(destination)
            destination.execSQL(
                "UPDATE agent_runs SET status = 'INTERRUPTED', terminal_error = 'BACKUP_RESTORED' " +
                    "WHERE status IN ('QUEUED', 'RUNNING', 'WAITING_PROVIDER_LIMIT','WAITING_MEMORY', 'WAITING_REMOTE_JOB')"
            )
            destination.execSQL(
                "UPDATE tool_events SET status = 'CANCELED', error = 'BACKUP_RESTORED' " +
                    "WHERE status IN ('PENDING', 'RUNNING')"
            )
        }
        if (CompleteBackupSection.AMAZON_DATA in selection.sections) {
            destination.execSQL("DELETE FROM amazon_check_events")
            pauseRestoredAmazon(destination)
        }
        if ("chats_v2" in selectedTables) {
            quarantineRestoredGatewayQueue(destination)
            checkActive()
            // Room has already indexed the replacement messages and their revisions
            // during insertion. Older databases without the full trigger set need a rebuild.
            if (!hasMessageSearchSync(destination)) rebuildSearch(destination)
        }
    }

    private fun hasMessageSearchSync(database: SupportSQLiteDatabase): Boolean = database.query(
        "SELECT COUNT(*) FROM sqlite_master WHERE type='trigger' AND tbl_name='messages_v2' AND name IN (" +
            "'room_fts_content_sync_messages_search_BEFORE_DELETE', 'room_fts_content_sync_messages_search_AFTER_INSERT', " +
            "'room_fts_content_sync_messages_search_BEFORE_UPDATE', 'room_fts_content_sync_messages_search_AFTER_UPDATE')"
    ).use { it.moveToFirst() && it.getInt(0) == 4 }

    // Both search indexes run delete triggers for every old message. Bound the work
    // between checkpoints without releasing the transaction or disabling those triggers.
    private fun clearMessages(database: SupportSQLiteDatabase, checkActive: () -> Unit, progress: (Long) -> Unit) {
        val sql = "DELETE FROM messages_v2 WHERE message_id IN (SELECT message_id FROM messages_v2 ORDER BY message_id LIMIT $PAGE_ROWS)"
        database.compileStatement(sql).use { statement ->
            var cleared = 0L
            do {
                checkActive()
                val count = statement.executeUpdateDelete()
                cleared += count
                if (count > 0) progress(cleared)
            } while (count == PAGE_ROWS)
        }
    }

    private fun lockedConversationIds(database: SupportSQLiteDatabase): List<Long> {
        if ("privacy_mode_locked" !in columns(database, "chats_v2")) return emptyList()
        return database.query("SELECT chat_id FROM chats_v2 WHERE privacy_mode_locked = 1").use { rows ->
            buildList { while (rows.moveToNext()) add(rows.getLong(0)) }
        }
    }

    private fun preserveConversationPrivacy(database: SupportSQLiteDatabase, chatIds: List<Long>) {
        // An older backup cannot revoke the current conversation's permanent policy.
        // Masking history still describes only the content actually present in the backup.
        chatIds.forEach { chatId ->
            database.execSQL("UPDATE chats_v2 SET privacy_mode_locked = 1 WHERE chat_id = ?", arrayOf<Any>(chatId))
        }
    }

    private fun quarantineRestoredGatewayQueue(database: SupportSQLiteDatabase) {
        if ("gateway_submissions" in tables(database)) database.execSQL("UPDATE gateway_submissions SET receipt='BACKUP_RESTORED' WHERE state IN ('LOCAL_QUEUE_ACTIVE','LOCAL_QUEUE_DELIVERY_PENDING')")
    }

    private val AMAZON_OPERATIONAL = setOf("amazon_request_budget", "amazon_check_events")

    private fun pauseRestoredAmazon(database: SupportSQLiteDatabase) {
        if ("amazon_watches" !in tables(database)) return
        database.execSQL("UPDATE amazon_watches SET state = 'PAUSED', generation = generation + 1, lastAttemptAt = NULL, lastSuccessAt = NULL, lastOutcome = 'BACKUP_RESTORED'")
        if ("platform_v2" in tables(database)) database.execSQL("UPDATE amazon_watches SET state = 'ORPHANED' WHERE ownerProfileUid NOT IN (SELECT uid FROM platform_v2)")
    }

    private fun rebuildSearch(database: SupportSQLiteDatabase) {
        if (database.query("SELECT name FROM sqlite_master WHERE name='messages_search'").use { it.moveToFirst() }) database.execSQL("INSERT INTO messages_search(messages_search) VALUES('rebuild')")
    }

    private fun tablesFor(selection: CompleteBackupSelection): Set<String> {
        val sections = selection.normalized().sections
        return buildSet {
            if (CompleteBackupSection.CONVERSATIONS in sections) {
                add("chats_v2")
                addAll(listOf("gateway_jobs", "gateway_conversations", "gateway_messages", "gateway_message_parts", "gateway_engineering_bindings", "gateway_engineering_events", "gateway_submissions", "gateway_migrations"))
                addAll(listOf("gateway_scopes", "gateway_conversations", "gateway_jobs", "gateway_messages", "gateway_replay_cursors", "gateway_commands", "gateway_engineering_bindings", "gateway_engineering_updates").map { "retained_v50_$it" })
                addAll(listOf("conversation_folders", "conversation_folder_members", "conversation_folder_moves", "reply_publications"))
                add("workspace_records")
                add("pending_prompts")
                addAll(listOf("knowledge_projects", "knowledge_project_chats", "knowledge_documents", "knowledge_chunks"))
                add("messages_v2")
                add("chat_platform_model_v2")
                // Manifest-owned runs are document identities even when execution history is omitted.
                add("agent_runs")
                add("combined_final_messages")
                add("combined_final_manifests")
                add("combined_final_block_index")
                add("combined_durable_blocks")
            }
            if (CompleteBackupSection.PLATFORMS in sections) {
                add("platform_v2")
                add("provider_connections")
            }
            if (CompleteBackupSection.TOOLS in sections) {
                add("marketplace_saved_searches")
                add("marketplace_bookmarks")
                add("tool_connections")
                add("agent_tool_bindings")
            }
            if (CompleteBackupSection.LOCAL_MODELS in sections) {
                add("local_models")
            }
            if (CompleteBackupSection.AGENT_HISTORY in sections) {
                add("agent_runs")
                add("run_policy_snapshots")
                add("agent_run_policy_refs")
                add("answer_segments")
                add("combined_delivery_checkpoints")
                add("combined_delivery_records")
                add("combined_final_manifests")
                add("combined_final_block_index")
                add("combined_durable_blocks")
                add("combined_final_messages")
                add("tool_events")
                add("tool_approvals")
                add("model_invocations")
            }
            if (CompleteBackupSection.AMAZON_DATA in sections) {
                add("amazon_observations")
                add("amazon_watches")
            }
            if (CompleteBackupSection.SETTINGS in sections) {
                // The queue cache is optional operational state, but keeping it with app
                // settings preserves existing complete-backup round trips.
                add("openrouter_batch_cache")
            }
        }
    }

    // Search tables are installed by a live-database callback independently of the
    // Room schema version. Older archives legitimately omit them; canonical owner
    // inserts/deletes keep the destination's installed index pending and coherent.
    private fun tables(db: SupportSQLiteDatabase, includeMetadata: Boolean = false): List<String> = db.query(
        "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'gpt_internal_%' AND name NOT LIKE 'messages_search%' AND name NOT LIKE 'knowledge_chunks_fts%' AND name NOT LIKE 'memory_graph_fts%' AND name NOT GLOB 'conversation_search_*' ORDER BY name"
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                val name = cursor.getString(0)
                if (includeMetadata || name !in setOf("room_master_table", "android_metadata")) add(name)
            }
        }
    }

    private fun dependencyOrder(db: SupportSQLiteDatabase): List<String> {
        val tables = tables(db).toSet()
        val visited = mutableSetOf<String>()
        val visiting = mutableSetOf<String>()
        val result = mutableListOf<String>()
        fun visit(table: String) {
            if (table in visited) return
            require(visiting.add(table)) { "Unsupported circular database relationship." }
            db.query("PRAGMA foreign_key_list(${quote(table)})").use { rows ->
                while (rows.moveToNext()) rows.getString(2).takeIf { it in tables && it != table }?.let(::visit)
            }
            visiting.remove(table)
            visited.add(table)
            result.add(table)
        }
        tables.forEach(::visit)
        return result
    }

    // sqlite_sequence has no declared key and only one short row for each table.
    private fun copySequences(source: SupportSQLiteDatabase, target: BackupRows.Target) {
        target.prepare("INSERT INTO sqlite_sequence(name, seq) VALUES (?, ?)").use { insert ->
            source.query("SELECT name, seq FROM sqlite_sequence WHERE name NOT GLOB 'conversation_search_*'").use { rows ->
                while (rows.moveToNext()) {
                    insert.bind(1, rows.getString(0))
                    insert.bind(2, rows.getLong(1))
                    insert.execute()
                }
            }
        }
    }

    private fun quote(name: String): String = BackupRows.quote(name)

    private fun excludedAttachmentColumn(table: String, selection: CompleteBackupSelection?): String? {
        if (selection == null || selection.includes(CompleteBackupSection.ATTACHMENTS)) return null
        return when (table) {
            "messages_v2" -> "attachments"
            "chats_v2" -> "draft_attachments"
            else -> null
        }
    }

    /** Import into the current schema, allowing new nullable/defaulted columns and ignoring retired fields. */
    private fun copyCompatibleRows(
        source: SupportSQLiteDatabase,
        destination: SupportSQLiteDatabase,
        table: String,
        selection: CompleteBackupSelection?,
        checkActive: () -> Unit,
        onRowsCopied: (Int) -> Unit = {}
    ) {
        checkActive()
        val incoming = columns(source, table)
        val target = columns(destination, table)
        val names = target.keys.filter { it in incoming }
        if (names.isEmpty()) return
        // Never read excluded media metadata. An older archive may have megabytes of it in one row.
        val excluded = excludedAttachmentColumn(table, selection)
        val projection = names.map { name ->
            val column = target.getValue(name)
            when {
                name == excluded -> BackupRows.Column(name, "'[]'")
                column.required && column.defaultValue != null -> BackupRows.Column(name, "COALESCE(${quote(name)}, ${column.defaultValue})")
                else -> BackupRows.Column(name)
            }
        }
        BackupRows.copy(source, table, projection, BackupRows.target(destination), checkActive = checkActive, onRowsCopied = onRowsCopied)
    }

    private data class ColumnShape(val affinity: String, val required: Boolean, val primaryKeyPosition: Int, val defaultValue: String?)

    private fun columns(db: SupportSQLiteDatabase, table: String): Map<String, ColumnShape> =
        db.query("PRAGMA table_info(${quote(table)})").use { rows ->
            buildMap {
                while (rows.moveToNext()) {
                    val type = rows.getString(2).orEmpty().uppercase()
                    val affinity = when {
                        "INT" in type -> "INTEGER"
                        listOf("CHAR", "CLOB", "TEXT").any(type::contains) -> "TEXT"
                        type.isBlank() || "BLOB" in type -> "BLOB"
                        listOf("REAL", "FLOA", "DOUB").any(type::contains) -> "REAL"
                        else -> "NUMERIC"
                    }
                    put(rows.getString(1), ColumnShape(affinity, rows.getInt(3) != 0, rows.getInt(5), rows.getString(4)?.takeUnless { it.equals("NULL", true) }))
                }
            }
        }
}
