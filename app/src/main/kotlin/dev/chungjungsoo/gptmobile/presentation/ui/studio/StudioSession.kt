package dev.chungjungsoo.gptmobile.presentation.ui.studio

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.studio.StudioImage
import dev.chungjungsoo.gptmobile.studio.StudioJob
import dev.chungjungsoo.gptmobile.studio.StudioJournal
import dev.chungjungsoo.gptmobile.studio.StudioManager
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioOperation
import dev.chungjungsoo.gptmobile.studio.StudioPolicy
import dev.chungjungsoo.gptmobile.studio.StudioQuality
import dev.chungjungsoo.gptmobile.studio.StudioRequest
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import dev.chungjungsoo.gptmobile.studio.StudioStage
import dev.chungjungsoo.gptmobile.studio.exportDamagedMedia
import dev.chungjungsoo.gptmobile.studio.privateStudio
import dev.chungjungsoo.gptmobile.studio.studioFailure
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class StudioLaunch(
    val library: Boolean = false,
    val prompt: String = "",
    val references: List<String> = emptyList(),
    val imageId: String? = null,
    val operation: StudioOperation = StudioOperation.CREATE,
    val quality: StudioQuality = StudioQuality.BALANCED,
    val composer: Boolean = false,
    val draft: String = "",
    val originalFiles: List<String> = emptyList(),
    val initialForm: StudioForm? = null,
    val reviewFirst: Boolean = false
)

