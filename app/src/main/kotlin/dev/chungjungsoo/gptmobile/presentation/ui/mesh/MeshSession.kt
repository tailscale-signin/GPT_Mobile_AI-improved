package dev.chungjungsoo.gptmobile.presentation.ui.mesh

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
import dev.chungjungsoo.gptmobile.studio.StudioDefaults
import dev.chungjungsoo.gptmobile.studio.StudioImage
import dev.chungjungsoo.gptmobile.studio.exportDamagedMedia
import dev.chungjungsoo.gptmobile.studio.mesh.GLB_LIMIT
import dev.chungjungsoo.gptmobile.studio.mesh.MeshCloudBlocked
import dev.chungjungsoo.gptmobile.studio.mesh.MeshDownload
import dev.chungjungsoo.gptmobile.studio.mesh.MeshEngine
import dev.chungjungsoo.gptmobile.studio.mesh.MeshInput
import dev.chungjungsoo.gptmobile.studio.mesh.MeshLibrary
import dev.chungjungsoo.gptmobile.studio.mesh.MeshManager
import dev.chungjungsoo.gptmobile.studio.mesh.MeshOptions
import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord
import dev.chungjungsoo.gptmobile.studio.mesh.NexusLinkClient
import dev.chungjungsoo.gptmobile.studio.mesh.OrbitSample
import dev.chungjungsoo.gptmobile.studio.mesh.TripoSource
import dev.chungjungsoo.gptmobile.studio.mesh.allowSubmission
import dev.chungjungsoo.gptmobile.studio.mesh.canCheckPhoto
import dev.chungjungsoo.gptmobile.studio.mesh.converting
import dev.chungjungsoo.gptmobile.studio.mesh.copyBounded
import dev.chungjungsoo.gptmobile.studio.mesh.inspectGlb
import dev.chungjungsoo.gptmobile.studio.mesh.meshError
import dev.chungjungsoo.gptmobile.studio.privateStudio
import dev.chungjungsoo.gptmobile.studio.requireStudioSpace
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class MeshPage { SOURCE, SETTINGS, REVIEW }

internal enum class MeshReview { STUDIO, GATEWAY, OPENROUTER, TRIPO }

/** A queued cloud record uses its full title as the approved prompt. Edit metadata only. */
internal fun MeshRecord.editDetails(name: String? = null, group: String? = null, favourite: Boolean? = null): MeshRecord {
    val renamed = name?.trim()?.takeIf { !active && it.isNotBlank() && it != title }?.take(180)
    return copy(
        title = renamed ?: title,
        collection = group?.trim()?.take(48) ?: collection,
        favourite = favourite ?: this.favourite
    )
}

/** Keep local viewing independent of any account or background worker. */
internal class MeshJobs(
    store: () -> MeshLibrary,
    val open: suspend () -> Unit,
    val discover: suspend (Boolean) -> List<MeshEngine>,
    val start: suspend (MeshRecord, List<MeshInput>) -> Unit,
    val stop: suspend (String) -> Unit,
    val resume: suspend (String) -> Unit,
    val tripoOffer: suspend () -> MeshEngine? = { null },
    val editTripo: suspend (String?) -> MeshEngine? = { error("No Tripo profile store") },
    val tripoAccess: Flow<Boolean> = flowOf(false),
    val discoverForImage: suspend (String?) -> List<MeshEngine> = { discover(false) },
    val downloads: suspend (MeshEngine, MeshDownload?) -> List<MeshDownload> = { _, _ -> emptyList() },
    val checkPhoto: suspend (String) -> Unit = { error("No Gateway status reader") }
) {
    val library by lazy(store)
}

