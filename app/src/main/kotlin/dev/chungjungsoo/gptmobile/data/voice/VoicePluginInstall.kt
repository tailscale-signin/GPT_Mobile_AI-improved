package dev.chungjungsoo.gptmobile.data.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.os.SystemClock
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.chungjungsoo.gptmobile.R
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

internal object VoicePluginInstall {
    private val mutableState = kotlinx.coroutines.flow.MutableStateFlow(VoiceInstallState())
    val state = mutableState.asStateFlow()
    private val attempt = VoiceInstallAttempt()

    @Volatile private var scheduling = false

    @Volatile private var scheduleGeneration = 0L

    private var startedAtElapsedMillis: Long? = null
    private var activeWorkId: UUID? = null
    private var selectedPlan: VoiceInstallPlan? = null
    private var requestedPlan: VoiceInstallPlan? = null
    private val operations = ConcurrentHashMap<Job, InstallOperation>()

    /** Only sources opened by this worker are cancelled; a shared install may have another owner. */
    private class InstallOperation(val owner: String, private val job: Job) {
        private val sources = mutableListOf<LocalVoiceAssetSource>()
        private var cancelled = false

        @Synchronized fun openSource(factory: () -> LocalVoiceAssetSource): LocalVoiceAssetSource {
            job.ensureActive()
            if (cancelled) throw CancellationException("Voice model download cancelled")
            return factory().also { sources += it }
        }

        fun cancel() {
            job.cancel()
            closeSources()
        }

        fun closeSources() {
            val opened = synchronized(this) {
                if (cancelled) return
                cancelled = true
                sources.toList()
            }
            opened.forEach { runCatching { it.cancel() } }
        }
    }

    fun observe(
        phase: String,
        failure: String? = null,
        stopReason: Int? = null,
        progress: Int? = state.value.progress,
        pendingReason: String? = if (phase == "RUNNING") "EXECUTING" else null,
        transfer: VoiceInstallTransfer? = state.value.transfer,
        owner: String? = null,
        failureStage: VoiceInstallWorkerStage? = null,
        workerFailure: Exception? = null
    ) {
        attempt.runIfCurrent(owner) {
            val elapsed = startedAtElapsedMillis?.let { start -> (SystemClock.elapsedRealtime() - start).takeIf { it >= 0 } }
            val observed = VoiceInstallState(phase, failure, pendingReason, stopReason, progress, elapsed, transfer, selectedPlan?.identity, failureStage, workerFailure?.let(::voiceAssetFailureKind))
                .retainFirstFailure(state.value)
            mutableState.value = observed
            // Only fixed enums and counters enter an explicitly selected voice report.
            runCatching {
                val fields = observed.diagnosticFields(if (Build.VERSION.SDK_INT >= 34) "JOB_SCHEDULER" else "WORK_MANAGER")
                dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportDiagnostics.fromFields("MANUAL_REPORT", fields, System.currentTimeMillis())
                    ?.let(dev.chungjungsoo.gptmobile.data.diagnostics.ReportDiagnosticSnapshots::retain)
            }
        }
    }

