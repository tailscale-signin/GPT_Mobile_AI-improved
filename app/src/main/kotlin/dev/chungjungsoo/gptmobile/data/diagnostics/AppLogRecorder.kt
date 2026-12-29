package dev.chungjungsoo.gptmobile.data.diagnostics

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Process
import dev.chungjungsoo.gptmobile.BuildConfig
import java.io.File
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal val diagnosticProcessSessionId = java.util.UUID.randomUUID().toString()

data class AppLogEntry(val time: Long, val level: String, val tag: String, val message: String, val eventId: String = java.util.UUID.randomUUID().toString(), val monotonicNanos: Long = System.nanoTime(), val bootMillis: Long? = runCatching { android.os.SystemClock.elapsedRealtime() }.getOrNull(), val processId: Int = runCatching { Process.myPid() }.getOrDefault(-1), val processName: String? = runCatching { Application.getProcessName() }.getOrNull(), val processSessionId: String = diagnosticProcessSessionId) {
    fun line(): String {
        val identity = eventId.take(64)
        val prefix = "${Instant.ofEpochMilli(time)} ${level.take(1)}/${tag.take(64)}: eventId=$identity · monoNs=$monotonicNanos · bootMs=${bootMillis ?: "unknown"} · processId=$processId · processName=${processName?.take(256) ?: "unknown"} · processSessionId=${processSessionId.take(64)} · "
        return boundedDiagnosticRecord(prefix, identity, message)
    }
}

/** Opt-in app logs. The gateway bridge receives allowlisted event metadata, never raw messages or HTTP bodies. */
object AppLogRecorder {
    private const val QUEUE_RECORD_LIMIT = 512
    private const val RECENT_ENTRY_LIMIT = 2000
    private const val RECENT_CHARACTER_LIMIT = 256 * 1024
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val droppedRecords = java.util.concurrent.atomic.AtomicLong()
    private val droppedCriticalRecords = java.util.concurrent.atomic.AtomicLong()
    internal val droppedCount: Long get() = droppedRecords.get()
    internal val droppedCriticalCount: Long get() = droppedCriticalRecords.get()
    private val captureEpoch = java.util.concurrent.atomic.AtomicLong()
    private val preferenceRevision = java.util.concurrent.atomic.AtomicLong()

    @Volatile private var collectionChangedAt = System.currentTimeMillis()

    @Volatile private var collectionChangeReason = "PROCESS_DEFAULT"

    @Synchronized internal fun collectionState(): kotlinx.serialization.json.JsonObject = kotlinx.serialization.json.buildJsonObject {
        put("configured", kotlinx.serialization.json.JsonPrimitive(mutableEnabled.value))
        put("active", kotlinx.serialization.json.JsonPrimitive(mutableEnabled.value && !privateSessionActive && app != null))
        put("privateSession", kotlinx.serialization.json.JsonPrimitive(privateSessionActive))
        put("androidLogState", kotlinx.serialization.json.JsonPrimitive(readerState.value.name))
        put("droppedRecords", kotlinx.serialization.json.JsonPrimitive(droppedCount))
        put("droppedCriticalRecords", kotlinx.serialization.json.JsonPrimitive(droppedCriticalCount))
        put("changedAtMillis", kotlinx.serialization.json.JsonPrimitive(collectionChangedAt))
        put("changeReason", kotlinx.serialization.json.JsonPrimitive(collectionChangeReason))
        put("scope", kotlinx.serialization.json.JsonPrimitive("APP_LOG_RECORDER_SEPARATE_FROM_NETWORK_DIAGNOSTICS"))
    }
    private val preferenceWriteLock = Any()
    private val queue = BoundedDiagnosticPendingQueue<Pair<Long, AppLogEntry>>(maximumRecords = QUEUE_RECORD_LIMIT) { critical ->
        droppedRecords.incrementAndGet()
        if (critical) droppedCriticalRecords.incrementAndGet()
    }
    private val mutableEnabled = MutableStateFlow(false)
    private val mutableEntries = MutableStateFlow<List<AppLogEntry>>(emptyList())
    private val mutableError = MutableStateFlow<String?>(null)
    val enabled = mutableEnabled.asStateFlow()
    val entries = mutableEntries.asStateFlow()
    val error = mutableError.asStateFlow()

    @Volatile private var app: Context? = null

    @Volatile private var crashEnvelopes: CausalCrashEnvelopeStore? = null

    internal fun causalCrashEnvelopes(): List<CausalCrashEnvelope> = if (privateSessionActive) emptyList() else crashEnvelopes?.read().orEmpty()
    internal fun clearCausalCrashEnvelopes() = crashEnvelopes?.clear()
    private val androidReader = AndroidLogReader(
        scope,
        open = { ProcessBuilder(androidLogCommand(Process.myPid())).start() },
        permitted = ::operationCaptureCurrent
    ) { epoch, line ->
        if (!isKnownAndroidDiagnosticNoise(line)) {
            val level = line.firstOrNull()?.takeIf { it in "VDIWEF" }?.toString() ?: "I"
            recordCaptured(epoch, androidDiagnosticSource(line), line, level)
        }
    }
    internal val readerState = androidReader.state

    private fun refreshReader(): Boolean =
        androidReader.update(operationCaptureEpoch()?.takeIf { app != null }, mutableEnabled.value && privateSessionActive)

    private val fileLock = Any()

    // UI publication must never wait for a log-file write or fsync.
    private val recentLock = Any()
    private val exportLock = Any()
    private var pendingClears = 0

    @Synchronized internal fun retainedShareEpoch(): Long? =
        captureEpoch.get().takeIf { !privateSessionActive && pendingClears == 0 }
    private val recent = ArrayDeque<AppLogEntry>()
    private var recentCharacters = 0
    private val coalescer = DiagnosticCoalescer()
    private val privateSessions = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    internal val privateSessionActive: Boolean get() = privateSessions.isNotEmpty()

