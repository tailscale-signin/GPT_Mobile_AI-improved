package dev.chungjungsoo.gptmobile.presentation.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dagger.Lazy
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.EntryPointAccessors
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.agent.ActiveAgentRun
import dev.chungjungsoo.gptmobile.data.agent.AgentRunCoordinator
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.localruntime.LocalInferencePhase
import dev.chungjungsoo.gptmobile.data.repository.ChatRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.research.ResearchBackgroundRuns
import dev.chungjungsoo.gptmobile.data.research.ResearchDispatchLifecycle
import dev.chungjungsoo.gptmobile.data.research.ResearchExecutionRecord
import dev.chungjungsoo.gptmobile.presentation.AppForegroundTracker
import dev.chungjungsoo.gptmobile.presentation.StartupDependencies
import dev.chungjungsoo.gptmobile.presentation.ui.main.MainActivity
import dev.chungjungsoo.gptmobile.util.runSuspendCatching
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@AndroidEntryPoint
class AgentRunForegroundService : Service() {

    @Inject
    lateinit var coordinatorProvider: Lazy<AgentRunCoordinator>
    private val agentRunCoordinator get() = coordinatorProvider.get()

    @Inject
    lateinit var settingsProvider: Lazy<SettingRepository>
    private val settingRepository get() = settingsProvider.get()

    @Inject
    lateinit var chatsProvider: Lazy<ChatRepository>
    private val chatRepository get() = chatsProvider.get()

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var activeRunsJob: Job? = null
    private var idleStopJob: Job? = null
    private var latestStartId = 0
    private var wakeLock: PowerManager.WakeLock? = null
    private var wakeLockRenewal: Job? = null
    private val serviceInstanceId = java.util.UUID.randomUUID().toString()
    private val createdAtMs = SystemClock.elapsedRealtime()
    private var stopReason = NO_STOP_RECEIPT
    private var wasActive = false
    private var isForeground = false
    private var lastOrdinaryRun: ActiveAgentRun? = null
    private var lastActiveChatId: Int? = null
    private var lastProgressMessageId: Int? = null
    private var lastNotificationUpdateTime = 0L
    private var lastNotificationText: String? = null

    override fun onCreate() {
        super.onCreate()
        // Lazy injection keeps databases/model initialization out of the promotion deadline.
        AppLogRecorder.record("AgentService", "SERVICE_CREATED · serviceId=$serviceInstanceId · elapsedMs=${SystemClock.elapsedRealtime()}")
        createNotificationChannel()
        updateNotification(emptyList())
        acquireWakeLock()
    }

