package dev.chungjungsoo.gptmobile.presentation

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.StrictMode
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.HiltAndroidApp
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.RuntimePlugin
import dev.chungjungsoo.gptmobile.data.agent.AgentRunCoordinator
import dev.chungjungsoo.gptmobile.data.backup.SanitizedChatBackup
import dev.chungjungsoo.gptmobile.data.database.dao.AgentPersistenceDao
import dev.chungjungsoo.gptmobile.data.database.dao.AgentRunDao
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportIncidents
import dev.chungjungsoo.gptmobile.data.diagnostics.LocalDiagnosticsPolicy
import dev.chungjungsoo.gptmobile.data.localmodel.PendingLocalPlatformActivator
import dev.chungjungsoo.gptmobile.data.localruntime.LocalRuntime
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayNetworkRecoveryMonitor
import dev.chungjungsoo.gptmobile.data.photos.allowsPhotoReload
import dev.chungjungsoo.gptmobile.data.repository.LocalModelRepository
import dev.chungjungsoo.gptmobile.data.repository.SecretMigrationError
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.util.runSuspendCatching
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltAndroidApp
class GPTMobileApp :
    Application(),
    Configuration.Provider {
    // TODO Delete when https://github.com/google/dagger/issues/3601 is resolved.
    @Inject
    @ApplicationContext
    lateinit var context: Context

    @Inject
    lateinit var workerFactory: javax.inject.Provider<HiltWorkerFactory>

    @Inject
    lateinit var gatewayNetworkRecoveryMonitor: javax.inject.Provider<GatewayNetworkRecoveryMonitor>

    @Inject
    lateinit var durablePromptQueue: javax.inject.Provider<dev.chungjungsoo.gptmobile.data.queue.DurablePromptQueue>

    @Inject
    lateinit var semanticMemory: javax.inject.Provider<dev.chungjungsoo.gptmobile.data.memory.LocalSemanticMemory>

    @Inject lateinit var completeBackup: javax.inject.Provider<dev.chungjungsoo.gptmobile.data.backup.CompleteBackupManager>

    @Inject lateinit var conversationDatabase: javax.inject.Provider<dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2>

    @Inject lateinit var photoNetwork: javax.inject.Provider<dev.chungjungsoo.gptmobile.data.network.NetworkClient>

    @Volatile
    var secretMigrationErrors: List<SecretMigrationError> = emptyList()
        private set

    @Inject lateinit var readiness: javax.inject.Provider<dev.chungjungsoo.gptmobile.data.readiness.ChatReadinessCoordinator>

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    internal val startupDisplay = StartupDisplay()

    private suspend fun awaitOptionalStartup() {
        StartupRecoveryGate.awaitReady()
        startupDisplay.awaitIfVisible(!AppForegroundTracker.isBackgrounded)
    }

    private val isHighRamDevice: Boolean by lazy {
        runCatching {
            val actManager = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            actManager?.getMemoryInfo(memInfo)
            memInfo.totalMem >= 10L * 1024 * 1024 * 1024 // 10 GB+
        }.getOrDefault(false)
    }

    @javax.inject.Inject lateinit var invocationLedger: javax.inject.Provider<dev.chungjungsoo.gptmobile.data.accounting.InvocationLedger>

    @javax.inject.Inject lateinit var toolApprovals: javax.inject.Provider<dev.chungjungsoo.gptmobile.data.permissions.ToolApprovalManager>

    @javax.inject.Inject lateinit var conversationDeletion: javax.inject.Provider<dev.chungjungsoo.gptmobile.data.privacy.ConversationDeletion>

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        dev.chungjungsoo.gptmobile.PlayPluginDelivery.attach(this)
    }

    override fun onCreate() {
        val startupStartTime = SystemClock.elapsedRealtime()

        // Provider fields keep the child process from eagerly opening Room or starting app services.
        dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.initialize(this)
        RuntimePlugin.initialize(this)
        super.onCreate()
        dev.chungjungsoo.gptmobile.data.localmodel.LinkedModelSources.initialize(this)
        if (dev.chungjungsoo.gptmobile.data.localruntime.isInferenceProcess() || android.app.Application.getProcessName().endsWith(":image_studio")) return
        dev.chungjungsoo.gptmobile.data.security.DevicePrivacySettings.initialize(this)
        applicationScope.launch { dev.chungjungsoo.gptmobile.studio.StudioPreferences.read(this@GPTMobileApp) }
        dev.chungjungsoo.gptmobile.data.agent.tool.installWebPublisherDomains()
        IssueReportIncidents.initialize(this)
        dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.initialize(this)
        applicationScope.launch {
            val settings = startupDependencies().settingRepository()
            LocalDiagnosticsPolicy.initialize { settings.getDebugMode() }
            LocalDiagnosticsPolicy.choices.collect { enabled ->
                if (enabled != null) runCatching { IssueReportIncidents.debugPreferenceChanged(enabled) }
            }
        }
        dev.chungjungsoo.gptmobile.data.network.FreeAiRequestLimiter.shared.initialize({ java.io.File(noBackupFilesDir, "free-provider-cooldowns.json") }, requireExplicitLoad = true)
        dev.chungjungsoo.gptmobile.data.free.FreeProviderDiagnostics.initialize { java.io.File(noBackupFilesDir, "free-provider-failures.json") }
        dev.chungjungsoo.gptmobile.data.photos.SavedPhotos.shared = dev.chungjungsoo.gptmobile.data.photos.SavedPhotos(
            noBackupFilesDir,
            applicationScope,
            favorites = { conversationDatabase.get().messageDao().favoriteRepliesWithPhotos() },
            reply = { conversationDatabase.get().messageDao().rawMessage(it) },
            download = { hit, chatId ->
                dev.chungjungsoo.gptmobile.data.photos.FreePhotoTransport(photoNetwork.get()) {
                    !dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active() &&
                        startupDependencies().settingRepository().getFeatureSettings().allowsPhotoReload(chatId)
                }.reload(hit)
            }
        )
        if (dev.chungjungsoo.gptmobile.BuildConfig.DEBUG) {
            // Diagnose unexpected UI-thread disk and network blocking in development builds.
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy.Builder()
                    .detectDiskReads()
                    .detectDiskWrites()
                    .detectNetwork()
                    .penaltyLog()
                    .build()
            )
        }
        registerActivityLifecycleCallbacks(AppForegroundTracker)
        FeaturePreparation.configure(
            applicationScope,
            localModels = { startupDependencies().localModelRepository().reconcile() },
            downloads = { startupDependencies().localModelRepository().awaitActiveDownloadScheduling() }
        )
        StartupRecoveryGate.start(applicationScope) {
            val gateStartTime = SystemClock.elapsedRealtime()
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                dev.chungjungsoo.gptmobile.studio.privateStudioCleanup.run(cacheDir)
                dev.chungjungsoo.gptmobile.data.network.FreeQuotaIdentity.initialize(java.io.File(noBackupFilesDir, "free-quota-device-key-v1"))
                dev.chungjungsoo.gptmobile.data.network.FreeAiRequestLimiter.shared.loadState()
            }
            StartupRecoveryGate.step("legacy-restore") { SanitizedChatBackup.restoreIfPresent(this@GPTMobileApp) }
            StartupRecoveryGate.step("backup-recovery") { completeBackup.get().recoverAtStartup() }
            StartupRecoveryGate.step("conversation-database") {
                dev.chungjungsoo.gptmobile.data.security.prepareStartupConversationDatabase {
                    conversationDatabase.get().openHelper.writableDatabase
                    Unit
                }
            }
            StartupRecoveryGate.step("research-observer") {
                withContext(Dispatchers.Main) {
                    androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
                        private var backgroundRelease: kotlinx.coroutines.Job? = null
                        override fun onStart(owner: androidx.lifecycle.LifecycleOwner) {
                            backgroundRelease?.cancel()
                            applicationScope.launch {
                                StartupRecoveryGate.awaitReady()
                                if (!RuntimePlugin.LOCAL.bundled && RuntimePlugin.LOCAL.companionInstalled) {
                                    startupDependencies().pendingLocalPlatformActivator().start()
                                }
                                gatewayNetworkRecoveryMonitor.get().onForeground()
                                startupDisplay.awaitIfVisible(!AppForegroundTracker.isBackgrounded)
                                dev.chungjungsoo.gptmobile.data.research.work.ResearchExaminationWorker.reconcile(this@GPTMobileApp, startupDependencies().researchArchiveRepository())
                            }
                        }
                        override fun onStop(owner: androidx.lifecycle.LifecycleOwner) {
                            backgroundRelease?.cancel()
                            backgroundRelease = applicationScope.launch {
                                delay(30_000L)
                                StartupRecoveryGate.awaitReady()
                                val startup = startupDependencies()
                                if (AppForegroundTracker.isBackgrounded && startup.agentRunCoordinator().activeRuns.value.isEmpty() && !dev.chungjungsoo.gptmobile.data.localruntime.InferenceAdmission.isExclusiveBusy) {
                                    if (RuntimePlugin.MEMORY.available) semanticMemory.get().releaseWhenIdle(0L)
                                    if (RuntimePlugin.LOCAL.available && startup.settingRepository().getFeatureSettings().localIdleMinutes > 0) {
                                        startup.localRuntime().unloadIfIdle(0L)
                                    }
                                }
                            }
                        }
                    })
                }
            }
            val startup = startupDependencies()
            conversationDeletion.get().recoverMediaDeletion()
            val temporary = conversationDatabase.get().chatRoomDao().temporaryChats()
            if (temporary.isNotEmpty()) {
                temporary.forEach { androidx.work.WorkManager.getInstance(this@GPTMobileApp).cancelAllWorkByTag("memory-chat-${it.id}") }
                conversationDeletion.get().delete(temporary)
            }
            val combinedSettings = startup.settingRepository()
            dev.chungjungsoo.gptmobile.data.free.FreeCatalogState.initialize(this@GPTMobileApp)
            dev.chungjungsoo.gptmobile.data.network.DeviceNetworkDiagnostics.initialize(this@GPTMobileApp)
            dev.chungjungsoo.gptmobile.data.free.FreeQueueJobs.initialize(this@GPTMobileApp)
            StartupRecoveryGate.step("platform-migration") { combinedSettings.migrateToPlatformV2() }
            combinedSettings.ensureFreeModels()
            startup.agentRunCoordinator().reconcileProviderWaits()
            val existingConversationIds = conversationDatabase.get().chatRoomDao().existingChatIds().toHashSet()
            combinedSettings.recoverConversationCombinedDeletions(existingConversationIds)
            val combinedJournal = dev.chungjungsoo.gptmobile.data.repository.CombinedSettingsSaveJournal(combinedSettings)
            combinedSettings.getFeatureSettings().combinedSettingsJournal.keys.filter { it in existingConversationIds }.forEach { chatId ->
                try {
                    combinedJournal.recover(chatId) { previous, next -> startup.agentPersistenceDao().applyCombinedSettings(previous, next) }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("CombinedSettings", "SAVE_RECOVERY_PENDING · chatId=$chatId · reason=${error.javaClass.simpleName}", "W")
                }
            }
            toolApprovals.get().recover()
            invocationLedger.get().recover()
            StartupRecoveryGate.step("observers") {
                if (RuntimePlugin.LOCAL.bundled) startup.pendingLocalPlatformActivator().start()
            }
            StartupRecoveryGate.step("maintenance") {
                secretMigrationErrors = runStartupMaintenance(
                    interruptPersistedWork = {
                        val interruptedAt = System.currentTimeMillis() / 1000
                        startup.agentRunDao().interruptActiveRuns(interruptedAt)
                        startup.agentPersistenceDao().cancelInterruptedToolEvents(interruptedAt)
                        val persistence = startup.agentPersistenceDao()
                        dev.chungjungsoo.gptmobile.data.agent.restoreInterruptedSummaries(
                            persistence::blankInterruptedReplies,
                            persistence::restoreInterruptedReply
                        ) {
                            Log.w(TAG, "Interrupted reply summary unavailable. The original run is retained.")
                        }
                        startup.combinedLifecycleReconciler().reconcile()
                        startup.researchStartupReconciler().reconcile()
                    },
                    migrateSecrets = startup.settingRepository()::migrateSecrets
                )
            }
            if (secretMigrationErrors.isNotEmpty()) {
                runSuspendCatching {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            this@GPTMobileApp,
                            R.string.credential_migration_warning,
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }.onFailure { error ->
                    Log.e(TAG, "Unable to show credential migration warning.", error)
                }
            }
            gatewayNetworkRecoveryMonitor.get().start()
            durablePromptQueue.get().start()
            Log.i(TAG, "Startup maintenance completed in ${SystemClock.elapsedRealtime() - gateStartTime}ms")
        }
        // An explicit local model or download request starts its own preparation
        // immediately via await(). Passive disk scans yield to the first screen.
        applicationScope.launch {
            awaitOptionalStartup()
            FeaturePreparation.start()
        }

        // Scheduling, provider inventory and hardware polling can contend for Room and
        // the credential vault. Keep them off the path to the first interactive screen.
        // The durable queue, Gateway reconnect and interrupted-run recovery remain above.
        applicationScope.launch {
            awaitOptionalStartup()
            val settings = startupDependencies().settingRepository()
            kotlinx.coroutines.flow.combine(settings.observeFeatureSettings(), settings.observePlatformV2s()) { features, profiles ->
                features to profiles.any { dev.chungjungsoo.gptmobile.data.pricing.billingProvider(it) == "OPENROUTER" }
            }.collect { (features, eligible) -> dev.chungjungsoo.gptmobile.data.pricing.PricingRefreshSchedule.reconcile(this@GPTMobileApp, features, eligible) }
        }
        applicationScope.launch {
            awaitOptionalStartup()
            val startup = startupDependencies()
            val settings = startup.settingRepository()
            kotlinx.coroutines.flow.combine(settings.observeFeatureSettings(), settings.observePlatformV2s()) { features, profiles ->
                dev.chungjungsoo.gptmobile.data.research.work.examinationConfigurationRevision(features, profiles)
            }.distinctUntilChanged().collect {
                dev.chungjungsoo.gptmobile.data.research.work.ResearchExaminationWorker.reconcile(this@GPTMobileApp, startup.researchArchiveRepository(), reconsider = true)
            }
        }
        applicationScope.launch {
            awaitOptionalStartup()
            runSuspendCatching { dev.chungjungsoo.gptmobile.data.agent.tool.GitHubEngineeringCiScheduler.recover(this@GPTMobileApp) }
                .onFailure { Log.w(TAG, "Saved GitHub checks were not scheduled. The next app start tries again.", it) }
        }

        applicationScope.launch {
            awaitOptionalStartup()
            readiness.get().start()
        }

        applicationScope.launch {
            awaitOptionalStartup()
            val startup = startupDependencies()
            val network = dev.chungjungsoo.gptmobile.data.model.WebSearchNetworkContext(this@GPTMobileApp)
            startup.settingRepository().observeFeatureSettings()
                .map { it.reuseSearchRequests && it.isToolPluginEnabled(dev.chungjungsoo.gptmobile.data.model.ToolPluginId.WEB_SEARCH) }
                .distinctUntilChanged()
                .collect { enabled ->
                    dev.chungjungsoo.gptmobile.data.research.SearchPerformanceLearning.attach(
                        startup.searchPerformanceState(),
                        canRetain = { enabled && !dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active() },
                        networkClass = network::current
                    )
                }
        }

        applicationScope.launch {
            awaitOptionalStartup()
            dev.chungjungsoo.gptmobile.data.photos.SavedPhotos.shared?.maintain()
        }

        applicationScope.launch {
            StartupRecoveryGate.awaitReady()
            while (isActive) {
                delay(60_000L)
                if (!RuntimePlugin.MEMORY.available && !RuntimePlugin.LOCAL.available) continue
                val startup = startupDependencies()
                val backgroundIdle = AppForegroundTracker.isBackgrounded && startup.agentRunCoordinator().activeRuns.value.isEmpty() && !dev.chungjungsoo.gptmobile.data.localruntime.InferenceAdmission.isExclusiveBusy
                if (RuntimePlugin.MEMORY.available) semanticMemory.get().releaseWhenIdle(if (backgroundIdle) 0L else 180_000L)
                if (RuntimePlugin.LOCAL.available) {
                    val idleMinutes = startup.settingRepository().getFeatureSettings().localIdleMinutes.coerceIn(0, 60)
                    if (idleMinutes > 0) startup.localRuntime().unloadIfIdle(if (backgroundIdle) 0L else idleMinutes * 60_000L)
                }
            }
        }

        Log.i(TAG, "GPTMobileApp.onCreate completed in ${SystemClock.elapsedRealtime() - startupStartTime}ms")
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        dev.chungjungsoo.gptmobile.data.diagnostics.IntelligenceMemoryPressure.releaseOptional("android_trim", force = true)
        dev.chungjungsoo.gptmobile.data.agent.tool.SharedToolMemoryPressure.trim()
        if (dev.chungjungsoo.gptmobile.data.localruntime.isInferenceProcess() || android.app.Application.getProcessName().endsWith(":image_studio") || !StartupRecoveryGate.ready) return
        if (RuntimePlugin.MEMORY.available) {
            applicationScope.launch {
                val memoryPressure = dev.chungjungsoo.gptmobile.data.memory.MemoryTrimPolicy.releaseImmediately(level)
                semanticMemory.get().releaseWhenIdle(if (memoryPressure) 0L else 180_000L, memoryPressure = memoryPressure, trimSignal = level)
            }
        }
        applicationScope.launch { readiness.get().trim(trimSignal = level) }
        dev.chungjungsoo.gptmobile.data.github.GitHubSessionCaches.releaseOptionalMemory()
        dev.chungjungsoo.gptmobile.presentation.ui.chat.clearChatRenderingCaches()
        if (!RuntimePlugin.LOCAL.available) return
        val hasActiveRuns = runCatching {
            startupDependencies().agentRunCoordinator().activeRuns.value.isNotEmpty()
        }.getOrDefault(false)

        // Never unload engine while background generation or agent runs are currently executing
        if (hasActiveRuns) {
            return
        }

        if (dev.chungjungsoo.gptmobile.data.memory.MemoryTrimPolicy.releaseLocalModel(level, android.os.Build.VERSION.SDK_INT, isHighRamDevice)) {
            applicationScope.launch {
                startupDependencies().localRuntime().unloadIfIdle(0L)
            }
        }
    }

    override val workManagerConfiguration: Configuration
        get() {
            check(!dev.chungjungsoo.gptmobile.data.localruntime.isInferenceProcess()) { "WorkManager belongs to the main process" }
            return Configuration.Builder()
                .setWorkerFactory(workerFactory.get())
                .build()
        }

    private fun startupDependencies(): StartupDependencies = EntryPointAccessors.fromApplication(
        this,
        StartupDependencies::class.java
    )

    private companion object {
        const val TAG = "GPTMobileApp"
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface StartupDependencies {
    fun searchPerformanceState(): dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore
    fun gatewayEngineeringRepository(): dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringRepository
    fun pendingLocalPlatformActivator(): PendingLocalPlatformActivator
    fun localModelRepository(): LocalModelRepository
    fun settingRepository(): SettingRepository
    fun agentRunDao(): AgentRunDao
    fun agentPersistenceDao(): AgentPersistenceDao
    fun combinedLifecycleReconciler(): dev.chungjungsoo.gptmobile.data.agent.CombinedLifecycleReconciler
    fun researchArchiveRepository(): dev.chungjungsoo.gptmobile.data.research.feature.ResearchArchiveRepository
    fun researchStartupReconciler(): dev.chungjungsoo.gptmobile.data.research.ResearchStartupReconciler
    fun localRuntime(): LocalRuntime
    fun agentRunCoordinator(): AgentRunCoordinator
}