    fun refresh(context: Context) {
        // A pending label is not proof that Android still owns a job. Reconcile it
        // while the entry screen is visible, but never race an unfinished enqueue.
        if (scheduling) return
        if (Build.VERSION.SDK_INT >= 34) {
            val scheduled = runCatching { context.getSystemService(JobScheduler::class.java).getPendingJob(JOB_ID) }
            if (scheduled.isFailure) {
                if (state.value.pending) observe(state.value.phase, state.value.failure, pendingReason = "UNAVAILABLE")
                return
            }
            val job = scheduled.getOrNull()
            if (job != null) {
                if (state.value.phase in setOf("COMPLETED", "FAILED", "CANCELLED")) return
                val owner = job.extras.getString(ATTEMPT) ?: "legacy-job-$JOB_ID"
                val plan = scheduledPlan(job.extras)
                if (!claimAttempt(owner, plan)) return
                if (plan == null) {
                    observe("FAILED", "WORKER_EXCEPTION", owner = owner, failureStage = VoiceInstallWorkerStage.PLAN_RESTORE)
                    return
                }
                val reason = runCatching { context.getSystemService(JobScheduler::class.java).getPendingJobReason(JOB_ID) }
                    .fold(::pendingReason, { "UNAVAILABLE" })
                val phase = when {
                    reason == "EXECUTING" || attempt.hasActiveTransfer(owner) -> "RUNNING"
                    reason == "CONNECTIVITY" -> "WAITING_NETWORK"
                    else -> "QUEUED"
                }
                observeScheduled(phase, reason, owner)
            } else if (state.value.pending && !attempt.hasActiveTransfer()) {
                observe("FAILED", "WORK_NOT_FOUND", pendingReason = "MISSING")
            }
            return
        }
        val generation = scheduleGeneration
        val pendingWork = WorkManager.getInstance(context).getWorkInfosForUniqueWork(WORK)
        pendingWork.addListener({
            if (generation != scheduleGeneration || scheduling) return@addListener
            val result = runCatching { pendingWork.get() }
            if (result.isFailure) {
                if (state.value.pending) observe(state.value.phase, state.value.failure, pendingReason = "UNAVAILABLE")
                return@addListener
            }
            val work = result.getOrThrow()
            val active = work.firstOrNull { it.state == WorkInfo.State.RUNNING }
                ?: work.firstOrNull { it.state in setOf(WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED) }
            if (active != null) {
                activeWorkId = active.id
                val owner = workOwner(active)
                val plan = workPlan(active)
                if (!claimAttempt(owner, plan)) return@addListener
                if (plan == null && active.tags.any { it.startsWith(PLAN_TAG) }) {
                    observe("FAILED", "WORKER_EXCEPTION", owner = owner, failureStage = VoiceInstallWorkerStage.PLAN_RESTORE)
                    return@addListener
                }
                val restored = if (attempt.hasActiveTransfer(owner)) null else runCatching { progressTransfer(active.progress, plan) }.getOrNull()
                observeScheduled(
                    requireNotNull(phaseForWorkStates(listOf(active.state))),
                    if (active.state == WorkInfo.State.BLOCKED) "OTHER_CONSTRAINT" else null,
                    owner,
                    restored
                )
            } else if (state.value.pending && !attempt.hasActiveTransfer()) {
                when (work.firstOrNull { it.id == activeWorkId }?.state) {
                    WorkInfo.State.SUCCEEDED -> observe("COMPLETED")
                    WorkInfo.State.FAILED -> observe("FAILED")
                    WorkInfo.State.CANCELLED -> observe("CANCELLED")
                    else -> observe("FAILED", "WORK_NOT_FOUND", pendingReason = "MISSING")
                }
            }
        }, androidx.core.content.ContextCompat.getMainExecutor(context))
    }

    fun captureReportObservation(recognition: LocalVoiceModelStatus, playback: LocalVoiceModelStatus, streaming: LocalVoiceModelStatus) {
        val scheduler = if (Build.VERSION.SDK_INT >= 34) "JOB_SCHEDULER" else "WORK_MANAGER"
        val fields = state.value.diagnosticFields(scheduler) + mapOf(
            "voice_install_recognition_status" to recognition.name,
            "voice_install_playback_status" to playback.name,
            "voice_install_streaming_status" to streaming.name
        )
        dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportDiagnostics.fromFields("MANUAL_REPORT", fields, System.currentTimeMillis())
            ?.let(dev.chungjungsoo.gptmobile.data.diagnostics.ReportDiagnosticSnapshots::retain)
    }

    private fun observeScheduled(phase: String, reason: String?, owner: String, transfer: VoiceInstallTransfer? = null) {
        attempt.runIfCurrent(owner) {
            if (!scheduling && state.value.phase !in setOf("COMPLETED", "FAILED", "CANCELLED")) {
                observe(
                    phase,
                    pendingReason = reason,
                    progress = transfer?.let { (it.downloadedBytes * 100 / it.totalBytes).toInt() } ?: state.value.progress,
                    transfer = transfer ?: state.value.transfer,
                    owner = owner
                )
            }
        }
    }