    private fun observeActiveRuns() {
        activeRunsJob = serviceScope.launch {
            agentRunCoordinator.activeRuns
                .map { runsMap ->
                    val runs = runsMap.values.toList()
                    val summaries = runs.map {
                        ActiveRunSummary(
                            runId = it.runId,
                            profileUid = it.profileUid,
                            phase = it.phase,
                            gatewayStage = it.gatewayStage,
                            gatewayMessage = it.gatewayMessage,
                            gatewayCheckpoint = it.gatewayCheckpoint
                        )
                    }
                    val active = runs.isNotEmpty()
                    Triple(active, summaries, runs)
                }
                .distinctUntilChanged { old, new ->
                    old.first == new.first && old.second == new.second
                }
                .collect { (isActive, _, runs) ->
                    if (isActive) {
                        idleStopJob?.cancel()
                        // Research finalizes per accepted root. Do not also alert on service idle.
                        runs.firstOrNull { it.researchRootWorkId == null }?.let { lastOrdinaryRun = it }
                        updateNotification(runs)
                        wasActive = true
                    } else {
                        scheduleIdleStop()
                    }
                }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        idleStopJob?.cancel()
        if (intent?.action != ACTION_CANCEL_ALL && stopReason != NO_STOP_RECEIPT) {
            // This instance outlived an earlier cancellation. The new work has its own outcome and notification.
            stopReason = NO_STOP_RECEIPT
            wasActive = false
        }
        acquireWakeLock()
        // Re-promote an existing instance if a previous run was stopping.
        updateNotification(agentRunCoordinator.activeRuns.value.values.toList())
        AppLogRecorder.record("AgentService", "START_DELIVERED · serviceId=$serviceInstanceId · startId=$startId · activeRunIds=${agentRunCoordinator.activeRuns.value.keys.joinToString(",")} · elapsedMs=${SystemClock.elapsedRealtime()}")
        if (activeRunsJob == null) observeActiveRuns()
        if (intent?.action == ACTION_CANCEL_ALL) {
            stopReason = "USER_CANCEL_ALL"
            agentRunCoordinator.cancelAll()
            scheduleIdleStop()
            return START_NOT_STICKY
        }
        if (agentRunCoordinator.activeRuns.value.isEmpty()) scheduleIdleStop()
        return START_NOT_STICKY
    }

    private fun scheduleIdleStop() {
        idleStopJob?.cancel()
        val startId = latestStartId
        idleStopJob = serviceScope.launch {
            // Let a queued restart publish its active run before deciding to stop.
            delay(500)
            if (startId != latestStartId || agentRunCoordinator.activeRuns.value.isNotEmpty()) return@launch
            if (shouldNotifyAgentRunsCompleted(wasActive, false, AppForegroundTracker.isBackgrounded, stopReason)) {
                kotlinx.coroutines.withTimeoutOrNull(3000) { showCompletionNotification() }
            }
            if (startId != latestStartId || agentRunCoordinator.activeRuns.value.isNotEmpty()) return@launch
            // stopSelfResult protects a later start; do not remove foreground status first.
            if (stopSelfResult(startId)) {
                ServiceCompat.stopForeground(this@AgentRunForegroundService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                isForeground = false
                promoted.value = false
                if (stopReason !in setOf("USER_CANCEL_ALL", "PLATFORM_TIMEOUT")) stopReason = if (wasActive) "ACTIVE_RUNS_SETTLED" else "NO_ACTIVE_RUN_OBSERVED"
                AppLogRecorder.record("AgentService", "STOPPED · serviceId=$serviceInstanceId · startId=$startId · reason=$stopReason · lifetimeMs=${SystemClock.elapsedRealtime() - createdAtMs} · activeRunCount=0 · providerOutcome=SEE_RUN_RECEIPTS")
            }
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopReason = "PLATFORM_TIMEOUT"
        AppLogRecorder.record("AgentService", "PLATFORM_TIMEOUT · startId=$startId · type=$fgsType · checkpointed evidence retained", "W")
        // Android's time limit ends this observer, not the user's accepted
        // gateway work. Preserve INTERRUPTED and its saved job identity so
        // reopening can reconcile the same result without replaying a prompt.
        agentRunCoordinator.interruptAll()
        releaseWakeLock()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        isForeground = false
        promoted.value = false
        stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        AppLogRecorder.record("AgentService", "SERVICE_DESTROYED · serviceId=$serviceInstanceId · reason=$stopReason · activeRunIds=${agentRunCoordinator.activeRuns.value.keys.joinToString(",")} · lifetimeMs=${SystemClock.elapsedRealtime() - createdAtMs}")
        promoted.value = false
        activeRunsJob?.cancel()
        serviceScope.cancel()
        releaseWakeLock()
        super.onDestroy()
    }

    private fun acquireWakeLock() {
        val lock = wakeLock ?: (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKELOCK_TAG)
            .apply { setReferenceCounted(false) }
            .also { wakeLock = it }
        lock.acquire(WAKELOCK_TIMEOUT_MS)
        if (wakeLockRenewal?.isActive == true) return
        // The timeout still frees the CPU if this process hangs. Work that is really running extends it.
        wakeLockRenewal = serviceScope.launch {
            while (true) {
                delay(WAKELOCK_RENEWAL_MS)
                if (agentRunCoordinator.activeRuns.value.isNotEmpty()) wakeLock?.acquire(WAKELOCK_TIMEOUT_MS)
            }
        }
    }

    private fun releaseWakeLock() {
        wakeLockRenewal?.cancel()
        wakeLockRenewal = null
        wakeLock?.let {
            if (it.isHeld) {
                it.release()
            }
        }
        wakeLock = null
    }

    private fun updateNotification(activeRuns: List<ActiveAgentRun>) {
        val contentText = resolveNotificationContentText(this, activeRuns)
        val now = SystemClock.uptimeMillis()

        // Several tasks can have identical status text. A handoff must immediately retarget the tap.
        val target = activeRuns.firstOrNull()
        val sameTarget = target?.chatId == lastActiveChatId && target?.assistantMessageId == lastProgressMessageId
        if (isForeground && sameTarget && contentText == lastNotificationText && (now - lastNotificationUpdateTime < NOTIFICATION_THROTTLE_MS)) {
            return
        }

        lastActiveChatId = target?.chatId
        lastProgressMessageId = target?.assistantMessageId
        lastNotificationText = contentText
        lastNotificationUpdateTime = now

        val notification = buildNotification(contentText, activeRuns)
        if (!isForeground) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
            )
            isForeground = true
            promoted.value = true
            AppLogRecorder.record("AgentService", "FOREGROUND_ENTERED · elapsedMs=${SystemClock.elapsedRealtime()}")
        } else {
            val manager = getSystemService(NotificationManager::class.java)
            manager?.notify(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(contentText: String, activeRuns: List<ActiveAgentRun>): Notification {
        // Use the new fancy AI notification icon
        val openApp = buildOpenAppPendingIntent(1, lastActiveChatId, lastProgressMessageId)

        val cancelIntent = Intent(this, AgentRunForegroundService::class.java).apply {
            action = ACTION_CANCEL_ALL
        }
        val cancelRuns = PendingIntent.getService(
            this,
            0,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_ai_notification)
            .setContentTitle(getString(R.string.agent_notification_title))
            .setContentText(contentText)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .addAction(0, getString(R.string.cancel_agent_runs), cancelRuns)

        val run = activeRuns.singleOrNull()
        val gatewayProgress = run?.let(::resolveGatewayProgressPercent)

        if (Build.VERSION.SDK_INT >= 36 && run != null) {
            val progressStyle = NotificationCompat.ProgressStyle()
                .addProgressSegment(NotificationCompat.ProgressStyle.Segment(20))
                .addProgressSegment(NotificationCompat.ProgressStyle.Segment(20))
                .addProgressSegment(NotificationCompat.ProgressStyle.Segment(20))
                .addProgressSegment(NotificationCompat.ProgressStyle.Segment(20))
                .addProgressSegment(NotificationCompat.ProgressStyle.Segment(20))

            if (gatewayProgress != null) {
                progressStyle.setProgress(gatewayProgress)
            } else {
                progressStyle.setProgressIndeterminate(true)
            }
            builder.setStyle(progressStyle)
        } else {
            builder.setProgress(0, 0, true)
        }

        return builder.build()
    }

    private suspend fun showCompletionNotification() {
        val ordinary = lastOrdinaryRun ?: return
        lastOrdinaryRun = null
        val features = runSuspendCatching { settingRepository.getFeatureSettings() }.getOrNull()
        if (features?.responseNotifications == false) return

        val chatId = ordinary.chatId.takeIf { it > 0 }
        val targetMessageId = ordinary.assistantMessageId
        val platformName = ordinary.profileUid.let { uid ->
            settingRepository.fetchPlatformV2s().firstOrNull { it.uid == uid }?.name
        }
        val room = chatId?.takeIf { it > 0 }?.let { chatRepository.fetchChatRoom(it) }
        val completedMessage = chatId?.takeIf { it > 0 }?.let { chatRepository.completionMessage(it, targetMessageId) }

        if (targetMessageId != null && completedMessage?.id != targetMessageId) return
        if (completedMessage?.timeline?.any { it.researchDeliveryReceipt != null } == true) return
        val title = room?.title?.takeIf { it.isNotBlank() }
            ?: platformName?.takeIf { it.isNotBlank() }
                ?.let { getString(R.string.agent_completion_platform_title, it) }
            ?: getString(R.string.agent_completion_notification_title)

        val preview = completedMessage?.content
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            ?.take(360)
            ?.takeIf { it.isNotBlank() }
            ?: getString(R.string.agent_completion_notification_text)

        val manager = getSystemService(NotificationManager::class.java)
        manager?.notify(
            COMPLETION_NOTIFICATION_BASE_ID + (chatId ?: 0).coerceAtLeast(0),
            buildCompletionNotification(title, preview, chatId, completedMessage?.id ?: targetMessageId)
        )
        triggerCompletionVibration()
    }

    private fun triggerCompletionVibration() {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vibratorManager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vibratorManager?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }

            vibrator?.let { vib ->
                if (vib.hasVibrator()) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        // Double pulse pattern: wait 0ms, buzz 150ms, wait 100ms, buzz 250ms
                        val timings = longArrayOf(0, 150, 100, 250)
                        val amplitudes = intArrayOf(0, VibrationEffect.DEFAULT_AMPLITUDE, 0, VibrationEffect.DEFAULT_AMPLITUDE)
                        val effect = VibrationEffect.createWaveform(timings, amplitudes, -1)
                        vib.vibrate(effect)
                    } else {
                        @Suppress("DEPRECATION")
                        vib.vibrate(longArrayOf(0, 150, 100, 250), -1)
                    }
                }
            }
        }
    }

