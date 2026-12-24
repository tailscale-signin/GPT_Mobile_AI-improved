package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkManager
import dagger.Lazy
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReport
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportAttachment
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportAttachmentCapture
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportAutomaticPolicy
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportBatch
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportBatchSnapshot
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportBurstWindow
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportIncidents
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportManualCapture
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportOutbox
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportRoute
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportRouting
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportWorker
import dev.chungjungsoo.gptmobile.data.diagnostics.LocalDiagnosticsPolicy
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltViewModel
class IssueReportViewModel @Inject constructor(@ApplicationContext private val context: Context, private val routing: Lazy<IssueReportRouting>) : ViewModel() {
    private val mutableSaving = MutableStateFlow(false)
    private val mutableManual = MutableStateFlow(false)
    private val mutableManualPreview = MutableStateFlow<IssueReport?>(null)
    private val mutableError = MutableStateFlow<Notice?>(null)
    private val mutableReports = MutableStateFlow<List<IssueReportOutbox.Entry>>(emptyList())
    private val mutableRoutes = MutableStateFlow<List<IssueReportRoute>>(emptyList())
    private val mutableRoute = MutableStateFlow<IssueReportRoute?>(null)
    private val mutableDraft = MutableStateFlow(ManualDraft())
    private val setupInProgress = MutableStateFlow(false)
    private val promptsVisible = MutableStateFlow(false)
    private val reviewedIncident = MutableStateFlow<IssueReportBatchSnapshot?>(null)
    private val incidentWindow = IssueReportBurstWindow()
    private data class ReportSelection(val reportId: String, val generation: Long, val closeWhenSent: Boolean)
    private var modalGeneration = 0L
    private val selectedReport = MutableStateFlow<ReportSelection?>(null)
    private val announced = MutableStateFlow<Set<String>>(emptySet())
    private val preferences by lazy { context.getSharedPreferences("issue_report_receipts", Context.MODE_PRIVATE) }
    private val mutableAutoRoute = MutableStateFlow(
        preferences.getString("automatic_report_route", null)?.let { saved ->
            runCatching { IssueReport.json.decodeFromString(IssueReportRoute.serializer(), saved) }.getOrNull()?.takeIf { it.valid() }
        }
    )
    internal val autoRoute = mutableAutoRoute.asStateFlow()

    internal fun setAutomaticReports(enabled: Boolean, destination: IssueReportRoute?) {
        val approved = destination?.takeIf {
            enabled && IssueReportAutomaticPolicy.allowed(LocalDiagnosticsPolicy.enabled, IssueReportIncidents.privateSession.value, it, mutableRoutes.value)
        }
        mutableAutoRoute.value = approved
        preferences.edit().apply {
            if (approved == null) {
                remove("automatic_report_route")
            } else {
                putString("automatic_report_route", IssueReport.json.encodeToString(IssueReportRoute.serializer(), approved))
            }
        }.apply()
    }

    internal fun submitAutomatically(snapshot: IssueReportBatchSnapshot, destination: IssueReportRoute) {
        if (!IssueReportAutomaticPolicy.allowed(LocalDiagnosticsPolicy.enabled, IssueReportIncidents.privateSession.value, destination, mutableRoutes.value)) return
        if (reviewedIncident.value != snapshot || mutableAutoRoute.value != destination) return
        val publication = IssueReportAutomaticPolicy.publication(snapshot, System.currentTimeMillis())
        if (publication == null) {
            dismissIncident(snapshot)
            return
        }
        enqueue(destination, incident = publication, reviewed = snapshot, background = true) { publication.report }
    }
    internal val saving = mutableSaving.asStateFlow()
    internal val manual = mutableManual.asStateFlow()
    internal val manualPreview = mutableManualPreview.asStateFlow()
    internal val error = mutableError.asStateFlow()
    internal val reports = mutableReports.asStateFlow()
    internal val routes = mutableRoutes.asStateFlow()
    internal val route = mutableRoute.asStateFlow()
    internal val draft = mutableDraft.asStateFlow()
    internal data class SubmissionPresentation(val report: IssueReportOutbox.Entry, val showSuccess: Boolean)

