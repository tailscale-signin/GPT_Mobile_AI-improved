package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.diagnostics.AndroidDiagnosticExportMemory
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticCaptureResult
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticCaptureStorage
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticContentMode
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticDatabaseSource
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticExportMemory
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticLogSnapshot
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticLogSource
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticValueProjector
import dev.chungjungsoo.gptmobile.data.diagnostics.ForensicExportConsent
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReport
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportContext
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportCorrelationIndex
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportIncidents
import dev.chungjungsoo.gptmobile.data.diagnostics.LocalRuntimeIncidentHistory
import dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnostics
import dev.chungjungsoo.gptmobile.data.diagnostics.RuntimeIncidentCapture
import dev.chungjungsoo.gptmobile.data.diagnostics.StagedDiagnosticCapture
import dev.chungjungsoo.gptmobile.data.diagnostics.retainedTaskDiagnosticRecord
import dev.chungjungsoo.gptmobile.data.diagnostics.retainedTaskPrivateCanaries
import dev.chungjungsoo.gptmobile.data.free.FreeProviderDiagnostics
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StagedChatDebugExportTest {
    private lateinit var context: Context
    private lateinit var destination: File
    private lateinit var database: DiagnosticDatabaseSource
    private val chatId = (UUID.randomUUID().hashCode() ushr 1).coerceAtLeast(1)
    private val selectedRoom = ChatRoomV2(chatId, "Test")
    private var captureCount = 0
    private var retainRecentLogs = true
    private val sourceContentModes = mutableMapOf<String, DiagnosticContentMode>()
    private var readSection: suspend (String, suspend () -> Unit, suspend (JsonObject) -> Unit) -> Unit = { _, _, _ -> }

    @Test fun configurationSnapshotExplainsReasoningAndGatewaySelectionWithoutClaimingExecution() = runBlocking {
        val profile = PlatformV2(uid = "selected-profile", name = "Profile", compatibleType = dev.chungjungsoo.gptmobile.data.model.ClientType.LLAMA, reasoning = false, token = "private-secret")
        val features = AppFeatureSettings(githubProfileOverrides = mapOf(profile.uid to dev.chungjungsoo.gptmobile.data.github.GitHubChatProfileOverride(engineeringGatewayProfileUid = "selected-gateway")))
        val result = writeStagedChatDiagnostics(context, destination, ChatRoomV2(chatId, "Test"), listOf(profile), ChatMcpToolConfig(), features, "", emptyList(), database, null, false, false) {}
        val settings = archive(result).getValue("feature-settings.jsonl")
        assertTrue(settings.contains("CURRENT_SNAPSHOT_NOT_EXECUTION_PROOF"))
        assertTrue(settings.contains("selected-gateway"))
        assertTrue(settings.contains("resolvedPreference"))
        assertTrue(settings.contains("OFF"))
        assertTrue(settings.contains("NOT_MEASURED_BY_SETTINGS"))
        assertFalse(settings.contains("private-secret"))
    }

    @Before fun prepare() {
        context = ApplicationProvider.getApplicationContext()
        destination = File(context.cacheDir, "export-test-${UUID.randomUUID()}")
        database = mockk()
        mockkObject(AppLogRecorder, AndroidDiagnosticExportMemory, LocalRuntimeIncidentHistory, FreeProviderDiagnostics, RunDiagnostics, IssueReportIncidents)
        coEvery { IssueReportIncidents.correlationSnapshot() } returns emptyList()
        every { AndroidDiagnosticExportMemory.sample() } returns DiagnosticExportMemory(1, 256L * 1024 * 1024, 64L * 1024 * 1024, 32L * 1024 * 1024, 224L * 1024 * 1024)
        every { LocalRuntimeIncidentHistory.capture() } returns RuntimeIncidentCapture("AVAILABLE", 123, emptyList(), 0)
        every { FreeProviderDiagnostics.snapshot(any()) } returns emptyList()
        every { RunDiagnostics.journal } returns null
        every { AppLogRecorder.captureForExport(any(), any()) } answers {
            captureCount++
            val directory = firstArg<File>().apply { mkdirs() }
            val sources = listOf("critical.log" to "tool-failure private-secret\n", "current.log" to "lifecycle private-secret\n").filter { retainRecentLogs || it.first.startsWith("critical") }.map { (name, text) ->
                val file = File(directory, name).apply { writeText(text) }
                DiagnosticLogSource(name, file, 1, file.length())
            }
            DiagnosticLogSnapshot(sources, 123, true, 0, snapshotDirectory = directory)
        }
        coEvery { database.causalRunIndex(any(), any(), any()) } returns Unit
        coEvery { database.latestFailureSummary(any(), any(), any(), any(), any(), any()) } coAnswers {
            arg<suspend () -> Unit>(4)()
            buildJsonObject { put("kind", "compact_failure_summary") }
        }
        coEvery { database.policyReferences(any(), any(), any()) } coAnswers {
            arg<suspend () -> Unit>(2)()
            buildJsonObject {
                put("kind", "accepted_policy_workspace_references")
                put("availability", "NO_RETAINED_WORKSPACE_POLICY_REFERENCES")
                put("references", JsonArray(emptyList()))
                put("referencesTruncated", false)
            }
        }
        // Each stage supplies its own timing, live page size and consent-bound redactor.
        coEvery { database.capture(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), timings = any(), currentPageSize = any(), protectedReuse = any(), contentMode = any(), fragmentRedactor = any()) } coAnswers {
            sourceContentModes[arg<String>(1)] = arg<DiagnosticContentMode>(15)
            val consume = arg<suspend (JsonObject) -> Unit>(4)
            val omitted = arg<(String) -> Unit>(5)
            // The real database producer projects each bounded row before passing it to the adapter.
            val maximumSourceBytes = arg<Int>(6)
            readSection(arg(1), arg(3)) { consume(DiagnosticValueProjector(maximumSourceBytes, omitted).element(it) as JsonObject) }
        }
    }

    @After fun clean() {
        DiagnosticCaptureStorage.deleteChat(context, chatId)
        destination.deleteRecursively()
        unmockkAll()
    }

    @Test fun reportUuidRemainsExportableAfterRestartWhenApplicationLogsWereDisabled() = runBlocking {
        val indexFile = File(context.noBackupFilesDir, "correlation-test-${UUID.randomUUID()}.json")
        try {
            val report = IssueReport.manual("private report title", "private report description", emptyList()).copy(
                context = IssueReportContext.fromFields("CHAT_FAILURE", mapOf("run_id" to "exact-incident-run", "http_status" to 409))
            )
            IssueReportCorrelationIndex(indexFile).retain(report)
            coEvery { IssueReportIncidents.correlationSnapshot() } coAnswers { IssueReportCorrelationIndex(indexFile).snapshot() }
            every { AppLogRecorder.captureForExport(any(), any()) } returns DiagnosticLogSnapshot(emptyList(), 123, false, 0, omissionReason = "APPLICATION_LOG_RECORDING_DISABLED")
            val files = archive(capture())
            val latest = files.getValue("latest-state.jsonl")
            assertTrue(latest.contains(report.reportId))
            assertTrue(latest.contains(IssueReportContext.identifierHash("run", "exact-incident-run")!!))
            assertTrue(latest.contains("APP_REPORT_HISTORY_NOT_CONVERSATION_ATTRIBUTION"))
            assertFalse(latest.contains("private report"))
            assertFalse(latest.contains("exact-incident-run"))
            assertTrue(files.getValue("capture-context.jsonl").contains("activeJobIdHash identifies a blocker, not ownership"))
        } finally {
            indexFile.delete()
            File(indexFile.path + ".bak").delete()
        }
    }

    @Test fun unavailableReportCorrelationDoesNotDiscardOtherLatestStateEvidence() = runBlocking {
        coEvery { IssueReportIncidents.correlationSnapshot() } throws IOException("private local path")
        readSection = { section, before, consume ->
            before()
            if (section == "latest_state") consume(buildJsonObject { put("kind", "retained_run_evidence") })
        }
        val result = capture()
        val files = archive(result)
        val latest = files.getValue("latest-state.jsonl")
        assertTrue(latest.contains("issue_report_correlation_metadata"))
        assertTrue(latest.contains("UNAVAILABLE"))
        assertTrue(latest.contains("retained_run_evidence"))
        assertTrue(files.getValue("profiles.jsonl").contains("profile-test-id"))
        assertEquals(JsonPrimitive("PARTIAL"), stage(result, "latest_state")["status"])
        assertFalse(files.values.any { "private local path" in it })
    }

    @Test fun failedConversationStillExportsLogsProfilesAndToolReceiptsWithoutCredentials() = runBlocking {
        readSection = { section, before, consume ->
            before()
            if (section == "conversation") throw IOException("sensitive-error-message")
            if (section == "tool_receipts") {
                consume(
                    buildJsonObject {
                        put("tool", "github_read")
                        put("errorCode", "GITHUB_TRANSIENT_NETWORK")
                        put("error", "PRIVATE SYNTHETIC TOOL FAILURE")
                        put("payload", "private-secret")
                    }
                )
            }
        }
        val result = capture()
        val files = archive(result)
        assertTrue(files.getValue("critical-app-logs.jsonl").contains("tool-failure"))
        assertTrue(files.getValue("tool-receipts.jsonl").contains("GITHUB_TRANSIENT_NETWORK"))
        assertTrue(files.getValue("profiles.jsonl").contains("profile-test-id"))
        assertEquals(JsonPrimitive("FAILED"), stage(result, "conversation")["status"])
        assertEquals(JsonPrimitive("PARTIAL"), stage(result, "tool_catalog")["status"])
        assertTrue(files.getValue("tool-catalog.jsonl").contains("NO_RETAINED_WORKSPACE_POLICY_REFERENCES"))
        assertFalse(files.values.any { "private-secret" in it || "sensitive-error-message" in it || "PRIVATE SYNTHETIC TOOL FAILURE" in it })
        assertTrue(result.retryRecommended)
    }

    @Test fun cancelledCaptureResumesWithoutRecapturingRotatedLogs() = runBlocking {
        readSection = { section, before, _ ->
            before()
            if (section == "conversation") throw CancellationException("interrupted")
        }
        assertTrue(runCatching { capture() }.exceptionOrNull() is CancellationException)
        assertNotNull(StagedDiagnosticCapture.findResumableSession(DiagnosticCaptureStorage.directory(context, chatId), diagnosticCaptureIdentity(selectedRoom.diagnosticScope(), fullHistory = true)))
        every { AppLogRecorder.captureForExport(any(), any()) } answers { error("The ring no longer contains the original failure") }
        readSection = { _, before, _ -> before() }
        val resumed = capture(resume = true)
        assertEquals(2, captureCount)
        assertTrue(archive(resumed).getValue("critical-app-logs.jsonl").contains("tool-failure"))
        assertEquals(JsonPrimitive(true), stage(resumed, "critical_logs")["reusedCheckpoint"])
    }

    @Test fun failedDestinationCopyDeliversItsPendingArchiveBeforeCapturingAnotherPart() = runBlocking {
        destination.writeText("destination is temporarily unavailable")
        assertTrue(runCatching { capture() }.isFailure)
        val work = DiagnosticCaptureStorage.directory(context, chatId)
        val identity = diagnosticCaptureIdentity(selectedRoom.diagnosticScope(), fullHistory = true)
        val session = requireNotNull(StagedDiagnosticCapture.findResumableSession(work, identity))
        val pending = requireNotNull(StagedDiagnosticCapture.pendingArchive(work, identity, session))
        val manifest = pending.manifest
        assertEquals(JsonPrimitive(1L), manifest["archivePart"])
        every { AppLogRecorder.captureForExport(any(), any()) } answers { error("Pending archive handoff must not recapture logs") }
        readSection = { _, _, _ -> error("Pending archive handoff must not advance history") }
        assertTrue(destination.delete())
        val delivered = capture(resume = true)
        assertEquals(manifest, delivered.manifest)
        assertEquals(2, captureCount)
        assertTrue(delivered.file.isFile)
        assertEquals(delivered.manifest, StagedDiagnosticCapture.verify(delivered.file))
        assertEquals(null, StagedDiagnosticCapture.pendingArchive(work, identity, session))
    }

    @Test fun recentMetadataWithoutLogEvidenceIsExplicitlyPartial() = runBlocking {
        retainRecentLogs = false
        val result = capture()
        val recent = stage(result, "recent_logs")
        assertEquals(JsonPrimitive("COMPLETED"), stage(result, "critical_logs")["status"])
        assertEquals(JsonPrimitive("PARTIAL"), recent["status"])
        assertEquals(JsonPrimitive(0), recent["evidenceRecords"])
        assertEquals(JsonPrimitive(1), (recent["omissions"] as JsonObject)["NO_RETAINED_APP_LOGS"])
        assertTrue(archive(result).getValue("critical-app-logs.jsonl").contains("tool-failure"))
    }

    @Test fun temporaryCaptureLeavesOnlyTheRequestedArchive() = runBlocking {
        val result = capture(temporary = true)
        assertTrue(result.file.isFile)
        assertEquals(JsonPrimitive(false), result.manifest["resumable"])
        assertFalse(DiagnosticCaptureStorage.directory(context, chatId).exists())
        assertTrue(DiagnosticCaptureStorage.transientDirectory(context, chatId).listFiles().isNullOrEmpty())
        assertFalse(diagnosticExportSummary(result.manifest).contains("Resume diagnostic capture"))
    }

    @Test fun deletingTemporaryChatRemovesItsForensicShareAndInterruptedWorkOnly() = runBlocking {
        val room = selectedRoom.copy(isTemporary = true)
        val shareDirectory = DiagnosticCaptureStorage.shareDirectory(context, room.id)
        val neighboringRoom = if (room.id > 1) room.id - 1 else room.id + 1
        val unrelated = File(DiagnosticCaptureStorage.shareDirectory(context, neighboringRoom), "unrelated.zip")
        unrelated.parentFile!!.mkdirs()
        unrelated.writeText("unrelated")
        try {
            val exported = writeStagedChatDiagnostics(
                context, shareDirectory, room, emptyList(), ChatMcpToolConfig(), AppFeatureSettings(), "", emptyList(), database,
                null, false, false, fullHistory = true, contentMode = DiagnosticContentMode.FULL_FORENSIC,
                forensicConsent = ForensicExportConsent.confirmed(room.diagnosticScope())
            ) {}
            val interrupted = File(DiagnosticCaptureStorage.transientDirectory(context, room.id), "abandoned")
            interrupted.parentFile!!.mkdirs()
            interrupted.writeText("interrupted")
            assertTrue(exported.file.exists())
            DiagnosticCaptureStorage.deleteChat(context, room.id)
            assertFalse(exported.file.exists())
            assertFalse(interrupted.exists())
            assertTrue(unrelated.exists())
        } finally {
            unrelated.delete()
        }
        Unit
    }

    @Test fun deletingChatDuringCaptureInvalidatesReusedAndNewFiles() = runBlocking {
        readSection = { section, before, _ ->
            if (section == "tool_receipts") DiagnosticCaptureStorage.deleteChat(context, chatId)
            before()
        }
        assertTrue(runCatching { capture() }.exceptionOrNull() is CancellationException)
        assertFalse(DiagnosticCaptureStorage.directory(context, chatId).walkTopDown().any(File::isFile))
        assertFalse(destination.walkTopDown().any(File::isFile))
    }

    @Test fun adapterChunksLargeEscapedUnicodeAfterRedactionAndMarksOversizedSourceIncomplete() = runBlocking {
        val content = "x".repeat(147_734) + "private-secret" + "\"\\\u0001😀\n".repeat(20_000)
        readSection = { section, before, consume ->
            before()
            if (section == "conversation") consume(buildJsonObject { put("content", content) })
        }
        val result = capture(contentMode = DiagnosticContentMode.FULL_FORENSIC)
        val lines = archive(result).getValue("conversation.jsonl").lineSequence().filter { it.isNotBlank() }.toList()
        val chunks = lines.map { kotlinx.serialization.json.Json.parseToJsonElement(it) as JsonObject }
        assertTrue(chunks.size > 1)
        assertTrue(lines.all { it.toByteArray().size <= 512 * 1024 })
        assertFalse(lines.any { "private-secret" in it })
        chunks.forEach { assertEquals(dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticRecordChunks.sha256((it["content"] as JsonPrimitive).content), (it["chunkSha256"] as JsonPrimitive).content) }
        val assembled = chunks.joinToString("") { (it["content"] as JsonPrimitive).content }
        assertEquals(dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticRecordChunks.sha256(assembled), (chunks.first()["recordSha256"] as JsonPrimitive).content)
        val decoded = kotlinx.serialization.json.Json.parseToJsonElement(assembled) as JsonObject
        assertEquals(content.replace("private-secret", "[redacted]"), (decoded["content"] as JsonPrimitive).content)
        assertEquals(JsonPrimitive("COMPLETED"), stage(result, "conversation")["status"])
        readSection = { section, before, consume ->
            before()
            if (section == "conversation") consume(buildJsonObject { put("content", "x".repeat(1_048_577)) })
        }
        val omitted = capture()
        assertEquals(JsonPrimitive("PARTIAL"), stage(omitted, "conversation")["status"])
        assertTrue(stage(omitted, "conversation")["omissions"].toString().contains("RECORD_CHARACTER_LIMIT"))
    }

    @Test fun automaticReducedMemoryPolicyProtectsConstrainedHeapWithoutChangingHealthyDefault() {
        val mib = 1024L * 1024
        val maximum = 268L * mib
        val healthy = DiagnosticExportMemory(1, maximum, maximum, 64L * mib, 204L * mib)
        val pressured = DiagnosticExportMemory(1, maximum, maximum, 252L * mib, 16L * mib)
        assertFalse(diagnosticCaptureUsesReducedMemory(false, healthy))
        assertTrue(diagnosticCaptureUsesReducedMemory(false, pressured))
        assertTrue(diagnosticCaptureUsesReducedMemory(true, healthy))
    }

    @Test fun automaticReducedMemoryCaptureRetainsCriticalEvidenceAndExplainsSelection() = runBlocking {
        val mib = 1024L * 1024
        every { AndroidDiagnosticExportMemory.sample() } returns DiagnosticExportMemory(
            1,
            268L * mib,
            268L * mib,
            252L * mib,
            16L * mib
        )
        val result = capture()
        assertEquals(JsonPrimitive(true), result.manifest["reducedMemory"])
        val contextSection = archive(result).getValue("capture-context.jsonl")
        val contextRecord = kotlinx.serialization.json.Json.parseToJsonElement(contextSection.lineSequence().first()) as JsonObject
        assertEquals(JsonPrimitive("REDUCED"), contextRecord["captureMemoryProfile"])
        assertEquals(JsonPrimitive(true), contextRecord["reducedMemorySelectedAutomatically"])
        assertEquals(JsonPrimitive("COMPLETED"), stage(result, "critical_logs")["status"])
    }

    @Test fun defaultArchiveRedactsPrivateHistoryBeforeHashingButRetainsCorrelationAndProtectionRanges() = runBlocking {
        readSection = { section, before, consume ->
            before()
            if (section == "conversation") {
                consume(
                    buildJsonObject {
                        put("table", "messages_v2")
                        put("rowId", 42)
                        put(
                            "fields",
                            buildJsonObject {
                                put("content", "PRIVATE SYNTHETIC MESSAGE")
                                put("thoughts", "PRIVATE SYNTHETIC THOUGHTS")
                                put("run_id", "synthetic-run")
                                put(
                                    "privacyProtection",
                                    buildJsonObject {
                                        put("confirmed", true)
                                        put(
                                            "ranges",
                                            JsonArray(
                                                listOf(
                                                    buildJsonObject {
                                                        put("start", 0)
                                                        put("endExclusive", 7)
                                                    }
                                                )
                                            )
                                        )
                                    }
                                )
                            }
                        )
                    }
                )
            }
        }
        val result = capture()
        val files = archive(result)
        val conversation = files.getValue("conversation.jsonl")
        assertFalse(files.values.any { "PRIVATE SYNTHETIC" in it || "draft private-secret" in it })
        assertTrue(conversation.contains("synthetic-run"))
        assertTrue(conversation.contains("endExclusive"))
        assertTrue(files.getValue("capture-context.jsonl").contains("\"diagnosticContentMode\":\"REDACTED\""))
        assertEquals(result.manifest, StagedDiagnosticCapture.verify(result.file))
    }

    @Test fun defaultResumeCannotReuseAnExplicitForensicCapture() = runBlocking {
        readSection = { section, before, _ ->
            before()
            if (section == "conversation") throw CancellationException("fixture interruption")
        }
        assertTrue(runCatching { capture(contentMode = DiagnosticContentMode.FULL_FORENSIC) }.exceptionOrNull() is CancellationException)
        val directory = DiagnosticCaptureStorage.directory(context, chatId)
        assertEquals(null, StagedDiagnosticCapture.findResumableSession(directory, diagnosticCaptureIdentity(selectedRoom.diagnosticScope(), true)))
        assertNotNull(StagedDiagnosticCapture.findResumableSession(directory, diagnosticCaptureIdentity(selectedRoom.diagnosticScope(), true, DiagnosticContentMode.FULL_FORENSIC)))
        assertTrue(runCatching { capture(resume = true) }.isFailure)
        readSection = { section, before, consume ->
            before()
            if (section == "conversation") consume(buildJsonObject { put("content", "EXPLICIT FORENSIC ORIGINAL private-secret") })
        }
        val result = capture(resume = true, contentMode = DiagnosticContentMode.FULL_FORENSIC)
        val files = archive(result)
        assertTrue(files.getValue("conversation.jsonl").contains("EXPLICIT FORENSIC ORIGINAL"))
        assertEquals(DiagnosticContentMode.FULL_FORENSIC, sourceContentModes["conversation"])
        assertFalse(files.values.any { "private-secret" in it })
        assertEquals(result.manifest, StagedDiagnosticCapture.verify(result.file))
    }

    @Test fun retainedTaskSchemasAreRedactedBeforeCheckpointAndStayRedactedInResumedArchive() = runBlocking {
        val record = retainedTaskDiagnosticRecord()
        var workspaceReads = 0
        readSection = { section, before, consume ->
            before()
            if (section == "workspace") {
                workspaceReads++
                consume(record)
            }
            if (section == "answer_segments") throw CancellationException("fixture interruption after workspace checkpoint")
        }
        assertTrue(runCatching { capture() }.exceptionOrNull() is CancellationException)
        val directory = DiagnosticCaptureStorage.directory(context, chatId)
        assertNotNull(StagedDiagnosticCapture.findResumableSession(directory, diagnosticCaptureIdentity(selectedRoom.diagnosticScope(), true)))
        val checkpoints = directory.walkTopDown().filter(File::isFile).map { it.readText() }.toList()
        assertTrue(checkpoints.isNotEmpty())
        for (privateValue in retainedTaskPrivateCanaries + "private-secret") assertFalse(privateValue, checkpoints.any { privateValue in it })
        assertTrue(checkpoints.any { "synthetic-retained-task" in it })
        readSection = { section, before, _ ->
            before()
            check(section != "workspace") { "The completed redacted workspace checkpoint must be reused" }
        }
        val resumed = capture(resume = true)
        val files = archive(resumed)
        for (privateValue in retainedTaskPrivateCanaries + "private-secret") assertFalse(privateValue, files.values.any { privateValue in it })
        val workspace = files.getValue("workspace.jsonl")
        for (metadata in listOf("synthetic-retained-task", "synthetic-source", "request_digest", "source_span", "total_count", "SYNTHETIC_METADATA_CODE")) assertTrue(metadata, workspace.contains(metadata))
        assertEquals(1, workspaceReads)
        assertEquals(JsonPrimitive(true), stage(resumed, "workspace")["reusedCheckpoint"])
        assertEquals(resumed.manifest, StagedDiagnosticCapture.verify(resumed.file))
    }

    @Test fun restrictedCaptureNeverReadsContentProducersOrSavesResumeCheckpoints() = runBlocking {
        readSection = { _, _, _ -> error("A restricted summary must not request database content.") }
        for (room in listOf(selectedRoom.copy(isTemporary = true), selectedRoom.copy(privacyModeLocked = true), selectedRoom.copy(privacyModeEnabled = true))) {
            val exported = capture(temporary = room.isTemporary, room = room)
            val files = archive(exported)
            assertEquals(setOf("manifest.json", "privacy-state.jsonl"), files.keys)
            assertTrue(files.getValue("privacy-state.jsonl").contains("\"metadataOnly\":true"))
            assertTrue(diagnosticExportSummary(exported.manifest).contains("Privacy status only"))
            assertFalse(files.values.any { "private-secret" in it || "profile-test-id" in it })
            assertFalse(DiagnosticCaptureStorage.directory(context, chatId).exists())
            assertEquals(exported.manifest, StagedDiagnosticCapture.verify(exported.file))
        }
        assertEquals(0, captureCount)
        assertTrue(sourceContentModes.isEmpty())
    }

    @Test fun collectorRejectsAnUnconfirmedForensicModeAndAnUnreviewedResume() = runBlocking {
        val mode = DiagnosticContentMode.FULL_FORENSIC
        assertTrue(runCatching { capture(contentMode = mode, consent = null) }.isFailure)
        assertTrue(runCatching { capture(contentMode = mode, consent = ForensicExportConsent.confirmed(selectedRoom.copy(privacyModeLocked = true).diagnosticScope())) }.isFailure)
        assertEquals(0, captureCount)
        assertFalse(destination.exists())
        readSection = { section, _, _ -> if (section == "conversation") throw CancellationException("fixture interruption") }
        assertTrue(runCatching { capture(contentMode = mode) }.exceptionOrNull() is CancellationException)
        val before = captureCount
        assertTrue(runCatching { capture(resume = true, contentMode = mode, consent = null) }.isFailure)
        assertTrue(runCatching { capture(resume = true, contentMode = mode, consent = ForensicExportConsent.confirmed(selectedRoom.diagnosticScope(), "different-session")) }.isFailure)
        assertEquals(before, captureCount)
        assertFalse(destination.exists())
    }

    private suspend fun capture(
        temporary: Boolean = false,
        resume: Boolean = false,
        contentMode: DiagnosticContentMode = DiagnosticContentMode.REDACTED,
        room: ChatRoomV2 = selectedRoom.copy(isTemporary = temporary),
        consent: ForensicExportConsent? = if (contentMode == DiagnosticContentMode.FULL_FORENSIC) {
            val session = if (resume) diagnosticResumeTarget(DiagnosticCaptureStorage.directory(context, chatId), room.diagnosticScope(), contentMode)?.first else null
            ForensicExportConsent.confirmed(room.diagnosticScope(), session)
        } else {
            null
        }
    ): DiagnosticCaptureResult = writeStagedChatDiagnostics(
        context, destination, room,
        listOf(PlatformV2(uid = "profile-test-id", name = "Profile", token = "private-secret", systemPrompt = "Prompt private-secret")),
        ChatMcpToolConfig(), AppFeatureSettings(), "draft private-secret", emptyList(), database, null,
        reducedMemory = false, resume = resume, fullHistory = true, contentMode = contentMode, forensicConsent = consent, stillAuthorized = {}
    )

    private fun archive(result: DiagnosticCaptureResult): Map<String, String> = ZipFile(result.file).use { zip -> zip.entries().asSequence().associate { it.name to zip.getInputStream(it).reader().use { reader -> reader.readText() } } }
    private fun stage(result: DiagnosticCaptureResult, id: String) = (result.manifest.getValue("stages") as JsonArray).filterIsInstance<JsonObject>().single { it["id"] == JsonPrimitive(id) }
}