    private fun buildCompletionNotification(
        title: String,
        preview: String,
        chatId: Int?,
        targetMessageId: Int?
    ): Notification = NotificationCompat.Builder(this, COMPLETION_CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_ai_notification)
        .setContentTitle(title)
        .setContentText(preview)
        .setStyle(NotificationCompat.BigTextStyle().bigText(preview))
        .setSubText("AI response complete")
        .setContentIntent(buildOpenAppPendingIntent(2, chatId, targetMessageId))
        .setAutoCancel(true)
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setCategory(NotificationCompat.CATEGORY_MESSAGE)
        .build()

    private fun buildOpenAppPendingIntent(
        requestCode: Int,
        chatId: Int? = null,
        targetMessageId: Int? = null
    ): PendingIntent {
        val openAppIntent = Intent().setClass(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (requestCode == 2) identifier = "reply/$chatId/$targetMessageId"
            if (chatId != null && chatId > 0) {
                putExtra(MainActivity.EXTRA_CHAT_ROOM_ID, chatId)
                putExtra(MainActivity.EXTRA_NOTIFICATION_EVENT_ID, java.util.UUID.randomUUID().toString())
            }
            if (targetMessageId != null && targetMessageId > 0) {
                putExtra(MainActivity.EXTRA_TARGET_MESSAGE_ID, targetMessageId)
            }
        }
        return PendingIntent.getActivity(
            this,
            requestCode,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        manager?.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.agent_notification_channel),
                NotificationManager.IMPORTANCE_LOW
            )
        )
        manager?.createNotificationChannel(
            NotificationChannel(
                COMPLETION_CHANNEL_ID,
                getString(R.string.agent_completion_notification_title),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = getString(R.string.agent_completion_notification_text)
                enableVibration(true)
            }
        )
    }

    companion object {
        private val promoted = MutableStateFlow(false)
        private const val CHANNEL_ID = "agent_runs"
        private const val COMPLETION_CHANNEL_ID = "agent_completion"
        private const val NOTIFICATION_ID = 8001
        private const val COMPLETION_NOTIFICATION_BASE_ID = 9000
        internal const val ACTION_CANCEL_ALL = "dev.chungjungsoo.gptmobile.action.CANCEL_AGENT_RUNS"
        private const val WAKELOCK_TAG = "dev.chungjungsoo.gptmobile:agent_execution_wakelock"
        private const val WAKELOCK_TIMEOUT_MS = 60 * 60 * 1000L // 1 hour max safeguard
        internal const val WAKELOCK_RENEWAL_MS = 30 * 60 * 1000L
        private const val NO_STOP_RECEIPT = "SERVICE_DESTROYED_WITHOUT_STOP_RECEIPT"
        private const val NOTIFICATION_THROTTLE_MS = 500L // Throttle notification updates

        internal fun isResearchInBackground(lifecycle: ResearchDispatchLifecycle): Boolean =
            AppForegroundTracker.isBackgrounded || ResearchBackgroundRuns.wasRequested(lifecycle.rootWorkId, lifecycle.attempt.attemptId)

        internal suspend fun publishResearchCompletion(
            context: Context,
            lifecycle: ResearchDispatchLifecycle,
            settled: ResearchExecutionRecord?,
            message: MessageV2,
            checkpoint: String?,
            chats: ChatRepository,
            settings: SettingRepository,
            background: Boolean
        ) {
            val root = lifecycle.rootWorkId
            val attemptId = lifecycle.attempt.attemptId
            try {
                if (!lifecycle.persistent || settled == null || settled.accepted.rootWorkId != root) return
                if (!background) return
                val target = researchNotificationTarget(settled, attemptId, lifecycle.runId, message.id, checkpoint) ?: return
                if (message.chatId != target.chatId || !settings.getFeatureSettings().responseNotifications) return
                val room = chats.fetchChatRoom(target.chatId) ?: return
                if (room.isTemporary || room.privacyModeLocked || room.privacyModeEnabled || dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active()) return
                withContext(Dispatchers.IO) { ResearchCompletionNotifications.post(context, target) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // Notification failure must not change a committed report or restart a provider call.
                AppLogRecorder.record("Research", "NOTIFICATION_UNAVAILABLE · ${error.javaClass.simpleName}", "W")
            } finally {
                if (settled?.attempt?.state?.terminal == true) ResearchBackgroundRuns.clear(root, attemptId)
            }
        }

        fun canStartNow(): Boolean = promoted.value || !AppForegroundTracker.isBackgrounded

        /**
         * The singleton coordinator owns the running jobs independently of the chat screen.
         * Do not leave the screen until Android actually promotes this service. A one-off tap
         * also works with automatic background generation disabled, without changing that setting.
         */
        suspend fun requestResearchBackground(context: Context, rootWorkId: String): String? = withContext(Dispatchers.Main.immediate) {
            val app = context.applicationContext
            val coordinator = EntryPointAccessors.fromApplication(app, StartupDependencies::class.java).agentRunCoordinator()
            val attempt = coordinator.activeResearchAttemptId(rootWorkId)
                ?: return@withContext "Research is no longer active. Check its latest status."
            try {
                start(app)
            } catch (_: RuntimeException) {
                return@withContext "Android could not start background research. Keep the app open."
            }
            if (withTimeoutOrNull(4000) { promoted.first { it } } != true) {
                return@withContext "Waiting for Android to allow background research. Keep the app open."
            }
            ResearchBackgroundRuns.mark(rootWorkId, attempt)
            if (coordinator.activeResearchAttemptId(rootWorkId) != attempt) {
                ResearchBackgroundRuns.clear(rootWorkId, attempt)
                return@withContext "Research changed. Check its latest status."
            }
            null
        }

        @androidx.annotation.MainThread
        fun start(context: Context) {
            // Active runs are published before this call. The existing observer updates the
            // notification; a contributor-to-writer handoff must not request a background start.
            if (promoted.value) return
            AppLogRecorder.record("AgentService", "START_REQUESTED · elapsedMs=${SystemClock.elapsedRealtime()}")
            ContextCompat.startForegroundService(
                context,
                Intent(context, AgentRunForegroundService::class.java)
            )
        }
    }
}

