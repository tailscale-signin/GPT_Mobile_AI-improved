package dev.chungjungsoo.gptmobile.data.diagnostics

import android.database.Cursor
import android.database.SQLException
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.research.feature.ResearchDatabase
import dev.chungjungsoo.gptmobile.data.workspace.WorkspaceRepository
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * A diagnostic projection, not a database backup. SQLite measures each row before its
 * text is loaded. At most one bounded row is decoded and redacted at a time; Combined
 * documents remain separate durable blocks instead of being hydrated into messages.
 */
class DiagnosticDatabaseSource @Inject constructor(
    private val database: ChatDatabaseV2,
    private val researchDatabase: ResearchDatabase,
    private val workspace: WorkspaceRepository
) {
    internal suspend fun causalRunIndex(chatId: Int, beforeRead: suspend () -> Unit, emit: suspend (JsonObject) -> Unit): Unit = withContext(Dispatchers.IO) {
        require(chatId > 0)
        val sql = database.openHelper.readableDatabase
        suspend fun row(role: String, selector: String): JsonObject? {
            beforeRead()
            val run = sql.query(SimpleSQLiteQuery("SELECT run_id, status, created_at, completed_at FROM agent_runs WHERE chat_id = ? AND $selector LIMIT 1", arrayOf<Any?>(chatId))).use { cursor ->
                if (!cursor.moveToFirst()) return null
                buildJsonObject {
                    put("kind", "causal_run_index")
                    put("role", role)
                    put("run_id", cursor.getString(0))
                    put("status", cursor.getString(1))
                    put("created_at_seconds", cursor.getLong(2))
                    if (!cursor.isNull(3)) put("completed_at_seconds", cursor.getLong(3))
                }
            }
            val runId = (run.getValue("run_id") as JsonPrimitive).content
            beforeRead()
            val suffix = dev.chungjungsoo.gptmobile.data.github.GitHubRunIncident.key(runId)
            val maximumBytes = DiagnosticIncidentEnvelope.MAXIMUM_EVIDENCE_BYTES
            val stored = sql.query(
                SimpleSQLiteQuery(
                    "SELECT id, kind, CASE WHEN length(CAST(payload AS BLOB)) <= $maximumBytes THEN payload ELSE NULL END FROM workspace_records WHERE chatId = ? AND runId = ? AND id GLOB ? ORDER BY updatedAt DESC, rowid DESC LIMIT 1",
                    arrayOf<Any?>(chatId, runId, "github-evidence:*:$suffix")
                )
            ).use { cursor -> if (cursor.moveToFirst()) Triple(cursor.getString(0), cursor.getString(1), cursor.getString(2).orEmpty()) else null }
            val incident = stored?.takeIf { it.third.isNotEmpty() }?.let {
                workspace.diagnosticPayload(chatId, it.first, it.second, it.third, maximumBytes, beforeRead, {}, allowOversizeProjection = false).payload as? JsonObject
            }?.takeIf { it["schema"] == JsonPrimitive("github.run-incident.v1") && it["run_id"] == run["run_id"] }
            return JsonObject(run + if (incident == null) mapOf("incident_availability" to JsonPrimitive(if (stored == null) "NOT_RETAINED" else "UNAVAILABLE")) else mapOf("incident" to incident))
        }
        row("LATEST_TERMINAL_FAILURE", "status IN ('BLOCKED','FAILED','INTERRUPTED','PARTIAL','EVIDENCE_MISSING') ORDER BY COALESCE(completed_at, created_at) DESC, rowid DESC")?.let { emit(it) }
        row("LATEST_ACTIVE_RUN", "status IN ('RUNNING','QUEUED','WAITING_PROVIDER_LIMIT','WAITING_REMOTE_JOB','WAITING_FOR_APPROVAL','WAITING_MEMORY') ORDER BY created_at DESC, rowid DESC")?.let { emit(it) }
    }

    /** Aggregate each ledger independently so a tool join cannot multiply invocation usage. */
    private fun retainedWork(sql: SupportSQLiteDatabase, runId: String): JsonObject {
        fun counts(query: String): JsonObject = try {
            sql.query(SimpleSQLiteQuery(query, arrayOf<Any?>(runId))).use { cursor ->
                buildJsonObject {
                    if (cursor.moveToFirst()) {
                        for (index in 0 until cursor.columnCount) {
                            if (!cursor.isNull(index)) put(cursor.getColumnName(index), cursor.getLong(index))
                        }
                    }
                }
            }
        } catch (_: SQLException) {
            buildJsonObject { put("availability", "UNAVAILABLE") }
        }
        val calls = counts(
            """
            SELECT COUNT(*) AS invocation_count,
                   COUNT(DISTINCT id) AS distinct_invocations,
                   COUNT(CASE WHEN status IN ('CANCELED','CANCELLED') THEN 1 END) AS canceled_invocations,
                   SUM(CASE WHEN status IN ('CANCELED','CANCELLED') THEN inputTokens + outputTokens END) AS canceled_recorded_tokens,
                   SUM(inputTokens + outputTokens) AS recorded_subtotal,
                   COUNT(CASE WHEN estimated != 0 OR inputTokens IS NULL OR outputTokens IS NULL THEN 1 END) AS estimated_or_missing
            FROM model_invocations WHERE parentRunId = ?
            """.trimIndent()
        )
        val tools = counts(
            """
            SELECT COUNT(*) AS receipt_count, COUNT(DISTINCT call_id) AS distinct_calls,
                   COUNT(CASE WHEN status = 'COMPLETED' AND is_error = 0 THEN 1 END) AS successful_receipts,
                   COUNT(CASE WHEN status = 'FAILED' OR is_error != 0 THEN 1 END) AS failed_receipts
            FROM tool_events WHERE run_id = ?
            """.trimIndent()
        )
        return buildJsonObject {
            put("scope", "RETAINED_ROWS_AT_QUERY_TIME")
            put("invocations", calls)
            put("receipts", tools)
            put("usage_scope", "Recorded subtotal includes estimates and canceled calls. Unknown dimensions are excluded.")
            put("verification_scope", "Tool receipts and run status do not establish answer verification.")
        }
    }

    /** A small, bounded failure index is emitted before heavier diagnostic sections. */
    internal suspend fun latestFailureSummary(
        chatId: Int,
        appVersion: String,
        appBuild: Int,
        appCommit: String,
        beforeRead: suspend () -> Unit,
        omitted: (String) -> Unit,
        selectedRunId: String? = null,
        maximumEvidenceBytes: Int = 256 * 1024
    ): JsonObject = withContext(Dispatchers.IO) {
        require(chatId > 0)
        require(selectedRunId == null || selectedRunId.isNotBlank() && selectedRunId.length <= 256)
        require(maximumEvidenceBytes in 4096..256 * 1024)
        beforeRead()
        var terminalTooLarge = false
        val run = database.openHelper.readableDatabase.query(
            SimpleSQLiteQuery(
                "SELECT run_id, status, CASE WHEN length(CAST(terminal_error AS BLOB)) <= $maximumEvidenceBytes THEN terminal_error ELSE NULL END, length(CAST(terminal_error AS BLOB)) " +
                    "FROM agent_runs WHERE chat_id = ? " +
                    (if (selectedRunId == null) "" else "AND run_id = ? ") +
                    "ORDER BY created_at DESC, rowid DESC LIMIT 1",
                if (selectedRunId == null) arrayOf<Any?>(chatId) else arrayOf<Any?>(chatId, selectedRunId)
            )
        ).use { cursor ->
            if (!cursor.moveToFirst()) {
                null
            } else {
                terminalTooLarge = !cursor.isNull(3) && cursor.getLong(3) > maximumEvidenceBytes
                Triple(cursor.getString(0), cursor.getString(1), cursor.getString(2))
            }
        }
        val evidence = mutableListOf<DiagnosticFailureEvidence>()
        val limitations = mutableListOf<JsonObject>()
        if (run != null) {
            if (terminalTooLarge) {
                limitations += buildJsonObject {
                    put("record_id", "agent_runs:${run.first}")
                    put("source", "TERMINAL_ERROR")
                    put("reason", "TERMINAL_ERROR_BYTE_LIMIT")
                    put("scope", "COMPACT_SUMMARY_PROJECTION; full records are captured independently")
                }
            }
            suspend fun load(predicate: String, identity: String? = null): Triple<String, String, String>? {
                beforeRead()
                return database.openHelper.readableDatabase.query(
                    SimpleSQLiteQuery(
                        "SELECT id, kind, CASE WHEN length(CAST(payload AS BLOB)) <= $maximumEvidenceBytes THEN payload ELSE NULL END " +
                            "FROM workspace_records WHERE chatId = ? AND runId = ? AND kind IN ('github_evidence','synthesis_checkpoint') AND $predicate " +
                            "ORDER BY updatedAt DESC, rowid DESC LIMIT 1",
                        if (identity == null) arrayOf<Any?>(chatId, run.first) else arrayOf<Any?>(chatId, run.first, identity)
                    )
                ).use { cursor ->
                    if (!cursor.moveToFirst()) null else Triple(cursor.getString(0), cursor.getString(1), cursor.getString(2).orEmpty())
                }
            }
            suspend fun project(stored: Triple<String, String, String>?, source: String, retain: Boolean = true): JsonObject? {
                if (stored == null) return null
                val reasons = mutableListOf<String>()
                val protected = workspace.diagnosticPayload(
                    chatId,
                    stored.first,
                    stored.second,
                    stored.third,
                    maximumEvidenceBytes,
                    beforeRead,
                    reasons::add,
                    allowOversizeProjection = selectedRunId == null
                )
                val payload = if (stored.third.isEmpty()) {
                    reasons += "PROTECTED_METADATA_LIMIT"
                    null
                } else if (protected.protected) {
                    (protected.payload as? JsonObject).also {
                        if (it == null) reasons += protected.omissionReason ?: "LATEST_FAILURE_EVIDENCE_UNAVAILABLE"
                    }
                } else {
                    DiagnosticValueProjector(maximumEvidenceBytes, reasons::add).text(stored.third) as? JsonObject
                }
                reasons.distinct().forEach { reason ->
                    limitations += buildJsonObject {
                        put("record_id", stored.first)
                        put("source", source)
                        put("reason", reason)
                        put("scope", "COMPACT_SUMMARY_PROJECTION; full records are captured independently")
                    }
                    // A small projection limit is not missing source evidence. The full
                    // latest-state/workspace collector independently records real omissions.
                    if (reason !in setOf("PROTECTED_PAYLOAD_BYTE_LIMIT", "PROTECTED_METADATA_LIMIT")) omitted(reason)
                }
                if (payload != null && retain) evidence += DiagnosticFailureEvidence(stored.first, source, payload)
                return payload
            }
            val current = load("id GLOB 'github-evidence:*:verification_current_*'")
            val report = project(current, "VERIFICATION_CURRENT")
            var verification = report
            var binding = current?.first?.removePrefix("github-evidence:")?.substringBeforeLast(':')
            if (report == null) {
                val event = load("id GLOB 'github-evidence:*:verification_event_*'")
                val projected = project(event, "VERIFICATION_EVENT")
                val snapshot = (projected?.get("snapshot_id") as? JsonPrimitive)?.contentOrNull
                val eventBinding = event?.first?.removePrefix("github-evidence:")?.substringBeforeLast(':')
                if (current != null && (snapshot != current.first.substringAfterLast(':') || eventBinding != binding)) {
                    evidence.removeAll { it.source == "VERIFICATION_EVENT" }
                    limitations += buildJsonObject {
                        put("source", "VERIFICATION_EVENT")
                        put("reason", "LATEST_FAILURE_SNAPSHOT_MISMATCH")
                    }
                } else {
                    verification = projected
                    if (binding == null && projected != null) binding = eventBinding
                }
            }
            // The output checkpoint supplies invocation/dispatch/recovery detail when
            // the verification event deliberately contains only a compact verdict.
            val retainedVerification = verification
            if (retainedVerification?.get("completion_verified") != JsonPrimitive(true) &&
                (retainedVerification == null || listOf("invocation_id", "failed_stage", "recovery_action").any { retainedVerification[it] == null || retainedVerification[it] == JsonNull })
            ) {
                val output = if (binding == null) load("id GLOB 'github-output:*'") else load("id = ?", "github-output:$binding")
                project(output, "OUTPUT_CHECKPOINT")
            }
            // The key is the same stable account/conversation/repository/task
            // binding used by ChatRepositoryImpl, and load() also pins this run.
            // Never search for a nearby/latest review from another binding.
            if (binding != null && run.second != "COMPLETED" && verification?.get("completion_verified") != JsonPrimitive(true)) {
                val stored = load("id = ?", "github-review:$binding:active")
                val review = project(stored, "REVIEW_CHECKPOINT", retain = false)
                if (stored != null && review != null && unresolvedGitHubReviewFailure(review)) {
                    evidence.add(0, DiagnosticFailureEvidence(stored.first, "REVIEW_CHECKPOINT", review))
                }
            }
            // Admission can end a run before a workspace checkpoint or invocation
            // exists. Its exact owned assistant still retains the typed failure.
            // Do not borrow a newer revision or another run's timeline by recency.
            if (run.second == "WAITING_MEMORY" || run.second == "BLOCKED" && run.third == "LOCAL_MEMORY_RESUME_BLOCKED" || run.second != "COMPLETED" && verification?.get("completion_verified") != JsonPrimitive(true)) {
                beforeRead()
                data class SavedWait(val fence: Long, val checkpoint: String, val scope: String, val status: String)
                val wait = database.openHelper.readableDatabase.query(
                    SimpleSQLiteQuery(
                        "SELECT w.fence, w.checkpoint, w.scope, r.status FROM provider_waits w JOIN agent_runs r ON r.run_id = w.runId JOIN messages_v2 m ON m.message_id = r.assistant_message_id WHERE r.run_id = ? AND r.chat_id = ? AND m.chat_id = r.chat_id AND r.ownership_fence = w.fence AND m.current_run_id = r.run_id AND m.ownership_fence = w.fence AND length(CAST(w.checkpoint AS BLOB)) <= $maximumEvidenceBytes LIMIT 1",
                        arrayOf<Any?>(run.first, chatId)
                    )
                ).use { cursor -> if (!cursor.moveToFirst()) null else SavedWait(cursor.getLong(0), cursor.getString(1), cursor.getString(2), cursor.getString(3)) }
                val savedWait = wait?.checkpoint?.let { runCatching { kotlinx.serialization.json.Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
                if (wait != null && savedWait != null && wait.status == run.second) {
                    DiagnosticMemoryWait.project(run.first, chatId, run.second, wait.scope, savedWait, run.third)?.let {
                        val source = if (run.second == "WAITING_MEMORY") "LOCAL_MEMORY_WAIT" else "LOCAL_MEMORY_RECOVERY"
                        evidence.add(0, DiagnosticFailureEvidence("provider_waits:${run.first}:${wait.fence}", source, it))
                    }
                }
                val recovery = savedWait?.get("recoveryFailure") as? JsonObject
                if (dev.chungjungsoo.gptmobile.data.agent.ProviderRecoveryFailure.retainedDetails(recovery) != null && recovery?.get("failure_origin") == JsonPrimitive("local_recovery")) {
                    evidence.add(0, DiagnosticFailureEvidence("provider_waits:${run.first}:${wait?.fence}", "PROVIDER_WAIT_RECOVERY", buildJsonObject { put("latest_recovery_failure", requireNotNull(recovery)) }))
                }
                beforeRead()
                val message = database.openHelper.readableDatabase.query(
                    SimpleSQLiteQuery(
                        "SELECT m.message_id, CASE WHEN length(CAST(m.timeline AS BLOB)) <= $maximumEvidenceBytes THEN m.timeline ELSE NULL END " +
                            "FROM messages_v2 m JOIN agent_runs r ON r.assistant_message_id = m.message_id " +
                            "WHERE r.run_id = ? AND r.chat_id = ? AND m.chat_id = r.chat_id " +
                            "AND m.current_run_id = r.run_id AND m.ownership_fence = r.ownership_fence LIMIT 1",
                        arrayOf<Any?>(run.first, chatId)
                    )
                ).use { cursor ->
                    if (!cursor.moveToFirst()) null else cursor.getLong(0) to cursor.getString(1)
                }
                if (message != null) {
                    val reasons = mutableListOf<String>()
                    val timeline = message.second?.let { DiagnosticValueProjector(maximumEvidenceBytes, reasons::add).text(it) }
                    if (timeline == null) reasons += "MESSAGE_TIMELINE_BYTE_LIMIT"
                    timeline?.let { diagnosticMessageFailureEvidence(message.first, it) }?.let(evidence::add)
                    reasons.distinct().forEach { reason ->
                        limitations += buildJsonObject {
                            put("record_id", "messages_v2:${message.first}:profileFailure")
                            put("source", "MESSAGE_PROFILE_FAILURE")
                            put("reason", reason)
                            put("scope", "COMPACT_SUMMARY_PROJECTION; full records are captured independently")
                        }
                    }
                }
            }
        }
        val summary = diagnosticFailureSummary(run?.first, run?.second, run?.third, appVersion, appBuild, appCommit, evidence, limitations)
        if (run == null) return@withContext summary
        beforeRead()
        JsonObject(summary + ("retained_work" to retainedWork(database.openHelper.readableDatabase, run.first)))
    }

    /** Metadata only: large result bodies stay in the independently resumable receipt stage. */
    internal suspend fun incidentReceiptIndex(chatId: Int, runId: String, beforeRead: suspend () -> Unit): JsonObject = withContext(Dispatchers.IO) {
        require(chatId > 0 && runId.isNotBlank() && runId.length <= 256)
        beforeRead()
        val rows = database.openHelper.readableDatabase.query(
            SimpleSQLiteQuery(
                "SELECT " + listOf("event_id", "call_id", "tool_name", "status").joinToString(", ") {
                    "CASE WHEN length(CAST(e.$it AS BLOB)) <= 1024 THEN e.$it ELSE NULL END"
                } + ", e.sequence, e.started_at, e.completed_at " +
                    "FROM tool_events e JOIN agent_runs r ON r.run_id = e.run_id " +
                    "WHERE r.chat_id = ? AND e.run_id = ? ORDER BY e.sequence DESC, e.rowid DESC LIMIT 4",
                arrayOf<Any?>(chatId, runId)
            )
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        buildJsonObject {
                            for ((index, name) in listOf("event_id", "call_id", "tool_name", "status").withIndex()) {
                                if (!cursor.isNull(index)) put(name, cursor.getString(index))
                            }
                            put("sequence", cursor.getLong(4))
                            if (!cursor.isNull(5)) put("started_at_seconds", cursor.getLong(5))
                            if (!cursor.isNull(6)) put("completed_at_seconds", cursor.getLong(6))
                        }
                    )
                }
            }
        }
        beforeRead()
        buildJsonObject {
            put("run_id", runId)
            put("record_limit", 4)
            put("records", JsonArray(rows))
            put("scope", "LATEST_RETAINED_TOOL_EVENT_METADATA; handler completion does not establish remote acceptance, result delivery or task completion")
        }
    }

    /** References only: accepted GitHub policies also live outside the legacy policy tables. */
    internal suspend fun policyReferences(chatId: Int, fullHistory: Boolean, beforeRead: suspend () -> Unit): JsonObject = withContext(Dispatchers.IO) {
        require(chatId > 0)
        beforeRead()
        val runSelection = if (fullHistory) "" else " ORDER BY created_at DESC, rowid DESC LIMIT 1"
        val limit = if (fullHistory) 128 else 16
        val references = database.openHelper.readableDatabase.query(
            SimpleSQLiteQuery(
                "SELECT rowid, id, runId FROM workspace_records WHERE chatId = ? " +
                    "AND runId IN (SELECT run_id FROM agent_runs WHERE chat_id = ?$runSelection) " +
                    "AND (id GLOB 'github-run-policy:*' OR id GLOB 'github-evidence:*:policy_*') ORDER BY updatedAt DESC, rowid DESC LIMIT ?",
                arrayOf<Any?>(chatId, chatId, limit + 1)
            )
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        buildJsonObject {
                            put("table", "workspace_records")
                            put("rowId", cursor.getLong(0))
                            put("record_id", cursor.getString(1))
                            put("run_id", cursor.getString(2))
                        }
                    )
                }
            }
        }
        buildJsonObject {
            put("kind", "accepted_policy_workspace_references")
            put("availability", if (references.isEmpty()) "NO_RETAINED_WORKSPACE_POLICY_REFERENCES" else "RETAINED_WORKSPACE_POLICY_REFERENCES")
            put("scope", if (fullHistory) "Selected conversation history" else "Latest run only")
            put("referenceLimit", limit)
            put("lookup", "Latest matching policy records are in latest-state.jsonl; full-history captures also include workspace.jsonl.")
            put("references", JsonArray(references.take(limit)))
            put("referencesTruncated", references.size > limit)
        }
    }

    /** The journal needs only authorized run IDs. Avoid hydrating and projecting a database row per ID. */
    internal suspend fun journalRunIds(chatId: Int, fullHistory: Boolean, beforeRead: suspend () -> Unit): Set<String> = withContext(Dispatchers.IO) {
        require(chatId > 0)
        beforeRead()
        val limit = if (fullHistory) "" else " LIMIT 4"
        val snapshot = database.openHelper.readableDatabase.query(
            SimpleSQLiteQuery("SELECT run_id FROM agent_runs WHERE chat_id = ? ORDER BY created_at DESC, rowid DESC$limit", arrayOf(chatId))
        ).use { cursor ->
            buildSet {
                while (cursor.moveToNext()) {
                    currentCoroutineContext().ensureActive()
                    add(cursor.getString(0))
                }
            }
        }
        beforeRead()
        snapshot
    }

    internal suspend fun capture(
        chatId: Int,
        section: String,
        maximumCharacters: Int,
        beforeRead: suspend () -> Unit,
        consume: suspend (JsonObject) -> Unit,
        omitted: (String) -> Unit,
        maximumSourceBytes: Int = maximumCharacters,
        metadata: suspend (JsonObject) -> Unit = {},
        resumeCursor: JsonObject? = null,
        checkpoint: (JsonObject) -> Unit = {},
        sourceRecord: (DiagnosticSourceRecord?) -> Unit = {},
        sourcePageSize: Int = 16,
        timings: DiagnosticCaptureTimings = DiagnosticCaptureTimings(),
        currentPageSize: () -> Int = { sourcePageSize },
        protectedReuse: dev.chungjungsoo.gptmobile.data.workspace.WorkspaceDiagnosticReuse? = null,
        contentMode: DiagnosticContentMode = DiagnosticContentMode.REDACTED,
        fragmentRedactor: (JsonElement) -> JsonElement = DiagnosticContentRedactor(contentMode)::redact
    ) = withContext(Dispatchers.IO) {
        require(chatId > 0 && maximumCharacters in 1024..1_048_576 && maximumSourceBytes in maximumCharacters..1_048_576)
        require(sourcePageSize in 1..16)
        require(
            resumeCursor == null ||
                resumeCursor.number("schema") == 1L &&
                resumeCursor.text("section") == section &&
                resumeCursor.number("chatId") == chatId.toLong() &&
                resumeCursor["tables"] is JsonObject
        ) { "DIAGNOSTIC_DATABASE_CURSOR_SCOPE_CHANGED" }
        val tableStates = (resumeCursor?.get("tables") as? JsonObject).orEmpty().toMutableMap()
        fun save(table: String, state: JsonObject) {
            tableStates[table] = state
            checkpoint(
                buildJsonObject {
                    put("schema", 1)
                    put("section", section)
                    put("chatId", chatId)
                    put("tables", JsonObject(tableStates))
                }
            )
        }
        val source = if (section == "research_database") researchDatabase.openHelper.readableDatabase else database.openHelper.readableDatabase
        for (table in tables(section)) {
            val state = tableStates[table.name] as? JsonObject
            if (state?.get("completed") == JsonPrimitive(true)) continue
            try {
                captureTable(source, table, chatId, maximumSourceBytes, beforeRead, consume, omitted, metadata, state, { save(table.name, it) }, sourceRecord, sourcePageSize, timings, currentPageSize, protectedReuse, contentMode, fragmentRedactor)
            } catch (_: SQLException) {
                omitted("DIAGNOSTIC_TABLE_READ_FAILED")
                if (table.name == "model_invocations") metadata(invocationUnavailable("DIAGNOSTIC_TABLE_READ_FAILED"))
                consume(
                    buildJsonObject {
                        put("table", table.name)
                        put("omitted", true)
                        put("reason", "DIAGNOSTIC_TABLE_READ_FAILED")
                    }
                )
            }
        }
    }

    private suspend fun captureTable(
        database: SupportSQLiteDatabase,
        table: Table,
        chatId: Int,
        maximumCharacters: Int,
        beforeRead: suspend () -> Unit,
        consume: suspend (JsonObject) -> Unit,
        omitted: (String) -> Unit,
        metadata: suspend (JsonObject) -> Unit,
        saved: JsonObject?,
        checkpoint: (JsonObject) -> Unit,
        sourceRecord: (DiagnosticSourceRecord?) -> Unit,
        sourcePageSize: Int,
        timings: DiagnosticCaptureTimings,
        currentPageSize: () -> Int,
        protectedReuse: dev.chungjungsoo.gptmobile.data.workspace.WorkspaceDiagnosticReuse?,
        contentMode: DiagnosticContentMode,
        fragmentRedactor: (JsonElement) -> JsonElement
    ) {
        var omissionCount = saved?.number("omissionCount") ?: 0L
        fun recordOmission(reason: String) {
            omissionCount++
            omitted(reason)
        }
        val startedAt = saved?.number("startedAtMillis") ?: System.currentTimeMillis()
        beforeRead()
        val schemaColumns = timings.measure(DiagnosticCaptureTimings.Phase.QUERY_MATERIALIZATION) {
            database.query("PRAGMA table_info(${table.name})").use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(cursor.getColumnIndexOrThrow("name"))) }
            }
        }
        val columns = table.columns ?: schemaColumns
        if (columns.isEmpty() || !schemaColumns.containsAll(columns)) {
            recordOmission("DIAGNOSTIC_TABLE_UNAVAILABLE")
            if (table.name == "model_invocations") metadata(invocationUnavailable("DIAGNOSTIC_TABLE_UNAVAILABLE"))
            return
        }
        // Table/column identifiers come only from the static allow-list and SQLite schema.
        check(columns.all { it.matches(Regex("[A-Za-z_][A-Za-z_0-9]*")) })
        // SQLite's length(TEXT) counts code points. Measure UTF-8 bytes before a CursorWindow
        // hydrates the row; otherwise non-ASCII text can overrun the same nominal limit.
        val selectedColumns = columns.joinToString { "t.\"$it\"" } + if (table.parentRunColumn == null) {
            ""
        } else {
            ", (SELECT substr(status, 1, 64) FROM agent_runs parent WHERE parent.run_id = t.\"${table.parentRunColumn}\") AS parentRunStatus"
        }
        val rowLength = columns.joinToString(" + ") { "COALESCE(length(CAST(t.\"$it\" AS BLOB)), 0)" }
        val where = table.where.replace(":chatId", chatId.toString())
        val highWatermark = saved?.number("highWatermark") ?: timings.measure(DiagnosticCaptureTimings.Phase.QUERY_MATERIALIZATION) {
            database.query("SELECT COALESCE(MAX(t.rowid), 0) FROM ${table.name} t WHERE $where").use { cursor ->
                check(cursor.moveToFirst())
                cursor.getLong(0)
            }
        }
        val expectedRows = saved?.number("expectedRows") ?: timings.measure(DiagnosticCaptureTimings.Phase.QUERY_MATERIALIZATION) {
            database.query("SELECT COUNT(*) FROM ${table.name} t WHERE ($where) AND t.rowid <= $highWatermark").use { cursor ->
                check(cursor.moveToFirst())
                cursor.getLong(0)
            }
        }
        var inspectedRows = saved?.number("inspectedRows") ?: 0L
        var emittedRows = saved?.number("emittedRows") ?: 0L
        val previousEmittedRows = emittedRows
        var after = saved?.number("afterRowId") ?: if (table.newestFirst) Long.MAX_VALUE else Long.MIN_VALUE
        var afterSort = saved?.number("afterSort") ?: after
        val sort = if (table.newestFirst && "updatedAt" in schemaColumns) "t.updatedAt" else "t.rowid"
        fun save(completed: Boolean = false) {
            checkpoint(
                buildJsonObject {
                    put("highWatermark", highWatermark)
                    put("expectedRows", expectedRows)
                    put("inspectedRows", inspectedRows)
                    put("emittedRows", emittedRows)
                    put("omissionCount", omissionCount)
                    put("afterRowId", after)
                    put("afterSort", afterSort)
                    put("newestFirst", table.newestFirst)
                    put("completed", completed)
                    put("startedAtMillis", startedAt)
                }
            )
        }
        var pageSize = sourcePageSize
        var rowsSinceCheckpoint = 0
        var bytesSinceCheckpoint = 0L
        fun advance(rowId: Long, order: Long, sourceBytes: Long) {
            after = rowId
            afterSort = order
            rowsSinceCheckpoint++
            bytesSinceCheckpoint += sourceBytes.coerceIn(0, 128 * 1024L)
            // A durable cursor and file byte boundary always move together. Normal
            // workspace capture may replay at most seven small rows after process death.
            if (table.name != "workspace_records" || pageSize == 1 || rowsSinceCheckpoint >= 8 || bytesSinceCheckpoint >= 128 * 1024) {
                save()
                rowsSinceCheckpoint = 0
                bytesSinceCheckpoint = 0
            }
        }
        save()
        while (true) {
            currentCoroutineContext().ensureActive()
            beforeRead()
            pageSize = currentPageSize().coerceIn(1, sourcePageSize)
            val page = timings.measure(DiagnosticCaptureTimings.Phase.QUERY_MATERIALIZATION) {
                database.query(
                    SimpleSQLiteQuery(
                        if (table.newestFirst) {
                            "SELECT t.rowid, $rowLength, $sort FROM ${table.name} t WHERE ($where) AND ($sort, t.rowid) < (?, ?) AND t.rowid <= ? ORDER BY $sort DESC, t.rowid DESC LIMIT $pageSize"
                        } else {
                            "SELECT t.rowid, $rowLength, t.rowid FROM ${table.name} t WHERE ($where) AND t.rowid > ? AND t.rowid <= ? ORDER BY t.rowid LIMIT $pageSize"
                        },
                        if (table.newestFirst) arrayOf<Any?>(afterSort, after, highWatermark) else arrayOf<Any?>(after, highWatermark)
                    )
                ).use { cursor -> buildList { while (cursor.moveToNext()) add(Triple(cursor.getLong(0), cursor.getLong(1), cursor.getLong(2))) } }
            }
            if (page.isEmpty()) break
            for ((rowId, sourceBytes, order) in page) {
                sourceRecord(DiagnosticSourceRecord(table.name, rowId, sourceBytes, maximumCharacters))
                beforeRead()
                inspectedRows++
                if (sourceBytes > maximumCharacters) {
                    if (table.name == "agent_runs") {
                        val fields = DiagnosticDatabaseFields.capture(
                            database, table.name, where, rowId, columns, maximumCharacters,
                            contentMode, beforeRead, fragmentRedactor, ::recordOmission, consume
                        )
                        if (fields == null) {
                            recordOmission("SOURCE_CHANGED_DURING_CAPTURE")
                        } else {
                            consume(
                                buildJsonObject {
                                    put("table", table.name)
                                    put("rowId", rowId)
                                    put("tableHighWatermark", highWatermark)
                                    put("fields", fields)
                                    put("oversizedFieldCapture", true)
                                }
                            )
                            emittedRows++
                        }
                        // Only a completely written group advances the durable cursor.
                        advance(rowId, order, sourceBytes)
                        sourceRecord(null)
                        continue
                    }
                    recordOmission("RECORD_BYTE_LIMIT")
                    consume(
                        buildJsonObject {
                            put("table", table.name)
                            put("rowId", rowId)
                            put("omitted", true)
                            put("reason", "RECORD_BYTE_LIMIT")
                            put("sourceBytes", sourceBytes)
                            put("maximumBytes", maximumCharacters)
                        }
                    )
                    advance(rowId, order, sourceBytes)
                    sourceRecord(null)
                    continue
                }
                // Recheck the bound in this query too: a live generation may update the row.
                val projector = DiagnosticValueProjector(maximumCharacters, ::recordOmission)
                val fields = timings.measure(DiagnosticCaptureTimings.Phase.QUERY_MATERIALIZATION) {
                    database.query(
                        SimpleSQLiteQuery("SELECT $selectedColumns FROM ${table.name} t WHERE t.rowid = ? AND ($where) AND ($rowLength) <= ?", arrayOf<Any?>(rowId, maximumCharacters))
                    ).use { cursor ->
                        if (!cursor.moveToFirst()) {
                            null
                        } else {
                            buildJsonObject {
                                for (index in 0 until cursor.columnCount) {
                                    val key = cursor.getColumnName(index)
                                    if (table.name == "workspace_records" && key == "payload") {
                                        put(key, JsonPrimitive(cursor.getString(index)))
                                    } else {
                                        put(key, cell(cursor, index, projector, ::recordOmission))
                                    }
                                }
                            }
                        }
                    }
                }
                if (fields == null) {
                    recordOmission("SOURCE_CHANGED_DURING_CAPTURE")
                    advance(rowId, order, sourceBytes)
                    sourceRecord(null)
                    continue
                }
                // Protected receipts are expanded only after the bounded row cursor is closed.
                var criteria: dev.chungjungsoo.gptmobile.data.workspace.WorkspaceDiagnosticCriteria? = null
                val projectedFields = if (table.name == "workspace_records") {
                    val storedPayload = (fields["payload"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                    val protected = timings.measureSuspending(DiagnosticCaptureTimings.Phase.PROTECTED_HYDRATION) {
                        workspace.diagnosticPayload(
                            chatId,
                            (fields["id"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                            (fields["kind"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                            storedPayload,
                            maximumCharacters,
                            beforeRead,
                            ::recordOmission,
                            projector,
                            timings,
                            protectedReuse
                        )
                    }
                    criteria = protected.criteria
                    if (protected.decodedBytes > 0) {
                        sourceRecord(DiagnosticSourceRecord(table.name, rowId, sourceBytes, maximumCharacters, hydratedBytes = protected.decodedBytes))
                    }
                    val payload = if (!protected.protected) {
                        projector.text(storedPayload)
                    } else if (protected.payload != null) {
                        // Protected hydration consumed this same row projector's budget.
                        // Reprojecting duplicates the walk and can expand a quoted value twice.
                        protected.payload
                    } else {
                        val reason = protected.omissionReason ?: "PROTECTED_PAYLOAD_UNAVAILABLE"
                        recordOmission(reason)
                        buildJsonObject {
                            put("availability", "omitted")
                            put("reason", reason)
                        }
                    }
                    JsonObject(fields + ("payload" to payload))
                } else if (table.name == "provider_waits") {
                    val saved = fields["checkpoint"] as? JsonObject
                    val decision = saved?.get("decision") as? JsonObject
                    JsonObject(
                        fields.filterKeys { it != "checkpoint" } + (
                            "recovery" to buildJsonObject {
                                saved?.filterKeys { it in setOf("mode", "resumeClaimId", "resumeClaimedAtMillis", "lastResumedAtMillis", "resumeCount", "recoveryFailure", "waitStartedAtMillis", "accumulatedProviderWaitMillis") }?.forEach { (key, value) -> put(key, value) }
                                if (decision != null) put("interruption", JsonObject(decision.filterKeys { it in setOf("category", "knownNotAccepted", "httpStatus", "retryAt", "retrySource", "consecutiveRejections", "checkpointContinuationAllowed", "gitHubCheckpoint") }))
                                put("first_start_source", "agent_runs.started_at; earlier legacy resume overwrites cannot be reconstructed")
                            }
                            )
                    )
                } else {
                    fields
                }
                // A complete compact index precedes the larger parent summary.
                // Its child records share the parent's authenticated source hash.
                // The cursor/file boundary advances only after the whole group,
                // so interruption discards an incomplete group before resuming.
                criteria?.records(rowId, DiagnosticRecordChunks.sha256((fields["id"] as? JsonPrimitive)?.contentOrNull.orEmpty()))?.forEach { record ->
                    beforeRead()
                    consume(record)
                }
                consume(
                    buildJsonObject {
                        put("table", table.name)
                        put("rowId", rowId)
                        put("tableHighWatermark", highWatermark)
                        if (table.name == "pending_prompts") {
                            // Accepted prompts survive process recreation to prevent replay. A
                            // retained row is not evidence of an unfinished or duplicate dispatch.
                            val delivery = when (fields["userMessageId"]) {
                                null -> "UNKNOWN"
                                JsonNull -> if (fields["paused"] == JsonPrimitive(1)) "PAUSED" else "QUEUED"
                                else -> "ACCEPTED"
                            }
                            put("queueState", delivery)
                        }
                        put("fields", projectedFields)
                    }
                )
                emittedRows++
                advance(rowId, order, sourceBytes)
                sourceRecord(null)
                if (pageSize == 1) kotlinx.coroutines.yield()
            }
        }
        if (inspectedRows != expectedRows) recordOmission("DATABASE_ROW_COUNT_CHANGED")
        metadata(
            buildJsonObject {
                put("kind", "database_capture_coverage")
                put("table", table.name)
                put(
                    "availability",
                    if (expectedRows == 0L) {
                        "EMPTY"
                    } else if (emittedRows == expectedRows && omissionCount == 0L) {
                        "AVAILABLE"
                    } else {
                        "PARTIAL"
                    }
                )
                put("tableHighWatermark", highWatermark)
                put("expectedRows", expectedRows)
                put("inspectedRows", inspectedRows)
                put("emittedRows", emittedRows)
                put("emittedRowsThisPart", emittedRows - previousEmittedRows)
                put("resumed", saved != null)
                put("newestFirst", table.newestFirst)
                put("omittedValuesOrRows", omissionCount)
                put("pageSize", pageSize)
                put("rowLimit", kotlinx.serialization.json.JsonNull)
                put("startedAtMillis", startedAt)
                put("completedAtMillis", System.currentTimeMillis())
                put("consistency", "Frozen row-id boundary; values observed during this table capture. Changes and resumed stages are not a transaction snapshot.")
                if (table.name == "model_invocations") {
                    put("invocationCoverage", DiagnosticInvocationCoverage.table(expectedRows, inspectedRows, emittedRows, omissionCount, LocalDiagnosticsPolicy.enabled))
                }
            }
        )
        save(completed = true)
    }

    private fun invocationUnavailable(reason: String): JsonObject = buildJsonObject {
        put("kind", "database_capture_coverage")
        put("table", "model_invocations")
        put("availability", "UNAVAILABLE")
        put("reason", reason)
        put("invocationCoverage", DiagnosticInvocationCoverage.table(null, null, null, 1, LocalDiagnosticsPolicy.enabled))
    }

    private fun cell(cursor: Cursor, index: Int, projector: DiagnosticValueProjector, omitted: (String) -> Unit): JsonElement = when (cursor.getType(index)) {
        Cursor.FIELD_TYPE_NULL -> JsonNull
        Cursor.FIELD_TYPE_INTEGER -> JsonPrimitive(cursor.getLong(index))
        Cursor.FIELD_TYPE_FLOAT -> JsonPrimitive(cursor.getDouble(index))
        Cursor.FIELD_TYPE_BLOB -> {
            omitted("BINARY_PAYLOAD_NOT_EXPORTED")
            JsonPrimitive("[binary payload omitted]")
        }
        else -> projector.text(cursor.getString(index))
    }

    private data class Table(val name: String, val where: String, val columns: List<String>? = null, val parentRunColumn: String? = null, val newestFirst: Boolean = false)

    private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.takeUnless { it == JsonNull }?.content
    private fun JsonObject.number(key: String): Long? = text(key)?.toLongOrNull()

    private fun tables(section: String): List<Table> {
        val runs = "SELECT run_id FROM agent_runs WHERE chat_id = :chatId"
        val latestRun = "SELECT run_id FROM agent_runs WHERE chat_id = :chatId ORDER BY created_at DESC, rowid DESC LIMIT 1"
        val latestWorkspace = listOf(
            "w.id GLOB 'github-evidence:*:verification_*' AND w.id NOT GLOB 'github-evidence:*:verification_plan_*' AND w.id NOT GLOB 'github-evidence:*:verification_progress_*' AND w.id NOT GLOB 'github-evidence:*:verification_event_*'",
            "w.id GLOB 'github-evidence:*:verification_progress_*'",
            "w.id GLOB 'github-evidence:*:verification_event_*'",
            "w.id GLOB 'github-evidence:*:checklist_*'",
            "w.id GLOB 'github-evidence:*:policy_*'",
            "w.id GLOB 'github-run-policy:*'",
            "w.id GLOB 'github-review:*'",
            "w.id GLOB 'github-active-task:*'",
            "w.id GLOB 'github-tool-budget:*'",
            "w.id GLOB 'github-output:*'"
        ).joinToString(" OR ") { predicate ->
            "t.rowid IN (SELECT w.rowid FROM workspace_records w WHERE w.chatId = :chatId AND w.runId IN ($latestRun) AND ($predicate) ORDER BY w.updatedAt DESC, w.rowid DESC LIMIT 1)"
        }
        val invocationScope = "t.parentRunId IN ($runs) OR (t.turnKey LIKE CAST(:chatId AS TEXT) || ':%' AND NOT EXISTS (SELECT 1 FROM agent_runs ar WHERE ar.run_id = t.parentRunId AND ar.chat_id != :chatId))"
        val researchWorks = "SELECT workId FROM research_save_receipts WHERE chatId = :chatId UNION SELECT workId FROM research_jobs WHERE chatId = :chatId"
        return when (section) {
            "latest_state" -> listOf(
                Table(
                    "agent_runs",
                    "t.run_id IN ($latestRun)",
                    listOf("run_id", "profile_uid", "provider_snapshot", "model_snapshot", "status", "created_at", "started_at", "completed_at", "terminal_error", "gateway_job_id", "gateway_last_sequence", "input_tokens", "output_tokens", "total_tokens", "ownership_fence")
                ),
                Table(
                    "provider_waits",
                    "t.runId IN ($latestRun) AND EXISTS (SELECT 1 FROM agent_runs r JOIN messages_v2 m ON m.message_id = r.assistant_message_id WHERE r.run_id = t.runId AND r.ownership_fence = t.fence AND m.current_run_id = r.run_id AND m.ownership_fence = t.fence)",
                    listOf("runId", "fence", "retryAt", "checkpoint")
                ),
                Table("agent_run_policy_refs", "t.runId IN ($latestRun)"),
                Table("run_policy_snapshots", "t.chatId = :chatId AND t.digest IN (SELECT digest FROM agent_run_policy_refs WHERE runId IN ($latestRun))"),
                Table("workspace_records", "t.chatId = :chatId AND ($latestWorkspace)", newestFirst = true),
                Table("tool_events", "t.rowid IN (SELECT rowid FROM tool_events WHERE run_id IN ($latestRun) ORDER BY rowid DESC LIMIT 8)", newestFirst = true),
                Table("pending_prompts", "t.rowid IN (SELECT rowid FROM pending_prompts WHERE chatId = :chatId ORDER BY rowid DESC LIMIT 1)")
            )
            "run_index" -> listOf(Table("agent_runs", "t.chat_id = :chatId", listOf("run_id")))
            "timeline" -> listOf(
                Table("agent_runs", "t.chat_id = :chatId", listOf("run_id", "status", "created_at", "started_at", "completed_at")),
                Table("tool_events", "t.run_id IN ($runs)", listOf("event_id", "run_id", "call_id", "sequence", "status", "started_at", "completed_at"), "run_id"),
                Table("model_invocations", invocationScope, listOf("id", "parentRunId", "status", "startedAt", "durationMs"), "parentRunId")
            )
            "conversation" -> listOf(Table("messages_v2", "t.chat_id = :chatId"))
            "tool_receipts" -> listOf(Table("tool_events", "t.run_id IN ($runs)"))
            "runs" -> listOf(Table("agent_runs", "t.chat_id = :chatId"), Table("run_policy_snapshots", "t.chatId = :chatId"), Table("agent_run_policy_refs", "t.chatId = :chatId"))
            "invocations" -> listOf(Table("model_invocations", invocationScope))
            "workspace" -> listOf(Table("workspace_records", "t.chatId = :chatId", newestFirst = true), Table("pending_prompts", "t.chatId = :chatId", newestFirst = true))
            "answer_segments" -> listOf(Table("answer_segments", "t.runId IN ($runs)"))
            "combined_documents" -> listOf(
                Table("combined_durable_blocks", "t.runId IN ($runs)"),
                Table("combined_delivery_records", "t.runId IN ($runs)"),
                Table("combined_final_manifests", "t.runId IN ($runs)"),
                Table("combined_final_block_index", "t.manifestId IN (SELECT id FROM combined_final_manifests WHERE runId IN ($runs))")
            )
            "research_database" -> listOf(
                Table("research_save_receipts", "t.chatId = :chatId"),
                Table("research_jobs", "t.chatId = :chatId"),
                Table("research_bindings", "t.chatId = :chatId"),
                Table("research_report_sections", "t.chatId = :chatId"),
                Table("research_archive", "t.workId IN ($researchWorks)"),
                Table("research_job_transitions", "t.jobId IN (SELECT jobId FROM research_jobs WHERE chatId = :chatId)")
            )
            else -> error("UNKNOWN_DIAGNOSTIC_SECTION")
        }
    }
}