    @RequiresApi(34)
    internal fun pendingReason(reason: Int): String? = when (reason) {
        JobScheduler.PENDING_JOB_REASON_UNDEFINED -> "UNDEFINED"
        JobScheduler.PENDING_JOB_REASON_APP -> "APP_STATE"
        JobScheduler.PENDING_JOB_REASON_APP_STANDBY -> "APP_STANDBY"
        JobScheduler.PENDING_JOB_REASON_BACKGROUND_RESTRICTION -> "BACKGROUND_RESTRICTION"
        JobScheduler.PENDING_JOB_REASON_CONSTRAINT_CONNECTIVITY -> "CONNECTIVITY"
        JobScheduler.PENDING_JOB_REASON_DEVICE_STATE -> "DEVICE_STATE"
        JobScheduler.PENDING_JOB_REASON_JOB_SCHEDULER_OPTIMIZATION -> "SCHEDULER_OPTIMIZATION"
        JobScheduler.PENDING_JOB_REASON_QUOTA -> "QUOTA"
        JobScheduler.PENDING_JOB_REASON_USER -> "USER"
        JobScheduler.PENDING_JOB_REASON_EXECUTING -> "EXECUTING"
        JobScheduler.PENDING_JOB_REASON_INVALID_JOB_ID -> "MISSING"
        JobScheduler.PENDING_JOB_REASON_CONSTRAINT_BATTERY_NOT_LOW,
        JobScheduler.PENDING_JOB_REASON_CONSTRAINT_CHARGING,
        JobScheduler.PENDING_JOB_REASON_CONSTRAINT_CONTENT_TRIGGER,
        JobScheduler.PENDING_JOB_REASON_CONSTRAINT_DEVICE_IDLE,
        JobScheduler.PENDING_JOB_REASON_CONSTRAINT_MINIMUM_LATENCY,
        JobScheduler.PENDING_JOB_REASON_CONSTRAINT_PREFETCH,
        JobScheduler.PENDING_JOB_REASON_CONSTRAINT_STORAGE_NOT_LOW -> "OTHER_CONSTRAINT"
        else -> null
    }

    internal fun phaseForWorkStates(states: List<WorkInfo.State>): String? = when {
        WorkInfo.State.RUNNING in states -> "RUNNING"
        states.any { it == WorkInfo.State.ENQUEUED || it == WorkInfo.State.BLOCKED } -> "QUEUED"
        else -> null
    }

    const val WORK = "voice-plugin-bundle-v1"
    const val JOB_ID = 40071
    const val ATTEMPT = "voice_install_attempt"
    const val CANCEL_ACTION = "dev.chungjungsoo.gptmobile.voice.CANCEL_INSTALL"
    const val NATIVE_VARIANT = "voice_install_native_variant"
    const val PLAN = "voice_install_plan"
    private const val DOWNLOADED = "voice_install_downloaded"
    private const val TOTAL = "voice_install_total"
    private const val PACK = "voice_install_pack"
    private const val STAGE = "voice_install_stage"
    private const val FIRST_LAUNCH = "started_streaming_bundle"
    private const val ATTEMPT_TAG = "voice-install-attempt:"
    private const val PLAN_TAG = "voice-install-plan:"
    private const val CHANNEL = "voice-plugin-install"

    internal fun claimAttempt(owner: String, plan: VoiceInstallPlan? = null): Boolean {
        if (!attempt.restore(owner)) return false
        return attempt.runIfCurrent(owner) {
            if (plan != null) {
                selectedPlan = plan
                mutableState.value = state.value.copy(planId = plan.identity)
            }
        }
    }
    internal fun ownsAttempt(owner: String): Boolean = attempt.owns(owner)
    private fun workOwner(work: WorkInfo): String = work.tags.firstOrNull { it.startsWith(ATTEMPT_TAG) }?.removePrefix(ATTEMPT_TAG) ?: "legacy-work-${work.id}"
    private fun workPlan(work: WorkInfo): VoiceInstallPlan? = VoiceInstallPlan.restore(work.tags.firstOrNull { it.startsWith(PLAN_TAG) }?.removePrefix(PLAN_TAG))

    internal fun scheduledPlan(extras: PersistableBundle): VoiceInstallPlan? =
        if (extras.containsKey(PLAN)) VoiceInstallPlan.restore(extras.getString(PLAN)) else VoiceInstallPlan.legacy(nativeVariant(extras.getString(NATIVE_VARIANT)))

    internal fun workPlan(data: Data): VoiceInstallPlan? =
        if (data.keyValueMap.containsKey(PLAN)) VoiceInstallPlan.restore(data.getString(PLAN)) else VoiceInstallPlan.legacy(nativeVariant(data.getString(NATIVE_VARIANT)))

    internal fun progressData(plan: VoiceInstallPlan, transfer: VoiceInstallTransfer): Data = workDataOf(
        PLAN to plan.identity,
        DOWNLOADED to transfer.downloadedBytes,
        TOTAL to transfer.totalBytes,
        PACK to transfer.pack,
        STAGE to transfer.stage?.name
    )