@HiltViewModel
internal class MeshSession(
    private val context: Context,
    private val manager: MeshJobs,
    linkClient: () -> NexusLinkClient? = { null }
) : ViewModel() {
    val nexus by lazy(linkClient)

    @Inject constructor(@ApplicationContext context: Context, manager: MeshManager) : this(
        context,
        MeshJobs(
            { manager.library },
            manager::open,
            manager::discover,
            manager::start,
            manager::stop,
            manager::resume,
            manager::tripoOffer,
            manager::editTripo,
            manager.observeTripoEnabled(),
            manager::discoverForImage,
            manager::downloads,
            manager::checkPhoto
        ),
        { manager.nexus }
    )

    private var watch: Job? = null
    private var task: Job? = null
    private var local: MeshLibrary? = null
    var privateMode by mutableStateOf(false)
        private set
    val records = MutableStateFlow<List<MeshRecord>>(emptyList())
    var historyReady by mutableStateOf(false)
        private set
    var afterTurn = 0
    var visible by mutableStateOf(false)
    var composerOptions by mutableStateOf(MeshOptions())
    private var preferences = StudioDefaults()
    private var referenceGateway: MeshChoice? = null
    var generationEnabled by mutableStateOf(true)
        private set

    fun applyDefaults(value: StudioDefaults) {
        if (!value.isLoaded || !value.meshEnabled || !value.linkEnabled) linkId = null
        if (!value.isLoaded || !value.meshEnabled) creationDraft = null
        if (!value.isLoaded) {
            generationEnabled = false
            return
        }
        if (value.mesh != preferences.mesh ||
            !generationEnabled ||
            value.meshRoute != preferences.meshRoute ||
            value.meshChoice != preferences.meshChoice
        ) {
            composerOptions = value.mesh
            referenceGateway = null
        }
        preferences = value
        generationEnabled = value.meshEnabled
        if (!generationEnabled && draft != null) dismiss()
    }

    private fun reviewConnection(requested: MeshReview) {
        if (privateMode || draft == null || !generationEnabled) return
        when (if (requested == MeshReview.STUDIO) MeshReview.valueOf(preferences.meshRoute) else requested) {
            MeshReview.STUDIO -> Unit
            MeshReview.GATEWAY -> pendingGatewayCheck = requested == MeshReview.GATEWAY || preferences.meshProfileUid != null
            MeshReview.OPENROUTER -> toggleCloud()
            MeshReview.TRIPO -> if (tripoAvailable) toggleTripo() else error = "Tripo 3D is off. Enable it or select another connection."
        }
    }
    var pendingGatewayCheck by mutableStateOf(false)
        private set
    var page by mutableStateOf(MeshPage.SOURCE)
    var draft by mutableStateOf<MeshDraft?>(null)

    // Library and model tools can interrupt Create inside the dialog. Keep the user's choices
    // separately from any engine, pricing, authorization or ready-to-send request.
    private class CreationDraft(val form: MeshDraft, val route: MeshReview?, val profiles: Map<MeshReview, MeshChoice>)
    private var creationDraft: CreationDraft? = null

    // Keep a one-job choice through a failed refresh. A PC is never a preference for a paid account.
    private val draftProfiles = mutableMapOf<MeshReview, MeshChoice>()
    var detail by mutableStateOf<String?>(null)
    var linkId by mutableStateOf<String?>(null)
    private var linkRoom: Pair<Int, Long>? = null

    fun bindLinkRoom(roomId: Int, createdAt: Long) {
        val room = roomId to createdAt
        if (linkRoom != null && linkRoom != room) {
            cancelImageConnection()
            linkId = null
            inlineModel = null
            restoredInline = false
        }
        linkRoom = room
    }

    fun link(row: MeshRecord) {
        if (busy || privateMode || !generationEnabled || !preferences.linkEnabled || nexus == null) return
        if (row.phase != "done" || row.file != "model.glb" || row !in records.value) return
        if (!visible) show(id = row.id)
        if (detail == row.id) linkId = row.id
    }
    private var failure by mutableStateOf<Pair<String?, String>?>(null)
    private val faceWarning: String?
        get() {
            val target = engine ?: return null
            val form = draft ?: return null
            if (form.operation !in listOf("generate", "lod", "remesh")) return null
            val faces = form.options.faces
            if (!target.supportsFaces || faces in target.minFaces..target.maxFaces) return null
            return "This engine cannot use $faces faces. Select a target between ${target.minFaces} and ${target.maxFaces} or change connection."
        }

    var error: String?
        get() = failure?.second ?: faceWarning
        set(value) {
            failure = value?.let { null to it }
        }

    fun reportError(row: MeshRecord?, message: String) {
        failure = row?.id to message
    }

    fun errorFor(row: MeshRecord): String? = failure?.takeIf { it.first == row.id }?.second

    var busy by mutableStateOf(false)
        private set
    var checking by mutableStateOf(false)
        private set
    var engines by mutableStateOf(emptyList<MeshEngine>())
    var engine by mutableStateOf<MeshEngine?>(null)
    private var remote by mutableStateOf<MeshReview?>(null)
    val cloudEnabled get() = remote != null
    val tripoSelected get() = remote == MeshReview.TRIPO
    var cloudNotice by mutableStateOf<String?>(null)
        private set
    var testId by mutableStateOf<String?>(null)
        private set
    val store: MeshLibrary? get() = if (privateMode) local else manager.library

    private var tripoInstalled by mutableStateOf(false)
    val tripoAvailable get() = tripoInstalled && !privateMode
    var inlineModel by mutableStateOf<String?>(null)
        private set

    init {
        viewModelScope.launch {
            manager.tripoAccess.catch { emit(false) }.collect { enabled ->
                tripoInstalled = enabled
                if (!enabled && tripoSelected) {
                    if (checking) dismiss()
                    remote = null
                    engines = emptyList()
                    engine = null
                    error = "Tripo 3D is off. Enable it in Plugins & Tools."
                }
            }
        }
    }

    private var restoredInline = false
    var preparingImage by mutableStateOf<String?>(null)
        private set

    var connectingImage by mutableStateOf(false)
        private set

    /** Cancellation ends at discovery. Once staging starts, the durable job owns cancellation. */
    fun cancelImageConnection() {
        if (!connectingImage || preparingImage == null) return
        task?.cancel()
        connectingImage = false
        preparingImage = null
        busy = false
    }

    /** Reattach the newest conversion after process death without resubmitting or undoing Collapse. */
    fun restoreInline(roomId: Int, roomCreated: Long) {
        if (privateMode || !historyReady || restoredInline || roomId <= 0 || linkRoom != (roomId to roomCreated)) return
        restoredInline = true
        if (inlineModel == null) {
            // A newer export or diagnostic job must not hide a usable conversion.
            inlineModel = records.value.firstOrNull {
                it.roomId == roomId &&
                    it.roomCreated == roomCreated &&
                    it.imageShortcut &&
                    it.inlineGeneration &&
                    (it.active || it.phase == "done" && it.file == "model.glb")
            }?.id
        }
    }

    /** Only the selected chat card owns a renderer. A Studio dialog takes priority. */
    fun previewInChat(row: MeshRecord) = selectInChat(row, inlineModel != row.id)

    fun selectInChat(row: MeshRecord, model: Boolean) {
        if (privateMode || busy || visible || row.roomId <= 0 || !row.inlineGeneration) return
        if (row.imageShortcut && linkRoom != (row.roomId to row.roomCreated)) return
        if (records.value.none { it.id == row.id && it.roomId == row.roomId && it.roomCreated == row.roomCreated && it.phase == "done" }) return
        error = null
        if (model) {
            inlineModel = row.id
        } else if (inlineModel == row.id) {
            inlineModel = null
        }
    }

    fun returnToChat(row: MeshRecord) {
        if (privateMode || row.roomId <= 0 || !row.inlineGeneration || detail != row.id) return
        inlineModel = row.id
        visible = false
        detail = null
    }

    private fun release() {
        val previous = local ?: return
        local = null
        CoroutineScope(Dispatchers.IO).launch { previous.clearPrivate() }
    }

    override fun onCleared() {
        release()
    }

    fun bind(protectedChat: Boolean) {
        if (watch != null && privateMode == protectedChat) return
        linkId = null
        watch?.cancel()
        task?.cancel()
        busy = false
        checking = false
        dismiss()
        historyReady = false
        restoredInline = false
        connectingImage = false
        preparingImage = null
        records.value = emptyList()
        inlineModel = null
        release()
        privateMode = protectedChat
        referenceGateway = null
        composerOptions = preferences.mesh
        watch = viewModelScope.launch {
            try {
                val library = if (protectedChat) {
                    withContext(Dispatchers.IO) { MeshLibrary.privateSession(context).also { it.load() } }.also { local = it }
                } else {
                    manager.open()
                    manager.library
                }
                library.records.collect {
                    records.value = it
                    historyReady = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = meshError(e)
            }
        }
    }

    /** The popup carries only output options. A connection check is an explicit, one-shot action. */
    fun review(form: MeshDraft?, target: MeshReview, preserveOptions: Boolean = false) {
        if (busy || visible || !generationEnabled) return
        if (target == MeshReview.TRIPO && !tripoAvailable) {
            show()
            if (!privateMode) error = "Enable Tripo 3D in Plugins & Tools to review this request."
            return
        }
        val initial = form ?: MeshDraft()
        show(if (preserveOptions) initial else initial.copy(options = composerOptions))
        if (target != MeshReview.STUDIO && draft?.mode != MeshSource.MULTI && draft?.sourceReady == true) {
            page = MeshPage.REVIEW
        }
        reviewConnection(target)
    }

    /** Use the reviewed output settings when a concept is made into a reference image.
     *  Only local settings survive the handoff, never an engine approval or prompt.
     */
    fun prepareReference(form: MeshDraft): Boolean {
        if (privateMode || busy || !visible || draft != form || form.operation != "generate") return false
        composerOptions = form.options
        referenceGateway = engine?.takeUnless { it.cloud }?.choice
        dismiss()
        return true
    }

    fun showReference(path: String) {
        if (privateMode || busy || !generationEnabled) return
        val previous = referenceGateway
        show(MeshDraft(photos = listOf(MeshInput(path = path)), options = composerOptions))
        if (previous != null) draftProfiles[MeshReview.GATEWAY] = previous
        reviewConnection(if (previous != null) MeshReview.GATEWAY else MeshReview.STUDIO)
    }

    /** The toolbar is an explicit Gateway action. Never reuse a cloud offer or switch PCs. */
    fun convertImage(
        image: StudioImage,
        options: MeshOptions,
        currentSource: () -> TripoSource?,
        owner: (suspend () -> ChatRoomV2)?,
        accepted: (MeshRecord) -> Unit,
        failed: (String) -> Unit
    ) {
        if (busy || visible || privateMode || !generationEnabled || !preferences.imageEnabled) return
        val source = currentSource() ?: return failed("Reopen the finished image and try again.")
        val form = image.meshReference(options, source.takeIf { owner != null })
        val preferred = referenceGateway ?: preferences.meshChoice.takeIf { preferences.meshRoute == "GATEWAY" }
        val turn = afterTurn
        val saved = preferences
        fun stillCurrent() = !privateMode &&
            generationEnabled &&
            preferences == saved &&
            currentSource() == source &&
            (owner == null || linkRoom == (source.roomId to source.roomCreated))
        if (!stillCurrent()) return failed("Return to the original chat to create this model.")
        val existing = records.value.firstOrNull { it.converting(source) }
        if (existing != null) {
            show(id = existing.id)
            return
        }
        if (android.os.Build.VERSION.SDK_INT >= 37 &&
            context.checkSelfPermission("android.permission.ACCESS_LOCAL_NETWORK") != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            review(form, MeshReview.GATEWAY, preserveOptions = true)
            return
        }
        preparingImage = image.id
        connectingImage = true
        action {
            try {
                val offers = try {
                    manager.discoverForImage(image.gatewayForConversion(preferred)).filter { !it.cloud && !it.tripo }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (problem: Exception) {
                    currentCoroutineContext().ensureActive()
                    if (stillCurrent()) {
                        present(form)
                        page = MeshPage.REVIEW
                        error = meshError(problem)
                    }
                    return@action
                }
                currentCoroutineContext().ensureActive()
                connectingImage = false
                if (!stillCurrent()) return@action failed("The image or settings changed. Tap the image again.")
                val target = image.quickGateway(offers, preferred)
                if (target == null || !form.canSubmit(target)) {
                    present(form)
                    engines = offers
                    engine = target
                    page = MeshPage.REVIEW
                    error = "Choose a ready Gateway model and check its settings. One-tap creation requires idle model switching."
                    return@action
                }
                val room = owner?.invoke()
                currentCoroutineContext().ensureActive()
                if (!stillCurrent() || room != null && (room.privateStudio || room.id <= 0 || room.id != source.roomId || room.createdAt != source.roomCreated)) {
                    return@action failed("Return to the original chat to create this model.")
                }
                val row = form.proposal(target, turn).copy(
                    roomId = room?.id ?: 0,
                    roomCreated = room?.createdAt ?: 0,
                    imageShortcut = true,
                    tripoSources = listOf(source),
                    status = "Waiting for Gateway"
                )
                manager.start(row, form.photos)
                currentCoroutineContext().ensureActive()
                if (privateMode || room != null && linkRoom != (room.id to room.createdAt)) return@action
                referenceGateway = null
                if (room != null) inlineModel = row.id else present(null, row.id)
                accepted(row)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (problem: Exception) {
                currentCoroutineContext().ensureActive()
                failed(meshError(problem))
            } finally {
                if (currentCoroutineContext()[Job]?.isActive == true) {
                    preparingImage = null
                    connectingImage = false
                }
            }
        }
    }

    fun consumeGatewayCheck(): Boolean {
        if (!pendingGatewayCheck) return false
        pendingGatewayCheck = false
        return visible && !privateMode && !busy && draft != null && !cloudEnabled
    }

    fun openCreation() {
        if (!visible || busy || privateMode || !generationEnabled || draft?.operation == "generate") return
        val saved = creationDraft
        show(saved?.form ?: MeshDraft(options = composerOptions))
        if (saved == null) {
            reviewConnection(MeshReview.STUDIO)
        } else {
            draftProfiles.putAll(saved.profiles)
            // An unselected connection stays unselected, even with a paid default.
            saved.route?.let(::reviewConnection)
        }
    }

    private fun keepCreation() {
        if (!visible || privateMode || !generationEnabled) return
        val form = draft?.takeIf { it.operation == "generate" } ?: return
        val route = remote ?: MeshReview.GATEWAY.takeIf { engine?.cloud == false || pendingGatewayCheck }
        creationDraft = CreationDraft(form, route, draftProfiles.toMap())
    }

    fun show(form: MeshDraft? = null, id: String? = null) {
        if (busy) return
        present(form, id)
    }

    private fun present(form: MeshDraft?, id: String? = null) {
        referenceGateway = null
        if (form?.operation == "generate") creationDraft = null else keepCreation()
        pendingGatewayCheck = false
        draftProfiles.clear()
        visible = true
        cloudNotice = null
        remote = null
        testId = null
        page = MeshPage.SOURCE
        draft = form?.takeUnless { privateMode || !generationEnabled }
        linkId = null
        detail = id
        engines = emptyList()
        engine = null
        error = null
    }

    fun dismiss() {
        linkId = null
        // Discovery is read-only. A user can dismiss it even if the PC is offline.
        if (busy && !checking) return
        if (checking) {
            task?.cancel()
            checking = false
            busy = false
        }
        creationDraft = null
        draftProfiles.clear()
        visible = false
        pendingGatewayCheck = false
        cloudNotice = null
        remote = null
        testId = null
        detail = null
        draft = null
        error = null
        engines = emptyList()
        engine = null
    }

    private fun action(discovery: Boolean = false, row: MeshRecord? = null, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        checking = discovery
        error = null
        task = viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                reportError(row, meshError(e))
            } finally {
                if (currentCoroutineContext()[Job]?.isActive == true) {
                    checking = false
                    busy = false
                }
            }
        }
    }

    // Paid generation is opt-in for this form. Changing routes or closing it clears the flag.
    fun clearRemote() {
        if (busy) return
        remote = null
        engine = null
        engines = emptyList()
        error = null
        cloudNotice = null
    }

    fun toggleCloud() {
        if (busy || privateMode || !visible || draft?.operation != "generate") return
        if (tripoSelected) clearRemote()
        if (cloudEnabled) {
            clearRemote()
        } else {
            remote = MeshReview.OPENROUTER
            discover(true)
        }
    }

    fun toggleTripo() {
        if (busy || !tripoAvailable || !visible || draft?.operation != "generate") return
        val closing = tripoSelected
        clearRemote()
        if (closing) return
        remote = MeshReview.TRIPO
        action(discovery = true) { selectTripo(manager.tripoOffer()) }
    }

    fun editTripo(key: String?) {
        if (busy || privateMode || !visible || !tripoSelected || draft?.operation != "generate") return
        action {
            selectTripo(manager.editTripo(key))
        }
    }

    private suspend fun selectTripo(offer: MeshEngine?) {
        currentCoroutineContext().ensureActive()
        require(tripoAvailable && tripoSelected && visible && (offer == null || offer.cloud && offer.tripo))
        engines = listOfNotNull(offer)
        engine = offer
    }

    fun chooseEngine(selected: MeshEngine) {
        if (!busy && selected in engines && selected.cloud == cloudEnabled && selected.tripo == tripoSelected) {
            error = null
            engine = selected
            if (!selected.tripo) draftProfiles[remote ?: MeshReview.GATEWAY] = selected.choice
        }
    }

    fun discover(cloud: Boolean, preferred: String? = null) = action(discovery = true) {
        require(visible && draft != null && !privateMode && (!cloud || remote == MeshReview.OPENROUTER))
        if (!cloud) remote = null
        val previous = engine?.takeUnless { it.cloud }
        val localOptions = engines.filterNot { it.cloud }
        val route = if (cloud) MeshReview.OPENROUTER else MeshReview.GATEWAY
        val pinned = preferences.meshChoice.takeIf { preferences.meshRoute == route.name }
        val prior = preferred?.takeUnless { cloud }?.let { MeshChoice(it) } ?: draftProfiles[route] ?: pinned
        cloudNotice = null
        engines = emptyList()
        engine = null
        val found = try {
            manager.discover(cloud)
        } catch (blocked: MeshCloudBlocked) {
            currentCoroutineContext().ensureActive()
            // Preserve the reviewed local setup without contacting a PC or submitting a job.
            remote = null
            engines = localOptions
            engine = previous
            cloudNotice = blocked.message
            return@action
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            if (cloud) {
                remote = null
                engines = localOptions
                engine = previous
            }
            throw failure
        }
        currentCoroutineContext().ensureActive()
        engines = found.filter { it.cloud == cloud && !it.tripo }
        if (prior != null) {
            engine = engines.singleOrNull { prior.matches(it) }
            if (engine == null) error = "Selected 3D profile or model unavailable. Restore it or choose another."
        } else if (cloud && engines.size > 1) {
            error = "Choose an OpenRouter profile and 3D model to review the price."
        } else {
            engine = engines.firstOrNull { draft?.operation in it.operations }
                ?: engines.firstOrNull { "smoke" in it.operations }
                ?: engines.firstOrNull()
        }
        engine?.let { draftProfiles[route] = it.choice }
    }

    suspend fun downloads(selected: MeshEngine, row: MeshDownload?): List<MeshDownload> {
        require(visible && !privateMode && generationEnabled && engine == selected && !selected.cloud && !selected.tripo)
        return manager.downloads(selected, row)
    }

    fun testGateway() = action {
        val selected = requireNotNull(engine)
        require(!privateMode && !selected.cloud && "smoke" in selected.operations)
        val row = MeshRecord(title = "Local GPU test", operation = "smoke", engine = selected)
        manager.start(row, emptyList())
        // A retest invalidates the old proof immediately, even if another profile is selected and back.
        val pending = selected.copy(operations = selected.operations - "generate")
        engines = engines.map { if (it == selected) pending else it }
        engine = pending
        testId = row.id
    }

    fun testComplete(test: MeshRecord) {
        if (test.id == testId && !busy && engine?.let(test::tests) == true && !cloudEnabled) {
            testId = null
            discover(false)
        }
    }

    fun submit(owner: (suspend () -> ChatRoomV2)?, accepted: (MeshRecord, MeshDraft) -> Unit) = action {
        val form = requireNotNull(draft)
        val selected = requireNotNull(engine)
        require(generationEnabled && !privateMode && visible && selected in engines && selected.cloud == cloudEnabled && selected.tripo == tripoSelected)
        require(!selected.tripo || tripoAvailable)
        val proposal = form.proposal(selected, afterTurn)
        val room = owner?.invoke()
        require(room?.privateStudio != true)
        currentCoroutineContext().ensureActive()
        val row = proposal.copy(roomId = room?.id ?: 0, roomCreated = room?.createdAt ?: 0).attachImage(form)
        if (row.imageShortcut) {
            check(linkRoom == (row.roomId to row.roomCreated)) { "3D · Reopen this image in its original chat." }
        }
        val inputs = if (form.source != null) listOf(MeshInput()) else form.photos
        try {
            manager.start(row, inputs)
        } catch (blocked: MeshCloudBlocked) {
            currentCoroutineContext().ensureActive()
            // Policy may change after discovery. Keep the reviewed inputs and require a fresh choice.
            remote = null
            engines = emptyList()
            engine = null
            cloudNotice = blocked.message
            return@action
        }
        currentCoroutineContext().ensureActive()
        if (form.operation == "generate") {
            creationDraft = null
            composerOptions = preferences.mesh
        }
        showResult(row.id)
        accepted(row, form)
    }

    fun importFile(uri: Uri, owner: (suspend () -> ChatRoomV2)?, accepted: (MeshRecord, MeshDraft) -> Unit) =
        addModel(uri, owner, accepted)

    fun openSample(owner: (suspend () -> ChatRoomV2)?, accepted: (MeshRecord, MeshDraft) -> Unit) =
        addModel(null, owner, accepted)

    private fun addModel(uri: Uri?, owner: (suspend () -> ChatRoomV2)?, accepted: (MeshRecord, MeshDraft) -> Unit) = action {
        val library = requireNotNull(store)
        val room = owner?.invoke()
        require(room?.privateStudio != true || library.ephemeral)
        val row = MeshRecord(roomId = room?.id ?: 0, roomCreated = room?.createdAt ?: 0, afterTurn = afterTurn, title = if (uri == null) "Orbit knot" else "Imported model", phase = "done", file = "model.glb", status = "Ready")
        withContext(Dispatchers.IO) {
            library.load()
            val file = library.artifact(row)
            if (uri != null) requireStudioSpace(file, GLB_LIMIT.toLong(), mesh = true)
            check(requireNotNull(file.parentFile).mkdirs())
            try {
                if (uri == null) {
                    file.writeBytes(OrbitSample.glb())
                } else {
                    requireNotNull(context.contentResolver.openInputStream(uri)).use { copyBounded(it, file, GLB_LIMIT.toLong()) }
                }
                val info = inspectGlb(file)
                currentCoroutineContext().ensureActive()
                val origin = if (uri == null) "Created on device" else "Imported on device"
                library.insert(row.copy(receipt = "$origin · ${info.triangles} triangles · ${info.materials} materials"))
            } catch (e: Exception) {
                file.delete()
                file.parentFile?.delete()
                throw e
            }
        }
        keepCreation()
        showResult(row.id)
        accepted(row, MeshDraft())
    }

    private fun showResult(id: String) {
        draftProfiles.clear()
        pendingGatewayCheck = false
        cloudNotice = null
        linkId = null
        detail = id
        draft = null
        testId = null
        remote = null
        engine = null
        engines = emptyList()
    }

    fun update(row: MeshRecord, name: String? = null, group: String? = null, favourite: Boolean? = null) = action(row = row) {
        val library = requireNotNull(store)
        withContext(Dispatchers.IO) {
            library.change(row.id) { it.editDetails(name, group, favourite) }
        }
    }

    fun exportDamaged(row: MeshRecord, destination: Uri) = action(row = row) {
        val library = requireNotNull(store)
        check(!privateMode && !library.ephemeral && visible && detail == row.id && row.phase == "damaged" && row in library.records.value)
        withContext(Dispatchers.IO) {
            requireNotNull(context.contentResolver.openOutputStream(destination, "wt")).use { output ->
                library.directory(row.id).exportDamagedMedia(mesh = true, output = output)
            }
        }
    }

    fun remove(row: MeshRecord) = action(row = row) {
        require(!row.active)
        val library = requireNotNull(store)
        withContext(Dispatchers.IO) { library.remove(row.id) }
        detail = null
    }

    fun checkPhoto(row: MeshRecord) = action(row = row) {
        require(!privateMode && row.canCheckPhoto)
        manager.checkPhoto(row.id)
        if (!visible && linkRoom == (row.roomId to row.roomCreated)) inlineModel = row.id
    }

    fun stop(row: MeshRecord) = action(row = row) {
        require(!privateMode && row.active)
        manager.stop(row.id)
    }
    fun canResume(row: MeshRecord) = !privateMode &&
        row.canResume &&
        (row.remote.isNotEmpty() || row.allowSubmission(generationEnabled, preferences.imageEnabled))

    fun resume(row: MeshRecord) = action(row = row) {
        require(canResume(row) && (row.engine?.tripo != true || tripoAvailable))
        manager.resume(row.id)
        if (row.imageShortcut && !visible && linkRoom == (row.roomId to row.roomCreated)) inlineModel = row.id
    }

    fun canExport(row: MeshRecord): Boolean = !privateMode &&
        (if (visible) detail == row.id else row.roomId > 0 && row.inlineGeneration && inlineModel == row.id) &&
        records.value.any {
            it.id == row.id &&
                it.roomId == row.roomId &&
                it.roomCreated == row.roomCreated &&
                it.phase == "done" &&
                it.file.isNotEmpty() &&
                it.file == row.file
        }

    fun export(row: MeshRecord, destination: Uri) = action(row = row) {
        check(canExport(row)) { "3D · Reopen this asset in a regular chat to save it." }
        val file = manager.library.artifact(row)
        withContext(Dispatchers.IO) {
            file.inputStream().use { input ->
                requireNotNull(context.contentResolver.openOutputStream(destination, "wt")).use { output ->
                    check(input.copyTo(output) == file.length())
                }
            }
        }
    }
}
