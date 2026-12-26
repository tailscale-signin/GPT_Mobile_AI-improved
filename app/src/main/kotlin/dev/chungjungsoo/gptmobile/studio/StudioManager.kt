package dev.chungjungsoo.gptmobile.studio

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private val deviceGate = Mutex()
    private val recovery = Mutex()
    private var recovered = false
    private val sessionRoot by lazy {
        File(context.cacheDir, "studio-private").also {
            it.deleteRecursively()
            check(it.mkdirs() || it.isDirectory)
        }
    }

    internal suspend fun open() = withContext(Dispatchers.IO) {
        recovery.withLock {
            if (recovered) return@withLock
            sessionRoot
            library.load()
            library.jobs.value.filter { it.active }.forEach { schedule(it.id) }
            recovered = true
        }
    }

    internal suspend fun privateSession(): StudioJournal = withContext(Dispatchers.IO) {
        StudioJournal(File(sessionRoot, UUID.randomUUID().toString()), true).apply { load() }
    }

    private suspend fun profiles(): List<PlatformV2> = settings.observePlatformV2s().first()
        .filter { it.enabled && !settings.providerActivationRequired(it) }

    private suspend fun resolve(model: StudioModel): PlatformV2? {
        if (model.route == StudioRoute.DEVICE) return null
        check(!privacy.state.value.enabled) { "Privacy mode only allows on-device images." }
        if (model.profileUid.isBlank() && model.route == StudioRoute.HORDE) return null
        return checkNotNull(profiles().singleOrNull { it.uid == model.profileUid }) {
            "Enable the selected image profile and check its permissions."
        }
    }

    internal suspend fun catalog(route: StudioRoute, privateMode: Boolean) = withContext(Dispatchers.IO) {
        if (route == StudioRoute.DEVICE) {
            providers.models(emptyList(), route) + StudioFiles.tools
        } else {
            check(!privateMode && !privacy.state.value.enabled) { "Privacy mode only allows on-device images." }
            providers.models(profiles(), route)
        }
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
            StudioPolicy.validate(request, store.ephemeral)
            check(room == null || room.id > 0 && room.privateStudio == store.ephemeral)
            resolve(request.model)
            val fresh = StudioJob(roomId = room?.id ?: 0, roomCreated = room?.createdAt ?: 0, afterTurn = turn, request = request)
            val dir = store.directory(fresh.id)
            var recorded = false
            try {
                val job = fresh.copy(request = StudioFiles.stage(context, dir, request))
                if (!store.ephemeral) verifyOwner(job)
                currentCoroutineContext().ensureActive()
                withContext(NonCancellable) {
                    store.add(job)
                    recorded = true
                    if (!store.ephemeral) {
                        try {
                            schedule(job.id)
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

    private fun schedule(id: String) {
        val request = OneTimeWorkRequestBuilder<StudioWorker>()
            .setInputData(workDataOf("studioJob" to id))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(workName(id), ExistingWorkPolicy.KEEP, request)
            .result.get(15, TimeUnit.SECONDS)
    }

    internal suspend fun stop(store: StudioJournal, id: String) = withContext(Dispatchers.IO) {
        val stopped = store.active(id) {
            it.copy(
                stage = StudioStage.STOPPED,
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
        val initial = store.jobs.value.singleOrNull { it.id == id && it.active } ?: return true
        val dir = store.directory(id)
        val materialized = mutableListOf<StudioImage>()
        var published = false
        try {
            check(initial.resumable) { "The previous submission was interrupted. Check your provider before generating again." }
            if (!store.ephemeral) verifyOwner(initial)
            val request = StudioFiles.prepare(dir, initial.request)
            val profile = resolve(request.model)
            val started = System.currentTimeMillis()
            suspend fun generate(): List<StudioOutput> {
                store.active(id) { it.copy(stage = StudioStage.RUNNING, status = if (it.remoteId == null) "Rendering" else "Reconnecting") } ?: return emptyList()
                if (request.model == StudioFiles.tools) return listOf(StudioFiles.photoTools(request))
                return providers.render(request, profile, id, initial.remoteId, authorize = {
                    verifyOwner(initial)
                    check(!privacy.state.value.enabled && resolve(request.model) == profile) { "Image privacy or profile changed. Select the renderer again." }
                }) { progress ->
                    currentCoroutineContext().ensureActive()
                    val preview = progress.preview?.takeIf { it.size <= 2_097_152 }?.let { bytes ->
                        File(dir, "preview-${System.nanoTime()}.jpg").also { it.writeBytes(bytes) }
                    }
                    val previous = store.jobs.value.find { it.id == id }?.preview
                    val updated = store.active(id) { job ->
                        job.copy(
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
            val outputs = if (request.model.route == StudioRoute.DEVICE) deviceGate.withLock { generate() } else generate()
            require(outputs.size in 1..request.count) { "No usable images were returned." }
            if (!store.ephemeral) verifyOwner(initial)
            outputs.forEach { output ->
                currentCoroutineContext().ensureActive()
                materialized += StudioFiles.materialize(dir, initial, request, output, System.currentTimeMillis() - started)
            }
            withContext(NonCancellable) {
                published = store.active(id) {
                    it.copy(stage = StudioStage.COMPLETE, images = materialized.toList(), status = "Ready", preview = null, percent = 100, eta = null)
                } != null
            }
        } catch (_: TimeoutCancellationException) {
            // A nested renderer deadline is a terminal failure. Worker cancellation still propagates.
            store.renderTimedOut(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val current = store.jobs.value.find { it.id == id } ?: return true
            if (current.active && current.remoteId != null && e is IOException && attempt < 4) {
                store.active(id) { it.copy(status = "Waiting to reconnect", preview = null) }
                return false
            }
            store.active(id) { it.copy(stage = StudioStage.FAILED, status = studioFailure(e), preview = null) }
        } finally {
            if (!published) materialized.forEach { File(it.path).delete() }
            dir.listFiles()?.filter { it.name.startsWith("preview-") || it.name in setOf("canvas.png", "border.png") }?.forEach { it.delete() }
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
        if (manager.execute(manager.library, id, runAttemptCount)) Result.success() else Result.retry()
    }
}
