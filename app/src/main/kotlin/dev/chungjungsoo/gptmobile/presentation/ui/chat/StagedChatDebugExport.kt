package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.content.Context
import dev.chungjungsoo.gptmobile.BuildConfig
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.diagnostics.AndroidDiagnosticExportMemory
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.diagnostics.CapturedJournalTimeline
import dev.chungjungsoo.gptmobile.data.diagnostics.CapturedJournalTimelineFailure
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticArchiveBundle
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticCaptureLogSnapshot
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticCaptureOptions
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticCaptureResult
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticCaptureStage
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticCaptureStorage
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticContentMode
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticContentRedactor
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticDatabaseSource
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticExportGate
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticExportMemory
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticExportScope
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticIncidentEnvelope
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticLogSnapshot
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticStageSink
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticTimeline
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticValueProjector
import dev.chungjungsoo.gptmobile.data.diagnostics.ForensicExportConsent
import dev.chungjungsoo.gptmobile.data.diagnostics.LocalRuntimeIncidentHistory
import dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnostics
import dev.chungjungsoo.gptmobile.data.diagnostics.StagedDiagnosticCapture
import dev.chungjungsoo.gptmobile.data.diagnostics.androidProcessExitHistory
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.research.ResearchSessionStore
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

internal fun ChatRoomV2.diagnosticScope() = DiagnosticExportScope(id, createdAt, isTemporary, privacyModeEnabled, privacyModeLocked)

internal fun diagnosticCaptureIdentity(
    owner: DiagnosticExportScope,
    fullHistory: Boolean = false,
    contentMode: DiagnosticContentMode = DiagnosticContentMode.REDACTED
): String = "${BuildConfig.APPLICATION_ID}:${owner.captureKey}:${BuildConfig.APP_COMMIT}:staged-v6:${contentMode.captureIdentity}" + if (fullHistory) "" else "-summary"

internal fun diagnosticResumeTarget(directory: File, owner: DiagnosticExportScope, contentMode: DiagnosticContentMode): Triple<String, String, Boolean>? {
    if (owner.temporary || owner.restricted && contentMode == DiagnosticContentMode.REDACTED) return null
    return listOf(false, true).firstNotNullOfOrNull { full ->
        val identity = diagnosticCaptureIdentity(owner, full, contentMode)
        StagedDiagnosticCapture.findResumableSession(directory, identity)?.let { Triple(it, identity, full) }
    }
}

/** Select the existing bounded mode before history allocation on constrained ART heaps. */
internal fun diagnosticCaptureUsesReducedMemory(requested: Boolean, memory: DiagnosticExportMemory): Boolean = dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticCaptureMemoryPolicy.reduced(requested, memory)