    @Synchronized fun setPrivateSession(owner: String, active: Boolean) {
        if (active) {
            privateSessions.add(owner)
            dev.chungjungsoo.gptmobile.presentation.ui.chat.clearChatRenderingCaches()
            dev.chungjungsoo.gptmobile.data.network.gateway.GatewayClientDiagnostics.pause()
            captureEpoch.incrementAndGet()
            CombinedOperationTrace.clearFrameHistory()
            FrameTimingRecorder.clearRunHistory()
            refreshReader()
            queue.clear()
            coalescer.clear()
            dev.chungjungsoo.gptmobile.data.agent.ToolCatalogDiagnostics.clear()
        } else {
            if (privateSessions.remove(owner) && privateSessions.isEmpty()) {
                // An admission can race entry after checking the enabled flag.
                // An identity read inside privacy must not survive its exit.
                captureEpoch.incrementAndGet()
                refreshReader()
            }
        }
        RunDiagnostics.journal?.privateSession = privateSessions.isNotEmpty()
        IssueReportIncidents.privacyChanged(privateSessionActive)
    }

    @Synchronized fun initialize(application: Application) {
        if (app != null) return
        app = application.applicationContext
        crashEnvelopes = CausalCrashEnvelopeStore(File(application.noBackupFilesDir, "causal-crash-envelopes"))
        LocalRuntimeIncidentHistory.initialize(application)
        RunDiagnostics.journal = RunDiagnosticJournal(
            dev.chungjungsoo.gptmobile.data.security.AndroidSecretVault(application, "gptmobile-diagnostic-metadata-v1", "run_diagnostics_v1"),
            scope
        )
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        if (previousHandler != null) {
            val emergency = DiagnosticFatalFailureHandler(previousHandler, report = { thread, failure ->
                val episodeId = java.util.UUID.randomUUID().toString()
                val epoch = captureEpoch.get()
                val envelope = if (!privateSessionActive && (LocalDiagnosticsPolicy.enabled || mutableEnabled.value)) {
                    captureIssueReport {
                        CausalCrashEnvelope.capture(episodeId, diagnosticProcessSessionId, Process.myPid(), System.currentTimeMillis(), BuildConfig.APP_COMMIT, failure, thread.name, RunDiagnostics.journal?.durableCrashBoundary())
                    }
                } else {
                    null
                }
                if (envelope != null && epoch == captureEpoch.get() && !privateSessionActive && (LocalDiagnosticsPolicy.enabled || mutableEnabled.value)) {
                    try {
                        crashEnvelopes?.write(envelope)
                    } catch (_: Exception) {
                        // The bounded ring and issue report remain independent fallback sinks.
                    }
                }
                captureIssueReport { IssueReportIncidents.crash(failure, episodeId) }
                // Keep sanitized method frames, including framework-only failures, even
                // when the async queue cannot drain. Only fixed safe message templates survive.
                captureIssueReport {
                    val summary = envelope?.stackSummary ?: crashDiagnosticSummary(failure, if (thread.name == "main") "main" else "worker")
                    checkpoint("AppCrash", summary.replaceFirst("\n", " · incidentId=$episodeId · causalEnvelopeFingerprint=${envelope?.fingerprint ?: "unavailable"}\n"), level = "F")
                }
            }, emergency = { IntelligenceMemoryPressure.enterDiagnosticEmergency() })
            Thread.setDefaultUncaughtExceptionHandler(emergency)
        }
        scope.launch {
            var publication: Job? = null
            while (isActive) {
                queue.awaitRecords()
                val retained = synchronized(fileLock) {
                    if (!mutableEnabled.value || privateSessions.isNotEmpty()) {
                        queue.clear()
                        return@synchronized null
                    }
                    // Dequeue and persist exactly one bounded record atomically
                    // with respect to export. The next capture sees it either in
                    // the queue or on disk, without waiting for a 64-record fsync burst.
                    val pending = queue.poll() ?: return@synchronized null
                    if (pending.first != captureEpoch.get()) return@synchronized null
                    val persisted = persistDiagnosticEntry(pending.second, persist = ::persistEntry)
                    if (persisted == null) {
                        droppedRecords.incrementAndGet()
                        if (criticalDiagnosticRecord(pending.second.tag, pending.second.message, pending.second.level)) droppedCriticalRecords.incrementAndGet()
                        return@synchronized null
                    }
                    pending.first to persisted
                }
                if (retained != null) {
                    val (epoch, event) = retained
                    if (operationCaptureCurrent(epoch)) dev.chungjungsoo.gptmobile.data.network.gateway.GatewayClientDiagnostics.appEvent(event)
                    synchronized(recentLock) {
                        if (operationCaptureCurrent(epoch)) retainRecent(event)
                    }
                    if (publication?.isActive != true) {
                        publication = scope.launch {
                            kotlinx.coroutines.delay(250)
                            synchronized(recentLock) {
                                mutableEntries.value = if (mutableEnabled.value && privateSessions.isEmpty()) recent.toList() else emptyList()
                            }
                        }
                    }
                }
                // Drain persistence continuously. Delaying the consumer caused dropped
                // records during bursts; only UI publication is throttled above.
            }
        }
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = event(activity, "created")
            override fun onActivityStarted(activity: Activity) = event(activity, "started")
            override fun onActivityResumed(activity: Activity) {
                event(activity, "resumed")
                FrameTimingRecorder.start(activity)
            }
            override fun onActivityPaused(activity: Activity) {
                FrameTimingRecorder.stop(activity)
                event(activity, "paused")
            }
            override fun onActivityStopped(activity: Activity) = event(activity, "stopped")
            override fun onActivityDestroyed(activity: Activity) {
                FrameTimingRecorder.stop(activity)
                event(activity, "destroyed")
            }
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            private fun event(activity: Activity, state: String) = record("Lifecycle", "${activity.javaClass.simpleName} $state")
        })
        val startupPreferenceRevision = preferenceRevision.get()
        scope.launch {
            // Context directory getters may touch disk even when constructing a File.
            // Prepare these locations on IO before enabling the existing capture gate.
            val storage = application.noBackupFilesDir
            dev.chungjungsoo.gptmobile.data.network.gateway.GatewayClientDiagnostics.initialize(File(storage, "gateway-diagnostics"))
            dev.chungjungsoo.gptmobile.data.localmodel.PackageDigest.configureReceiptDirectory(File(storage, "model-verification"))
            dev.chungjungsoo.gptmobile.data.localmodel.GgufImportAdapter.configureMetadataCache(File(storage, "gguf-metadata"))
            val retainedTracking = trackingPreference(application.getSharedPreferences("app_diagnostics", Context.MODE_PRIVATE).all)
            restoreTrackingPreference(startupPreferenceRevision, retainedTracking)
        }
    }

    /** A delayed startup read must not override a newer explicit tracking choice. */
    @Synchronized internal fun restoreTrackingPreference(revision: Long, value: Boolean): Boolean {
        if (preferenceRevision.get() != revision) return false
        setEnabled(value)
        collectionChangeReason = "RESTORED_PREFERENCE"
        operationCaptureEpoch()?.let { recordCaptured(it, "Application", "Started process ${Process.myPid()}") }
        return true
    }

    @Synchronized fun setEnabled(value: Boolean) {
        collectionChangedAt = System.currentTimeMillis()
        collectionChangeReason = "EXPLICIT_APP_LOG_SETTING"
        // Diagnostic-only work has an epoch even while tracking is off. Starting
        // a capture must not import an exchange that belonged to that earlier mode.
        if (value && !mutableEnabled.value) captureEpoch.incrementAndGet()
        mutableEnabled.value = value
        RunDiagnostics.journal?.enabled = value
        FrameTimingRecorder.refresh()
        val revision = preferenceRevision.incrementAndGet()
        val owner = app
        scope.launch {
            synchronized(preferenceWriteLock) {
                if (preferenceRevision.get() == revision) {
                    owner?.getSharedPreferences("app_diagnostics", Context.MODE_PRIVATE)?.edit()?.putBoolean("tracking", value)?.apply()
                }
            }
        }
        if (!value) {
            captureEpoch.incrementAndGet()
            refreshReader()
            CombinedOperationTrace.clearFrameHistory()
            FrameTimingRecorder.clearRunHistory()
            queue.clear()
            coalescer.clear()
            dev.chungjungsoo.gptmobile.data.agent.ToolCatalogDiagnostics.clear()
            return
        }
        if (!refreshReader()) return
        mutableError.value = null
        val epoch = captureEpoch.get()
        record("Diagnostics", "Log tracking enabled")
        // Read historical ANR stacks only on IO, never while constructing the UI.
        scope.launch { captureHistoricalAnrSummaries(epoch) }
        scope.launch {
            checkpoint("Application", "version=${BuildConfig.VERSION_NAME} · versionCode=${BuildConfig.VERSION_CODE} · package=${BuildConfig.APPLICATION_ID} · appCommit=${BuildConfig.APP_COMMIT} · variant=${BuildConfig.BUILD_TYPE} · droppedRecords=${droppedRecords.get()} · vendor_log_available=false · process=${Process.myPid()}", epoch = epoch)
            checkpoint("AndroidBuild", androidBuildDiagnostic(), epoch = epoch)
        }
    }

    internal fun operationCaptureEpoch(): Long? {
        val epoch = captureEpoch.get()
        return epoch.takeIf { mutableEnabled.value && privateSessions.isEmpty() }
    }

    internal fun operationCaptureCurrent(epoch: Long): Boolean = mutableEnabled.value && privateSessions.isEmpty() && epoch == captureEpoch.get()

    /** Also fences diagnostic-only mirrors across privacy and tracking transitions. */
    @Synchronized internal fun diagnosticCaptureEpoch(): Long = captureEpoch.get()

    /** Check ownership and publish under the same monitor as privacy/tracking changes. */
    @Synchronized internal fun recordCapturedOrMirror(epoch: Long, tag: String, message: String, mirror: ((String) -> Unit)? = null) {
        if (privateSessionActive || epoch != captureEpoch.get()) return
        if (mutableEnabled.value) {
            recordCaptured(epoch, tag, message)
        } else {
            recordWithinBudget("I") { mirror?.invoke(diagnosticMessageForStorage(message, tag)) }
        }
    }

    /** Preserve same-capture issue evidence even when app tracking is off. */
    @Synchronized internal fun recordCapturedEvent(epoch: Long, tag: String, eventName: String, fields: Map<String, Any?>, level: String = "I") {
        if (privateSessionActive || epoch != captureEpoch.get()) return
        recordEvent(tag, eventName, fields, level)
    }

    fun record(tag: String, message: String, level: String = "I") = record(tag, message, level, null)

    fun record(tag: String, message: String, level: String, reportCode: String?, reportError: Throwable? = null, reportFields: Map<String, Any?> = emptyMap(), reportSource: String? = null) {
        val epoch = captureEpoch.get()
        recordCaptured(epoch, tag, message, level)
        if (!privateSessionActive) {
            recordWithinBudget(level) {
                captureIssueReport {
                    IssueReportIncidents.log(tag, level, mutableEnabled.value, reportCode, reportError, reportFields, reportSource)
                }
            }
        }
    }

    /** A long-running producer cannot publish old capture data after clear or a privacy transition. */
    internal fun recordCaptured(epoch: Long, tag: String, message: String, level: String = "I") {
        if (!operationCaptureCurrent(epoch)) return
        val critical = criticalDiagnosticRecord(tag, message, level)
        recordWithinBudget(
            level,
            critical,
            if (critical) {
                { reason ->
                    if (operationCaptureCurrent(epoch)) {
                        enqueueCaptured(epoch, listOf(Triple(tag.take(64), DiagnosticEventEnvelope.criticalMetadata(tag, message, reason), level)))
                        true
                    } else {
                        false
                    }
                }
            } else {
                null
            }
        ) {
            val sanitized = diagnosticMessageForStorage(message, tag)
            val safe = if (critical && (sanitized.startsWith(DiagnosticProcessingBudget.OMITTED) || sanitized.startsWith("[oversized diagnostic message omitted]"))) {
                val reason = DiagnosticProcessingBudget.Reason.entries.firstOrNull { sanitized.contains("diagnosticOmissionReason=${it.name}") } ?: DiagnosticProcessingBudget.Reason.INPUT_CHARACTERS
                DiagnosticEventEnvelope.criticalMetadata(tag, message, reason)
            } else {
                sanitized
            }
            enqueueCaptured(epoch, coalescer.accept(tag.take(64), safe, level, epoch))
        }
    }

    /** Parsing and coalescing cannot import metadata from an earlier or private capture. */
    @Synchronized internal fun recordParsedMetadata(epoch: Long, observation: ParsedMetadataObservation) {
        if (!operationCaptureCurrent(epoch)) return
        recordWithinBudget("I") { enqueueCaptured(epoch, coalescer.acceptMetadata(epoch, observation)) }
    }

    private fun recordWithinBudget(level: String, critical: Boolean = false, fallback: ((DiagnosticProcessingBudget.Reason) -> Boolean)? = null, action: () -> Unit) {
        // Preserve the recorder reserve and loss counters with one processing owner.
        // Do not use DiagnosticRecordingBudget.attempt as an OOM-swallowing fallback:
        // a fatal allocator failure must reach the platform handler without retry.
        var reason = DiagnosticProcessingBudget.Reason.SERIALIZATION_UNAVAILABLE
        val recorded = DiagnosticProcessingBudget.admission.observed({ rejected, _ -> reason = rejected }) { allowance ->
            if (!DiagnosticRecordingBudget.permits(DiagnosticRecordingBudget.headroomBytes())) {
                allowance.reject(DiagnosticProcessingBudget.Reason.RECORDING_RESERVE)
                return@observed null
            }
            if (allowance.constrained && fallback != null) {
                allowance.reject(DiagnosticProcessingBudget.Reason.PRESSURE_CONSTRAINED)
                return@observed null
            }
            action()
            true
        } == true
        if (!recorded) {
            // One fixed-size metadata projection can use the reserved queue lane.
            // Emergency pressure, recording reserve, fatal errors and cancellation never retry.
            if (fallback != null && reason !in setOf(DiagnosticProcessingBudget.Reason.PRESSURE_EMERGENCY, DiagnosticProcessingBudget.Reason.RECORDING_RESERVE)) {
                val retained = DiagnosticProcessingBudget.criticalMetadataAdmission.optional {
                    DiagnosticRecordingBudget.permits(DiagnosticRecordingBudget.headroomBytes()) && fallback(reason)
                } == true
                if (retained) return
            }
            droppedRecords.incrementAndGet()
            if (critical || level == "E" || level == "F") droppedCriticalRecords.incrementAndGet()
        }
    }

    private fun enqueueCaptured(epoch: Long, records: List<Triple<String, String, String>>) {
        records.forEach { (eventTag, eventMessage, eventLevel) ->
            if (!operationCaptureCurrent(epoch)) return@forEach
            val entry = AppLogEntry(System.currentTimeMillis(), eventLevel.take(1), eventTag, eventMessage)
            val characters = entry.message.length + entry.tag.length + entry.level.length + entry.processName.orEmpty().length + 256
            queue.offer(epoch to entry, characters, criticalDiagnosticRecord(entry.tag, entry.message, entry.level))
        }
    }

    /** Typed metadata follows the same opt-in, privacy, bounded-queue and durable export path. */
    fun recordEvent(tag: String, eventName: String, fields: Map<String, Any?>, level: String = "I") {
        val epoch = captureEpoch.get()
        if (privateSessionActive) return
        val critical = criticalDiagnosticRecord(tag, eventName, level)
        recordWithinBudget(
            level,
            critical,
            if (critical) {
                { reason ->
                    if (operationCaptureCurrent(epoch)) {
                        enqueueCaptured(epoch, listOf(Triple(tag.take(64), DiagnosticEventEnvelope.criticalEvent(eventName, fields, reason), level)))
                        true
                    } else {
                        false
                    }
                }
            } else {
                null
            }
        ) {
            if (operationCaptureCurrent(epoch)) {
                // The typed emitter already sanitized every value inside this same allowance.
                val message = structuredDiagnosticEventMessage(eventName, fields)
                val safe = if (critical && message == DiagnosticProcessingBudget.OMITTED_EVENT) DiagnosticEventEnvelope.criticalEvent(eventName, fields, DiagnosticProcessingBudget.Reason.SERIALIZATION_UNAVAILABLE) else message
                enqueueCaptured(epoch, coalescer.accept(tag.take(64), safe, level, epoch))
            }
            captureIssueReport {
                IssueReportIncidents.log(tag, level, mutableEnabled.value, IssueReportCodes.fromFields(fields), fields = fields)
            }
        }
    }

    /** IO-thread startup markers survive an abort before the async log queue drains. */
    internal fun checkpoint(tag: String, message: String, level: String = "I", epoch: Long = captureEpoch.get()) {
        if (!operationCaptureCurrent(epoch)) return
        recordWithinBudget(level) { checkpointAdmitted(tag, message, level, epoch) }
    }

    private fun checkpointAdmitted(tag: String, message: String, level: String, epoch: Long) {
        val entry = AppLogEntry(System.currentTimeMillis(), level, tag.take(64), diagnosticMessageForStorage(message, tag))
        synchronized(fileLock) {
            if (!mutableEnabled.value || privateSessions.isNotEmpty() || epoch != captureEpoch.get()) return
            synchronized(recentLock) {
                retainRecent(entry)
                mutableEntries.value = recent.toList()
            }
            dev.chungjungsoo.gptmobile.data.network.gateway.GatewayClientDiagnostics.appEvent(entry)
            try {
                val line = entry.line()
                appendCritical(line)
                append(line, durable = true)
            } catch (failure: Exception) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                mutableError.value = "Unable to save logs. Check available storage."
            }
        }
    }

    fun clear() {
        IssueReportIncidents.clearRecent()
        // A share may already hold exportLock. Revoke it on tap, then keep new
        // shares out until every queued clear has finished its disk work.
        synchronized(this) {
            pendingClears++
            captureEpoch.incrementAndGet()
        }
        scope.launch {
            try {
                clearRetainedCapture()
            } finally {
                synchronized(this@AppLogRecorder) {
                    pendingClears--
                    if (pendingClears == 0) refreshReader()
                }
            }
        }
    }

    private suspend fun clearRetainedCapture() {
        clearCausalCrashEnvelopes()
        app?.let(DiagnosticCaptureStorage::clear)
        RunDiagnostics.journal?.clear()
        dev.chungjungsoo.gptmobile.data.free.FreeProviderDiagnostics.clear()
        dev.chungjungsoo.gptmobile.data.network.gateway.GatewayClientDiagnostics.clear()
        synchronized(exportLock) {
            synchronized(fileLock) {
                // Invalidate producers that began sanitizing a record before this clear.
                captureEpoch.incrementAndGet()
                CombinedOperationTrace.clearFrameHistory()
                FrameTimingRecorder.clearRunHistory()
                queue.clear()
                synchronized(recentLock) {
                    recent.clear()
                    recentCharacters = 0
                    mutableEntries.value = emptyList()
                }
                coalescer.clear()
                dev.chungjungsoo.gptmobile.data.agent.ToolCatalogDiagnostics.clear()
                droppedRecords.set(0)
                droppedCriticalRecords.set(0)
                runCatching {
                    directory()?.listFiles()?.forEach { it.delete() }
                    app?.let { File(it.cacheDir, "diagnostics").listFiles()?.forEach { file -> file.deleteRecursively() } }
                }
            }
        }
    }

    /** IO only. Copies bounded, immutable files; callers own and close the returned snapshot. */
    fun captureForExport(directory: File, reducedMemory: Boolean = false): DiagnosticLogSnapshot = synchronized(exportLock) {
        val initial = logCounterSnapshot()
        val owner = app
        if (owner == null || initial.privateSession) {
            return@synchronized DiagnosticLogSnapshot(
                emptyList(),
                initial.observedAtMillis,
                initial.enabled,
                initial.dropped,
                if (owner == null) "NOT_INITIALIZED" else "PRIVATE_SESSION",
                droppedCriticalRecords = initial.droppedCritical,
                captureEpoch = initial.epoch
            )
        }
        check(directory.mkdirs() || directory.isDirectory)
        val snapshotDirectory = File(directory, "log-snapshot-${java.util.UUID.randomUUID()}")
        check(snapshotDirectory.mkdir())
        val opened = mutableListOf<DiagnosticLogFiles.FrozenSource>()
        try {
            val failures = mutableMapOf<String, String>()
            val boundary = synchronized(fileLock) {
                val epoch = captureEpoch.get()
                val enabled = mutableEnabled.value
                if (privateSessions.isNotEmpty()) {
                    return@synchronized LogCaptureBoundary(epoch, enabled, droppedRecords.get(), droppedCriticalRecords.get(), emptyList())
                }
                // Flush only coalesced metadata into the existing bounded queue. The
                // writer keeps ownership of those records; export never fsyncs it.
                if (enabled) {
                    coalescer.drain(epoch).forEach { (tag, message, level) ->
                        val entry = AppLogEntry(System.currentTimeMillis(), level, tag, message)
                        queue.offer(epoch to entry, message.length + tag.length + 256, criticalDiagnosticRecord(tag, message, level))
                    }
                }
                listOf("critical-previous.log", "critical.log", "previous.log", "current.log").forEach { name ->
                    val source = File(owner.filesDir, "diagnostics/$name")
                    if (source.isFile) {
                        try {
                            opened += DiagnosticLogFiles.freeze(source)
                        } catch (_: java.io.IOException) {
                            failures[name] = "SOURCE_READ_FAILED"
                        }
                    }
                }
                LogCaptureBoundary(epoch, enabled, droppedRecords.get(), droppedCriticalRecords.get(), queue.snapshot().filter { it.first == epoch }.map { it.second })
            }
            fun requireCurrentCapture() {
                check(boundary.epoch == captureEpoch.get() && privateSessions.isEmpty()) { "DIAGNOSTIC_CAPTURE_REVOKED" }
            }
            requireCurrentCapture()
            val sources = opened.mapNotNull { source ->
                requireCurrentCapture()
                val target = File(snapshotDirectory, source.name)
                val limit = when {
                    source.name.startsWith("critical") -> DiagnosticLogFiles.CRITICAL_FILE_BYTES
                    reducedMemory -> DiagnosticLogFiles.REDUCED_RECENT_FILE_BYTES
                    else -> DiagnosticLogFiles.RECENT_FILE_BYTES
                }
                try {
                    DiagnosticLogFiles.copyTail(source, target, limit)
                } catch (_: java.io.IOException) {
                    target.delete()
                    failures[source.name] = "SOURCE_READ_FAILED"
                    null
                }
            }.toMutableList()
            // Pending records were frozen with the disk lengths. Later appends
            // cannot enter those prefixes, so adding them here neither loses nor
            // duplicates the live writer's queued work.
            for (critical in listOf(true, false)) {
                val pending = boundary.pending.filter { !critical || criticalDiagnosticRecord(it.tag, it.message, it.level) }
                if (pending.isEmpty()) continue
                requireCurrentCapture()
                val name = if (critical) "critical.log" else "current.log"
                val index = sources.indexOfFirst { it.name == name }
                val previous = sources.getOrNull(index)
                val target = File(snapshotDirectory, name)
                try {
                    var records = 0L
                    java.io.FileOutputStream(target, true).bufferedWriter(Charsets.UTF_8).use { writer ->
                        pending.forEach { entry ->
                            requireCurrentCapture()
                            entry.line().lineSequence().forEach { line ->
                                writer.append(redactLogMessage(line)).append('\n')
                                records++
                            }
                        }
                    }
                    val updated = DiagnosticLogSource(name, target, (previous?.recordCount ?: 0) + records, target.length(), previous?.skippedSourceBytes ?: 0, previous?.truncatedRecords ?: 0)
                    if (index < 0) sources += updated else sources[index] = updated
                } catch (_: java.io.IOException) {
                    target.delete()
                    if (index >= 0) sources.removeAt(index)
                    failures["pending-records"] = "SOURCE_WRITE_FAILED"
                }
            }
            requireCurrentCapture()
            val omission = when {
                sources.any { it.recordCount > 0 } -> null
                failures.isNotEmpty() -> failures.values.first()
                !boundary.enabled -> "TRACKING_DISABLED_NO_RETAINED_LOGS"
                else -> "NO_RETAINED_LOGS"
            }
            DiagnosticLogSnapshot(sources, boundary.capturedAtMillis, boundary.enabled, boundary.dropped, omission, failures, snapshotDirectory, droppedCriticalRecords = boundary.droppedCritical, captureEpoch = boundary.epoch)
        } catch (failure: Throwable) {
            snapshotDirectory.deleteRecursively()
            throw failure
        } finally {
            opened.forEach { runCatching { it.close() } }
        }
    }

    private data class LogCaptureBoundary(val epoch: Long, val enabled: Boolean, val dropped: Long, val droppedCritical: Long, val pending: List<AppLogEntry>, val capturedAtMillis: Long = System.currentTimeMillis())

    private data class LogCounterSnapshot(val epoch: Long, val enabled: Boolean, val privateSession: Boolean, val dropped: Long, val droppedCritical: Long, val observedAtMillis: Long)

    /** Export holds exportLock; these monitors also fence clear resets and privacy/tracking epochs. */
    @Synchronized private fun logCounterSnapshot(): LogCounterSnapshot = synchronized(fileLock) {
        LogCounterSnapshot(captureEpoch.get(), mutableEnabled.value, privateSessions.isNotEmpty(), droppedRecords.get(), droppedCriticalRecords.get(), System.currentTimeMillis())
    }

    /** Only one app-log conversion runs at a time; histories remain on disk throughout. */
    suspend fun export(structured: Boolean = false): File? = DiagnosticExportGate.run {
        synchronized(exportLock) {
            val context = app ?: return@synchronized null
            if (privateSessions.isNotEmpty()) return@synchronized null
            val folder = File(context.cacheDir, "diagnostics").also { it.mkdirs() }
            // Independent exports cannot overwrite a file still being shared/read.
            val target = File.createTempFile("app-diagnostics-", if (structured) ".jsonl" else ".log", folder)
            try {
                captureForExport(folder).use { snapshot ->
                    val exportCounters = logCounterSnapshot()
                    check(!exportCounters.privateSession && snapshot.captureEpoch == exportCounters.epoch) { "DIAGNOSTIC_CAPTURE_REVOKED" }
                    val exportedAt = exportCounters.observedAtMillis
                    val exportDropped = exportCounters.dropped
                    val snapshotMetadata = if (structured) diagnosticSnapshotMetadata(snapshot, exportedAt, exportCounters.epoch, exportDropped, exportCounters.droppedCritical) else null
                    val incidents = DiagnosticIncidentTracker()
                    if (structured) {
                        snapshot.sources.forEach { source ->
                            val cursor = DiagnosticCaptureCursor(source.name) { true }
                            source.file.bufferedReader().useLines { lines ->
                                lines.forEachIndexed { index, line ->
                                    val record = cursor.accept(line, index)
                                    incidents.index(line, record.identity, record.parent)
                                }
                            }
                        }
                        incidents.finishIndex()
                    }
                    val duplicateReferences = DiagnosticExportDeduplicator()
                    val nativeVoiceBreadcrumbs = NativeVoiceBreadcrumbIndex()
                    snapshot.sources.forEach { source ->
                        runCatching {
                            source.file.bufferedReader().useLines { lines -> lines.forEach(nativeVoiceBreadcrumbs::observe) }
                        }
                    }
                    target.bufferedWriter().use { output ->
                        val summary = if (structured) DiagnosticExportSummary(incidentCorrelationLimited = incidents.correlationLimited) else null
                        snapshotMetadata?.let { summary?.snapshot(it, snapshot.droppedRecords, snapshot.droppedCriticalRecords, snapshot.sourceFailures.size) }
                        fun writeLine(line: String) {
                            summary?.accept(line)
                            output.appendLine(line)
                        }
                        if (structured) writeLine(structuredDiagnosticLine("${Instant.ofEpochMilli(exportedAt)} I/Export: version=${BuildConfig.VERSION_NAME} · build=${BuildConfig.VERSION_CODE} · package=${BuildConfig.APPLICATION_ID} · appCommit=${BuildConfig.APP_COMMIT} · variant=${BuildConfig.BUILD_TYPE} · captureDroppedRecords=${snapshot.droppedRecords} · exportDroppedRecords=$exportDropped · vendor_log_available=false · process=${Process.myPid()}"))
                        snapshotMetadata?.let { writeLine(it.toString()) }
                        val buildMetadata = "${Instant.now()} I/AndroidBuild: ${androidBuildDiagnostic()}"
                        writeLine(if (structured) structuredDiagnosticLine(buildMetadata) else buildMetadata)
                        historicalExitMetadata(context, nativeVoiceBreadcrumbs).forEach { line ->
                            writeLine(if (structured) structuredDiagnosticLine(line, "android_exit_history", exportedAtMillis = exportedAt) else line)
                        }
                        val logAvailability = "${Instant.ofEpochMilli(snapshot.capturedAtMillis)} I/DiagnosticLogCapture: retainedRecords=${snapshot.recordCount} · retainedBytes=${snapshot.byteCount} · trackingEnabled=${snapshot.trackingEnabled} · omissionReason=${snapshot.omissionReason ?: "none"} · sourceFailures=${snapshot.sourceFailures.size} · droppedRecords=${snapshot.droppedRecords} · droppedCriticalRecords=${snapshot.droppedCriticalRecords} · duplicateTracking=BOUNDED_WINDOW"
                        writeLine(if (structured) structuredDiagnosticLine(logAvailability) else logAvailability)
                        val seen = BoundedDiagnosticIdentityWindow()
                        dev.chungjungsoo.gptmobile.data.free.FreeProviderDiagnostics.snapshot().forEach { failure ->
                            val line = providerFailureLine(failure)
                            val identity = diagnosticEventIdentity(line)
                            val association = incidents.accept(line, identity, null)
                            writeLine(if (structured) structuredDiagnosticLine(line, "provider_failure", duplicate = !seen.add(identity), captureIdentity = identity, incidentId = association.id, incidentRoot = association.first, exportedAtMillis = exportedAt, incidentOutcome = association.outcome) else line)
                        }
                        LocalRuntimeIncidentHistory.snapshot().forEach { incident ->
                            val line = runtimeIncidentLine(incident)
                            val identity = diagnosticEventIdentity(line)
                            val association = incidents.accept(line, identity, null)
                            writeLine(if (structured) structuredDiagnosticLine(line, "runtime_incident_history", duplicate = !seen.add(identity), captureIdentity = identity, incidentId = association.id, incidentRoot = association.first, exportedAtMillis = exportedAt, incidentOutcome = association.outcome) else line)
                        }
                        snapshot.sources.forEach { sourceFile ->
                            val source = sourceFile.name
                            val cursor = DiagnosticCaptureCursor(source, seen::add)
                            sourceFile.file.bufferedReader().useLines { lines ->
                                lines.forEachIndexed { index, line ->
                                    val record = cursor.accept(line, index)
                                    val incident = incidents.accept(line, record.identity, record.parent)
                                    if (structured) {
                                        val duplicate = duplicateReferences.accept(line, record.identity, source, index)
                                        duplicate.batch?.let(::writeLine)
                                        if (duplicate.duplicate) return@forEachIndexed
                                    }
                                    writeLine(if (structured) structuredDiagnosticLine(line, source, record.duplicate, record.parent, record.sequence, record.identity, incident.id, incident.first, exportedAtMillis = exportedAt, incidentOutcome = incident.outcome, sourceLine = index + 1L) else line)
                                }
                            }
                        }
                        if (structured) duplicateReferences.flush()?.let(::writeLine)
                        if (seen.evictedRecords > 0) {
                            val limits = "${Instant.ofEpochMilli(exportedAt)} I/DiagnosticLogCapture: duplicateTracking=BOUNDED_WINDOW · identitiesEvicted=${seen.evictedRecords}"
                            writeLine(if (structured) structuredDiagnosticLine(limits) else limits)
                        }
                        summary?.line(snapshot.recordCount)?.let(output::appendLine)
                    }
                }
                target
            } catch (failure: Throwable) {
                target.delete()
                throw failure
            }
        }
    }

    private fun androidBuildDiagnostic(): String {
        fun field(value: String) = value.replace(Regex("[^A-Za-z0-9._:/ -]"), "_").take(256)
        return "manufacturer=${field(android.os.Build.MANUFACTURER)} · model=${field(android.os.Build.MODEL)} · sdk=${android.os.Build.VERSION.SDK_INT} · androidRelease=${field(android.os.Build.VERSION.RELEASE)} · buildId=${field(android.os.Build.ID)} · buildFingerprint=${field(android.os.Build.FINGERPRINT)} · source=public_build_api · protected_properties_read=false"
    }

    /** Capture only allow-listed main-thread stack frames, never raw ANR traces or private text. */
    private fun captureHistoricalAnrSummaries(epoch: Long) {
        val context = app ?: return
        if (!operationCaptureCurrent(epoch)) return
        if (android.os.Build.VERSION.SDK_INT < 30) return
        runCatching {
            val manager = context.getSystemService(android.app.ActivityManager::class.java) ?: return
            val preferences = context.getSharedPreferences("app_diagnostics", Context.MODE_PRIVATE)
            val lastTimestamp = preferences.getLong("last_sanitized_anr", 0L)
            val exits = manager.getHistoricalProcessExitReasons(context.packageName, 0, 8)
                .filter { it.reason == android.app.ApplicationExitInfo.REASON_ANR && it.timestamp > lastTimestamp }
                .sortedBy { it.timestamp }
            for (exit in exits) {
                if (!operationCaptureCurrent(epoch)) return
                val frames = exit.traceInputStream?.bufferedReader()?.use { reader ->
                    mainThreadAnrFrames(generateSequence { reader.readLine() })
                }.orEmpty()
                recordCaptured(
                    epoch,
                    "AnrTraceSummary",
                    "exitTime=${exit.timestamp} · mainAppFrames=${frames.size} · trace=${if (frames.isEmpty()) "not_available_or_no_app_frames" else "sanitized"}" +
                        if (frames.isEmpty()) "" else "\n" + frames.joinToString("\n"),
                    "W"
                )
                if (!operationCaptureCurrent(epoch)) return
                preferences.edit().putLong("last_sanitized_anr", exit.timestamp).apply()
            }
        }.onFailure { recordCaptured(epoch, "AnrTraceSummary", "coverage=unavailable · reason=trace_access_failed", "W") }
    }

    /** Bounded platform metadata plus sanitized native evidence; raw tombstones are discarded. */
    private fun historicalExitMetadata(context: Context, voiceBreadcrumbs: NativeVoiceBreadcrumbIndex): List<String> {
        val prefix = "${Instant.now()} I/ProcessExit: "
        if (android.os.Build.VERSION.SDK_INT < 30) return listOf(prefix + "coverage=unsupported")
        return try {
            val manager = context.getSystemService(android.app.ActivityManager::class.java)
            val exits = manager?.getHistoricalProcessExitReasons(context.packageName, 0, 8)
                ?: return listOf(prefix + "coverage=unavailable")
            if (exits.isEmpty()) {
                listOf(prefix + "coverage=no_records · reason=unknown")
            } else {
                exits.map { exit ->
                    val evidence = androidProcessExitEvidence(exit.reason)
                    val native = if (exit.reason == android.app.ApplicationExitInfo.REASON_CRASH_NATIVE) {
                        val traceEvidence = try {
                            nativeCrashTraceEvidence(exit.traceInputStream, expectedProcessId = exit.pid)
                        } catch (_: Exception) {
                            NativeCrashTraceEvidence("unavailable", "trace_access_failed")
                        }
                        " · ${traceEvidence.fields()}"
                    } else {
                        ""
                    }
                    val voice = if (exit.reason == android.app.ApplicationExitInfo.REASON_CRASH_NATIVE) {
                        " · " + (
                            voiceBreadcrumbs.correlate(exit.pid, exit.timestamp)?.fields(exit.timestamp)
                                ?: "voiceNativeCorrelation=none · voiceNativeAttribution=unverified"
                            )
                    } else {
                        ""
                    }
                    "${Instant.ofEpochMilli(exit.timestamp)} I/ProcessExit: coverage=available · exitTime=${exit.timestamp} · occurredAtMillis=${exit.timestamp} · processId=${exit.pid} · processName=${exit.processName?.takeIf { it == context.packageName || it.startsWith(context.packageName + ":") } ?: "unknown"} · workerExitConfirmed=true · workerExitEvidence=ANDROID_APPLICATION_EXIT_INFO · reasonCode=${exit.reason} · osExitReasonName=${evidence.name} · statusCode=${exit.status} · cause=${evidence.cause} · processCrashConfirmed=${evidence.crashConfirmed ?: "unknown"} · importance=${exit.importance} · pssKb=${exit.pss} · rssKb=${exit.rss}$native$voice"
                }
            }
        } catch (_: Exception) {
            listOf(prefix + "coverage=unavailable · reason=unknown")
        }
    }

    private fun retainRecent(entry: AppLogEntry) {
        recent.addLast(entry)
        recentCharacters += entry.message.length + entry.tag.length
        while (recent.size > RECENT_ENTRY_LIMIT || recentCharacters > RECENT_CHARACTER_LIMIT) {
            val removed = recent.removeFirst()
            recentCharacters -= removed.message.length + removed.tag.length
        }
    }

    private fun persistEntry(entry: AppLogEntry) {
        val line = entry.line()
        if (criticalDiagnosticRecord(entry.tag, entry.message, entry.level)) appendCritical(line)
        append(line)
    }

    private fun appendCritical(line: String) {
        val folder = directory() ?: return
        BoundedDiagnosticLogStore(folder, "critical.log", "critical-previous.log", DiagnosticLogFiles.CRITICAL_FILE_BYTES)
            .append(line, durable = true)
    }

    private fun directory(): File? = app?.let { File(it.filesDir, "diagnostics").also { folder -> folder.mkdirs() } }
    private fun append(line: String, durable: Boolean = false) {
        val folder = directory() ?: return
        BoundedDiagnosticLogStore(folder, "current.log", "previous.log", DiagnosticLogFiles.RECENT_FILE_BYTES)
            .append(line, durable)
    }
}