    // A single emission owns the progress-to-success transition. Independent flows
    // can briefly remove the dialog or expose an unrelated pending incident.
    internal val submissionPresentation = combine(mutableReports, selectedReport) { reports, selected ->
        reports.firstOrNull { it.reportId == selected?.reportId }?.let { report ->
            SubmissionPresentation(report, selected?.closeWhenSent == true && report.state == IssueReportOutbox.State.SENT)
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    internal val receipts = combine(mutableReports, selectedReport, announced) { reports, selected, seen ->
        reports.filter { it.reportId != selected?.reportId && it.state in setOf(IssueReportOutbox.State.SENT, IssueReportOutbox.State.FAILED) && it.receiptKey !in seen }
    }
    internal val currentIncident = combine(reviewedIncident, LocalDiagnosticsPolicy.state, IssueReportIncidents.privateSession, setupInProgress) { snapshot, debug, isPrivate, setup ->
        snapshot.takeIf { debug && !isPrivate && !setup }
    }

    init {
        viewModelScope.launch {
            val available = combine(LocalDiagnosticsPolicy.state, IssueReportIncidents.privateSession) { debug, isPrivate -> debug && !isPrivate }
            val canPresent = combine(setupInProgress, mutableManual, selectedReport, promptsVisible) { setup, manual, selected, visible -> visible && !setup && !manual && selected == null }
            combine(IssueReportIncidents.pending, available, canPresent, reviewedIncident) { pending, allowed, present, frozen ->
                IncidentReviewInput(pending, allowed, present, frozen)
            }.collectLatest { input ->
                if (!input.allowed) {
                    incidentWindow.reset()
                    reviewedIncident.value = null
                    return@collectLatest
                }
                if (input.frozen != null) return@collectLatest
                incidentWindow.observe(input.pending, System.currentTimeMillis())
                if (!input.present) return@collectLatest
                val remaining = incidentWindow.remainingMillis(System.currentTimeMillis()) ?: return@collectLatest
                delay(remaining)
                try {
                    reviewedIncident.value = withContext(Dispatchers.Default) { incidentWindow.snapshot(System.currentTimeMillis()) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Evidence stays pending; a reporting failure must not crash the conversation.
                    mutableError.value = Notice.SaveFailed
                }
            }
        }
        viewModelScope.launch {
            combine(LocalDiagnosticsPolicy.state, IssueReportIncidents.privateSession) { debug, isPrivate -> debug && !isPrivate }
                .collect { available ->
                    if (!available) previewManualDiagnostics(mutableDraft.value.includeDiagnostics)
                }
        }
        viewModelScope.launch(Dispatchers.IO) {
            announced.value = preferences.getStringSet("announced", emptySet()).orEmpty().toSet()
            refresh()
            refreshRoutes()
            IssueReportWorker.resumeApproved(context)
            refresh()
            WorkManager.getInstance(context).getWorkInfosByTagFlow(IssueReportWorker.TAG).collect { refresh() }
        }
    }

    internal fun openManual() {
        modalGeneration++
        selectedReport.value = null
        setupInProgress.value = false
        mutableError.value = null
        // This timestamp describes report creation, not an inferred failure time.
        if (mutableManualPreview.value == null) mutableManualPreview.value = IssueReport.manual("", "", emptyList())
        mutableManual.value = true
        refreshAvailability()
    }

    internal fun setPromptsVisible(visible: Boolean) {
        promptsVisible.value = visible
    }

    internal fun closeManual() {
        // Dismiss only the UI. An already accepted outbox operation retains its
        // identity and continues independently of the dialog window.
        modalGeneration++
        mutableError.value = null
        mutableManual.value = false
    }

    /** The user selects current download observations; the usual preview and approval remain required. */
    internal fun openVoiceDownloadReport() {
        if (mutableSaving.value) return
        modalGeneration++
        setupInProgress.value = false
        selectedReport.value = null
        mutableError.value = null
        mutableManualPreview.value = IssueReport.manual("", "", emptyList())
        mutableDraft.value = ManualDraft(
            title = "Voice Chat plugin download problem",
            includeDiagnostics = true,
            diagnosticArea = "VOICE"
        )
        mutableManual.value = true
        previewManualDiagnostics(true)
        refreshAvailability()
    }

    internal fun selectReport(reportId: String) {
        modalGeneration++
        mutableManual.value = false
        mutableError.value = null
        val report = mutableReports.value.firstOrNull { it.reportId == reportId }
        selectedReport.value = ReportSelection(reportId, modalGeneration, report != null && report.state != IssueReportOutbox.State.SENT)
        mutableRoute.value = report?.route ?: defaultRoute(mutableRoutes.value)
        refreshAvailability()
    }

    internal fun selectRoute(route: IssueReportRoute) {
        if (!mutableSaving.value && route in mutableRoutes.value) mutableRoute.value = route
    }

    internal fun updateDraft(value: ManualDraft) {
        mutableDraft.value = value
    }

    internal fun selectManualAttachment(uri: Uri?) {
        if (uri == null || mutableSaving.value) return
        viewModelScope.launch {
            try {
                val attachment = withContext(Dispatchers.IO) {
                    val resolver = context.contentResolver
                    var name = "report-evidence.txt"
                    var declared: Long? = null
                    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { name = cursor.getString(it) ?: name }
                            cursor.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !cursor.isNull(it) }?.let { declared = cursor.getLong(it).takeIf { size -> size >= 0 } }
                        }
                    }
                    require(declared == null || declared!! <= IssueReportAttachment.MAX_ORIGINAL_BYTES)
                    val bytes = requireNotNull(resolver.openInputStream(uri)).use { input ->
                        val limit = (IssueReportAttachment.MAX_ORIGINAL_BYTES + 1).toInt()
                        val buffer = ByteArray(limit)
                        var size = 0
                        while (size < limit) {
                            val count = input.read(buffer, size, limit - size)
                            if (count < 0) break
                            if (count == 0) {
                                val byte = input.read()
                                if (byte < 0) break
                                buffer[size++] = byte.toByte()
                            } else {
                                size += count
                            }
                        }
                        buffer.copyOf(size)
                    }
                    val mediaType = resolver.getType(uri)?.substringBefore(';')?.lowercase() ?: "text/plain"
                    IssueReportAttachmentCapture.fromBytes(name, mediaType, declared, bytes)
                }
                mutableDraft.update { it.copy(attachment = attachment, includeAttachment = false) }
                mutableError.value = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableError.value = Notice.AttachmentRejected
            }
        }
    }