    internal fun progressTransfer(data: Data, plan: VoiceInstallPlan?): VoiceInstallTransfer? {
        if (plan == null || data.getString(PLAN) != plan.identity) return null
        val bytes = data.getLong(DOWNLOADED, -1)
        val total = data.getLong(TOTAL, -1)
        val pack = data.getString(PACK)?.takeIf { it in plan.packs } ?: return null
        val stage = VoiceTransferStage.entries.firstOrNull { it.name == data.getString(STAGE) }
        if (bytes < 0 || total != plan.downloadBytes || bytes > total) return null
        return VoiceInstallTransfer(pack, stage, bytes, total)
    }

    private fun beginAttempt(plan: VoiceInstallPlan): String = UUID.randomUUID().toString().also { owner ->
        attempt.begin(owner)
        selectedPlan = plan
        startedAtElapsedMillis = SystemClock.elapsedRealtime()
        observe("QUEUED", progress = null, transfer = null)
    }

    suspend fun onFirstVoiceLaunch(context: Context, variant: KokoroModelVariant, installed: Boolean): Unit = withContext(Dispatchers.IO) {
        synchronized(this@VoicePluginInstall) {
            val preferences = context.getSharedPreferences(WORK, Context.MODE_PRIVATE)
            if (!preferences.getBoolean(FIRST_LAUNCH, false)) {
                if (installed) markFirstLaunchHandled(context) else start(context, variant)
            }
        }
    }

    private fun markFirstLaunchHandled(context: Context) {
        context.getSharedPreferences(WORK, Context.MODE_PRIVATE).edit().putBoolean(FIRST_LAUNCH, true).apply()
    }

    internal fun nativeVariant(value: String?): KokoroModelVariant =
        KokoroModelVariant.entries.firstOrNull { it.name == value } ?: KokoroModelVariant.INT8

    /** The historical three-pack bundle is retained only for its explicit settings action. */
    fun start(context: Context, variant: KokoroModelVariant = KokoroModelVariant.INT8) = start(context, VoiceInstallPlan.legacy(variant))

    fun startModels(context: Context, configuration: VoiceRecognitionConfiguration, engine: MediaPipeSpeechEngine, forcedAlignment: Boolean = false) =
        start(context, VoiceInstallPlan.models(configuration, engine, forcedAlignment))

    /** Setup passes the exact plan shown and committed before scheduling any transfer. */
    fun startPlan(context: Context, plan: VoiceInstallPlan) = start(context, plan)