/** An old string or integer must never opt the user in or abort asynchronous startup. */
internal fun trackingPreference(values: Map<String, *>): Boolean = values["tracking"] as? Boolean ?: false

/** Keep system warnings available for diagnosis without attributing them to app logic. */
internal fun androidDiagnosticSource(line: String): String = when {
    line.startsWith("E/System") && line.contains("Settings key: <asus_leak_detect_proj> is not readable") -> "AndroidVendorSettings"
    line.startsWith("W/libc") && line.contains("Access denied finding property \"ro.hardware.chipname\"") -> "AndroidVendorProperty"
    line.startsWith("W/native") && line.contains("inference_feedback_manager.cc:") -> "AndroidInferenceFeedback"
    else -> "Android"
}

internal fun isKnownAndroidDiagnosticNoise(line: String): Boolean {
    val normalized = line.lowercase()
    return KNOWN_ANDROID_NOISE.any(normalized::contains)
}

private val KNOWN_ANDROID_NOISE = listOf(
    "windowonbackdispatcher",
    "d/adpflog",
    "d/insetscontroller",
    "sendcancelifrunning",
    "imetracker",
    "image decoding logging dropped",
    "frame time is",
    "in the future",
    "unrecognized profile/level",
    "nosupport [codec.profilelevel",
    "unsupported profile",
    "codec2client query -- param skipped"
)