@HiltViewModel
internal class StudioSession @Inject constructor(
    @ApplicationContext private val context: Context,
    private val manager: StudioManager
) : ViewModel() {
    val composer = StudioChatDraft()
    var pendingQuestion by mutableStateOf<dev.chungjungsoo.gptmobile.presentation.ui.chat.StudioQuestion?>(null)
    private val renders = mutableMapOf<String, Job>()
    private var session: StudioJournal? = null
    private var fetch: Job? = null
    private var watch: Job? = null
    private var journal by mutableStateOf<StudioJournal?>(null)
    val historyReady get() = journal != null
    private var privateMode = false
    val publicLibrary get() = !privateMode && journal?.ephemeral == false
    val jobs = MutableStateFlow<List<StudioJob>>(emptyList())
    var sheet by mutableStateOf<StudioLaunch?>(null)
        private set
    var models by mutableStateOf<List<StudioModel>>(emptyList())
        private set
    var error by mutableStateOf<String?>(null)
    var fetching by mutableStateOf(false)
        private set
    var submitting by mutableStateOf(false)
        private set
    var selectedJob by mutableStateOf<String?>(null)

    fun bind(privateMode: Boolean) {
        if (watch != null && privateMode == this.privateMode) return
        watch?.cancel()
        fetch?.cancel()
        fetching = false
        if (privateMode != this.privateMode) {
            composer.clear()
            pendingQuestion = null
            sheet = null
            jobs.value = emptyList()
            models = emptyList()
            this.privateMode = privateMode
            journal = null
            clearSession()
        }
        watch = viewModelScope.launch {
            try {
                val store = if (privateMode) {
                    manager.privateSession().also { session = it }
                } else {
                    manager.open()
                    manager.library
                }
                journal = store
                store.jobs.collect { jobs.value = it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = studioFailure(e)
            }
        }
    }

    fun show(launch: StudioLaunch) {
        if (submitting) return
        error = null
        sheet = launch
    }

    fun dismiss() {
        if (submitting) return
        sheet = null
        fetch?.cancel()
        fetching = false
        error = null
        models = emptyList()
    }

    suspend fun imageMarkets() = if (privateMode) emptyList() else manager.imageMarkets()

    suspend fun changeImageMarket(market: dev.chungjungsoo.gptmobile.studio.GatewayImageMarket, action: String, model: String) =
        if (privateMode) error("Gateway marketplace is unavailable in private mode.") else manager.changeImageMarket(market, action, model)

    fun load(route: StudioRoute?) {
        if (submitting) return
        fetch?.cancel()
        val local = privateMode
        fetch = viewModelScope.launch {
            fetching = true
            error = null
            try {
                val choices = manager.catalog(route ?: StudioRoute.DEVICE, local)
                val paired = if (route == null && !local) {
                    try {
                        withTimeoutOrNull(3500) { manager.catalog(StudioRoute.GATEWAY, false) }.orEmpty()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyList()
                    }
                } else {
                    emptyList()
                }
                models = models.filterNot { if (route == null) !it.cloud else it.route == route } + choices + paired
                if (choices.isEmpty() && paired.isEmpty()) error = "No compatible models found. Check the profile and image service."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                models = models.filterNot { if (route == null) !it.cloud else it.route == route }
                error = studioFailure(e)
            } finally {
                if (currentCoroutineContext()[Job]?.isActive == true) fetching = false
            }
        }
    }

    /** Dispatch only an explicit image request using the saved renderer and current privacy policy. */
    fun autoSubmit(
        form: StudioForm,
        afterTurn: Int,
        owner: suspend () -> ChatRoomV2,
        accepted: (StudioJob) -> Unit,
        failed: (String) -> Unit
    ) {
        if (submitting || fetching || sheet != null) return
        val store = journal ?: run {
            failed("Image history is still loading.")
            return
        }
        submitting = true
        viewModelScope.launch {
            try {
                val permission = "android.permission.ACCESS_LOCAL_NETWORK"
                val gatewayAllowed = android.os.Build.VERSION.SDK_INT < 37 ||
                    context.checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED
                val routes = when {
                    privateMode -> listOf(StudioRoute.DEVICE)
                    form.route != null -> listOfNotNull(form.route)
                    gatewayAllowed -> listOf(StudioRoute.GATEWAY, StudioRoute.DEVICE)
                    else -> listOf(StudioRoute.DEVICE)
                }
                var selected: dev.chungjungsoo.gptmobile.studio.StudioModel? = null
                for (route in routes) {
                    check(route != StudioRoute.GATEWAY || gatewayAllowed) { "Allow local network access in Gateway settings first." }
                    val candidates = try {
                        if (form.route == null && route == StudioRoute.GATEWAY) {
                            withTimeoutOrNull(3500) { manager.catalog(route, privateMode) }.orEmpty()
                        } else {
                            manager.catalog(route, privateMode)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (form.route == null && route == StudioRoute.GATEWAY) {
                            emptyList()
                        } else {
                            throw e
                        }
                    }
                    val match = form.select(form.available(candidates, privateMode))
                    if (match != null && form.problem(match) == null) {
                        selected = match
                        break
                    }
                }
                val model = checkNotNull(selected) { "The default renderer is unavailable for this request." }
                val request = form.request(model)
                dev.chungjungsoo.gptmobile.studio.StudioPolicy.validate(request, store.ephemeral)
                val room = owner()
                check(journal === store && store.ephemeral == room.privateStudio) { "The privacy setting changed." }
                val job = manager.submit(store, room, afterTurn, request)
                if (store.ephemeral) {
                    renders[job.id] = viewModelScope.launch {
                        try {
                            withContext(Dispatchers.IO) { manager.execute(store, job.id, 0) }
                        } finally {
                            renders.remove(job.id)
                        }
                    }
                }
                selectedJob = job.id
                accepted(job)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(studioFailure(e))
            } finally {
                submitting = false
            }
        }
    }

    fun submit(
        request: StudioRequest,
        afterTurn: Int,
        owner: (suspend () -> ChatRoomV2)?,
        accepted: (StudioLaunch, StudioJob) -> Unit
    ) {
        val launch = sheet ?: return
        if (fetching || submitting) return
        submitting = true
        error = null
        viewModelScope.launch {
            try {
                val store = checkNotNull(journal) { "Wait for image history to load." }
                require(request.model in models) { "Refresh the image models and select one." }
                StudioPolicy.validate(request, store.ephemeral)
                val room = owner?.invoke()
                check(journal === store && store.ephemeral == (room?.privateStudio == true)) { "The privacy setting changed. Reopen Image Studio." }
                val job = manager.submit(store, room, afterTurn, request)
                if (store.ephemeral) {
                    renders[job.id] = viewModelScope.launch {
                        try {
                            withContext(Dispatchers.IO) { manager.execute(store, job.id, 0) }
                        } finally {
                            renders.remove(job.id)
                        }
                    }
                }
                sheet = if (room == null) StudioLaunch(library = true) else null
                models = emptyList()
                selectedJob = job.id
                accepted(launch, job)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = studioFailure(e)
            } finally {
                submitting = false
            }
        }
    }

    fun exportDamaged(id: String, destination: Uri) = modify { store ->
        check(!store.ephemeral && store.jobs.value.any { it.id == id && it.stage == StudioStage.DAMAGED })
        requireNotNull(context.contentResolver.openOutputStream(destination, "wt")).use { output ->
            store.directory(id).exportDamagedMedia(mesh = false, output = output)
        }
    }

    fun update(image: StudioImage) = modify { it.update(image) }
    fun delete(jobId: String, imageId: String? = null) = modify { it.remove(jobId, imageId) }
    fun resume(id: String) = modify { store ->
        check(!store.ephemeral)
        manager.resume(id)
    }

    fun stop(id: String) {
        renders.remove(id)?.cancel()
        modify { manager.stop(it, id) }
    }

    private fun modify(block: suspend (StudioJournal) -> Unit) {
        val store = journal ?: return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { block(store) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = studioFailure(e)
            }
        }
    }

    fun attach(source: File, onAttach: (String) -> Unit) {
        viewModelScope.launch {
            var staged: File? = null
            try {
                withContext(Dispatchers.IO) {
                    val dir = File(context.filesDir, "attachments").apply { mkdirs() }
                    check(source.isFile && source.length() in 1..50_331_648)
                    staged = File.createTempFile("image-", "." + source.extension, dir)
                    source.copyTo(requireNotNull(staged), overwrite = true)
                }
                currentCoroutineContext().ensureActive()
                onAttach(requireNotNull(staged).path)
                staged = null
                dismiss()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = studioFailure(e)
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { staged?.delete() }
            }
        }
    }

    private fun clearSession() {
        val directory = session?.root ?: return
        session = null
        val active = renders.values.toList()
        active.forEach { it.cancel() }
        CoroutineScope(Dispatchers.IO).launch {
            active.forEach { it.join() }
            directory.deleteRecursively()
        }
    }

    override fun onCleared() {
        clearSession()
        super.onCleared()
    }
}