    @Synchronized
    private fun start(context: Context, plan: VoiceInstallPlan) {
        markFirstLaunchHandled(context)
        if (scheduling && requestedPlan == plan) return
        if (selectedPlan == plan && state.value.pending && attempt.hasActiveTransfer()) return
        val generation = ++scheduleGeneration
        requestedPlan = plan
        scheduling = true
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                val scheduler = context.getSystemService(JobScheduler::class.java)
                val existing = scheduler.getPendingJob(JOB_ID)
                val owner = existing?.extras?.getString(ATTEMPT) ?: "legacy-job-$JOB_ID"
                val samePlan = existing != null && scheduledPlan(existing.extras) == plan
                if (samePlan && state.value.phase !in setOf("COMPLETED", "FAILED", "CANCELLED") && claimAttempt(owner, plan)) {
                    scheduling = false
                    refresh(context)
                    return
                }
                retireTransfer()
                scheduler.cancel(JOB_ID)
                startTransfer(context, beginAttempt(plan), plan)
                scheduling = false
                refresh(context)
                return
            }
            val manager = WorkManager.getInstance(context)
            val work = manager.getWorkInfosForUniqueWork(WORK)
            work.addListener({
                synchronized(this@VoicePluginInstall) {
                    if (generation != scheduleGeneration) return@addListener
                    try {
                        val active = work.get().firstOrNull { !it.state.isFinished }
                        val samePlan = active != null && workPlan(active) == plan
                        val legacyOwner = active != null && plan.nativeVariant != null && active.tags.none { it.startsWith(PLAN_TAG) }
                        if (active != null && (samePlan || legacyOwner) && state.value.phase !in setOf("COMPLETED", "FAILED", "CANCELLED") && claimAttempt(workOwner(active), workPlan(active))) {
                            activeWorkId = active.id
                            scheduling = false
                            refresh(context)
                            return@addListener
                        }
                        if (active != null && plan.nativeVariant != null) {
                            // Keep the explicit old bundle's cancellation-drain semantics.
                            // Its retired worker must disappear before that legacy action retries.
                            scheduling = false
                            return@addListener
                        }
                        retireTransfer()
                        val owner = beginAttempt(plan)
                        val request = OneTimeWorkRequestBuilder<VoicePluginInstallWorker>()
                            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                            .setInputData(workDataOf(ATTEMPT to owner, PLAN to plan.identity, NATIVE_VARIANT to plan.nativeVariant?.name))
                            .addTag(ATTEMPT_TAG + owner)
                            .addTag(PLAN_TAG + plan.identity)
                            .build()
                        activeWorkId = request.id
                        val policy = if (plan.nativeVariant != null) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE
                        val operation = manager.enqueueUniqueWork(WORK, policy, request)
                        operation.result.addListener({
                            synchronized(this@VoicePluginInstall) {
                                if (generation == scheduleGeneration) {
                                    scheduling = false
                                    runCatching { operation.result.get() }
                                        .onSuccess { refresh(context) }
                                        .onFailure { observe("FAILED", "SCHEDULE_EXCEPTION", owner = owner) }
                                }
                            }
                        }, androidx.core.content.ContextCompat.getMainExecutor(context))
                    } catch (_: Exception) {
                        scheduling = false
                        schedulingFailed(plan)
                    }
                }
            }, androidx.core.content.ContextCompat.getMainExecutor(context))
        } catch (_: Exception) {
            scheduling = false
            schedulingFailed(plan)
        }
    }

    private fun schedulingFailed(plan: VoiceInstallPlan) {
        retireTransfer()
        val owner = beginAttempt(plan)
        observe("FAILED", "SCHEDULE_EXCEPTION", owner = owner)
    }

    @RequiresApi(34)
    private fun startTransfer(context: Context, owner: String, plan: VoiceInstallPlan) {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        val job = JobInfo.Builder(JOB_ID, ComponentName(context, VoicePluginTransferService::class.java))
            .setRequiredNetwork(
                NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    // Builder defaults exclude VPNs. A user-selected VPN is a valid
                    // internet route; do not wait forever for a non-VPN alternative.
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build()
            )
            .setEstimatedNetworkBytes(plan.downloadBytes, 0)
            .setUserInitiated(true)
            .setExtras(
                PersistableBundle().apply {
                    putString(ATTEMPT, owner)
                    putString(PLAN, plan.identity)
                    plan.nativeVariant?.let { putString(NATIVE_VARIANT, it.name) }
                }
            )
            .build()
        if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) observe("FAILED", "SCHEDULE_REJECTED", owner = owner)
    }

    private fun retireTransfer() {
        var retiring = emptyList<InstallOperation>()
        attempt.runIfCurrent(null) {
            retiring = operations.values.filter { attempt.owns(it.owner) }
            attempt.cancel()
        }
        retiring.forEach { it.cancel() }
    }

    @Synchronized
    fun cancel(context: Context, owner: String? = null) {
        attempt.runIfCurrent(owner) {
            markFirstLaunchHandled(context)
            scheduleGeneration++
            retireTransfer()
            scheduling = false
            requestedPlan = null
            activeWorkId = null
            observe("CANCELLED")
            context.getSystemService(JobScheduler::class.java).cancel(JOB_ID)
            WorkManager.getInstance(context).cancelUniqueWork(WORK)
        }
    }

    internal fun notificationCancelAction(context: Context, owner: String): PendingIntent = PendingIntent.getBroadcast(
        context,
        JOB_ID,
        notificationCancelRequest(context, owner),
        PendingIntent.FLAG_IMMUTABLE
    )

    internal fun notificationCancelRequest(context: Context, owner: String): Intent = Intent(context, VoicePluginCancelReceiver::class.java)
        .setAction(CANCEL_ACTION)
        .setData(Uri.Builder().scheme("gptmobile-voice-install").authority("cancel").appendPath(owner).build())
        .putExtra(ATTEMPT, owner)

    fun notification(context: Context, downloaded: Long = 0, total: Long = 0, cancel: PendingIntent): Notification {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Voice plugin download", NotificationManager.IMPORTANCE_LOW))
        val percent = if (total > 0) (downloaded * 100 / total).toInt().coerceIn(0, 100) else 0
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_ai_notification)
            .setContentTitle("Voice Chat plugin")
            .setContentText(if (percent == 100) "Checking files" else "Downloading")
            .setProgress(100, percent, total == 0L || percent == 100)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .addAction(0, "Cancel", cancel)
            .build()
    }

    suspend fun install(
        context: Context,
        owner: String,
        variant: KokoroModelVariant,
        sourceFactory: () -> LocalVoiceAssetSource = { HttpsVoiceAssetSource() },
        progress: (Long, Long) -> Unit
    ): Boolean = install(context, owner, VoiceInstallPlan.legacy(variant), sourceFactory, progress = progress)

    suspend fun install(
        context: Context,
        owner: String,
        plan: VoiceInstallPlan,
        sourceFactory: () -> LocalVoiceAssetSource = { HttpsVoiceAssetSource() },
        persistProgress: suspend (VoiceInstallTransfer) -> Unit = {},
        progress: (Long, Long) -> Unit
    ): Boolean = coroutineScope {
        val job = currentCoroutineContext().job
        val operation = InstallOperation(owner, job)
        if (!attempt.runIfCurrent(owner) {
                operations[job] = operation
                attempt.acquireTransfer(owner)
            }
        ) {
            return@coroutineScope false
        }
        // Android can cancel either scheduler while a blocking HTTPS read is in
        // progress. Close only this operation's sources immediately so a retry
        // does not have to wait for the retired read to time out and release its lock.
        val cancellation = launch(start = CoroutineStart.UNDISPATCHED) {
            suspendCancellableCoroutine<Nothing> { continuation ->
                continuation.invokeOnCancellation { operation.closeSources() }
            }
        }
        var observer: Job? = null
        var workerStage = VoiceInstallWorkerStage.MODEL_PREPARATION
        try {
            observe("RUNNING", owner = owner)
            val source = { operation.openSource(sourceFactory) }
            val directory = File(context.noBackupFilesDir, "voice-models")
            val recognition = RecognitionModelStore(directory, plan.recognitionModel, plan.recognitionCompute, sourceFactory = source)
            val streaming = plan.streaming.localStore(directory, source)
            val parts = buildList {
                val recognitionPack = when (plan.recognitionModel) {
                    VoiceRecognitionModel.NEMOTRON_3_5 -> "NEMOTRON"
                    VoiceRecognitionModel.ZIPFORMER_EN, VoiceRecognitionModel.ZIPFORMER_FR -> "ZIPFORMER"
                    else -> "MOONSHINE"
                }
                add(VoiceInstallPart(recognitionPack, recognition.state) { recognition.install(waitForOwner = true) })
                val streamingPack = if (plan.streamingEngine == MediaPipeSpeechEngine.POCKET_MULTILINGUAL) "POCKET_MULTILINGUAL" else "POCKET"
                add(VoiceInstallPart(streamingPack, streaming.state) { streaming.install(waitForOwner = true) })
                if (plan.portugal) {
                    val portugal = PocketPortugal.store(directory, source)
                    add(VoiceInstallPart("POCKET_PORTUGAL", portugal.state) { portugal.install(waitForOwner = true) })
                }
                if (plan.forcedAlignment) {
                    val alignment = PocketForcedAlignmentModelStore.localStore(directory, source)
                    add(VoiceInstallPart("POCKET_FORCED_ALIGNMENT", alignment.state) { alignment.install(waitForOwner = true) })
                }
                plan.nativeVariant?.let { variant ->
                    val native = KokoroModelPack.store(directory, source, variant)
                    add(VoiceInstallPart("KOKORO", native.state) { native.install(waitForOwner = true) })
                }
            }
            observer = launch {
                combine(parts.map { it.state }) { states ->
                    val models = parts.mapIndexed { index, part -> part.pack to states[index] }
                    Triple(states.sumOf { it.downloadedBytes }, states.sumOf { it.totalBytes }, voiceInstallTransfer(models))
                }.collect { (bytes, total, transfer) ->
                    if (attempt.runIfCurrent(owner) {
                            observe("RUNNING", progress = (bytes * 100 / total.coerceAtLeast(1)).toInt().coerceIn(0, 100), transfer = transfer, owner = owner)
                            progress(bytes, total)
                        } &&
                        transfer != null
                    ) {
                        persistProgress(transfer)
                    }
                }
            }
            workerStage = VoiceInstallWorkerStage.ASSET_INSTALLATION
            val ready = installVoiceParts(parts, plan.packs) { attempt.owns(owner) }
            observer.cancelAndJoin()
            workerStage = VoiceInstallWorkerStage.FINAL_VERIFICATION
            observe(
                if (ready) "COMPLETED" else "FAILED",
                if (ready) null else "ASSET_FAILURE",
                progress = if (ready) 100 else state.value.progress,
                transfer = voiceInstallTransfer(parts.map { it.pack to it.state.value }),
                failureStage = VoiceInstallWorkerStage.ASSET_INSTALLATION.takeUnless { ready },
                owner = owner
            )
            ready
        } catch (cancelled: CancellationException) {
            // A model-specific cancel may retire only the transfer child. Complete the
            // owning scheduler job in that case, but propagate Android stopping this job.
            currentCoroutineContext().ensureActive()
            observer?.cancel()
            observe("CANCELLED", owner = owner)
            false
        } catch (failure: Exception) {
            observer?.cancel()
            observe("FAILED", "WORKER_EXCEPTION", owner = owner, failureStage = workerStage, workerFailure = failure)
            throw failure
        } finally {
            observer?.cancel()
            cancellation.cancel()
            operations.remove(job, operation)
            attempt.releaseTransfer(owner)
        }
    }

    internal fun transferObservation(recognition: LocalVoiceModelState, playback: LocalVoiceModelState, streaming: LocalVoiceModelState): VoiceInstallTransfer? =
        voiceInstallTransfer(listOf("MOONSHINE" to recognition, "POCKET" to streaming, "KOKORO" to playback))
}

class VoicePluginInstallWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val owner = inputData.getString(VoicePluginInstall.ATTEMPT) ?: "legacy-work-$id"
        val plan = VoicePluginInstall.workPlan(inputData)
        if (!VoicePluginInstall.claimAttempt(owner, plan)) return Result.failure()
        if (plan == null) {
            VoicePluginInstall.observe("FAILED", "WORKER_EXCEPTION", owner = owner, failureStage = VoiceInstallWorkerStage.PLAN_RESTORE)
            return Result.failure()
        }
        val context = applicationContext
        var workerStage = VoiceInstallWorkerStage.FOREGROUND_NOTIFICATION
        return try {
            val manager = WorkManager.getInstance(context)
            val cancel = manager.createCancelPendingIntent(id)
            val notifications = context.getSystemService(NotificationManager::class.java)
            val notificationId = id.hashCode()
            setForeground(ForegroundInfo(notificationId, VoicePluginInstall.notification(context, cancel = cancel), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC))
            workerStage = VoiceInstallWorkerStage.ASSET_INSTALLATION
            var persisted: Pair<Int, VoiceTransferStage?>? = null
            val installed = VoicePluginInstall.install(context, owner, plan, persistProgress = { transfer ->
                val marker = (transfer.downloadedBytes * 100 / transfer.totalBytes.coerceAtLeast(1)).toInt() to transfer.stage
                if (marker != persisted) {
                    setProgress(VoicePluginInstall.progressData(plan, transfer))
                    persisted = marker
                }
            }) { bytes, total ->
                notifications.notify(notificationId, VoicePluginInstall.notification(context, bytes, total, cancel))
            }
            if (installed) Result.success() else Result.failure()
        } catch (cancelled: CancellationException) {
            if (VoicePluginInstall.state.value.phase != "CANCELLED") {
                val reason = stopReason.takeIf { it >= 0 }
                VoicePluginInstall.observe(
                    if (reason == JobParameters.STOP_REASON_CONSTRAINT_CONNECTIVITY) "WAITING_NETWORK" else "QUEUED",
                    stopReason = reason,
                    pendingReason = when (reason) {
                        JobParameters.STOP_REASON_CONSTRAINT_CONNECTIVITY -> "CONNECTIVITY"
                        JobParameters.STOP_REASON_DEVICE_STATE -> "DEVICE_STATE"
                        else -> "UNAVAILABLE"
                    },
                    owner = owner
                )
            }
            throw cancelled
        } catch (failure: Exception) {
            VoicePluginInstall.observe("FAILED", "WORKER_EXCEPTION", owner = owner, failureStage = workerStage, workerFailure = failure)
            Result.failure()
        }
    }
}