private data class ActiveRunSummary(
    val runId: String,
    val profileUid: String,
    val phase: LocalInferencePhase?,
    val gatewayStage: String?,
    val gatewayMessage: String?,
    val gatewayCheckpoint: Int?
)

internal fun resolveNotificationContentText(context: Context, activeRuns: List<ActiveAgentRun>): String {
    val count = activeRuns.size.coerceAtLeast(1)
    if (activeRuns.size == 1) {
        val singleRun = activeRuns.first()
        if (singleRun.researchRootWorkId != null) return "Research in progress"
        singleRun.gatewayMessage?.takeIf { it.isNotBlank() }?.let { return it.take(120) }
        singleRun.gatewayStage?.takeIf { it.isNotBlank() }?.let {
            return it.replace('_', ' ').replaceFirstChar(Char::uppercase)
        }
        when (singleRun.phase) {
            LocalInferencePhase.PREFILL -> return context.getString(R.string.agent_run_phase_prefill)
            LocalInferencePhase.GENERATING -> return context.getString(R.string.agent_run_phase_generating)
            LocalInferencePhase.QUEUED -> return "Waiting for local model"
            LocalInferencePhase.INSPECTING -> return "Checking model"
            LocalInferencePhase.LOADING -> return "Loading model"
            LocalInferencePhase.CANCELLING -> return "Stopping local model"
            LocalInferencePhase.RESETTING -> return "Resetting local runtime"
            null -> Unit
        }
    }
    return context.resources.getQuantityString(R.plurals.agent_runs_active, count, count)
}

