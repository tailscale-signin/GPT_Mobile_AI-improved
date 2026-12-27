package dev.chungjungsoo.gptmobile.data.diagnostics

import android.app.Application
import androidx.room.Room
import dev.chungjungsoo.gptmobile.data.agent.ToolResultCheckpoint
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventResultType
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.queue.PendingPrompt
import dev.chungjungsoo.gptmobile.data.research.feature.ResearchDatabase
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import dev.chungjungsoo.gptmobile.data.workspace.WorkspaceRepository
import dev.chungjungsoo.gptmobile.presentation.ui.chat.diagnosticScope
import dev.chungjungsoo.gptmobile.presentation.ui.chat.writeStagedChatDiagnostics
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DiagnosticDatabaseSourceTest {
    @get:Rule val diagnosticMemory = AmpleDiagnosticMemory()

    private lateinit var database: ChatDatabaseV2
    private lateinit var research: ResearchDatabase
    private lateinit var workspace: WorkspaceRepository
    private lateinit var source: DiagnosticDatabaseSource
    private val values = mutableMapOf<String, ByteArray>()
    private var vaultReads = 0
    private val vault = object : SecretVault {
        override suspend fun put(secretRef: String, secret: ByteArray) {
            values[secretRef] = secret.copyOf()
        }
        override suspend fun read(secretRef: String) = values[secretRef]?.copyOf().also { vaultReads++ }
        override suspend fun storedSize(secretRef: String) = values[secretRef]?.size?.plus(38)?.toLong()
        override suspend fun recordRevision(secretRef: String) = values[secretRef]?.let { DiagnosticRecordChunks.hex(java.security.MessageDigest.getInstance("SHA-256").digest(it)) }
        override suspend fun delete(secretRef: String) {
            values.remove(secretRef)
        }
    }

    @Before fun setUp() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDatabaseV2::class.java).build()
        research = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ResearchDatabase::class.java).build()
        workspace = WorkspaceRepository(database, vault)
        source = DiagnosticDatabaseSource(database, research, workspace)
    }

    @After fun close() {
        database.close()
        research.close()
    }

    @Test fun emptyInvocationSourceReportsRetainedScopeWithoutClaimingNoModelRequests() = runBlocking {
        val chat = createRun("empty-invocations", null)
        val rows = mutableListOf<JsonObject>()
        val metadata = mutableListOf<JsonObject>()
        source.capture(chat, "invocations", 4096, {}, { rows += it }, {}, metadata = { metadata += it })
        assertTrue(rows.isEmpty())
        val coverage = metadata.single().getValue("invocationCoverage").jsonObject
        assertEquals(JsonPrimitive("NO_RETAINED_ROWS"), coverage["availability"])
        assertEquals(JsonPrimitive(0L), coverage["expectedRetainedRows"])
        assertEquals(JsonNull, coverage["totalModelCalls"])
        assertEquals(JsonPrimitive("NOT_ESTABLISHED_BY_EXPORT"), coverage["recordingAtExecution"])
    }

    @Test fun acceptedPromptOnACompletedTurnIsNotQueuedAgainOrReportedAsWaiting() = runBlocking {
        val chat = createRun("image-turn", null)
        val run = requireNotNull(database.agentPersistenceDao().recoveryRun("image-turn"))
        database.openHelper.writableDatabase.execSQL("UPDATE agent_runs SET status = 'COMPLETED' WHERE chat_id = ?", arrayOf<Any>(chat))
        val accepted = PendingPrompt("image-turn", chat, "request", "{}", 1, userMessageId = run.userMessageId)
        val queue = database.pendingPromptDao()
        queue.insert(accepted)
        assertFalse(queue.enqueueOnce(accepted.copy(userMessageId = null)))
        assertNull(queue.firstPending(chat))
        queue.insert(PendingPrompt("new", chat, "request", "{}", 2))
        queue.insert(PendingPrompt("hold", chat, "request", "{}", 3, paused = true))
        assertEquals(listOf("new", "hold"), queue.pendingForChat(chat).map { it.id })
        val rows = mutableListOf<JsonObject>()
        source.capture(chat, "workspace", 4096, {}, { rows += it }, {})
        val delivery = rows.filter { it["table"] == JsonPrimitive("pending_prompts") }
            .associate { it.getValue("fields").jsonObject.getValue("id").jsonPrimitive.content to it.getValue("queueState").jsonPrimitive.content }
        assertEquals(mapOf("image-turn" to "ACCEPTED", "new" to "QUEUED", "hold" to "PAUSED"), delivery)
    }

    @Test fun recoveryPagesRetainEveryRowAndReportOnlyMeasuredSourceLocation() = runBlocking {
        val chat = createRun("bounded-recovery", null)
        repeat(3) { index -> workspace.saveSynthesisCheckpoint("recovery-$index", chat, "bounded-recovery", buildJsonObject { put("value", "private fixture $index") }) }
        val rows = mutableListOf<JsonObject>()
        val locations = mutableListOf<DiagnosticSourceRecord>()
        val coverage = mutableListOf<JsonObject>()
        source.capture(
            chat, "workspace", 4096, {}, { rows += it }, {}, metadata = { coverage += it },
            sourceRecord = { it?.let(locations::add) }, sourcePageSize = 1
        )
        assertEquals(3, rows.size)
        assertEquals(rows.map { it.getValue("rowId").jsonPrimitive.long }, locations.map { it.rowId })
        assertEquals(3, locations.map { it.rowId }.distinct().size)
        assertTrue(locations.all { it.table == "workspace_records" && it.sourceBytes > 0 && it.maximumBytes == 4096 })
        assertFalse(locations.joinToString { it.json().toString() }.contains("private fixture"))
        assertEquals(setOf("workspace_records", "pending_prompts"), coverage.map { it.getValue("table").jsonPrimitive.content }.toSet())
        assertTrue(coverage.all { it["pageSize"] == JsonPrimitive(1) })
        val workspaceCoverage = coverage.single { it["table"] == JsonPrimitive("workspace_records") }
        assertEquals(JsonPrimitive(3L), workspaceCoverage["expectedRows"])
        assertEquals(JsonPrimitive(3L), workspaceCoverage["inspectedRows"])
        assertEquals(JsonPrimitive(3L), workspaceCoverage["emittedRows"])
        assertEquals(JsonPrimitive("AVAILABLE"), workspaceCoverage["availability"])
        val pendingCoverage = coverage.single { it["table"] == JsonPrimitive("pending_prompts") }
        assertEquals(JsonPrimitive(0L), pendingCoverage["expectedRows"])
        assertEquals(JsonPrimitive(0L), pendingCoverage["inspectedRows"])
        assertEquals(JsonPrimitive(0L), pendingCoverage["emittedRows"])
        assertEquals(JsonPrimitive("EMPTY"), pendingCoverage["availability"])
    }

    @Test fun fencedWaitRecoveryExplainsTerminalStateWhenWorkspaceStillHasTheOriginalInterruption() = runBlocking {
        val chat = createRun("wait-run", "PROVIDER_WAIT_CHECKPOINT_CHANGED")
        val run = requireNotNull(database.agentPersistenceDao().recoveryRun("wait-run"))
        val message = requireNotNull(database.agentPersistenceDao().recoveryMessage(run.assistantMessageId))
        database.agentPersistenceDao().updateMessage(message.copy(currentRunId = run.runId, ownershipFence = run.ownershipFence))
        val original = buildJsonObject {
            put("code", "429")
            put(
                "details",
                buildJsonObject {
                    put("http_status", 429)
                    put("invocation_id", "old-invocation")
                }
            )
        }
        val failure = dev.chungjungsoo.gptmobile.data.agent.ProviderRecoveryFailure("PROVIDER_WAIT_CHECKPOINT_CHANGED", original)
        val saved = buildJsonObject {
            put("recoveryFailure", requireNotNull(failure.event().failureDetails))
            put("lastResumedAtMillis", 20_000)
            put("accumulatedProviderWaitMillis", 15_000)
            put("private_policy", "must not enter the narrow wait projection")
        }
        database.agentPersistenceDao().saveProviderWait(dev.chungjungsoo.gptmobile.data.agent.ProviderWait(run.runId, run.ownershipFence, "scope", 1000, saved.toString()))
        workspace.saveProtectedSynthesisCheckpoint(
            "github-evidence:binding:verification_current_snapshot",
            chat,
            run.runId,
            buildJsonObject {
                put("completion_verified", false)
                put("failure_code", "429")
            }
        )
        workspace.saveProtectedSynthesisCheckpoint(
            "github-output:binding",
            chat,
            run.runId,
            buildJsonObject {
                put("state", "WAITING_PROVIDER_LIMIT")
                put("failure_code", "429")
                put("resume_allowed", true)
            }
        )
        val summary = source.latestFailureSummary(chat, "test", 141, "build", {}, {})
        assertEquals(JsonPrimitive("PROVIDER_WAIT_CHECKPOINT_CHANGED"), summary["failure_code"])
        assertEquals(JsonPrimitive("lifecycle"), summary["failed_stage"])
        assertEquals(JsonPrimitive("REVIEW_SAVED_RECOVERY"), summary["recovery_action"])
        assertEquals(JsonNull, summary["invocation_id"])
        assertEquals(original, summary["original_interruption"])
        val latest = mutableListOf<JsonObject>()
        source.capture(chat, "latest_state", 16_384, {}, { latest += it }, {})
        val wait = latest.single { it["table"] == JsonPrimitive("provider_waits") }.getValue("fields").jsonObject
        assertEquals(JsonPrimitive(15_000), wait.getValue("recovery").jsonObject["accumulatedProviderWaitMillis"])
        assertFalse(wait.toString().contains("private_policy"))
        database.agentRunDao().updateStatus(run.runId, "COMPLETED", run.startedAt, 25, null)
        val completed = source.latestFailureSummary(chat, "test", 141, "build", {}, {})
        assertFalse(completed["failure_code"] == JsonPrimitive("PROVIDER_WAIT_CHECKPOINT_CHANGED"))
        assertFalse(completed.toString().contains("provider_waits:"))
    }

    @Test fun byteBoundSkipsOversizedUnicodeWhileRetainingOtherRowsAndChatScope() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Selected")).toInt()
        val other = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Other")).toInt()
        database.messageDao().addMessages(
            MessageV2(chatId = chat, content = "漢".repeat(600), platformType = null),
            MessageV2(chatId = chat, content = "retained message", platformType = null),
            MessageV2(chatId = other, content = "other chat private message", platformType = null)
        )
        val rows = mutableListOf<JsonObject>()
        val omissions = mutableListOf<String>()
        source.capture(chat, "conversation", 1024, {}, { rows += it }, omissions::add)
        assertTrue(omissions.contains("RECORD_BYTE_LIMIT"))
        assertTrue(rows.toString().contains("retained message"))
        assertFalse(rows.toString().contains("漢"))
        assertFalse(rows.toString().contains("other chat private message"))
    }

    @Test fun newRowsAfterCaptureStartsDoNotMoveTheHighWatermark() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Selected")).toInt()
        repeat(20) { database.messageDao().addMessages(MessageV2(chatId = chat, content = "original-$it", platformType = null)) }
        val rows = mutableListOf<JsonObject>()
        source.capture(chat, "conversation", 4096, {}, { row ->
            rows += row
            if (rows.size == 1) database.messageDao().addMessages(MessageV2(chatId = chat, content = "later row", platformType = null))
        }, {})
        assertEquals(20, rows.size)
        assertFalse(rows.toString().contains("later row"))
        assertEquals(1, rows.map { it["tableHighWatermark"] }.distinct().size)
    }

    @Test fun durableDatabaseCursorResumesAfterCommittedRowsWithoutMovingItsBoundary() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Cursor resume")).toInt()
        repeat(40) { database.messageDao().addMessages(MessageV2(chatId = chat, content = "original-$it", platformType = null)) }
        val prefix = mutableListOf<JsonObject>()
        var cursor: JsonObject? = null
        val interrupted = runCatching {
            source.capture(chat, "conversation", 4096, {}, { row ->
                if (prefix.size == 17) throw CancellationException("pause before next row")
                prefix += row
            }, {}, checkpoint = { cursor = it })
        }.exceptionOrNull()
        assertTrue(interrupted is CancellationException)
        assertEquals(17, prefix.size)
        database.messageDao().addMessages(MessageV2(chatId = chat, content = "inserted after first part", platformType = null))
        val tail = mutableListOf<JsonObject>()
        val coverage = mutableListOf<JsonObject>()
        source.capture(chat, "conversation", 4096, {}, { tail += it }, {}, metadata = { coverage += it }, resumeCursor = requireNotNull(cursor))
        val prefixIds = prefix.map { it.getValue("rowId") }.toSet()
        val tailIds = tail.map { it.getValue("rowId") }.toSet()
        assertEquals(23, tail.size)
        assertTrue(prefixIds.intersect(tailIds).isEmpty())
        assertEquals(40, (prefixIds + tailIds).size)
        assertFalse(tail.toString().contains("inserted after first part"))
        assertEquals(40L, coverage.single().getValue("emittedRows").jsonPrimitive.long)
        assertEquals(23L, coverage.single().getValue("emittedRowsThisPart").jsonPrimitive.long)
        assertEquals(1, (prefix + tail).map { it["tableHighWatermark"] }.distinct().size)
        val wrongChat = runCatching { source.capture(chat + 1, "conversation", 4096, {}, {}, {}, resumeCursor = cursor) }.exceptionOrNull()
        assertEquals("DIAGNOSTIC_DATABASE_CURSOR_SCOPE_CHANGED", wrongChat?.message)
    }

    @Test fun indexedWorkspacePagesPreserveTiesAndExcludeNewRowsAfterResume() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Indexed ties")).toInt()
        repeat(40) { index ->
            workspace.saveSynthesisCheckpoint("tie-$index", chat, "run", buildJsonObject { put("value", index) })
            database.openHelper.writableDatabase.execSQL("UPDATE workspace_records SET updatedAt = ? WHERE id = ?", arrayOf<Any>(index / 5, "tie-$index"))
        }
        val sql = database.openHelper.readableDatabase
        val plan = sql.query("EXPLAIN QUERY PLAN SELECT rowid, updatedAt FROM workspace_records WHERE chatId=$chat AND (updatedAt,rowid)<(8,1000) AND rowid<=1000 ORDER BY updatedAt DESC, rowid DESC LIMIT 16").use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(3)) }
        }
        assertTrue(plan.toString(), plan.any { "index_workspace_records_chatId_updatedAt" in it })
        assertFalse(plan.toString(), plan.any { "TEMP B-TREE" in it })
        val rows = mutableListOf<String>()
        var cursor: JsonObject? = null
        val timings = DiagnosticCaptureTimings()
        runCatching {
            source.capture(chat, "workspace", 4096, {}, { row ->
                if (rows.size == 8) throw CancellationException("saved boundary")
                rows += row.getValue("fields").jsonObject.getValue("id").jsonPrimitive.content
            }, {}, checkpoint = { cursor = it }, timings = timings)
        }
        workspace.saveSynthesisCheckpoint("after-watermark", chat, "run", buildJsonObject { put("value", "new") })
        source.capture(chat, "workspace", 4096, {}, { row ->
            rows += row.getValue("fields").jsonObject.getValue("id").jsonPrimitive.content
        }, {}, resumeCursor = requireNotNull(cursor), timings = timings)
        assertEquals((39 downTo 0).map { "tie-$it" }, rows)
        val phases = timings.json().getValue("phases").jsonObject
        assertTrue(phases.getValue("QUERY_MATERIALIZATION").jsonObject.getValue("calls").jsonPrimitive.long > 40)
        assertTrue(phases.getValue("PROTECTED_HYDRATION").jsonObject.getValue("calls").jsonPrimitive.long >= 40)
    }

    @Test fun newestWorkspaceRowsAreFirstAndResumePreservesTheOrderingBoundary() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Newest first")).toInt()
        repeat(30) { index ->
            workspace.saveSynthesisCheckpoint("history-$index", chat, "run", buildJsonObject { put("history", index) })
            database.openHelper.writableDatabase.execSQL("UPDATE workspace_records SET updatedAt = ? WHERE id = ?", arrayOf<Any>(index.toLong(), "history-$index"))
        }
        var cursor: JsonObject? = null
        val prefix = mutableListOf<String>()
        runCatching {
            source.capture(chat, "workspace", 4096, {}, { row ->
                if (prefix.size == 8) throw CancellationException("next part")
                prefix += row.getValue("fields").jsonObject.getValue("id").jsonPrimitive.content
            }, {}, checkpoint = { cursor = it })
        }
        val tail = mutableListOf<String>()
        source.capture(chat, "workspace", 4096, {}, { row ->
            tail += row.getValue("fields").jsonObject.getValue("id").jsonPrimitive.content
        }, {}, resumeCursor = requireNotNull(cursor))
        assertEquals((29 downTo 0).map { "history-$it" }, prefix + tail)
        assertTrue(prefix.toSet().intersect(tail.toSet()).isEmpty())
    }

    @Test fun largeWorkspaceIncludesNewestVerdictPolicyBudgetCleanupAndRemainingWorkBeforeHistory() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Large workspace")).toInt()
        val user = database.agentPersistenceDao().insertMessage(MessageV2(chatId = chat, content = "request", platformType = null)).toInt()
        val assistant = database.agentPersistenceDao().insertMessage(MessageV2(chatId = chat, content = "partial response", platformType = null)).toInt()
        database.agentPersistenceDao().insertRun(AgentRun("latest-run", chat, user, assistant, "profile", "provider", "actual-model", status = "PARTIAL", terminalError = "GITHUB_TASK_INCOMPLETE"))
        database.openHelper.writableDatabase.execSQL(
            "INSERT INTO run_policy_snapshots (chatId, digest, schemaVersion, kind, policyRevision, taskDigest, authorityDigest, payload) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any>(chat, "accepted-policy", 1, "github", "revision", "task", "authority", "{\"policy\":\"latest accepted policy\"}")
        )
        database.openHelper.writableDatabase.execSQL("INSERT INTO agent_run_policy_refs (runId, chatId, digest) VALUES (?, ?, ?)", arrayOf<Any>("latest-run", chat, "accepted-policy"))
        val padding = "x".repeat(128 * 1024)
        repeat(144) { index ->
            val history = buildJsonObject {
                put("history_sequence", index)
                put("historical_payload", padding)
            }
            workspace.saveSynthesisCheckpoint("history-$index", chat, "old-run", history)
        }
        workspace.saveProtectedSynthesisCheckpoint("github-tool-budget:latest", chat, "latest-run", buildJsonObject { put("remaining_calls", 17) })
        workspace.saveProtectedSynthesisCheckpoint(
            "github-evidence:task:verification_latest",
            chat,
            "latest-run",
            buildJsonObject {
                put("verification_failure", "GITHUB_TASK_INCOMPLETE")
                put("cleanup_status", "OWNED_FIXTURE_REMOVED")
                put("remaining_requirements", JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive("verify exact CI head"))))
                put("token", "never-export-this-secret")
            },
            appendOnly = true
        )
        workspace.saveProtectedSynthesisCheckpoint(
            "github-evidence:task:verification_event_after",
            chat,
            "latest-run",
            buildJsonObject {
                put("phase", "TERMINAL_EVENT")
                put("snapshot_id", "verification_latest")
            },
            appendOnly = true
        )
        val context = RuntimeEnvironment.getApplication()
        val destination = File(context.cacheDir, "latest-large-workspace-export").apply { mkdirs() }
        try {
            val room = ChatRoomV2(id = chat, title = "Large workspace")
            val result = writeStagedChatDiagnostics(context, destination, room, emptyList(), ChatMcpToolConfig(), AppFeatureSettings(), "", emptyList(), source, null, false, false, fullHistory = true, contentMode = DiagnosticContentMode.FULL_FORENSIC, forensicConsent = ForensicExportConsent.confirmed(room.diagnosticScope())) {}
            ZipFile(result.file).use { zip ->
                val names = zip.entries().asSequence().map { it.name }.toList()
                assertTrue(names.indexOf("latest-state.jsonl") < names.indexOf("workspace.jsonl"))
                val latest = zip.getInputStream(zip.getEntry("latest-state.jsonl")).bufferedReader().use { it.readText() }
                assertTrue(latest.contains("GITHUB_TASK_INCOMPLETE"))
                assertTrue(latest.contains("latest accepted policy"))
                assertTrue(latest.contains("remaining_calls"))
                assertTrue(latest.contains("OWNED_FIXTURE_REMOVED"))
                assertTrue(latest.contains("verify exact CI head"))
                assertFalse(latest.contains("historical_payload"))
                assertFalse(latest.contains("never-export-this-secret"))
                assertTrue(zip.getEntry("workspace.jsonl").size > 16L * 1024 * 1024)
                val first = zip.getInputStream(zip.getEntry("workspace.jsonl")).bufferedReader().use { it.readLine() }
                assertTrue(first.contains("verification_event_after"))
            }
            val workspaceReceipt = (result.manifest.getValue("stages") as JsonArray).map { it.jsonObject }.single { it["id"]?.jsonPrimitive?.content == "workspace" }
            assertEquals("COMPLETED", workspaceReceipt.getValue("status").jsonPrimitive.content)
            assertEquals(result.manifest, StagedDiagnosticCapture.verify(result.file))
        } finally {
            DiagnosticCaptureStorage.deleteChat(context, chat)
            destination.deleteRecursively()
        }
    }

    @Test fun compactFailureSummaryRecoversOwnedAdmissionFailureWithoutWorkspaceOrInvocation() = runBlocking {
        val runId = "owned-admission"
        val chat = createRun(runId, "private unstructured failure")
        val timeline = """[{"type":"NOTICE","modelAuthored":false,"profileFailure":{"category":"ENGINEERING_STATE_OR_INPUT_CHANGED","phase":"engineering_guard","retryAllowed":false,"requestReplayAllowed":false}}]"""
        database.openHelper.writableDatabase.execSQL(
            "UPDATE messages_v2 SET timeline = ?, current_run_id = ? WHERE message_id = (SELECT assistant_message_id FROM agent_runs WHERE run_id = ?)",
            arrayOf<Any>(timeline, runId, runId)
        )
        val summary = source.latestFailureSummary(chat, "test", 141, "build", {}, {})
        assertEquals(JsonPrimitive("ENGINEERING_STATE_OR_INPUT_CHANGED"), summary["failure_code"])
        assertEquals(JsonPrimitive("engineering_guard"), summary["failed_stage"])
        assertEquals(JsonPrimitive(false), summary["request_replay_allowed"])
        assertEquals(JsonPrimitive("MESSAGE_PROFILE_FAILURE"), summary.getValue("field_sources").jsonObject["failure_code"])
        assertEquals(JsonNull, summary["tested_sha"])
        assertEquals(JsonNull, summary["invocation_id"])
        assertFalse(summary.containsKey("dispatched"))
        assertFalse(summary.toString().contains("private unstructured"))
    }

    @Test fun compactFailureSummaryDoesNotBorrowMessageFromAnotherRunOrOwnershipFence() = runBlocking {
        val runId = "owned-fence"
        val chat = createRun(runId, null)
        val timeline = """[{"type":"NOTICE","profileFailure":{"category":"REQUEST_REJECTED","phase":"provider_admission"}}]"""
        for ((messageRun, fence) in listOf("another-run" to 0L, runId to 1L)) {
            database.openHelper.writableDatabase.execSQL(
                "UPDATE messages_v2 SET timeline = ?, current_run_id = ?, ownership_fence = ? WHERE message_id = (SELECT assistant_message_id FROM agent_runs WHERE run_id = ?)",
                arrayOf<Any>(timeline, messageRun, fence, runId)
            )
            val summary = source.latestFailureSummary(chat, "test", 141, "build", {}, {})
            assertEquals(JsonNull, summary["failure_code"])
            assertTrue(summary.getValue("source_record_ids").jsonArray.isEmpty())
        }
    }

    @Test fun compactFailureSummaryBoundsOwnedTimelineWithoutClaimingFullCaptureOmission() = runBlocking {
        val runId = "oversized-message"
        val chat = createRun(runId, null)
        val timeline = JsonArray(
            listOf(
                buildJsonObject {
                    put("type", "NOTICE")
                    put("text", "漢".repeat(100_000))
                    put("profileFailure", buildJsonObject { put("category", "REQUEST_REJECTED") })
                }
            )
        ).toString()
        database.openHelper.writableDatabase.execSQL(
            "UPDATE messages_v2 SET timeline = ?, current_run_id = ? WHERE message_id = (SELECT assistant_message_id FROM agent_runs WHERE run_id = ?)",
            arrayOf<Any>(timeline, runId, runId)
        )
        val omissions = mutableListOf<String>()
        val summary = source.latestFailureSummary(chat, "test", 141, "build", {}, omissions::add)
        assertEquals(JsonNull, summary["failure_code"])
        assertEquals(JsonPrimitive("MESSAGE_TIMELINE_BYTE_LIMIT"), summary.getValue("projection_limitations").jsonArray.single().jsonObject["reason"])
        assertTrue(omissions.isEmpty())
        assertTrue(summary.toString().length < 4096)
        assertFalse(summary.toString().contains("漢"))
    }

    @Test fun compactFailureSummaryLeadsWithBoundedCausalEvidenceAndExactBuildBinding() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Failure summary")).toInt()
        val user = database.agentPersistenceDao().insertMessage(MessageV2(chatId = chat, content = "request", platformType = null)).toInt()
        val assistant = database.agentPersistenceDao().insertMessage(MessageV2(chatId = chat, content = "partial response", platformType = null)).toInt()
        database.agentPersistenceDao().insertRun(AgentRun("run-summary", chat, user, assistant, "profile", "provider", "model", status = "PARTIAL"))
        workspace.saveProtectedSynthesisCheckpoint(
            "github-evidence:repo-binding:verification_current_0123456789abcdef01234567",
            chat,
            "run-summary",
            buildJsonObject {
                put("task_state", "PARTIAL")
                put("task_outcome", "PARTIAL")
                put("stop_code", "GITHUB_EVIDENCE_MISSING")
                put("failure_code", "GITHUB_EXTRACTION_OUTPUT_LIMIT")
                put("invocation_id", "claim-batch-3")
                put("failed_stage", "claim_extraction")
                put("recovery_action", "RESUME_SAVED_BATCH_WITH_SMALLER_CLAIM_LIMIT")
                put("tested_sha", "a".repeat(40))
                put(
                    "execution_ledger",
                    buildJsonObject {
                        put(
                            "pending_graph_index",
                            buildJsonObject {
                                put("operation", "repository_graph:index")
                                put("attempt_hash", "b".repeat(64))
                            }
                        )
                    }
                )
                put(
                    "acceptance_ledger",
                    buildJsonObject {
                        put(
                            "requirements",
                            JsonArray(
                                listOf(
                                    buildJsonObject {
                                        put("id", "verify-current-ci")
                                        put("requirement", "Refresh the PR check for the pinned head SHA")
                                        put("acceptance_state", "BLOCKED")
                                        put("missing_evidence_ids", JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive("receipt-ci-7"))))
                                    }
                                )
                            )
                        )
                    }
                )
            },
            appendOnly = true
        )

        val summary = source.latestFailureSummary(chat, "0.9.test", 999, "build-sha", {}, {})
        assertEquals("repository_graph:index", summary.getValue("pending_operation").jsonPrimitive.content)
        assertEquals("b".repeat(64), summary.getValue("graph_index_attempt_hash").jsonPrimitive.content)
        assertEquals("run-summary", summary.getValue("run_id").jsonPrimitive.content)
        assertEquals("0.9.test", summary.getValue("app_version").jsonPrimitive.content)
        assertEquals(999, summary.getValue("app_build").jsonPrimitive.int)
        assertEquals("GITHUB_EXTRACTION_OUTPUT_LIMIT", summary.getValue("latest_verdict").jsonPrimitive.content)
        assertEquals("Refresh the PR check for the pinned head SHA", summary.getValue("failed_criterion").jsonPrimitive.content)
        assertEquals("receipt-ci-7", summary.getValue("causal_receipt_ids").jsonArray.single().jsonPrimitive.content)
        assertEquals("claim-batch-3", summary.getValue("invocation_id").jsonPrimitive.content)
        assertEquals("a".repeat(40), summary.getValue("tested_sha").jsonPrimitive.content)
    }

    @Test fun protectedEvidenceIsRestoredWithinBudgetInsteadOfExportingOnlyChunkReferences() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Selected")).toInt()
        workspace.saveProtectedSynthesisCheckpoint(
            "github-evidence:one",
            chat,
            "run",
            buildJsonObject {
                put("report", "Retained verified tool receipt")
                put("token", "must-never-export")
            },
            appendOnly = true
        )
        val rows = mutableListOf<JsonObject>()
        val omissions = mutableListOf<String>()
        source.capture(chat, "workspace", 4096, {}, { rows += it }, omissions::add)
        assertTrue(rows.toString().contains("Retained verified tool receipt"))
        assertFalse(rows.toString().contains("must-never-export"))
        assertFalse(rows.toString().contains("workspace-memory-"))
        assertTrue(omissions.isEmpty())
    }

    @Test fun oversizedProtectedCriterionIndexPrecedesItsParentAndSharesItsAuthenticatedIdentity() = runBlocking {
        val chat = createRun("criteria-run", null)
        val ledger = buildJsonObject {
            put(
                "requirements",
                JsonArray(
                    List(133) { index ->
                        buildJsonObject {
                            put("id", "requirement-$index")
                            put("criterion", "private-criterion-canary-$index")
                            put("kind", "REQUIREMENT")
                            put("state", "NOT_TESTED")
                        }
                    }
                )
            )
        }
        val indexed = JsonObject(ledger + ("diagnostic_projection" to dev.chungjungsoo.gptmobile.data.github.GitHubAcceptanceDiagnostics.snapshot(ledger)) + ("diagnostic_pages" to JsonArray(dev.chungjungsoo.gptmobile.data.github.GitHubAcceptanceDiagnostics.pages(ledger))))
        val payload = buildJsonObject {
            put("task_state", "BLOCKED")
            put("acceptance_ledger", indexed)
            put(
                "task_recovery_checkpoint",
                buildJsonObject {
                    put("view_cursor", "private-continuation-canary")
                    put("page", 3)
                }
            )
            put("history", JsonArray(List((1_340_000 - indexed.toString().length) / 1000) { JsonPrimitive("private-history-canary" + "x".repeat(978)) }))
        }
        assertTrue(payload.toString().length in 1_300_000..1_500_000)
        val recordId = "github-evidence:binding:verification_current_snapshot"
        workspace.saveProtectedSynthesisCheckpoint(recordId, chat, "criteria-run", payload)
        val rows = mutableListOf<JsonObject>()
        val omissions = mutableListOf<String>()
        source.capture(chat, "workspace", 256 * 1024, {}, { rows += it }, omissions::add, sourcePageSize = 1)
        val criteria = rows.filter { it["kind"] == JsonPrimitive("protected_criterion") }
        assertEquals(133, criteria.size)
        assertEquals((1..133).toList(), criteria.map { it.getValue("fields").jsonObject.getValue("ordinal").jsonPrimitive.int })
        val parent = rows.single { it["table"] == JsonPrimitive("workspace_records") }
        assertTrue(rows.indexOf(parent) > rows.indexOf(criteria.last()))
        assertTrue(criteria.all { it["parent_row_id"] == parent["rowId"] && it["parent_source_sha256"] == JsonPrimitive(WorkspaceRepository.digest(payload.toString())) && it["parent_record_id_sha256"] == JsonPrimitive(WorkspaceRepository.digest(recordId)) })
        assertFalse(criteria.toString().contains("private-criterion-canary"))
        assertFalse(rows.toString().contains("private-history-canary"))
        assertFalse(rows.toString().contains("private-continuation-canary"))
        assertTrue("PROTECTED_PAYLOAD_BYTE_LIMIT" in omissions)
        val continuation = rows.single { it["kind"] == JsonPrimitive("protected_continuation_reference") }
        val restored = requireNotNull(dev.chungjungsoo.gptmobile.data.workspace.readDiagnosticContinuationRequest(chat, continuation.toString(), 0) { selected, reference, offset -> workspace.diagnosticContinuation(selected, reference, emptyList(), offset) })
        assertEquals(JsonPrimitive("gptmobile.protected-semantic-page.v1"), restored["schema"])
        assertEquals(JsonPrimitive(false), restored["execution_authority"])
        val restoredRow = (restored.getValue("rows") as JsonArray).single().jsonObject
        assertEquals(JsonPrimitive("EXACT_VALUE"), restoredRow["state"])
        assertEquals(JsonPrimitive("/task_recovery_checkpoint"), restoredRow["pointer"])
        assertEquals(payload["task_recovery_checkpoint"], restoredRow["value"])
        assertNull(workspace.diagnosticContinuation(chat + 1, recordId, continuation, emptyList()))
        assertNull(workspace.diagnosticContinuation(chat, recordId, JsonObject(continuation + ("parent_source_sha256" to JsonPrimitive("0".repeat(64)))), emptyList()))
        var checks = 0
        assertNull(
            workspace.diagnosticContinuation(chat, recordId, continuation, emptyList(), beforeRead = {
                if (++checks == 2) database.openHelper.writableDatabase.execSQL("UPDATE chats_v2 SET is_temporary = 1 WHERE chat_id = ?", arrayOf<Any>(chat))
            })
        )
        database.openHelper.writableDatabase.execSQL("UPDATE chats_v2 SET is_temporary = 0 WHERE chat_id = ?", arrayOf<Any>(chat))
        workspace.saveProtectedSynthesisCheckpoint(recordId, chat, "criteria-run", JsonObject(payload + ("task_state" to JsonPrimitive("CHANGED"))))
        assertNull(workspace.diagnosticContinuation(chat, recordId, continuation, emptyList()))
    }

    @Test fun sharedCaptureHydrationReuseRechecksRowsAndSkipsRepeatedVaultDecryptionAcrossStages() = runBlocking {
        val chat = createRun("reuse-run", null)
        workspace.saveProtectedSynthesisCheckpoint(
            "github-evidence:binding:verification_current_snapshot",
            chat,
            "reuse-run",
            buildJsonObject {
                put("task_state", "BLOCKED")
                put("prompt", "private-request-canary")
            }
        )
        val reuse = dev.chungjungsoo.gptmobile.data.workspace.WorkspaceDiagnosticReuse(DiagnosticContentRedactor()::redact)
        val timings = DiagnosticCaptureTimings()
        source.capture(chat, "latest_state", 4096, {}, {}, {}, timings = timings, protectedReuse = reuse)
        val firstReads = vaultReads
        assertTrue(firstReads > 0)
        val rows = mutableListOf<JsonObject>()
        source.capture(chat, "workspace", 4096, {}, { rows += it }, {}, timings = timings, protectedReuse = reuse)
        assertEquals(firstReads, vaultReads)
        assertEquals(JsonPrimitive(1L), timings.json()["protectedHydrationReuseHits"])
        assertFalse(rows.toString().contains("private-request-canary"))
    }

    @Test fun oversizedVerificationUsesMatchingCompactEventAndOutputWithoutDroppingTheFailure() = runBlocking {
        val chat = createRun("large-summary", "A job is active · code=conversation_conflict · dispatch=not_dispatched")
        workspace.saveProtectedSynthesisCheckpoint(
            "github-evidence:binding:verification_current_snapshot",
            chat,
            "large-summary",
            buildJsonObject {
                put("failure_code", "conversation_conflict")
                put("large_checklist", "x".repeat(364_489))
            }
        )
        workspace.saveProtectedSynthesisCheckpoint(
            "github-evidence:binding:verification_event_after",
            chat,
            "large-summary",
            buildJsonObject {
                put("snapshot_id", "verification_current_snapshot")
                put("task_state", "BLOCKED")
                put("task_outcome", "PARTIAL")
                put("failure_code", "conversation_conflict")
                put("phase", "INTERRUPTED")
            },
            appendOnly = true
        )
        workspace.saveProtectedSynthesisCheckpoint(
            "github-output:binding",
            chat,
            "large-summary",
            buildJsonObject {
                put(
                    "failure_details",
                    buildJsonObject {
                        put("code", "conversation_conflict")
                        put("invocation_id", "rejected-send")
                        put("failed_stage", "provider_admission")
                        put("dispatch_state", "not_dispatched")
                    }
                )
            }
        )
        val omissions = mutableListOf<String>()
        val summary = source.latestFailureSummary(chat, "test", 141, "app-commit", {}, omissions::add)
        assertEquals("conversation_conflict", summary.getValue("failure_code").jsonPrimitive.content)
        assertEquals("BLOCKED", summary.getValue("task_state").jsonPrimitive.content)
        assertEquals("PARTIAL", summary.getValue("task_outcome").jsonPrimitive.content)
        assertEquals("provider_admission", summary.getValue("failed_stage").jsonPrimitive.content)
        assertEquals("rejected-send", summary.getValue("invocation_id").jsonPrimitive.content)
        assertEquals("RECONCILE_ACTIVE_GATEWAY_JOB", summary.getValue("recovery_action").jsonPrimitive.content)
        assertEquals("VERIFICATION_EVENT", summary.getValue("field_sources").jsonObject.getValue("failure_code").jsonPrimitive.content)
        assertEquals("FAILURE_CODE_POLICY", summary.getValue("field_sources").jsonObject.getValue("recovery_action").jsonPrimitive.content)
        assertEquals("PROTECTED_PAYLOAD_BYTE_LIMIT", summary.getValue("projection_limitations").jsonArray.single().jsonObject.getValue("reason").jsonPrimitive.content)
        assertTrue(omissions.isEmpty())
        assertTrue(summary.toString().length < 4096)

        workspace.saveProtectedSynthesisCheckpoint(
            "github-evidence:binding:verification_event_unrelated",
            chat,
            "large-summary",
            buildJsonObject {
                put("snapshot_id", "verification_current_unrelated")
                put("task_state", "VERIFIED")
                put("failure_code", "GITHUB_UNRELATED_FAILURE")
            },
            appendOnly = true
        )
        val mismatched = source.latestFailureSummary(chat, "test", 141, "app-commit", {}, omissions::add)
        assertEquals("conversation_conflict", mismatched.getValue("failure_code").jsonPrimitive.content)
        assertEquals(kotlinx.serialization.json.JsonNull, mismatched["task_state"])
        assertFalse(mismatched.toString().contains("GITHUB_UNRELATED_FAILURE"))
        assertTrue(mismatched.getValue("projection_limitations").jsonArray.any { it.jsonObject["reason"] == JsonPrimitive("LATEST_FAILURE_SNAPSHOT_MISMATCH") })
    }

    @Test fun admissionFailureCannotBorrowAnotherRunsVerdictAndRetainsItsTypedRecovery() = runBlocking {
        val chat = createRun("prior", null)
        workspace.saveProtectedSynthesisCheckpoint(
            "github-evidence:old:verification_current_snapshot",
            chat,
            "prior",
            buildJsonObject {
                put("failure_code", "GITHUB_UNRELATED_FAILURE")
                put("tested_sha", "f".repeat(40))
            }
        )
        val user = database.agentPersistenceDao().insertMessage(MessageV2(chatId = chat, content = "new request", platformType = null)).toInt()
        val assistant = database.agentPersistenceDao().insertMessage(MessageV2(chatId = chat, content = "", platformType = null)).toInt()
        database.agentPersistenceDao().insertRun(AgentRun("current", chat, user, assistant, "profile", "provider", "model", status = "FAILED", terminalError = "The selected profile could not be verified (EXECUTION_SELECTION_INVALID; provider_admission)."))
        val summary = source.latestFailureSummary(chat, "test", 141, "build-commit", {}, {})
        assertEquals("current", summary.getValue("run_id").jsonPrimitive.content)
        assertEquals("EXECUTION_SELECTION_INVALID", summary.getValue("failure_code").jsonPrimitive.content)
        assertEquals("provider_admission", summary.getValue("failed_stage").jsonPrimitive.content)
        assertEquals("REFRESH_SELECTED_PROFILE_AND_GATEWAY_READINESS", summary.getValue("recovery_action").jsonPrimitive.content)
        assertEquals("TERMINAL_ERROR", summary.getValue("field_sources").jsonObject.getValue("failure_code").jsonPrimitive.content)
        assertEquals("NOT_RETAINED", summary.getValue("tested_sha_status").jsonPrimitive.content)
        assertTrue(summary.getValue("source_record_ids").jsonArray.isEmpty())
    }

    @Test fun exactBoundActiveReviewFailureOverridesSuccessfulOutputWithoutBorrowingAnotherTask() = runBlocking {
        val runId = "review-run"
        val chat = createRun(runId, null)
        val verificationId = "github-evidence:bound-task:verification_current_snapshot"
        val reviewId = "github-review:bound-task:active"
        workspace.saveProtectedSynthesisCheckpoint(
            verificationId,
            chat,
            runId,
            buildJsonObject {
                put("completion_verified", false)
                put("head_sha", "a".repeat(40))
            }
        )
        workspace.saveProtectedSynthesisCheckpoint(
            "github-output:bound-task",
            chat,
            runId,
            buildJsonObject {
                put("state", "COMPLETED")
                put("invocation_id", "successful-primary")
            }
        )
        workspace.saveProtectedSynthesisCheckpoint(reviewId, chat, runId, activeReviewFailure("review-attempt"))
        workspace.saveProtectedSynthesisCheckpoint("github-review:another-task:active", chat, runId, activeReviewFailure("unrelated-review"))

        val summary = source.latestFailureSummary(chat, "test", 141, "build", {}, {})
        assertEquals(JsonPrimitive("review-attempt"), summary["invocation_id"])
        assertEquals(JsonPrimitive("provider_admission"), summary["failed_stage"])
        assertEquals(JsonPrimitive("EXECUTION_SELECTION_INVALID"), summary["failure_code"])
        assertEquals(JsonPrimitive("REVIEW_CHECKPOINT"), summary.getValue("field_sources").jsonObject["invocation_id"])
        assertEquals(JsonPrimitive(reviewId), summary.getValue("source_record_ids").jsonArray.first())
        assertEquals(JsonNull, summary["tested_sha"])
        assertEquals(JsonPrimitive("a".repeat(40)), summary["observed_head_sha"])
        assertFalse(summary.toString().contains("unrelated-review"))

        workspace.saveProtectedSynthesisCheckpoint(reviewId, chat, runId, activeReviewFailure(null))
        val withoutInvocation = source.latestFailureSummary(chat, "test", 141, "build", {}, {})
        assertEquals(JsonNull, withoutInvocation["invocation_id"])
        assertEquals(JsonPrimitive("EXECUTION_SELECTION_INVALID"), withoutInvocation["failure_code"])

        workspace.saveProtectedSynthesisCheckpoint(
            verificationId,
            chat,
            runId,
            buildJsonObject {
                put("completion_verified", true)
                put("head_sha", "a".repeat(40))
                put("tested_sha", "b".repeat(40))
            }
        )
        val verified = source.latestFailureSummary(chat, "test", 141, "build", {}, {})
        assertEquals(JsonPrimitive("VERIFIED"), verified["latest_verdict"])
        assertEquals(JsonNull, verified["failure_code"])
        assertEquals(JsonPrimitive("b".repeat(40)), verified["tested_sha"])
        assertEquals(JsonPrimitive("a".repeat(40)), verified["observed_head_sha"])
        assertEquals(listOf(JsonPrimitive(verificationId)), verified.getValue("source_record_ids").jsonArray.toList())
    }

    @Test fun resolvedReviewFailureFieldsAreHistoricalAndDoNotOverrideCurrentEvidence() = runBlocking {
        val chat = createRun("resolved-review", null)
        workspace.saveProtectedSynthesisCheckpoint("github-evidence:binding:verification_current_snapshot", chat, "resolved-review", buildJsonObject { put("completion_verified", false) })
        workspace.saveProtectedSynthesisCheckpoint(
            "github-output:binding",
            chat,
            "resolved-review",
            buildJsonObject {
                put("state", "COMPLETED")
                put("invocation_id", "successful-primary")
            }
        )
        for (state in listOf("REVIEWED", "COMPLETED")) {
            workspace.saveProtectedSynthesisCheckpoint(
                "github-review:binding:active",
                chat,
                "resolved-review",
                JsonObject(activeReviewFailure("historical-review") + ("state" to JsonPrimitive(state)))
            )
            val summary = source.latestFailureSummary(chat, "test", 141, "build", {}, {})
            assertEquals(JsonNull, summary["failure_code"])
            assertEquals(JsonPrimitive("successful-primary"), summary["invocation_id"])
            assertFalse(summary.getValue("source_record_ids").jsonArray.contains(JsonPrimitive("github-review:binding:active")))
        }
    }

    @Test fun unboundOrEarlierRunReviewCannotSupplyFailureProvenance() = runBlocking {
        val chat = createRun("earlier-review", null)
        workspace.saveProtectedSynthesisCheckpoint("github-review:binding:active", chat, "earlier-review", activeReviewFailure("earlier-run-review"))
        // Without a verification binding, even the same-run review is not joined by recency.
        val unbound = source.latestFailureSummary(chat, "test", 141, "build", {}, {})
        assertEquals(JsonNull, unbound["failure_code"])
        assertEquals(JsonNull, unbound["invocation_id"])

        val user = database.agentPersistenceDao().insertMessage(MessageV2(chatId = chat, content = "new request", platformType = null)).toInt()
        val assistant = database.agentPersistenceDao().insertMessage(MessageV2(chatId = chat, content = "", platformType = null)).toInt()
        database.agentPersistenceDao().insertRun(AgentRun("current-review", chat, user, assistant, "profile", "provider", "model", status = "FAILED"))
        workspace.saveProtectedSynthesisCheckpoint("github-evidence:binding:verification_current_snapshot", chat, "current-review", buildJsonObject { put("completion_verified", false) })
        val boundToAnotherRun = source.latestFailureSummary(chat, "test", 141, "build", {}, {})
        assertEquals(JsonPrimitive("current-review"), boundToAnotherRun["run_id"])
        assertEquals(JsonNull, boundToAnotherRun["failure_code"])
        assertEquals(JsonNull, boundToAnotherRun["invocation_id"])
        assertFalse(boundToAnotherRun.toString().contains("earlier-run-review"))
    }

    private fun activeReviewFailure(invocationId: String?) = buildJsonObject {
        put("state", "BLOCKED")
        put("generation_state", "COMPLETED")
        put("review_state", "FAILED")
        put("delivery_state", "WITHHELD")
        put("failure_code", "EXECUTION_SELECTION_INVALID")
        put("failed_stage", "provider_admission")
        put("review_stage", "answer_review")
        invocationId?.let { put("invocation_id", it) }
    }

    @Test fun plainCheckpointAndWorkspacePolicyRemainDiscoverableWithoutLegacyPolicyRows() = runBlocking {
        val chat = createRun("plain-run", null)
        workspace.saveSynthesisCheckpoint(
            "github-evidence:plain:verification_current_snapshot",
            chat,
            "plain-run",
            buildJsonObject { put("failure_code", "GITHUB_EVIDENCE_MISSING") }
        )
        workspace.saveProtectedSynthesisCheckpoint(
            "github-run-policy:plain-run:digest",
            chat,
            "plain-run",
            buildJsonObject { put("schema", "github.run-policy.v1") },
            appendOnly = true
        )
        val summary = source.latestFailureSummary(chat, "test", 141, "build", {}, {})
        assertEquals("GITHUB_EVIDENCE_MISSING", summary.getValue("failure_code").jsonPrimitive.content)
        val references = source.policyReferences(chat, fullHistory = false) {}
        assertEquals("github-run-policy:plain-run:digest", references.getValue("references").jsonArray.single().jsonObject.getValue("record_id").jsonPrimitive.content)
        val latest = mutableListOf<JsonObject>()
        source.capture(chat, "latest_state", 4096, {}, { latest += it }, {})
        assertTrue(latest.any { it["fields"]?.jsonObject?.get("id") == JsonPrimitive("github-run-policy:plain-run:digest") })
    }

    @Test fun historicalPolicyReferencesRemainBoundToTheSelectedChatAndRun() = runBlocking {
        val chat = createRun("older-policy", null)
        val otherChat = createRun("other-policy", null)
        for ((id, owner) in listOf("older-policy" to chat, "other-policy" to otherChat)) {
            workspace.saveProtectedSynthesisCheckpoint(
                "github-run-policy:$id:digest",
                owner,
                id,
                buildJsonObject { put("schema", "github.run-policy.v1") },
                appendOnly = true
            )
        }
        val user = database.agentPersistenceDao().insertMessage(MessageV2(chatId = chat, content = "next", platformType = null)).toInt()
        val assistant = database.agentPersistenceDao().insertMessage(MessageV2(chatId = chat, content = "", platformType = null)).toInt()
        database.agentPersistenceDao().insertRun(AgentRun("newer-run", chat, user, assistant, "profile", "provider", "model", status = "RUNNING"))
        assertTrue(source.policyReferences(chat, false) {}.getValue("references").jsonArray.isEmpty())
        val refs = source.policyReferences(chat, true) {}.getValue("references").jsonArray
        assertEquals("older-policy", refs.single().jsonObject.getValue("run_id").jsonPrimitive.content)
    }

    @Test fun terminalIncidentIsStreamedBeforeNewerActiveRunAndOptionalHistory() = runBlocking {
        val chat = createRun("terminal", "private error detail")
        val failed = requireNotNull(database.agentPersistenceDao().rawRecoveryRun("terminal"))
        database.agentPersistenceDao().insertRun(failed.copy(runId = "active", status = "RUNNING", createdAt = failed.createdAt + 1, terminalError = null))
        val binding = "b".repeat(64)
        val id = dev.chungjungsoo.gptmobile.data.github.GitHubRunIncident.key("terminal")
        val incident = buildJsonObject {
            put("schema", "github.run-incident.v1")
            put("run_id", "terminal")
            put("pr_read_stage", "CHECKS")
        }
        assertTrue(workspace.saveProtectedSynthesisCheckpoint("github-evidence:$binding:$id", chat, "terminal", incident))
        val rows = mutableListOf<JsonObject>()
        source.causalRunIndex(chat, {}) { rows += it }
        assertEquals(listOf("terminal", "active"), rows.map { it.getValue("run_id").jsonPrimitive.content })
        assertEquals(incident, rows.first()["incident"])
        assertEquals(JsonPrimitive("NOT_RETAINED"), rows.last()["incident_availability"])
        assertFalse(rows.toString().contains("private error detail"))
        val partial = mutableListOf<JsonObject>()
        val stopped = runCatching { source.causalRunIndex(chat, { if (partial.isNotEmpty()) throw CancellationException("deferred") }) { partial += it } }.exceptionOrNull()
        assertTrue(stopped is CancellationException)
        assertEquals(listOf(rows.first()), partial)

        val activeId = dev.chungjungsoo.gptmobile.data.github.GitHubRunIncident.key("active")
        val activeIncident = JsonObject(incident + mapOf("run_id" to JsonPrimitive("active"), "pr_read_stage" to JsonPrimitive("FILES")))
        assertTrue(workspace.saveProtectedSynthesisCheckpoint("github-evidence:$binding:$activeId", chat, "active", activeIncident))
        val mib = 1024L * 1024
        if (java.lang.Boolean.getBoolean("gptmobile.heapStress")) assertTrue(Runtime.getRuntime().maxMemory() <= 256 * mib)
        val context = RuntimeEnvironment.getApplication()
        val directory = File(context.cacheDir, "causal-index-heap-test").apply { mkdirs() }
        try {
            val capture = writeStagedChatDiagnostics(
                context, directory, ChatRoomV2(id = chat, title = "Causal evidence"), emptyList(),
                ChatMcpToolConfig(), AppFeatureSettings(), "", emptyList(), source, null, false, false,
                fullHistory = true, workspace = workspace,
                memorySampler = { DiagnosticExportMemory.sample().copy(javaHeadroomBytes = 2 * mib) }
            ) {}
            assertFalse(capture.complete)
            assertEquals(capture.manifest, StagedDiagnosticCapture.verify(capture.file))
            val stages = capture.manifest.getValue("stages").jsonArray.map { it.jsonObject }
            assertTrue(stages.any { it["omissionReason"] == JsonPrimitive("JAVA_HEAP_PRESSURE") })
            ZipFile(capture.file).use { archive ->
                val index = archive.getInputStream(archive.getEntry("latest-state.jsonl")).bufferedReader().useLines { lines ->
                    lines.map { Json.parseToJsonElement(it).jsonObject }.filter { it["kind"] == JsonPrimitive("causal_run_index") }.toList()
                }
                assertEquals(listOf("LATEST_TERMINAL_FAILURE", "LATEST_ACTIVE_RUN"), index.map { it.getValue("role").jsonPrimitive.content })
                assertEquals(listOf(incident, activeIncident), index.map { it["incident"] })
                assertFalse(index.toString().contains("private error detail"))
            }
        } finally {
            DiagnosticCaptureStorage.deleteChat(context, chat)
            directory.deleteRecursively()
        }
    }

    @Test fun selectedFailureEnvelopeReadsOnlyItsRunAndBoundsEvidenceBeforeHydration() = runBlocking {
        val chat = createRun("selected-terminal", "code=GITHUB_RUN_INTERRUPTED")
        val terminal = requireNotNull(database.agentPersistenceDao().rawRecoveryRun("selected-terminal"))
        database.agentPersistenceDao().insertRun(terminal.copy(runId = "new-active", status = "RUNNING", createdAt = terminal.createdAt + 1, terminalError = null))
        workspace.saveProtectedSynthesisCheckpoint(
            "github-evidence:terminal-binding:verification_current_snapshot",
            chat,
            terminal.runId,
            buildJsonObject {
                put("failure_code", "GITHUB_RUN_INTERRUPTED")
                put("failed_stage", "tool_replay_preparation")
                put("cause_types", JsonArray(listOf(JsonPrimitive("JavaHeapWorkDeferred"))))
            }
        )
        val selected = source.latestFailureSummary(chat, "test", 153, "installed", {}, {}, selectedRunId = terminal.runId, maximumEvidenceBytes = 4096)
        assertEquals(JsonPrimitive(terminal.runId), selected["run_id"])
        assertEquals(JsonPrimitive("GITHUB_RUN_INTERRUPTED"), selected["failure_code"])
        assertEquals(JsonPrimitive("tool_replay_preparation"), selected["failed_stage"])
        assertEquals(JsonArray(listOf(JsonPrimitive("JavaHeapWorkDeferred"))), selected["cause_types"])
        val latest = source.latestFailureSummary(chat, "test", 153, "installed", {}, {})
        assertEquals(JsonPrimitive("new-active"), latest["run_id"])
        assertEquals(JsonNull, latest["failure_code"])
        val otherChat = createRun("other-chat", null)
        val unavailable = source.latestFailureSummary(otherChat, "test", 153, "installed", {}, {}, selectedRunId = terminal.runId)
        assertEquals(JsonNull, unavailable["run_id"])
        assertEquals(JsonNull, unavailable["failure_code"])

        repeat(7) { index ->
            database.agentPersistenceDao().insertToolEvent(
                ToolEvent(
                    "selected-event-$index", terminal.runId, index, "selected-call-$index", null, null,
                    "github_context", "github_context", "{}", "private tool body".repeat(4096), ToolEventResultType.TEXT,
                    "COMPLETED", startedAt = 1000L + index, completedAt = 2000L + index
                )
            )
        }
        val receipts = source.incidentReceiptIndex(chat, terminal.runId) {}
        assertEquals(listOf(6, 5, 4, 3), receipts.getValue("records").jsonArray.map { it.jsonObject.getValue("sequence").jsonPrimitive.int })
        assertFalse(receipts.toString().contains("private tool body"))
        assertTrue(source.incidentReceiptIndex(otherChat, terminal.runId) {}.getValue("records").jsonArray.isEmpty())

        workspace.saveProtectedSynthesisCheckpoint(
            "github-evidence:terminal-binding:verification_current_snapshot",
            chat,
            terminal.runId,
            buildJsonObject {
                put("failure_code", "MUST_NOT_HYDRATE")
                put("large", "retained elsewhere".repeat(32 * 1024))
            }
        )
        val before = vaultReads
        val bounded = source.latestFailureSummary(chat, "test", 153, "installed", {}, {}, selectedRunId = terminal.runId, maximumEvidenceBytes = 4096)
        assertEquals(JsonPrimitive("GITHUB_RUN_INTERRUPTED"), bounded["failure_code"])
        assertFalse(bounded.toString().contains("retained elsewhere"))
        assertEquals(before, vaultReads)
        assertTrue(bounded.getValue("projection_limitations").jsonArray.isNotEmpty())
    }

    @Test fun compactMemoryWaitRequiresCurrentRunMessageFenceAndLocalScope() = runBlocking {
        val chat = createRun("memory-run", null)
        val run = requireNotNull(database.agentPersistenceDao().rawRecoveryRun("memory-run"))
        val message = requireNotNull(database.agentPersistenceDao().recoveryMessage(run.assistantMessageId))
        database.agentPersistenceDao().updateMessage(message.copy(currentRunId = run.runId, ownershipFence = run.ownershipFence))
        database.openHelper.writableDatabase.execSQL("UPDATE agent_runs SET status = 'WAITING_MEMORY' WHERE run_id = ?", arrayOf<Any>(run.runId))
        val saved = buildJsonObject {
            put("chatId", chat)
            put("mode", "LOCAL_MEMORY")
            put("decision", JsonNull)
            put("private_platform", "must not appear in compact diagnostics")
            put(
                "localMemory",
                buildJsonObject {
                    put("operation", "tool_replay")
                    put("requiredHeadroomBytes", 16 * 1024 * 1024)
                    put("estimatedAllocationBytes", 1024 * 1024)
                    put("observedHeadroomBytes", 1024)
                    put("createdAtMillis", 1000)
                    put("taskDeadlineMillis", 30000)
                    put("attempts", 0)
                }
            )
        }
        val row = dev.chungjungsoo.gptmobile.data.agent.ProviderWait(run.runId, run.ownershipFence, "local-memory:${run.runId}", 1000, saved.toString())
        database.agentPersistenceDao().saveProviderWait(row)
        val summary = source.latestFailureSummary(chat, "test", 153, "build", {}, {})
        assertEquals(JsonPrimitive("WAITING_MEMORY"), summary["latest_verdict"])
        assertEquals(JsonPrimitive("JAVA_HEAP_WORK_DEFERRED"), summary["failure_code"])
        assertEquals(JsonPrimitive(1024), summary["observed_headroom_bytes"])
        assertEquals(JsonPrimitive("LOCAL_MEMORY_WAIT"), summary.getValue("field_sources").jsonObject["failure_code"])
        assertFalse(summary.toString().contains("private_platform"))
        assertFalse(summary.containsKey("dispatched"))
        database.agentPersistenceDao().saveProviderWait(row.copy(scope = "local-memory:another-run"))
        assertEquals(JsonNull, source.latestFailureSummary(chat, "test", 153, "build", {}, {})["failure_code"])
        database.agentPersistenceDao().saveProviderWait(row.copy(fence = run.ownershipFence + 1))
        assertEquals(JsonNull, source.latestFailureSummary(chat, "test", 153, "build", {}, {})["failure_code"])
        database.agentPersistenceDao().saveProviderWait(row)
        database.agentPersistenceDao().updateMessage(message.copy(currentRunId = "another-run", ownershipFence = run.ownershipFence))
        assertEquals(JsonNull, source.latestFailureSummary(chat, "test", 153, "build", {}, {})["failure_code"])
        database.agentPersistenceDao().updateMessage(message.copy(currentRunId = run.runId, ownershipFence = run.ownershipFence))
        database.openHelper.writableDatabase.execSQL("UPDATE agent_runs SET status = 'BLOCKED', terminal_error = 'LOCAL_MEMORY_RESUME_BLOCKED' WHERE run_id = ?", arrayOf<Any>(run.runId))
        val blocked = JsonObject(
            saved + (
                "recoveryFailure" to buildJsonObject {
                    put("failure_origin", "LOCAL_RESOURCE")
                    put("code", "LOCAL_MEMORY_RESUME_BLOCKED")
                    put("memory_resume_reason", "INPUT_CHANGED")
                    put("failed_stage", "tool_replay")
                }
                )
        )
        database.agentPersistenceDao().saveProviderWait(row.copy(checkpoint = blocked.toString()))
        val stopped = source.latestFailureSummary(chat, "test", 153, "build", {}, {})
        assertEquals(JsonPrimitive("BLOCKED"), stopped["task_state"])
        assertEquals(JsonPrimitive("LOCAL_MEMORY_RESUME_BLOCKED"), stopped["failure_code"])
        assertEquals(JsonPrimitive("INPUT_CHANGED"), stopped["memory_resume_reason"])
        assertFalse(stopped.containsKey("observed_headroom_bytes"))
    }

    private suspend fun createRun(id: String, terminalError: String?): Int {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = id)).toInt()
        val user = database.agentPersistenceDao().insertMessage(MessageV2(chatId = chat, content = "request", platformType = null)).toInt()
        val assistant = database.agentPersistenceDao().insertMessage(MessageV2(chatId = chat, content = "", platformType = null)).toInt()
        database.agentPersistenceDao().insertRun(AgentRun(id, chat, user, assistant, "profile", "provider", "model", status = "FAILED", terminalError = terminalError))
        return chat
    }

    @Test fun oversizedForensicRunRetainsIdentityAndStreamsCompleteStructuredSnapshot() = runBlocking {
        val chat = createRun("oversized-run-field", "PROVIDER_UNAVAILABLE")
        val other = createRun("other-private-run", null)
        val snapshot = buildJsonObject {
            put(
                "sources",
                JsonArray(
                    (0 until 200).map { index ->
                        buildJsonObject {
                            put("index", index)
                            put("content", "retained source $index ".repeat(20))
                            put("api_key", "private-test-credential")
                        }
                    }
                )
            )
        }.toString()
        database.openHelper.writableDatabase.execSQL("UPDATE agent_runs SET synthesis_snapshot = ? WHERE chat_id IN (?, ?)", arrayOf<Any>(snapshot, chat, other))
        val rows = mutableListOf<JsonObject>()
        val omissions = mutableListOf<String>()
        val coverage = mutableListOf<JsonObject>()
        source.capture(chat, "runs", 4096, {}, { rows += it }, omissions::add, metadata = { coverage += it }, contentMode = DiagnosticContentMode.FULL_FORENSIC)
        val run = rows.single { (it["fields"] as? JsonObject)?.get("run_id") == JsonPrimitive("oversized-run-field") }
        val fields = run.getValue("fields").jsonObject
        assertEquals(JsonPrimitive("FAILED"), fields["status"])
        assertEquals(JsonPrimitive("PROVIDER_UNAVAILABLE"), fields["terminal_error"])
        val reference = fields.getValue("synthesis_snapshot").jsonObject
        assertEquals(JsonPrimitive(true), reference["complete"])
        assertEquals(JsonPrimitive(DiagnosticRecordChunks.sha256(snapshot)), reference["observedSourceSha256"])
        val fragments = rows.filter { it["kind"] == JsonPrimitive("diagnostic_field_fragment") }
        assertEquals(fragments.size, reference.getValue("fragments").jsonPrimitive.int)
        var chain = "0".repeat(64)
        fragments.forEachIndexed { index, row ->
            val fragment = row.getValue("fragment").jsonObject
            assertEquals(index, fragment.getValue("fragmentIndex").jsonPrimitive.int)
            val digest = DiagnosticRecordChunks.sha256(fragment.toString())
            assertEquals(JsonPrimitive(digest), row["fragmentSha256"])
            chain = DiagnosticRecordChunks.sha256(chain + digest)
            assertEquals(JsonPrimitive(chain), row["chainSha256"])
        }
        assertEquals(JsonPrimitive(chain), reference["chainSha256"])
        assertEquals(JsonPrimitive("AVAILABLE"), coverage.single { it["table"] == JsonPrimitive("agent_runs") }["availability"])
        assertTrue(omissions.toString(), omissions.isEmpty())
        assertFalse(rows.toString().contains("private-test-credential"))
        assertFalse(rows.toString().contains("other-private-run"))
        assertTrue(rows.toString().contains("retained source 199"))
    }

    @Test fun redactedAndOpaqueOversizedSnapshotsDoNotEraseRunMetadataOrClaimCompleteFields() = runBlocking {
        val chat = createRun("oversized-private-run", "WRITER_FAILURE")
        database.openHelper.writableDatabase.execSQL("UPDATE agent_runs SET synthesis_snapshot = ? WHERE chat_id = ?", arrayOf<Any>("private opaque snapshot ".repeat(1000), chat))
        for (mode in DiagnosticContentMode.entries) {
            val rows = mutableListOf<JsonObject>()
            val omissions = mutableListOf<String>()
            source.capture(chat, "runs", 4096, {}, { rows += it }, omissions::add, contentMode = mode)
            val fields = rows.single { it["fields"] is JsonObject }.getValue("fields").jsonObject
            assertEquals(JsonPrimitive("oversized-private-run"), fields["run_id"])
            assertEquals(JsonPrimitive("WRITER_FAILURE"), fields["terminal_error"])
            assertEquals(JsonPrimitive(false), fields.getValue("synthesis_snapshot").jsonObject["complete"])
            assertTrue(omissions.isNotEmpty())
            assertFalse(rows.toString().contains("private opaque snapshot"))
        }
    }

    @Test fun interruptedFieldCaptureDoesNotAdvanceItsRunCursor() = runBlocking {
        val chat = createRun("interrupted-field", null)
        val snapshot = buildJsonObject { put("sources", JsonArray((0 until 100).map { JsonPrimitive("value-$it".repeat(30)) })) }.toString()
        database.openHelper.writableDatabase.execSQL("UPDATE agent_runs SET synthesis_snapshot = ? WHERE chat_id = ?", arrayOf<Any>(snapshot, chat))
        var cursor: JsonObject? = null
        var seen = 0
        try {
            source.capture(chat, "runs", 4096, {}, {
                if (it["kind"] == JsonPrimitive("diagnostic_field_fragment") && ++seen == 3) throw CancellationException("capture interrupted")
            }, {}, checkpoint = { cursor = it }, contentMode = DiagnosticContentMode.FULL_FORENSIC)
            throw AssertionError("Capture should be interrupted")
        } catch (_: CancellationException) {
            assertEquals(Long.MIN_VALUE, cursor!!.getValue("tables").jsonObject.getValue("agent_runs").jsonObject.getValue("afterRowId").jsonPrimitive.long)
        }
        val resumed = mutableListOf<JsonObject>()
        source.capture(chat, "runs", 4096, {}, { resumed += it }, {}, resumeCursor = cursor, contentMode = DiagnosticContentMode.FULL_FORENSIC)
        assertEquals(JsonPrimitive(0), resumed.first { it["kind"] == JsonPrimitive("diagnostic_field_fragment") }.getValue("fragment").jsonObject["fragmentIndex"])
        assertEquals(JsonPrimitive(true), resumed.single { it["kind"] == JsonPrimitive("diagnostic_field_commit") }.getValue("reference").jsonObject["complete"])
    }

    @Test fun sourceBudgetRetainsOversizedAssistantForRedactedChunking() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Selected")).toInt()
        val content = "x".repeat(147_734)
        database.messageDao().addMessages(MessageV2(chatId = chat, content = content, platformType = null))
        val rows = mutableListOf<JsonObject>()
        val omissions = mutableListOf<String>()
        source.capture(chat, "conversation", 98_304, {}, { rows += it }, omissions::add, maximumSourceBytes = 256 * 1024)
        assertEquals(1, rows.size)
        assertTrue(rows.single().toString().contains(content))
        assertTrue(omissions.isEmpty())
    }

    @Test fun stagedForensicToolArgumentsPreserveEncodedAndTypedArrays() = runBlocking {
        val runId = "tool-argument-types"
        val chat = createRun(runId, null)
        val arguments = listOf(
            buildJsonObject {
                put("action", "names")
                put("names", " [ \"read_recovery_context\" ] ")
            },
            buildJsonObject {
                put("names", JsonArray(listOf(JsonPrimitive("read_recovery_context"))))
            }
        )
        arguments.forEachIndexed { index, value ->
            database.agentPersistenceDao().insertToolEvent(
                ToolEvent(
                    "argument-event-$index", runId, index, "argument-call-$index", "connection", "Connection",
                    "discover_available_tools", "discover_available_tools", value.toString(), "{}", ToolEventResultType.JSON,
                    "COMPLETED", isError = false, startedAt = 1000L + index, completedAt = 2000L + index
                )
            )
        }
        val context = RuntimeEnvironment.getApplication()
        val destination = File(context.cacheDir, "tool-argument-type-export").apply { mkdirs() }
        try {
            val room = ChatRoomV2(id = chat, title = "Tool argument evidence")
            val exported = writeStagedChatDiagnostics(
                context, destination, room, emptyList(), ChatMcpToolConfig(), AppFeatureSettings(), "", emptyList(),
                source, null, false, false, fullHistory = true, contentMode = DiagnosticContentMode.FULL_FORENSIC, forensicConsent = ForensicExportConsent.confirmed(room.diagnosticScope())
            ) {}
            ZipFile(exported.file).use { zip ->
                for (entryName in listOf("latest-state.jsonl", "tool-receipts.jsonl")) {
                    val rows = zip.getInputStream(zip.getEntry(entryName)).bufferedReader().use { reader ->
                        reader.lineSequence().map { Json.parseToJsonElement(it).jsonObject }
                            .filter { it["table"] == JsonPrimitive("tool_events") && it["fields"] is JsonObject }
                            .map { it.getValue("fields").jsonObject }.associateBy { it.getValue("event_id").jsonPrimitive.content }
                    }
                    assertEquals(entryName, arguments.size, rows.size)
                    arguments.forEachIndexed { index, value ->
                        assertEquals(entryName, value, rows.getValue("argument-event-$index")["arguments"])
                    }
                }
            }
            assertEquals(exported.manifest, StagedDiagnosticCapture.verify(exported.file))
        } finally {
            DiagnosticCaptureStorage.deleteChat(context, chat)
            destination.deleteRecursively()
        }
    }

    @Test fun stagedToolResultsOmitOriginalContentAndRetainExecutionEvidenceByDefault() = runBlocking {
        val runId = "tool-content-redaction"
        val chat = createRun(runId, null)
        val connectionLabel = "synthetic-private-connection-label"
        val originals = listOf("synthetic-original-text", "synthetic-original-display", "synthetic-original-json", "synthetic-original-json-text")
        val execution = buildJsonObject {
            put("schema", "gptmobile.tool-execution.v1")
            put("error_code", "GITHUB_PATH_IS_DIRECTORY")
            put("phase", "PREFLIGHT_REJECTED")
            put("dispatched", false)
            put("requires_reconciliation", false)
        }
        val results = listOf(
            ToolEventResultType.CHECKPOINT to ToolResultCheckpoint.encode(originals[0], ToolEventResultType.TEXT, "{\"record\":\"" + originals[1], executionReceipt = execution),
            ToolEventResultType.CHECKPOINT to ToolResultCheckpoint.encode("{\"beneficiary\":\"" + originals[2] + "\"}", ToolEventResultType.JSON, "{\"beneficiary\":\"" + originals[2] + "\"}", executionReceipt = execution),
            ToolEventResultType.JSON to "{\"beneficiary\":\"" + originals[2] + "\"}",
            // The projector parses JSON-looking TEXT too; the declared type
            // cannot turn this original output into structural evidence.
            ToolEventResultType.TEXT to "{\"beneficiary\":\"" + originals[3] + "\"}"
        )
        results.forEachIndexed { index, (type, result) ->
            database.agentPersistenceDao().insertToolEvent(
                ToolEvent(
                    "tool-content-event-" + index, runId, index, "tool-content-call-" + index, "synthetic-connection-uid", connectionLabel,
                    "synthetic_tool", "synthetic_tool", "{}", result, type, if (index < 2) "FAILED" else "COMPLETED",
                    isError = index < 2, startedAt = 1000L + index, completedAt = 2000L + index
                )
            )
        }
        val context = RuntimeEnvironment.getApplication()
        val destination = File(context.cacheDir, "tool-content-export").apply { mkdirs() }
        try {
            val room = ChatRoomV2(id = chat, title = "Tool evidence")
            val exported = writeStagedChatDiagnostics(context, destination, room, emptyList(), ChatMcpToolConfig(), AppFeatureSettings(), "", emptyList(), source, null, false, false, fullHistory = true) {}
            ZipFile(exported.file).use { zip ->
                for (entryName in listOf("latest-state.jsonl", "tool-receipts.jsonl")) {
                    val rows = zip.getInputStream(zip.getEntry(entryName)).bufferedReader().use { reader ->
                        reader.lineSequence().map { Json.parseToJsonElement(it).jsonObject }
                            .filter { it["table"] == JsonPrimitive("tool_events") && it["fields"] is JsonObject }.toList()
                    }
                    assertEquals(entryName, results.size, rows.size)
                    for (row in rows) {
                        val fields = row.getValue("fields").jsonObject
                        assertEquals(JsonPrimitive(DiagnosticContentRedactor.PRIVATE_CONTENT_OMITTED), fields["connection_name_snapshot"])
                        assertTrue(fields.getValue("event_id").jsonPrimitive.content.startsWith("tool-content-event-"))
                        assertEquals(JsonPrimitive("synthetic_tool"), fields["tool_name"])
                        assertTrue(fields.getValue("completed_at").jsonPrimitive.long >= 2000)
                        if (fields["result_type"] == JsonPrimitive(ToolEventResultType.CHECKPOINT)) {
                            assertEquals(execution, fields.getValue("result").jsonObject["execution"])
                        } else {
                            assertEquals(JsonPrimitive(DiagnosticContentRedactor.PRIVATE_CONTENT_OMITTED), fields["result"])
                        }
                    }
                }
                val allRecords = zip.entries().asSequence().filterNot { it.isDirectory }.joinToString("\n") { entry ->
                    zip.getInputStream(entry).bufferedReader().use { it.readText() }
                }
                for (original in originals + connectionLabel) assertFalse(original, allRecords.contains(original))
            }
            assertEquals(exported.manifest, StagedDiagnosticCapture.verify(exported.file))
            val forensic = writeStagedChatDiagnostics(context, destination, room, emptyList(), ChatMcpToolConfig(), AppFeatureSettings(), "", emptyList(), source, null, false, false, fullHistory = true, contentMode = DiagnosticContentMode.FULL_FORENSIC, forensicConsent = ForensicExportConsent.confirmed(room.diagnosticScope())) {}
            val originalRows = ZipFile(forensic.file).use { zip -> zip.getInputStream(zip.getEntry("tool-receipts.jsonl")).bufferedReader().use { it.readText() } }
            for (original in originals + connectionLabel) assertTrue(original, originalRows.contains(original))
            assertEquals(forensic.manifest, StagedDiagnosticCapture.verify(forensic.file))
        } finally {
            DiagnosticCaptureStorage.deleteChat(context, chat)
            destination.deleteRecursively()
        }
    }

    @Test fun allReceiptsBeyondOneHundredHaveExplicitCoverageAndProjectedTimeline() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Selected")).toInt()
        val messages = listOf(
            database.agentPersistenceDao().insertMessage(MessageV2(chatId = chat, content = "request", platformType = null)),
            database.agentPersistenceDao().insertMessage(MessageV2(chatId = chat, content = "response", platformType = null))
        )
        val run = AgentRun("run", chat, messages[0].toInt(), messages[1].toInt(), "profile", "provider", "model", status = "PARTIAL")
        database.agentPersistenceDao().insertRun(run)
        repeat(153) { index ->
            database.agentPersistenceDao().insertToolEvent(ToolEvent("event-$index", "run", index, "call-$index", null, null, "github_context", "github_context", "{}", "{}", "JSON", "COMPLETED"))
        }
        // A metadata-only run index must remain available even when full run snapshots are large.
        database.openHelper.writableDatabase.execSQL("UPDATE agent_runs SET synthesis_snapshot = ? WHERE run_id = ?", arrayOf("x".repeat(200_000), "run"))
        val rows = mutableListOf<JsonObject>()
        val coverage = mutableListOf<JsonObject>()
        val omissions = mutableListOf<String>()
        source.capture(chat, "tool_receipts", 4096, {}, { rows += it }, omissions::add, metadata = { coverage += it })
        assertEquals(153, rows.size)
        assertEquals(153L, coverage.single()["expectedRows"]!!.jsonPrimitive.long)
        assertEquals(153L, coverage.single()["emittedRows"]!!.jsonPrimitive.long)
        assertEquals("null", coverage.single()["rowLimit"].toString())
        val runs = mutableListOf<JsonObject>()
        source.capture(chat, "run_index", 1024, {}, { runs += it }, omissions::add)
        assertEquals(1, runs.size)
        assertFalse(runs.toString().contains("synthesis_snapshot"))
        val timeline = mutableListOf<JsonObject>()
        source.capture(chat, "timeline", 4096, {}, { timeline += requireNotNull(DiagnosticTimeline.database(it, 123)) }, omissions::add)
        assertEquals(154, timeline.size)
        assertTrue(timeline.any { it["eventId"]?.jsonPrimitive?.content == "tool_events:event-152" })
        assertTrue(omissions.isEmpty())
        val context = RuntimeEnvironment.getApplication()
        val destination = File(context.cacheDir, "all-receipt-export").apply { mkdirs() }
        try {
            val exported = writeStagedChatDiagnostics(context, destination, ChatRoomV2(id = chat, title = "Selected"), emptyList(), ChatMcpToolConfig(), AppFeatureSettings(), "", emptyList(), source, null, false, false, fullHistory = true) {}
            val exportedRows = ZipFile(exported.file).use { zip ->
                zip.getInputStream(zip.getEntry("tool-receipts.jsonl")).bufferedReader().use { reader ->
                    reader.lineSequence().map { Json.parseToJsonElement(it).jsonObject }.filter { it["fields"] is JsonObject }.toList()
                }
            }
            assertEquals(153, exportedRows.size)
            assertEquals(153, exportedRows.map { it.getValue("fields").jsonObject.getValue("event_id") }.distinct().size)
            assertEquals(exported.manifest, StagedDiagnosticCapture.verify(exported.file))
        } finally {
            DiagnosticCaptureStorage.deleteChat(context, chat)
            destination.deleteRecursively()
        }
    }

    @Test fun roomBackedAdapterPublishesVerifiableOversizedAndEscapedMessageChunks() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Chunk verification")).toInt()
        val content = "x".repeat(147_734)
        val escaped = "\"\\\u0001😀\n".repeat(30_000)
        database.messageDao().addMessages(
            MessageV2(chatId = chat, content = content, platformType = null),
            MessageV2(chatId = chat, content = escaped, platformType = null),
            MessageV2(chatId = chat, content = "x".repeat(1_048_577), platformType = null)
        )
        val context = RuntimeEnvironment.getApplication()
        val destination = File(context.cacheDir, "large-message-export").apply { mkdirs() }
        try {
            val room = ChatRoomV2(id = chat, title = "Chunk verification")
            val result = writeStagedChatDiagnostics(context, destination, room, emptyList(), ChatMcpToolConfig(), AppFeatureSettings(), "", emptyList(), source, null, false, false, fullHistory = true, contentMode = DiagnosticContentMode.FULL_FORENSIC, forensicConsent = ForensicExportConsent.confirmed(room.diagnosticScope())) {}
            val lines = ZipFile(result.file).use { zip ->
                zip.getInputStream(zip.getEntry("conversation.jsonl")).bufferedReader().use { it.readLines() }
            }
            assertTrue(lines.all { it.toByteArray(Charsets.UTF_8).size <= 512 * 1024 })
            val chunks = lines.map { Json.parseToJsonElement(it).jsonObject }.filter { it["kind"]?.jsonPrimitive?.content == "diagnostic_record_chunk" }
            val contents = chunks.groupBy { it.getValue("recordId").jsonPrimitive.content }.values.map { group ->
                val ordered = group.sortedBy { it.getValue("chunkIndex").jsonPrimitive.int }
                assertEquals(ordered.size, ordered.first().getValue("chunkCount").jsonPrimitive.int)
                ordered.forEachIndexed { index, chunk ->
                    assertEquals(index, chunk.getValue("chunkIndex").jsonPrimitive.int)
                    assertEquals(DiagnosticRecordChunks.sha256(chunk.getValue("content").jsonPrimitive.content), chunk.getValue("chunkSha256").jsonPrimitive.content)
                }
                val reassembled = ordered.joinToString("") { it.getValue("content").jsonPrimitive.content }
                assertEquals(DiagnosticRecordChunks.sha256(reassembled), ordered.first().getValue("recordSha256").jsonPrimitive.content)
                Json.parseToJsonElement(reassembled).jsonObject.getValue("fields").jsonObject.getValue("content").jsonPrimitive.content
            }
            assertEquals(setOf(content, escaped), contents.toSet())
            val receipt = (result.manifest.getValue("stages") as JsonArray).map { it.jsonObject }.single { it["id"]?.jsonPrimitive?.content == "conversation" }
            assertEquals("PARTIAL", receipt.getValue("status").jsonPrimitive.content)
            assertEquals(1L, receipt.getValue("omissions").jsonObject.getValue("RECORD_BYTE_LIMIT").jsonPrimitive.long)
            assertFalse(result.complete)
        } finally {
            DiagnosticCaptureStorage.deleteChat(context, chat)
            destination.deleteRecursively()
        }
    }
}