internal suspend fun writeStagedChatDiagnostics(
    context: Context,
    destinationDirectory: File,
    room: ChatRoomV2,
    profiles: List<PlatformV2>,
    tools: ChatMcpToolConfig,
    features: AppFeatureSettings,
    draft: String,
    liveMessages: List<MessageV2>,
    database: DiagnosticDatabaseSource,
    research: ResearchSessionStore?,
    reducedMemory: Boolean,
    resume: Boolean,
    fullHistory: Boolean = false,
    workspace: dev.chungjungsoo.gptmobile.data.workspace.WorkspaceRepository? = null,
    contentMode: DiagnosticContentMode = DiagnosticContentMode.REDACTED,
    forensicConsent: ForensicExportConsent? = null,
    memorySampler: () -> DiagnosticExportMemory = AndroidDiagnosticExportMemory::sample,
    stillAuthorized: () -> Unit
): DiagnosticCaptureResult = DiagnosticExportGate.run {
    withContext(Dispatchers.IO) {
        val guard = DiagnosticCaptureStorage.guard(room.id)
        guard()
        stillAuthorized()
        val owner = room.diagnosticScope()
        require(owner.chatId > 0) { "Open a saved conversation before exporting diagnostics." }
        val metadataOnly = owner.restricted && contentMode == DiagnosticContentMode.REDACTED
        val transientCapture = room.isTemporary || metadataOnly
        val workDirectory = if (transientCapture) File(DiagnosticCaptureStorage.transientDirectory(context, room.id), UUID.randomUUID().toString()) else DiagnosticCaptureStorage.directory(context, room.id)
        val resumed = if (resume) {
            checkNotNull(diagnosticResumeTarget(workDirectory, owner, contentMode)) { "No matching unfinished diagnostic capture is available." }
        } else {
            null
        }
        if (contentMode == DiagnosticContentMode.FULL_FORENSIC) {
            checkNotNull(forensicConsent) { "Confirm the forensic export before collecting original content." }.consume(owner, resumed?.first)
        } else {
            check(forensicConsent == null)
        }
        val includeHistory = !metadataOnly && (resumed?.third ?: fullHistory)
        val identity = resumed?.second ?: diagnosticCaptureIdentity(owner, includeHistory, contentMode)
        var sessionDirectory: File? = null
        val initialMemory = memorySampler()
        val useReducedMemory = diagnosticCaptureUsesReducedMemory(reducedMemory, initialMemory)
        val automaticReducedMemory = useReducedMemory && !reducedMemory
        var releaseRedactionReuse: () -> Unit = {}
        val options = DiagnosticCaptureOptions(
            reducedMemory = useReducedMemory,
            minimumHeadroomBytes = if (useReducedMemory) 4L * 1024 * 1024 else 16L * 1024 * 1024,
            memorySampler = memorySampler,
            guard = {
                guard()
                stillAuthorized()
            },
            onSessionReady = { sessionDirectory = it },
            traceStage = { stage ->
                val trace = dev.chungjungsoo.gptmobile.data.diagnostics.CombinedOperationTrace.begin("diagnostic_$stage", dev.chungjungsoo.gptmobile.data.diagnostics.CombinedOperationOwner(screen = "DiagnosticExport"))
                val finish: () -> Unit = { dev.chungjungsoo.gptmobile.data.diagnostics.CombinedOperationTrace.end(trace) }
                finish
            },
            resumable = !transientCapture,
            deferArchiveHandoff = !transientCapture,
            cooperativeHeapRecovery = dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticCaptureMemoryPolicy.cooperative(initialMemory, useReducedMemory),
            releaseOptionalCaches = {
                dev.chungjungsoo.gptmobile.data.diagnostics.IntelligenceMemoryPressure.releaseOptional("diagnostic_export")
                clearChatRenderingCaches()
                releaseRedactionReuse()
            }
        )
        val maximumCharacters = if (useReducedMemory) 12 * 1024 else 96 * 1024
        // A single measured source row may exceed one JSONL record; redact it once, then chunk.
        val maximumSourceCharacters = if (useReducedMemory) 256 * 1024 else 1024 * 1024
        val json = Json { encodeDefaults = true }
        val redactor = DiagnosticContentRedactor(contentMode, if (metadataOnly) emptyList() else profiles.mapNotNull { it.token })
        // Never retain full forensic text. Reuse is local to this capture and cannot skip protected-source checks.
        val redactionReuse = if (contentMode == DiagnosticContentMode.REDACTED) {
            dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticRedactionReuse(
                redactor::redact,
                maximumWeightBytes = if (useReducedMemory) 128 * 1024 else 512 * 1024,
                maximumInputCharacters = if (useReducedMemory) 64 * 1024 else 256 * 1024
            )
        } else {
            null
        }
        val protectedReuse = if (contentMode == DiagnosticContentMode.REDACTED) {
            dev.chungjungsoo.gptmobile.data.workspace.WorkspaceDiagnosticReuse(redactor::redact, maximumWeightBytes = if (useReducedMemory) 128 * 1024 else 512 * 1024)
        } else {
            null
        }
        releaseRedactionReuse = {
            redactionReuse?.clear()
            protectedReuse?.clear()
        }
        val logs = mutableMapOf<Boolean, DiagnosticLogSnapshot>()
        var publishedFile: File? = null
        fun authorized() {
            guard()
            stillAuthorized()
        }
        suspend fun DiagnosticStageSink.emit(value: kotlinx.serialization.json.JsonElement, evidence: Boolean = true, projected: Boolean = false) {
            authorized()
            checkBudget()
            val bounded = if (projected) value else DiagnosticValueProjector(maximumSourceCharacters) { omit(it) }.element(value)
            val redacted = phaseTimings.measure(dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticCaptureTimings.Phase.REDACTION) {
                val reusable = redactionReuse?.takeIf { projected && (bounded as? JsonObject)?.get("table") == JsonPrimitive("workspace_records") }
                if (reusable == null) {
                    redactor.redact(bounded)
                } else {
                    val result = reusable.workspaceRow(bounded, ::authorized)
                    if (result.reused) phaseTimings.redactionReused()
                    result.value
                }
            }
            authorized()
            redactedRecord(redacted, maximumCharacters, evidence)
        }
        suspend fun captureLogs(sink: DiagnosticStageSink, critical: Boolean) {
            authorized()
            val snapshot = logs[critical] ?: DiagnosticCaptureLogSnapshot.open(
                checkNotNull(sessionDirectory),
                beforeRead = {
                    authorized()
                    sink.checkBudget()
                },
                redactLine = { line, omitted ->
                    val bounded = DiagnosticValueProjector(maximumCharacters, omitted).text(line)
                    if (bounded is JsonPrimitive && bounded.content.startsWith("[diagnostic value omitted:")) {
                        null
                    } else {
                        redactor.logLine((bounded as? JsonPrimitive)?.content ?: bounded.toString())
                    }
                },
                capture = { AppLogRecorder.captureForExport(it, useReducedMemory) },
                critical = critical,
                requireFrozen = sink.resumeCursor != null
            ).also { logs[critical] = it }
            val cursor = sink.resumeCursor
            val sources = snapshot.sources.filter { it.name.startsWith("critical") == critical }
            val identity = snapshot.capturedAtMillis
            fun boundary(source: Int, offset: Long) = buildJsonObject {
                put("snapshot_at_ms", identity)
                put("source_index", source)
                put("byte_offset", offset)
            }
            val start = cursor?.let {
                require(it["snapshot_at_ms"] == JsonPrimitive(identity)) { "LOG_SNAPSHOT_CHANGED" }
                requireNotNull((it["source_index"] as? JsonPrimitive)?.content?.toIntOrNull()).also { index -> require(index in 0..sources.size) }
            } ?: 0
            val offset = cursor?.let { requireNotNull((it["byte_offset"] as? JsonPrimitive)?.content?.toLongOrNull()) } ?: 0L
            if (cursor == null) {
                sink.note(
                    buildJsonObject {
                        put("kind", "log_capture_metadata")
                        put("capturedAtMillis", snapshot.capturedAtMillis)
                        put("trackingEnabled", snapshot.trackingEnabled)
                        put("droppedRecords", snapshot.droppedRecords)
                        put("droppedCriticalRecords", snapshot.droppedCriticalRecords)
                        put("retainedLogRecords", snapshot.recordCount)
                        put("skippedSourceBytes", sources.sumOf { it.skippedSourceBytes })
                        put("failedSourceCount", snapshot.sourceFailures.size)
                        put("omissionReason", snapshot.omissionReason)
                    }.toString()
                )
                // A functioning recorder may simply have observed no critical events.
                // Drops, disabled tracking and failed reads must still be reported.
                val noCriticalEvents = critical &&
                    snapshot.trackingEnabled &&
                    snapshot.recordCount == 0L &&
                    snapshot.droppedCriticalRecords == 0L &&
                    snapshot.sourceFailures.isEmpty() &&
                    snapshot.omissionReason == "NO_RETAINED_CRITICAL_LOGS"
                if (!noCriticalEvents) snapshot.omissionReason?.let { sink.omit(it) }
                snapshot.sourceFailures.filterKeys { it == "pending-records" || it.startsWith("critical") == critical }.values.forEach { sink.omit(it) }
                sources.forEach { source ->
                    if (source.skippedSourceBytes > 0) sink.omit("LOG_SOURCE_WINDOW_LIMIT")
                    if (source.truncatedRecords > 0) sink.omit("LOG_RECORD_TRUNCATED", source.truncatedRecords)
                }
                sink.checkpoint(boundary(0, 0))
            }
            for (index in start until sources.size) {
                val source = sources[index]
                var batch = 0
                DiagnosticCaptureLogSnapshot.frozenLines(source.file, if (index == start) offset else 0L, {
                    authorized()
                    sink.checkBudget()
                }) { line, next ->
                    // The immutable snapshot is already bounded, content-redacted
                    // and checksum-verified under this capture's consent identity.
                    // Re-redacting its JSON wrapper reparses every retained line.
                    authorized()
                    sink.redactedRecord(
                        buildJsonObject {
                            put("source", source.name)
                            put("line", line)
                        },
                        maximumCharacters
                    )
                    if (++batch >= sink.sourcePageSize) {
                        sink.checkpoint(boundary(index, next))
                        batch = 0
                        kotlinx.coroutines.yield()
                    }
                }
                sink.checkpoint(boundary(index + 1, 0))
            }
        }
        val stages = mutableListOf(
            DiagnosticCaptureStage("latest_state", "latest-state.jsonl", critical = true, lowMemorySafe = true, resumableRecords = true, refreshOnResume = true) { sink ->
                // Keep the existing stage plan and database cursor format so previously
                // captured parts remain resumable. Commit the small causal preamble
                // before any optional snapshot or large workspace hydration can defer.
                val incidentBoundary = buildJsonObject {
                    put("schema", 1)
                    put("section", "latest_state")
                    put("chatId", room.id)
                    put("tables", JsonObject(emptyMap()))
                }
                database.causalRunIndex(room.id, {
                    authorized()
                    sink.checkBudget()
                }) { index ->
                    sink.emit(index, evidence = false)
                    sink.checkpoint(incidentBoundary)
                    val runId = (index["run_id"] as JsonPrimitive).content
                    val summary = database.latestFailureSummary(
                        room.id,
                        BuildConfig.VERSION_NAME,
                        BuildConfig.VERSION_CODE,
                        BuildConfig.APP_COMMIT,
                        {
                            authorized()
                            sink.checkBudget()
                        },
                        { sink.omit(it) },
                        selectedRunId = runId,
                        maximumEvidenceBytes = DiagnosticIncidentEnvelope.MAXIMUM_EVIDENCE_BYTES
                    )
                    // Commit the selected cause before another guarded read. The
                    // receipt index may still be unavailable under growing pressure.
                    sink.emit(summary)
                    sink.checkpoint(incidentBoundary)
                    val receipts = database.incidentReceiptIndex(room.id, runId) {
                        authorized()
                        sink.checkBudget()
                    }
                    sink.emit(DiagnosticIncidentEnvelope.record(index, summary, receipts, memorySampler()))
                    sink.checkpoint(incidentBoundary)
                }
                val latestFailure = database.latestFailureSummary(
                    room.id,
                    BuildConfig.VERSION_NAME,
                    BuildConfig.VERSION_CODE,
                    BuildConfig.APP_COMMIT,
                    {
                        authorized()
                        sink.checkBudget()
                    },
                    { sink.omit(it) }
                )
                sink.emit(latestFailure, evidence = false)
                sink.emit(
                    buildJsonObject {
                        put("kind", "latest_state_projection")
                        sessionDirectory?.name?.let { put("captureId", it) }
                        put("scope", "Latest retained run verdict, provider retry deadline, accepted policy fragments, tool receipt, pending work, and GitHub verification/review/budget/output/task checkpoints.")
                        put("version", BuildConfig.VERSION_NAME)
                        put("build", BuildConfig.VERSION_CODE)
                        put("appCommit", BuildConfig.APP_COMMIT)
                        put("testedShaAvailability", "A retained exact tested SHA is included in compact_failure_summary; otherwise its status is NOT_RETAINED.")
                        put("fullHistorySelected", includeHistory)
                        put("diagnosticContentMode", contentMode.name)
                        put("journalScope", if (includeHistory) "All runs in this conversation" else "Four most recent runs in this conversation")
                        put("capturedAtMillis", System.currentTimeMillis())
                    },
                    evidence = false
                )
                authorized()
                sink.checkBudget()
                val reportCorrelations = try {
                    dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportIncidents.correlationSnapshot()
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    sink.omit("ISSUE_REPORT_CORRELATION_UNAVAILABLE")
                    null
                }
                sink.emit(
                    buildJsonObject {
                        put("kind", "issue_report_correlation_metadata")
                        put("status", if (reportCorrelations == null) "UNAVAILABLE" else "AVAILABLE")
                        reportCorrelations?.let { put("retainedReports", it.size) }
                        put("scope", "Recent app-wide report identities. Only an exact context identifier hash joins a report to this conversation; time proximity does not establish a shared failure.")
                    },
                    evidence = false
                )
                val latestRunId = (latestFailure["run_id"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                sink.emit(dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportCausalIndex.project(latestRunId, reportCorrelations), evidence = false)
                reportCorrelations.orEmpty().forEach { correlation ->
                    authorized()
                    sink.checkBudget()
                    sink.emit(correlation, evidence = false)
                }
                database.capture(room.id, "latest_state", maximumCharacters, {
                    authorized()
                    sink.checkBudget()
                }, { sink.emit(it, projected = true) }, { sink.omit(it) }, maximumSourceBytes = maximumSourceCharacters, metadata = { sink.emit(it, evidence = false, projected = true) }, resumeCursor = sink.resumeCursor, checkpoint = sink::checkpoint, sourceRecord = sink::sourceRecord, sourcePageSize = sink.sourcePageSize, timings = sink.phaseTimings, currentPageSize = { sink.sourcePageSize }, protectedReuse = protectedReuse, contentMode = contentMode, fragmentRedactor = redactor::redact)
            },
            DiagnosticCaptureStage("critical_logs", "critical-app-logs.jsonl", critical = true, lowMemorySafe = true, resumableRecords = true, emptyReason = "NO_RETAINED_CRITICAL_LOGS", eventOnly = true) { captureLogs(it, critical = true) },
            DiagnosticCaptureStage("capture_context", "capture-context.jsonl", lowMemorySafe = true, content = dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticStageContent.CONFIGURATION) { sink ->
                sink.emit(
                    buildJsonObject {
                        put("schema", "gptmobile.diagnostic-context.v1")
                        put("chatId", room.id)
                        put("version", BuildConfig.VERSION_NAME)
                        put("build", BuildConfig.VERSION_CODE)
                        put("appCommit", BuildConfig.APP_COMMIT)
                        put("buildVariant", BuildConfig.BUILD_TYPE)
                        put("capturedAtMillis", System.currentTimeMillis())
                        put("representation", "Independent JSONL sections; database field names and bounded decoded storage values. Combined text is retained as durable blocks.")
                        put("consistency", "Each stage has its own timestamp and table high-watermark. Live changes and resumed stages are not a transaction snapshot.")
                        put("recordChunking", "diagnostic_record_chunk records reassemble by recordId/chunkIndex; verify each chunkSha256 and the recordSha256 over concatenated UTF-8 content before parsing JSON.")
                        put("fieldFragmentation", "Full forensic oversized run JSON fields use diagnostic_field_fragment plus diagnostic_field_commit. Group by fieldId within the capture; require complete=true, consecutive fragmentIndex, matching valueSha256/fragmentSha256 and the chain initialized to 64 zeroes and advanced with SHA256(previousChain + fragmentSha256). Rebuild OBJECT/ARRAY/VALUE nodes at JSON pointers in order, using REDACTED_VALUE as a leaf; serialize the reconstructed tree back to the original text field. The credential-redacted semantic tree is retained, not original JSON whitespace. Missing or incomplete commits are partial; source SHA describes observed UTF-8 bytes, not a transactional snapshot. Private scalar, encoded, depth or source limits remain explicit field omissions.")
                        put("captureParts", "All chunks of a logical record stay in one archive part. Resume advances frozen database table cursors and references earlier archive/section digests; retain previous parts to reconstruct complete captured history.")
                        put("timelineKeys", "Journal eventId/runId/invocationId and database run_id/parentRunId/call_id join source records. Sequence orders each journal stream; stage intervals qualify cross-section comparisons.")
                        put("issueReportCorrelation", "latest-state.jsonl retains public reportId values independently of app-log recording. Context IDs use SHA256 of UTF-8 gptmobile.issue-context.v1:<kind>:<raw-id>, where kind is run, invocation, call, or job. activeJobIdHash identifies a blocker, not ownership. Context source and unavailableFields distinguish retained evidence from absent facts; MANUAL_REPORT time is report creation, not an inferred incident time.")
                        put("drawTimingScope", "Measured FIRST_VISIBLE_TEXT records observe Compose drawContent completion in a focused, resumed, visible window with intersecting clipped bounds for the owned run/fence/part. ANSWER_DRAW includes profile selection where known. ANSWER_FRAME_COMMITTED observes hardware submission when supported, with outputOrigin, processSession and monotonicNanos. Exact-byte provenance may link a model invocation; provider-to-draw timing requires MODEL_TEXT plus matching INVOCATION_STARTED and FIRST_TEXT in the same process. System errors, progress notices and ambiguous output are not provider latency. Draw completion does not confirm display presentation; per-HTTP first_ui_paint_ms remains unmeasured without explicit lineage.")
                        put("finalReportDrawScope", "Application-report acknowledgements do not establish final-report timing. A final-report span requires a terminal ownership fence, its last committed APPLICATION_REPORT fingerprint and an exact matching render-input part followed by a measured draw in the same run and process; otherwise the span is unmeasured.")
                        put("frameHeapScope", "FRAME_WINDOW_EVIDENCE records observed callback timestamps, frame durations and sampled process Java heap peaks separately. Run associations are active phases at the observed callbacks; shared process work prevents causal attribution or an exact per-run heap peak. Lifetime allocation and GC counters are not run metrics.")
                        put("sourceDigests", "Record digests describe their original stored representations. Content and credential redaction can change text; stage file hashes certify the bytes in this export. A retained message digest does not authenticate omitted text.")
                        put("logSnapshotScope", "Logs are frozen independently per log section and capture session, then retained for interrupted stages. Resume does not replace captured evidence after ring rotation. Start a new capture to collect newer logs.")
                        put("logRecorderScope", "Network diagnostics and the application log recorder are independent settings. If application recording was disabled, enable it, reproduce the issue, then start a new capture; resuming cannot create missing historical logs.")
                        put("workspacePayloadReferences", "A fields.payload_ref identifies an earlier complete payload in this stage and archive part. fields.payload_body_refs maps omitted top-level payload field names to earlier immutable bodies while preserving the current event envelope. Resolve the reference rowId and JSON pointer, verify redactedJsonSha256 against compact redacted JSON, and restore that field. References never require another part or a future row. Changed or unavailable bodies retain their own representation.")
                        put("acceptedPolicyLocations", "Accepted GitHub policy references are indexed in tool-catalog.jsonl and retained as workspace records in latest-state.jsonl and full-history workspace.jsonl. Empty legacy policy tables do not establish that no accepted policy was retained.")
                        put("profileScope", "Current configured profiles; actual routing evidence is in runs and invocations, not inferred from settings.")
                        put("memoryMeasurements", "Native allocated heap and ART counters where available; null does not mean zero.")
                        put("captureMemoryProfile", if (useReducedMemory) "REDUCED" else "STANDARD")
                        put("reducedMemorySelectedAutomatically", automaticReducedMemory)
                        put("diagnosticContentMode", contentMode.name)
                        put("privacy", contentMode.explanation)
                    },
                    evidence = false
                )
                sink.emit(androidProcessExitHistory(context), evidence = false)
                sink.emit(
                    buildJsonObject {
                        put("conversation", json.encodeToJsonElement(room.copy(draftText = null, draftAttachments = "[]", lastShareToken = null)))
                        put("chatTools", json.encodeToJsonElement(tools))
                        put("draftAttachments", "Attachment contents are not captured by this diagnostic format.")
                    },
                    evidence = false
                )
                if (draft.length <= maximumCharacters) sink.emit(buildJsonObject { put("composerDraft", draft) }, evidence = false) else sink.omit("COMPOSER_DRAFT_CHARACTER_LIMIT")
            },
            DiagnosticCaptureStage("recent_logs", "recent-app-logs.jsonl", lowMemorySafe = true, resumableRecords = true, emptyReason = "NO_RETAINED_APP_LOGS") { captureLogs(it, critical = false) },
            DiagnosticCaptureStage("profiles", "profiles.jsonl", lowMemorySafe = true, content = dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticStageContent.CONFIGURATION) { sink ->
                profiles.forEach { profile ->
                    sink.checkBudget()
                    val characters = profile.systemPrompt.orEmpty().length.toLong() + profile.openRouterRouting.orEmpty().length + profile.ollamaOptions.orEmpty().length + profile.labels.orEmpty().length
                    if (characters > maximumCharacters) {
                        sink.omit("PROFILE_SETTINGS_CHARACTER_LIMIT")
                        sink.emit(json.encodeToJsonElement(profile.copy(token = null, secretRef = null, systemPrompt = "[omitted: character limit]", openRouterRouting = null, ollamaOptions = null, labels = null)), evidence = false)
                    } else {
                        sink.emit(json.encodeToJsonElement(profile.copy(token = null, secretRef = null)), evidence = false)
                    }
                }
            },
            DiagnosticCaptureStage("tool_catalog", "tool-catalog.jsonl", lowMemorySafe = true, refreshOnResume = true) { sink ->
                sink.emit(
                    database.policyReferences(room.id, includeHistory) {
                        authorized()
                        sink.checkBudget()
                    },
                    evidence = false
                )
                // Current process inventories do not stand in for a past run's admissions.
                dev.chungjungsoo.gptmobile.data.agent.ToolCatalogDiagnostics.snapshot().filter { it["kind"] != JsonPrimitive("run_tool_admission") }.forEach { row ->
                    sink.emit(row, evidence = row["kind"] == JsonPrimitive("tool_catalog_stage"))
                }
                if (workspace == null) {
                    sink.omit("RUN_TOOL_ADMISSION_STORE_UNAVAILABLE")
                } else {
                    val records = workspace.dao.githubTaskEvidence(room.id, "tool-admission:")
                    sink.emit(
                        buildJsonObject {
                            put("kind", "run_tool_admission_snapshot_scope")
                            put("availability", if (records.isEmpty()) "NO_RETAINED_RUN_SNAPSHOTS" else "PERSISTED_RUN_SNAPSHOTS")
                            put("retainedRecordCount", minOf(records.size, 4096))
                            put("recordCountTruncated", records.size > 4096)
                            put("scope", "Saved preparation-stage receipts for this conversation. Missing receipts do not prove an empty catalog or successful preparation.")
                        },
                        evidence = false
                    )
                    if (records.size > 4096) sink.omit("RUN_TOOL_ADMISSION_RECORD_LIMIT")
                    records.take(4096).forEach { record ->
                        authorized()
                        sink.checkBudget()
                        val snapshot = workspace.protectedSynthesisCheckpoint(record.id)
                        if (snapshot == null || snapshot["schema"] != JsonPrimitive("gptmobile.run-tool-admission.v1") || snapshot["runId"] != JsonPrimitive(record.runId)) {
                            sink.omit("RUN_TOOL_ADMISSION_SNAPSHOT_UNREADABLE")
                        } else {
                            sink.emit(snapshot)
                        }
                    }
                }
            }
        )
        val sections = listOf("tool_receipts", "invocations", "runs") +
            if (includeHistory) listOf("conversation", "workspace", "answer_segments", "combined_documents", "research_database") else emptyList()
        sections.forEach { section ->
            stages += DiagnosticCaptureStage(section, "${section.replace('_', '-')}.jsonl", resumableRecords = true) { sink ->
                database.capture(room.id, section, maximumCharacters, {
                    authorized()
                    sink.checkBudget()
                }, { sink.emit(it, projected = true) }, { sink.omit(it) }, maximumSourceBytes = maximumSourceCharacters, metadata = { sink.emit(it, evidence = false, projected = true) }, resumeCursor = sink.resumeCursor, checkpoint = sink::checkpoint, sourceRecord = sink::sourceRecord, sourcePageSize = sink.sourcePageSize, timings = sink.phaseTimings, currentPageSize = { sink.sourcePageSize }, protectedReuse = protectedReuse, contentMode = contentMode, fragmentRedactor = redactor::redact)
            }
        }
        stages += DiagnosticCaptureStage("live_messages", "live-messages.jsonl") { sink ->
            liveMessages.forEach { message ->
                sink.checkBudget()
                val characters = message.content.length.toLong() + message.thoughts.length + message.combinedSources.sumOf { it.content.length.toLong() } + message.revisions.sumOf { revision -> revision.content.length.toLong() + revision.thoughts.length }
                if (characters > maximumSourceCharacters) sink.omit("LIVE_MESSAGE_CHARACTER_LIMIT") else sink.emit(json.encodeToJsonElement(message))
            }
        }
        stages += DiagnosticCaptureStage("research", "research.jsonl") { sink ->
            if (research == null) {
                sink.omit("RESEARCH_STORE_UNAVAILABLE")
            } else {
                research.streamDiagnosticRecords(
                    room.id,
                    if (useReducedMemory) 32 * 1024 else 128 * 1024,
                    {
                        authorized()
                        sink.checkBudget()
                    },
                    { sink.emit(it) },
                    { sink.omit(it) }
                )
            }
        }
        stages += DiagnosticCaptureStage("run_journal", "run-journal.jsonl") { sink ->
            val journal = RunDiagnostics.journal
            if (journal == null) {
                sink.omit("RUN_JOURNAL_UNAVAILABLE")
            } else {
                // Null event fields carry no observation. Avoid building, scanning and
                // serializing dozens per event on constrained heaps. Keep schema,
                // defaults, false/zero observations and the full redaction pipeline.
                val journalJson = if (options.cooperativeHeapRecovery) Json(json) { explicitNulls = false } else json
                val runIds = database.journalRunIds(room.id, includeHistory) {
                    authorized()
                    sink.checkBudget()
                }
                journal.streamRuns(
                    runIds,
                    beforeRead = {
                        authorized()
                        sink.checkBudget()
                    },
                    consume = { sink.emit(journalJson.encodeToJsonElement(it)) }
                ) { runId, coverage ->
                    sink.emit(
                        buildJsonObject {
                            put("kind", "journal_coverage")
                            put("runId", runId)
                            (json.encodeToJsonElement(coverage) as JsonObject).forEach { (key, value) -> put(key, value) }
                        },
                        evidence = false
                    )
                    if (coverage.missingBatches > 0 || coverage.missingSequences > 0 || coverage.storageFailed || coverage.unreadableCheckpoints > 0) sink.omit("RUN_JOURNAL_COVERAGE_GAPS")
                    if (coverage.unknownTailStreams > 0) sink.omit("LEGACY_JOURNAL_TAIL_UNKNOWN")
                }
            }
        }
        stages += DiagnosticCaptureStage("timeline", "timeline.jsonl", refreshOnResume = true) { sink ->
            sink.emit(
                buildJsonObject {
                    put("kind", "timeline_coverage")
                    put("sources", "agent_runs,tool_events,model_invocations,run_journal")
                    put("ordering", "Streaming source order; sort timestampMillis then eventId for display. Journal streamId/sequence is authoritative within each stream.")
                    put("consistency", "Database sources have independent frozen row boundaries. Journal observations are projected from the exact verified run-journal.jsonl in this capture, without reopening the live journal. A terminal parent with a RUNNING child requires lifecycle reconciliation; it is not proof of a stuck request.")
                },
                evidence = false
            )
            database.capture(room.id, "timeline", maximumCharacters, {
                authorized()
                sink.checkBudget()
            }, { row ->
                val event = DiagnosticTimeline.database(row, System.currentTimeMillis())
                if (event == null) sink.omit("TIMELINE_SOURCE_UNAVAILABLE") else sink.emit(event)
            }, { sink.omit(it) }, metadata = { sink.emit(it, evidence = false) }, timings = sink.phaseTimings)
            try {
                // One rollback boundary prevents a damaged captured journal from
                // contributing apparently valid timeline events before its final hash check.
                sink.logicalRecord {
                    val coverage = CapturedJournalTimeline.stream(
                        checkNotNull(sessionDirectory),
                        beforeRead = {
                            authorized()
                            sink.checkBudget()
                        },
                        consume = { row, evidence -> sink.emit(row, evidence, projected = true) },
                        omitted = { sink.omit(it) }
                    )
                    sink.emit(coverage, evidence = false, projected = true)
                }
            } catch (failure: CapturedJournalTimelineFailure) {
                sink.omit(failure.code)
            }
        }
        stages += DiagnosticCaptureStage("runtime_incidents", "runtime-incidents.jsonl", lowMemorySafe = true, emptyReason = "NO_RETAINED_RUNTIME_INCIDENTS") { sink ->
            val captured = LocalRuntimeIncidentHistory.capture()
            sink.emit(captured.metadata, evidence = false)
            if (captured.availability in setOf("UNAVAILABLE", "FAILED", "PARTIAL")) sink.omit("RUNTIME_INCIDENT_CAPTURE_${captured.availability}")
            captured.records.forEach { sink.emit(it) }
            dev.chungjungsoo.gptmobile.data.free.FreeProviderDiagnostics.snapshot(room.id).forEach { sink.emit(json.encodeToJsonElement(it)) }
        }
        stages += DiagnosticCaptureStage("causal_crashes", "causal-crash-envelopes.jsonl", critical = true, lowMemorySafe = true, emptyReason = "NO_RETAINED_CAUSAL_CRASH_ENVELOPES", eventOnly = true) { sink ->
            val envelopes = AppLogRecorder.causalCrashEnvelopes()
            sink.emit(
                buildJsonObject {
                    put("schemaVersion", 1)
                    put("scope", "Bounded redacted application crash envelopes from opted-in diagnostics. The last durable journal boundary supplies context, not causal attribution.")
                    put("retainedEpisodes", envelopes.size)
                    put("historyComplete", false)
                    put("virtualMachineFailureStackCapture", "NOT_ATTEMPTED_TO_PRESERVE_FATAL_TERMINATION")
                },
                evidence = false
            )
            envelopes.forEach { envelope ->
                sink.checkBudget()
                sink.emit(json.encodeToJsonElement(envelope))
            }
        }
        stages += DiagnosticCaptureStage("feature_settings", "feature-settings.jsonl", content = dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticStageContent.CONFIGURATION) { sink ->
            sink.emit(
                buildJsonObject {
                    put("diagnosticsCollection", features.diagnosticsCollection)
                    put("diagnosticsCollectionScope", "NETWORK_DIAGNOSTICS")
                    put("appLogCollection", AppLogRecorder.collectionState())
                    put("localAssistPolicy", json.encodeToJsonElement(features.localAssistPolicy))
                    put("configurationEvidence", "CURRENT_SNAPSHOT_NOT_EXECUTION_PROOF")
                    put("currentChatReasoningOverride", json.encodeToJsonElement(tools.reasoning ?: features.conversationReasoning[room.id]))
                    put(
                        "reasoningByProfile",
                        buildJsonObject {
                            profiles.filter { it.compatibleType == dev.chungjungsoo.gptmobile.data.model.ClientType.LLAMA }.forEach { profile ->
                                put(
                                    profile.uid,
                                    buildJsonObject {
                                        put("legacyEnabled", profile.reasoning)
                                        put("explicitMode", json.encodeToJsonElement(features.llamaReasoningModes[profile.uid]))
                                        put("resolvedPreference", dev.chungjungsoo.gptmobile.data.context.ReasoningPolicy.preference(profile.reasoning, features.llamaReasoningModes[profile.uid], tools.reasoning ?: features.conversationReasoning[room.id]).name)
                                        put("observedComputation", "NOT_MEASURED_BY_SETTINGS")
                                    }
                                )
                            }
                        }
                    )
                    put(
                        "engineeringGatewayByProfile",
                        buildJsonObject {
                            profiles.forEach { profile -> put(profile.uid, json.encodeToJsonElement(features.githubProfileOverrides[profile.uid]?.engineeringGatewayProfileUid)) }
                        }
                    )
                    put("scope", "Current diagnostic, local-assist, reasoning and explicit engineering-route settings. Accepted per-run policies are retained in runs.jsonl; observed routing and reasoning require invocation receipts. Unrelated preference histories are excluded.")
                },
                evidence = false
            )
        }
        val approvedStages = owner.captureStages(stages, BuildConfig.VERSION_CODE, forensicConsent != null) { AppLogRecorder.privateSessionActive }
        try {
            authorized()
            val session = resumed?.first
            if (session != null) sessionDirectory = File(workDirectory, "diagnostic-capture-checkpoints/$session")
            val result = session?.let { StagedDiagnosticCapture.pendingArchive(workDirectory, identity, it) }
                ?: StagedDiagnosticCapture.capture(workDirectory, identity, approvedStages, options, session)
            authorized()
            check(destinationDirectory.mkdirs() || destinationDirectory.isDirectory)
            val share = DiagnosticArchiveBundle.prepare(result, listOf(workDirectory, destinationDirectory), guard = ::authorized)
            val destination = File(destinationDirectory, share.file.name)
            val partial = File(destinationDirectory, "${destination.name}.partial")
            try {
                FileOutputStream(partial).use { output ->
                    share.file.inputStream().use { source -> source.copyTo(output, options.bufferBytes) }
                    output.fd.sync()
                }
                authorized()
                check(partial.renameTo(destination)) { "Unable to publish diagnostic archive" }
                publishedFile = destination
                if (transientCapture) result.file.delete() else StagedDiagnosticCapture.acknowledgeArchiveHandoff(workDirectory, result, retainArchive = true)
                share.copy(file = destination)
            } finally {
                partial.delete()
                if (share.file != result.file) share.file.delete()
            }
        } finally {
            redactionReuse?.clear()
            protectedReuse?.clear()
            logs.values.forEach { it.close() }
            // Ordinary coroutine cancellation retains checkpoints. A privacy/context
            // invalidation must also remove files created during the final clear race.
            val invalidation = runCatching { authorized() }.exceptionOrNull()
            if (invalidation != null) {
                publishedFile?.delete()
                sessionDirectory?.let { session ->
                    session.deleteRecursively()
                    workDirectory.listFiles().orEmpty().filter { it.isFile && session.name in it.name }.forEach { it.delete() }
                }
            }
            if (transientCapture) workDirectory.deleteRecursively()
            if (invalidation != null) throw invalidation
        }
    }
}