internal fun resolveGatewayProgressPercent(run: ActiveAgentRun): Int? {
    val stage = run.gatewayStage?.lowercase()?.replace('-', '_') ?: return null
    return when {
        stage.contains("complete") -> 100
        stage.contains("final") || stage.contains("synth") -> 90
        stage.contains("verify") || stage.contains("test") || stage.contains("review") -> 75
        stage.contains("tool") || stage.contains("research") || stage.contains("prefetch") -> 55
        stage.contains("model") || stage.contains("reason") || stage.contains("generat") -> 35
        stage.contains("memory") || stage.contains("context") || stage.contains("plan") || stage.contains("preflight") -> 20
        stage.contains("start") || stage.contains("resum") -> 5
        else -> null
    }
}

internal fun shouldNotifyAgentRunsCompleted(
    wasActive: Boolean,
    isActive: Boolean,
    isAppBackground: Boolean,
    stopReason: String? = null
): Boolean = wasActive && !isActive && isAppBackground && stopReason !in setOf("USER_CANCEL_ALL", "PLATFORM_TIMEOUT")

internal fun shouldInterruptAgentRunsOnDestroy(stoppedBecauseInactive: Boolean, hasActiveRuns: Boolean): Boolean = !stoppedBecauseInactive && hasActiveRuns