    internal fun refreshAvailability() {
        viewModelScope.launch(Dispatchers.IO) { refreshRoutes() }
    }

    internal fun closeForSetup() {
        modalGeneration++
        setupInProgress.value = true
        mutableManual.value = false
        selectedReport.value = null
    }

    internal fun completeSetup() {
        if (setupInProgress.compareAndSet(expect = true, update = false)) refreshAvailability()
    }

    internal fun finishSuccess(reportId: String) {
        val selected = selectedReport.value
        if (selected == null || selected.reportId != reportId || !selected.closeWhenSent || mutableReports.value.none { it.reportId == reportId && it.state == IssueReportOutbox.State.SENT }) return
        closeSubmission()
    }

    internal fun closeSubmission() {
        val saved = mutableReports.value.firstOrNull { it.reportId == selectedReport.value?.reportId }
        modalGeneration++
        selectedReport.value = null
        mutableError.value = null
        viewModelScope.launch {
            if (saved?.state in setOf(IssueReportOutbox.State.SENT, IssueReportOutbox.State.FAILED)) saved?.let { acknowledge(it) }
        }
    }

    internal suspend fun acknowledge(receipt: IssueReportOutbox.Entry) = withContext(Dispatchers.IO) {
        announced.update { it + receipt.receiptKey }
        preferences.edit().putStringSet("announced", announced.value).apply()
    }

    internal fun submitManual(preview: IssueReport, draft: ManualDraft, approvedRoute: IssueReportRoute?) {
        if (draft.title.isBlank() || draft.description.isBlank() || preview.reportId != mutableManualPreview.value?.reportId) return
        if (draft.title.length > IssueReport.TITLE_LIMIT || draft.description.length > IssueReportManualCapture.descriptionLimit(draft.relatedIssueNumber)) return
        if (draft.includeDiagnostics && (draft.diagnosticArea == null || preview.context?.diagnostics?.area != draft.diagnosticArea)) return
        if (draft.includeDiagnostics && (preview.context?.diagnostics?.values?.isNotEmpty() == true || preview.events.isNotEmpty()) && !IssueReportIncidents.diagnosticCaptureEnabled()) {
            previewManualDiagnostics(true)
            mutableError.value = Notice.DiagnosticsChanged
            return
        }
        enqueue(approvedRoute) {
            IssueReportManualCapture.submission(
                preview,
                draft.title,
                draft.description,
                draft.includeDiagnostics,
                draft.relatedIssueNumber,
                draft.attachment.takeIf { draft.includeAttachment }
            )
        }
    }