@RequiresApi(34)
class VoicePluginTransferService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var transfer: Job? = null
    private var transferOwner: String? = null
    private var transferNetwork: AtomicReference<Network>? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val owner = params.extras.getString(VoicePluginInstall.ATTEMPT) ?: "legacy-job-${VoicePluginInstall.JOB_ID}"
        val plan = VoicePluginInstall.scheduledPlan(params.extras)
        if (!VoicePluginInstall.claimAttempt(owner, plan)) return false
        if (plan == null) {
            VoicePluginInstall.observe("FAILED", "WORKER_EXCEPTION", owner = owner, failureStage = VoiceInstallWorkerStage.PLAN_RESTORE)
            return false
        }
        val network = params.network ?: run {
            VoicePluginInstall.observe("FAILED", "WORKER_EXCEPTION", pendingReason = "CONNECTIVITY", owner = owner, failureStage = VoiceInstallWorkerStage.NETWORK_BINDING)
            return false
        }
        val cancel = try {
            val intent = VoicePluginInstall.notificationCancelAction(this, owner)
            val notification = VoicePluginInstall.notification(this, cancel = intent)
            setNotification(params, VoicePluginInstall.JOB_ID, notification, JOB_END_NOTIFICATION_POLICY_REMOVE)
            intent
        } catch (failure: Exception) {
            VoicePluginInstall.observe("FAILED", "WORKER_EXCEPTION", owner = owner, failureStage = VoiceInstallWorkerStage.FOREGROUND_NOTIFICATION, workerFailure = failure)
            return false
        }
        val notifications = getSystemService(NotificationManager::class.java)
        transfer?.cancel()
        transferOwner = owner
        val assignedNetwork = AtomicReference(network)
        transferNetwork = assignedNetwork
        transfer = scope.launch {
            try {
                val sourceFactory = {
                    HttpsVoiceAssetSource { url -> assignedNetwork.get().openConnection(url) }
                }
                VoicePluginInstall.install(this@VoicePluginTransferService, owner, plan, sourceFactory) { bytes, total ->
                    notifications.notify(VoicePluginInstall.JOB_ID, VoicePluginInstall.notification(this@VoicePluginTransferService, bytes, total, cancel))
                }
                if (VoicePluginInstall.ownsAttempt(owner)) jobFinished(params, false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                VoicePluginInstall.observe("FAILED", "WORKER_EXCEPTION", owner = owner, failureStage = VoiceInstallWorkerStage.ASSET_INSTALLATION, workerFailure = failure)
                if (VoicePluginInstall.ownsAttempt(owner)) jobFinished(params, false)
            }
        }
        return true
    }

    override fun onNetworkChanged(params: JobParameters) {
        val owner = params.extras.getString(VoicePluginInstall.ATTEMPT) ?: "legacy-job-${VoicePluginInstall.JOB_ID}"
        if (transferOwner == owner) params.network?.let { transferNetwork?.set(it) }
    }

    override fun onStopJob(params: JobParameters): Boolean {
        val owner = params.extras.getString(VoicePluginInstall.ATTEMPT) ?: "legacy-job-${VoicePluginInstall.JOB_ID}"
        if (transferOwner == owner) {
            transfer?.cancel()
            transfer = null
            transferOwner = null
            transferNetwork = null
        }
        val retry = params.stopReason in setOf(JobParameters.STOP_REASON_CONSTRAINT_CONNECTIVITY, JobParameters.STOP_REASON_DEVICE_STATE)
        VoicePluginInstall.observe(
            if (params.stopReason == JobParameters.STOP_REASON_CONSTRAINT_CONNECTIVITY) {
                "WAITING_NETWORK"
            } else if (retry) {
                "QUEUED"
            } else {
                "CANCELLED"
            },
            stopReason = params.stopReason,
            pendingReason = when (params.stopReason) {
                JobParameters.STOP_REASON_CONSTRAINT_CONNECTIVITY -> "CONNECTIVITY"
                JobParameters.STOP_REASON_DEVICE_STATE -> "DEVICE_STATE"
                else -> null
            },
            owner = owner
        )
        return retry && VoicePluginInstall.ownsAttempt(owner)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

class VoicePluginCancelReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val owner = intent.getStringExtra(VoicePluginInstall.ATTEMPT) ?: return
        if (intent.action != VoicePluginInstall.CANCEL_ACTION ||
            intent.data?.scheme != "gptmobile-voice-install" ||
            intent.data?.authority != "cancel" ||
            intent.data?.pathSegments != listOf(owner)
        ) {
            return
        }
        VoicePluginInstall.cancel(context, owner)
    }
}
