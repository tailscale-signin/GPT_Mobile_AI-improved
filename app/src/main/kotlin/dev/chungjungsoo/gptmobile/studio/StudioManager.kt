package dev.chungjungsoo.gptmobile.studio

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.database.dao.ChatRoomV2Dao
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private fun workName(id: String) = "nexus-image-$id"

internal object StudioLibrary {
    private val stores = mutableMapOf<File, StudioJournal>()

    @Synchronized
    fun get(context: Context): StudioJournal {
        val dir = File(context.noBackupFilesDir, "image-studio/library")
        return stores.getOrPut(dir) { StudioJournal(dir) }
    }

    suspend fun erase(context: Context, roomId: Int): Boolean {
        if (roomId <= 0 || !File(context.noBackupFilesDir, "image-studio/library").exists()) return true
        val journal = get(context)
        journal.load()
        var success = true
        journal.jobs.value.filter { it.roomId == roomId }.forEach { job ->
            try {
                if (journal.active(job.id) { it.copy(stage = StudioStage.STOPPED) } != null) {
                    WorkManager.getInstance(context).cancelUniqueWork(workName(job.id))
                }
                journal.remove(job.id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                success = false
            }
        }
        return success
    }
}

internal fun studioFailure(error: Throwable): String {
    if (error is SecurityException) return "Access denied. Check photo permissions and the selected connection."
    if (error is IOException) return "Could not read the photo, write a file or reach the selected renderer."
    val message = error.message.orEmpty()
    return if ((error is IllegalArgumentException || error is IllegalStateException) &&
        message.length in 1..220 &&
        message.none { it in "/\\@?=&\n" } &&
        !message.contains("failed requirement", true) &&
        !message.contains("check failed", true)
    ) {
        message
    } else {
        "Unable to render. Check the model, connection and image settings."
    }
}

internal val ChatRoomV2.privateStudio get() = isTemporary || privacyModeLocked || privacyModeEnabled

internal suspend fun StudioJournal.renderTimedOut(id: String) {
    currentCoroutineContext().ensureActive()
    active(id) { it.copy(stage = StudioStage.FAILED, status = "The renderer timed out. Check its progress before trying again.", preview = null, eta = null) }
}

@Singleton
class StudioManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingRepository,
    private val rooms: ChatRoomV2Dao,
    private val privacy: PrivacyModeStore
) {
    internal val library by lazy { StudioLibrary.get(context) }
    private val providers by lazy { StudioProviders(context) }
    private fun requireEnabled() {
        check(StudioPreferences.read(context).imageEnabled) { "Enable Image Studio in Plugins & Tools." }
    }

    private val deviceGate = Mutex()
    private val imageMarketReads = Semaphore(2)
    private val recovery = Mutex()
    private var recovered = false
    private val sessionRoot by lazy {
        File(context.cacheDir, "studio-private").also {
            privateStudioCleanup.run(context.cacheDir)
            check(it.mkdirs() || it.isDirectory)
        }
    }

    internal suspend fun open() = withContext(Dispatchers.IO) {
        recovery.withLock {
            if (recovered) return@withLock
            sessionRoot
            library.load()
            library.jobs.value.filter { it.active }.forEach { schedule(it) }
            recovered = true
        }
    }

    internal suspend fun privateSession(): StudioJournal = withContext(Dispatchers.IO) {
        StudioJournal(File(sessionRoot, UUID.randomUUID().toString()), true).apply { load() }
    }

    private suspend fun profiles(): List<PlatformV2> = settings.observePlatformV2s().first()
        .filter { it.enabled && !settings.providerActivationRequired(it) }

    internal suspend fun imageMarkets(skipProfiles: Set<String> = emptySet()): List<GatewayImageMarket> = withContext(Dispatchers.IO) {
        requireEnabled()
        PrivacyModeStore.requireUnprotectedTransport()
        val profiles = profiles().filter { studioProfileMatches(it, StudioRoute.GATEWAY) }
        coroutineScope {
            profiles.filter { profile -> profiles.count { it.uid == profile.uid } == 1 }.map { profile ->
                async {
                    if (profile.uid in skipProfiles) return@async unavailableImageMarket(profile)
                    imageMarketReads.withPermit {
                        try {
                            withTimeoutOrNull(12_000) { providers.imageMarket(profile) }
                                ?: unavailableImageMarket(profile)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            unavailableImageMarket(profile)
                        }
                    }
                }
            }.awaitAll()
        }
    }

    private fun unavailableImageMarket(profile: PlatformV2) = GatewayImageMarket(
        profile.uid,
        profile.name,
        "",
        false,
        "",
        emptyList(),
        "Unable to reach this Gateway. Check its connection and refresh."
    )

    internal suspend fun changeImageMarket(market: GatewayImageMarket, action: String, model: String): GatewayImageMarket =
        withContext(Dispatchers.IO) {
            requireEnabled()
            PrivacyModeStore.requireUnprotectedTransport()
            check(market.online) { "Refresh the Gateway connection before changing its models." }
            val offer = market.offers.singleOrNull { it.id == model }
            check(offer != null && market.permits(offer, action)) { "The model's status changed. Refresh the marketplace." }
            val profile = profiles().singleOrNull { it.uid == market.profileUid && studioProfileMatches(it, StudioRoute.GATEWAY) }
                ?: error("Gateway profile changed. Refresh the marketplace.")
            providers.imageMarket(profile, action, model, market.authority)
        }

    internal suspend fun imageOfferModels(market: GatewayImageMarket, offerId: String): List<StudioModel> = withContext(Dispatchers.IO) {
        requireEnabled()
        PrivacyModeStore.requireUnprotectedTransport()
        check(market.online) { "Refresh the Gateway connection before selecting a model." }
        val profile = profiles().singleOrNull { it.uid == market.profileUid && studioProfileMatches(it, StudioRoute.GATEWAY) }
            ?: error("Gateway profile changed. Refresh the marketplace.")
        val current = providers.imageMarket(profile, authority = market.authority)
        val offer = current.offers.singleOrNull { it.id == offerId }
            ?: error("The model catalog changed. Refresh the marketplace.")
        check(offer.canSelect) { "This model is not ready for selection. Refresh the marketplace." }
        val models = providers.models(listOf(profile), StudioRoute.GATEWAY)
        PrivacyModeStore.requireUnprotectedTransport()
        current.modelsFor(offer, models).also {
            check(it.isNotEmpty()) { "The installed model is unavailable. Refresh models on the PC." }
        }
    }

    internal suspend fun saveImageDefault(model: StudioModel) = withContext(Dispatchers.IO) {
        requireEnabled()
        PrivacyModeStore.requireUnprotectedTransport()
        require(
            model.route == StudioRoute.GATEWAY &&
                model.unavailableReason.isBlank() &&
                StudioOperation.CREATE in model.operations &&
                model.minReferences == 0
        ) {
            "Choose a model that can create images without a reference as the default."
        }
        val profile = resolve(model) ?: error("Gateway profile changed. Refresh models.")
        val client = providers.transport(profile, StudioRoute.GATEWAY, directImageGateway = true)
        check(client.authority == model.authority) { "Gateway connection changed. Refresh models." }
        StudioPreferences.update(context) {
            it.copy(image = it.image.changeModel(StudioRoute.GATEWAY, model.key))
        }
    }

    private suspend fun resolve(model: StudioModel): PlatformV2? {
        StudioPreferences.read(context).permitImage(model)
        if (model.route == StudioRoute.DEVICE) return null
        check(!privacy.state.value.enabled) { "Privacy mode only allows on-device images." }
        if (model.route == StudioRoute.FREE || model.route == StudioRoute.HORDE && model.provider == "horde") {
            check(StudioPreferences.read(context).freeProviders && FreeProfiles.revision(context, model.provider) == model.authority.substringBefore(':')) {
                "Image profile changed. Refresh models."
            }
            if (model.route != StudioRoute.FREE || !freeSource(model.provider).onPc) return null
            check(model.profileUid.isNotBlank() && ':' in model.authority)
        }
        if (model.profileUid.isBlank() && model.route == StudioRoute.HORDE) return null
        return checkNotNull(profiles().singleOrNull { it.uid == model.profileUid }) {
            "Enable the selected image profile and check its permissions."
        }
    }

    internal suspend fun catalog(route: StudioRoute, privateMode: Boolean) = withContext(Dispatchers.IO) {
        requireEnabled()
        if (route == StudioRoute.DEVICE) {
            providers.models(emptyList(), route) + StudioFiles.tools
        } else {
            check(!privateMode && !privacy.state.value.enabled) { "Privacy mode only allows on-device images." }
            val prefs = StudioPreferences.read(context)
            if (prefs.freeOnly && route == StudioRoute.GEMINI) return@withContext emptyList()
            providers.models(if (route == StudioRoute.HORDE) emptyList() else profiles(), route)
                .filter { !prefs.freeOnly || it.route != StudioRoute.OPENROUTER || it.verifiedFreeRouterImage }
        }
    }

    internal suspend fun lookupImageModel(id: String, privateMode: Boolean) = withContext(Dispatchers.IO) {
        requireEnabled()
        check(!privateMode && !privacy.state.value.enabled) { "Privacy mode only allows on-device images." }
        val prefs = StudioPreferences.read(context)
        providers.lookupImageModel(profiles(), id)
            .filter { !prefs.freeOnly || it.verifiedFreeRouterImage }
    }

    private suspend fun verifyOwner(job: StudioJob) {
        if (job.roomId == 0) return
        val room = rooms.getChatRoom(job.roomId)
        check(room != null && room.createdAt == job.roomCreated && !room.privateStudio) {
            "The conversation was removed or its privacy changed."
        }
    }

    internal suspend fun submit(store: StudioJournal, room: ChatRoomV2?, turn: Int, request: StudioRequest): StudioJob =
        withContext(Dispatchers.IO) {
            requireEnabled()
            StudioPolicy.validate(request, store.ephemeral)
            check(room == null || room.id > 0 && room.privateStudio == store.ephemeral)
            resolve(request.model)
            val fresh = StudioJob(roomId = room?.id ?: 0, roomCreated = room?.createdAt ?: 0, afterTurn = turn, request = request)
            val dir = store.directory(fresh.id)
            request.checkStorage(dir)
            var recorded = false
            try {
                val job = fresh.copy(request = StudioFiles.stage(context, dir, request))
                if (!store.ephemeral) verifyOwner(job)
                currentCoroutineContext().ensureActive()
                withContext(NonCancellable) {
                    requireEnabled()
                    store.add(job)
                    recorded = true
                    if (!store.ephemeral) {
                        try {
                            schedule(job)
                        } catch (e: Exception) {
                            store.active(job.id) { it.copy(stage = StudioStage.FAILED, status = "Could not queue this image.") }
                            throw e
                        }
                    }
                    request.mask?.let(::File)?.takeIf { it.parentFile == File(context.cacheDir, "studio-masks") }?.delete()
                }
                job
            } finally {
                if (!recorded) dir.deleteRecursively()
            }
        }

    private fun schedule(job: StudioJob, policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP) {
        val id = job.id
        val request = OneTimeWorkRequestBuilder<StudioWorker>()
            .apply {
                if (job.request.model.cloud) setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            }
            .setInputData(workDataOf("studioJob" to id))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(workName(id), policy, request)
            .result.get(15, TimeUnit.SECONDS)
    }

    internal suspend fun resume(id: String) = withContext(Dispatchers.IO) {
        requireEnabled()
        val row = library.resumeRemote(id)
        try {
            schedule(row, ExistingWorkPolicy.REPLACE)
        } catch (e: Exception) {
            library.active(id) { if (it == row) it.copy(stage = StudioStage.PAUSED, status = "Could not resume. Try again.") else it }
            throw e
        }
    }

    internal suspend fun stop(store: StudioJournal, id: String) = withContext(Dispatchers.IO) {
        val stopped = store.active(id) {
            it.copy(
                stage = if (it.remoteId != null && it.request.model.route.paidRender) StudioStage.PAUSED else StudioStage.STOPPED,
                status = if (it.request.model.cloud) "Stopped here. A submitted cloud render may still finish and incur a charge." else "Stopped",
                preview = null
            )
        } ?: return@withContext
        if (!store.ephemeral) WorkManager.getInstance(context).cancelUniqueWork(workName(id))
        val model = stopped.request.model
        val remote = stopped.remoteId ?: return@withContext
        try {
            withTimeoutOrNull(10000) { providers.cancel(model, resolve(model), remote) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Local terminal state wins even when the remote worker cannot be reached.
        }
    }

    /** Only poll an existing remote job after interruption. Never resend an uncertain paid request. */
    internal suspend fun execute(store: StudioJournal, id: String, attempt: Int): Boolean {
        store.load()
        // Unique WorkManager chains normally serialize jobs. Also guard immediate private
        // execution and overlap between a cancelled worker and its replacement.
        return store.singleExecution(id) { executeOnce(store, id, attempt) }
    }

    private suspend fun executeOnce(store: StudioJournal, id: String, attempt: Int): Boolean {
        val initial = store.jobs.value.singleOrNull { it.id == id && it.active } ?: return true
        if (initial.stage == StudioStage.QUEUED && !StudioPreferences.read(context).imageEnabled) {
            store.active(id) {
                if (store.ephemeral) {
                    it.copy(stage = StudioStage.STOPPED, status = "Image Studio is off.")
                } else {
                    it.copy(status = "Paused · Enable Image Studio to continue.")
                }
            }
            return store.ephemeral
        }
        val dir = store.directory(id)
        val materialized = mutableListOf<StudioImage>()
        var published = false
        try {
            check(initial.resumable) { "The previous submission was interrupted. Check your provider before generating again." }
            if (!store.ephemeral) verifyOwner(initial)
            initial.request.checkStorage(dir)
            val request = StudioFiles.prepare(dir, initial.request.copy(localCaption = ""))
            val profile = resolve(request.model)
            suspend fun generate(): List<StudioOutput> {
                if (initial.remoteId == null) requireEnabled()
                // Keep network preflight queued until the provider reports its first submission.
                if (request.model.route == StudioRoute.DEVICE || initial.remoteId != null) {
                    store.active(id) { it.copy(stage = StudioStage.RUNNING, status = if (it.remoteId == null) "Rendering" else "Reconnecting") } ?: return emptyList()
                }
                if (request.model == StudioFiles.tools) return listOf(StudioFiles.photoTools(request))
                return providers.render(request, profile, id, initial.remoteId, beforePost = ::requireEnabled, authorize = {
                    val live = store.jobs.value.singleOrNull { it.id == id && it.active }
                        ?: throw CancellationException("Render stopped")
                    if (live.remoteId == null) requireEnabled()
                    verifyOwner(initial)
                    request.checkStorage(dir)
                    check(store.jobs.value.any { it.id == id && it.active }) { "Render stopped" }
                    check(!privacy.state.value.enabled && resolve(request.model) == profile) { "Image privacy or profile changed. Select the renderer again." }
                }) { progress ->
                    currentCoroutineContext().ensureActive()
                    val preview = progress.preview?.takeIf { it.size <= 2_097_152 }?.let { bytes ->
                        val file = File(dir, "preview-${System.nanoTime()}.jpg")
                        try {
                            file.writeBytes(bytes)
                            file
                        } catch (_: IOException) {
                            file.delete()
                            null
                        }
                    }
                    val previous = store.jobs.value.find { it.id == id }?.preview
                    val updated = store.active(id) { job ->
                        job.copy(
                            stage = StudioStage.RUNNING,
                            remoteId = progress.remoteId ?: job.remoteId,
                            percent = progress.percent?.coerceIn(0, 100),
                            eta = progress.etaSeconds?.takeIf { it >= 0 },
                            status = progress.status.take(140),
                            preview = preview?.path ?: job.preview
                        )
                    }
                    if (preview != null) previous?.let(::File)?.delete()
                    if (updated == null) throw CancellationException("Render stopped")
                }
            }
            var elapsed: Long? = null
            suspend fun timedGenerate(): List<StudioOutput> {
                val started = android.os.SystemClock.elapsedRealtime()
                val results = generate()
                if (initial.remoteId == null && initial.stage == StudioStage.QUEUED) {
                    elapsed = (android.os.SystemClock.elapsedRealtime() - started).coerceAtLeast(1L)
                }
                return results
            }
            val outputs = if (request.model.route == StudioRoute.DEVICE) {
                deviceGate.withLock { timedGenerate() }
            } else {
                timedGenerate()
            }
            require(outputs.size in 1..request.count) { "No usable images were returned." }
            suspend fun saveOutputs() {
                if (!store.ephemeral) verifyOwner(initial)
                outputs.forEach { output ->
                    currentCoroutineContext().ensureActive()
                    if (store.jobs.value.none { it.id == id && it.active }) return
                    requireStudioSpace(dir, output.bytes.size.toLong())
                    materialized += StudioFiles.materialize(dir, initial, request, output, elapsed ?: 0L, elapsed)
                }
                if (!store.ephemeral) verifyOwner(initial)
                published = store.active(id) {
                    it.copy(
                        stage = StudioStage.COMPLETE,
                        images = materialized.toList(),
                        status = "Ready",
                        preview = null,
                        percent = 100,
                        eta = null,
                        requestCostUsd = outputs.mapNotNull { output -> output.requestCostUsd }.distinct().singleOrNull()
                    )
                } != null
            }
            // The paid response is already in memory. Finish the local write if Android stops
            // the worker now, but never publish after the user stopped or removed this job.
            if (request.model.route.paidRender) withContext(NonCancellable) { saveOutputs() } else saveOutputs()
        } catch (_: TimeoutCancellationException) {
            // A nested renderer deadline is a terminal failure. Worker cancellation still propagates.
            store.renderTimedOut(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val current = store.jobs.value.find { it.id == id } ?: return true
            if (current.waitForNetwork(e, attempt)) {
                store.active(id) { it.copy(status = "Waiting to reconnect", preview = null) }
                return false
            }
            val status = if (e is IOException && !current.resumable && current.request.model.route.paidRender) {
                context.getString(R.string.studio_charge_uncertain)
            } else {
                studioFailure(e)
            }
            val canPoll = current.remoteId != null && (e is StudioSpaceUnavailable || current.waitForNetwork(e, 0))
            store.active(id) { it.copy(stage = if (canPoll) StudioStage.PAUSED else StudioStage.FAILED, status = status, preview = null) }
        } finally {
            if (!published) materialized.forEach { File(it.path).delete() }
            dir.listFiles()?.filter { it.name.startsWith("preview-") || it.name in setOf("canvas.png", "border.png", "photo-output.part") }?.forEach { it.delete() }
        }
        return true
    }
}

@HiltWorker
class StudioWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val manager: StudioManager
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        dev.chungjungsoo.gptmobile.presentation.StartupRecoveryGate.await()
        val id = inputData.getString("studioJob") ?: return@withContext Result.failure()
        val library = manager.library
        library.load()
        val job = library.jobs.value.singleOrNull { it.id == id && it.active } ?: return@withContext Result.success()
        if (job.request.model.route.paidRender && job.resumable) {
            try {
                setForeground(renderNotification())
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // Android may disallow foreground promotion while the app is in the background.
                // Do not start paid work until promotion succeeded.
                val retry = runAttemptCount < 5
                library.active(id) {
                    it.copy(
                        stage = when {
                            retry -> it.stage
                            it.remoteId != null -> StudioStage.PAUSED
                            else -> StudioStage.FAILED
                        },
                        status = applicationContext.getString(R.string.studio_foreground_denied)
                    )
                }
                return@withContext if (retry) Result.retry() else Result.failure()
            }
        }
        if (manager.execute(library, id, runAttemptCount)) Result.success() else Result.retry()
    }

    private fun renderNotification(): ForegroundInfo {
        val channel = "studio-renders"
        val title = applicationContext.getString(R.string.studio_rendering)
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(channel, title, NotificationManager.IMPORTANCE_LOW))
        val notification = NotificationCompat.Builder(applicationContext, channel)
            .setContentTitle(title)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(0, 0, true)
            .build()
        return ForegroundInfo(id.hashCode(), notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }
}