    internal fun previewManualDiagnostics(include: Boolean) {
        val area = mutableDraft.value.diagnosticArea
        val snapshot = if (include && area != null) IssueReportIncidents.diagnosticSnapshot(area) else null
        val events = if (include && IssueReportIncidents.diagnosticCaptureEnabled()) IssueReportIncidents.recentEvents() else emptyList()
        mutableManualPreview.update { report -> report?.let { IssueReportManualCapture.preview(it, include, area, snapshot, events) } }
    }

    internal fun followUpReport(receipt: IssueReportOutbox.Entry) {
        if (mutableSaving.value) return
        val number = receipt.issueNumber?.takeIf { it > 0 && receipt.state == IssueReportOutbox.State.SENT } ?: return
        val original = runCatching { IssueReport.json.decodeFromString(IssueReport.serializer(), receipt.payload) }.getOrNull()
        val area = original?.context?.diagnostics?.area ?: when {
            original?.errorCode == "GITHUB_TASK_INCOMPLETE" -> "ACCEPTANCE"
            original?.feature == "voice" -> "VOICE"
            original?.feature == "tools" -> "TOOL"
            original?.feature == "gateway" -> "GATEWAY"
            original?.feature in setOf("chat", "local") -> "PROVIDER"
            original?.feature == "app" -> "APP"
            else -> null
        }
        modalGeneration++
        mutableManualPreview.value = IssueReport.manual("", "", emptyList())
        mutableDraft.value = ManualDraft(
            title = original?.title?.takeIf(String::isNotBlank) ?: original?.errorCode.orEmpty(),
            includeDiagnostics = true,
            diagnosticArea = area,
            relatedIssueNumber = number
        )
        selectedReport.value = null
        mutableError.value = null
        mutableManual.value = true
        previewManualDiagnostics(true)
        refreshAvailability()
    }

    internal fun submitIncident(snapshot: IssueReportBatchSnapshot, approvedRoute: IssueReportRoute?) {
        if (!LocalDiagnosticsPolicy.enabled || IssueReportIncidents.privateSession.value) return
        if (reviewedIncident.value != snapshot) return
        enqueue(approvedRoute, incident = snapshot) { snapshot.report }
    }

    internal fun dismissIncident(snapshot: IssueReportBatchSnapshot) {
        if (mutableSaving.value || reviewedIncident.value != snapshot) return
        modalGeneration++
        mutableError.value = null
        viewModelScope.launch { consumeIncident(snapshot) }
    }

    internal fun exportIncident(reportId: String?, snapshotDigest: String?, uri: Uri?) {
        if (uri == null || !LocalDiagnosticsPolicy.enabled || IssueReportIncidents.privateSession.value) return
        val snapshot = reviewedIncident.value?.takeIf { it.report.reportId == reportId && IssueReportBatch.sha256(it.exportPayload()) == snapshotDigest }
        if (snapshot == null) {
            mutableError.value = Notice.DiagnosticsChanged
            return
        }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    check(LocalDiagnosticsPolicy.enabled && !IssueReportIncidents.privateSession.value)
                    require(snapshot.valid())
                    requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(snapshot.exportPayload().encodeToByteArray()) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableError.value = Notice.SaveFailed
            }
        }
    }

    private suspend fun consumeIncident(snapshot: IssueReportBatchSnapshot) {
        // A producer may have replaced a grouped incident while this review was open.
        // Consume only exactly reviewed versions; newer evidence remains for the next batch.
        snapshot.originals.forEach { IssueReportIncidents.dismissExact(it) }
        incidentWindow.reset()
        if (reviewedIncident.value == snapshot) reviewedIncident.value = null
    }

    internal fun retrySubmission(reportId: String, approvedRoute: IssueReportRoute?) {
        val owner = modalGeneration
        viewModelScope.launch { if (owner == modalGeneration) retry(reportId, approvedRoute) }
    }

    internal suspend fun retry(reportId: String, approvedRoute: IssueReportRoute?): Boolean {
        if (!mutableSaving.compareAndSet(expect = false, update = true)) return false
        val owner = modalGeneration
        return try {
            mutableError.value = null
            val saved = mutableReports.value.firstOrNull { it.reportId == reportId } ?: return false
            val destination = approvedRoute ?: return false
            if (saved.mayHaveBeenSubmitted && saved.route != destination) return false
            IssueReportWorker.retry(context, reportId, destination)
            if (owner == modalGeneration) {
                mutableManual.value = false
                selectedReport.value = ReportSelection(reportId, owner, closeWhenSent = true)
            }
            refresh()
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (owner == modalGeneration) mutableError.value = Notice.SaveFailed
            false
        } finally {
            mutableSaving.value = false
        }
    }

    internal fun removeFailed(reportId: String) {
        val owner = modalGeneration
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { IssueReportOutbox.forContext(context).removeFailed(reportId) }
                if (owner == modalGeneration && selectedReport.value?.reportId == reportId) {
                    modalGeneration++
                    selectedReport.value = null
                }
                refresh()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (owner == modalGeneration) mutableError.value = Notice.SaveFailed
            }
        }
    }

    private fun enqueue(approvedRoute: IssueReportRoute?, incident: IssueReportBatchSnapshot? = null, reviewed: IssueReportBatchSnapshot? = incident, background: Boolean = false, buildReport: () -> IssueReport) {
        if (!mutableSaving.compareAndSet(expect = false, update = true)) return
        val owner = modalGeneration
        viewModelScope.launch {
            try {
                if (owner == modalGeneration) mutableError.value = null
                val report = buildReport()
                if (incident != null) {
                    withContext(Dispatchers.IO) {
                        check(LocalDiagnosticsPolicy.enabled && !IssueReportIncidents.privateSession.value)
                        incident.originals.forEach { IssueReportIncidents.retainCorrelation(it) }
                    }
                }
                val saved = IssueReportWorker.enqueue(context, report, approvedRoute, incident)
                // Publish the saved entry before changing modal ownership so the
                // submission dialog never waits for the next WorkManager refresh.
                mutableReports.update { reports -> if (reports.any { it.reportId == saved.reportId }) reports else listOf(saved) + reports }
                if (owner == modalGeneration && !background) {
                    if (incident == null) {
                        mutableManual.value = false
                        mutableManualPreview.value = null
                        mutableDraft.value = ManualDraft()
                    }
                    selectedReport.value = ReportSelection(saved.reportId, owner, closeWhenSent = true)
                }
                if (reviewed != null) consumeIncident(reviewed)
                refresh()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: IllegalArgumentException) {
                if (owner == modalGeneration) mutableError.value = Notice.TooLarge
            } catch (failure: IllegalStateException) {
                if (owner == modalGeneration) mutableError.value = if (failure.message == IssueReportOutbox.CAPACITY_MESSAGE) Notice.StorageFull else Notice.SaveFailed
            } catch (_: Exception) {
                if (owner == modalGeneration) mutableError.value = Notice.SaveFailed
            } finally {
                mutableSaving.value = false
            }
        }
    }

    private suspend fun refresh() = withContext(Dispatchers.IO) { mutableReports.value = IssueReportOutbox.forContext(context).entries() }

    private data class IncidentReviewInput(val pending: List<IssueReport>, val allowed: Boolean, val present: Boolean, val frozen: IssueReportBatchSnapshot?)

    private suspend fun refreshRoutes() {
        try {
            val available = routing.get().options()
            mutableRoutes.value = available
            val current = mutableRoute.value
            val saved = mutableReports.value.firstOrNull { it.reportId == selectedReport.value?.reportId }
            if (saved?.mayHaveBeenSubmitted == true) {
                mutableRoute.value = saved.route
            } else if (current !in available) {
                mutableRoute.value = defaultRoute(available)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Availability must never stay optimistically enabled after local lookup fails.
            mutableRoutes.value = listOfNotNull(IssueReportRouting.serviceRoute())
            mutableRoute.value = defaultRoute(mutableRoutes.value)
        }
    }

    private fun defaultRoute(options: List<IssueReportRoute>): IssueReportRoute? = options.firstOrNull { it.kind == IssueReportRoute.Kind.SERVICE } ?: options.singleOrNull()

    internal enum class Notice { SaveFailed, TooLarge, StorageFull, DiagnosticsChanged, AttachmentRejected }
    internal data class ManualDraft(
        val title: String = "",
        val description: String = "",
        val includeDiagnostics: Boolean = false,
        val diagnosticArea: String? = null,
        val relatedIssueNumber: Int? = null,
        val attachment: IssueReportAttachment? = null,
        val includeAttachment: Boolean = false
    )
}
