package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.LocalMakeMesh
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshCard
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshDraft
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshReview
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshSession
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshStudio
import dev.chungjungsoo.gptmobile.presentation.ui.studio.LocalTripoImages
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioCard
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioForm
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioHost
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioLaunch
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioSession
import dev.chungjungsoo.gptmobile.presentation.ui.studio.TripoImages
import dev.chungjungsoo.gptmobile.presentation.ui.studio.rememberTripoImages
import dev.chungjungsoo.gptmobile.presentation.ui.studio.retryForm
import dev.chungjungsoo.gptmobile.studio.StudioJob
import dev.chungjungsoo.gptmobile.studio.StudioOperation
import dev.chungjungsoo.gptmobile.studio.StudioPolicy
import dev.chungjungsoo.gptmobile.studio.StudioQuality
import dev.chungjungsoo.gptmobile.studio.StudioRequest
import dev.chungjungsoo.gptmobile.studio.mesh.MeshInput
import dev.chungjungsoo.gptmobile.studio.mesh.MeshOptions
import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord
import dev.chungjungsoo.gptmobile.studio.mesh.explicitMeshCommand
import dev.chungjungsoo.gptmobile.studio.mesh.meshCommand
import dev.chungjungsoo.gptmobile.studio.mesh.meshHint
import dev.chungjungsoo.gptmobile.studio.mesh.tripoCommand

/** Keep the attachment ID for draft cleanup, but show and stage the same verified photo the user reviewed. */
internal fun List<ChatAttachmentDraft>.meshPhotos(eligible: List<String>): Map<String, MeshInput> =
    filter { it.id in eligible && it.status == ChatAttachmentDraft.Status.Ready && it.isChatPhoto() }
        .take(4)
        .associate { draft ->
            val path = draft.preparedFilePath?.takeIf { it.isNotBlank() } ?: draft.sourceFilePath
            draft.id to MeshInput(path = path)
        }

// Private sessions can inspect files but have no generation form or send-as-text action.
internal fun reviewMeshInChat(text: String, privateMode: Boolean): Boolean =
    tripoCommand(text) || if (privateMode) explicitMeshCommand(text) else meshCommand(text)

internal fun meshPrompt(text: String): String = when {
    tripoCommand(text) -> text.trimStart().drop(6).trim()
    explicitMeshCommand(text) -> text.trimStart().drop(3).trim()
    else -> text.trim()
}

internal class ChatStudios(
    val studio: StudioSession,
    val mesh: MeshSession,
    val chatImages: List<StudioJob>,
    val chatMeshes: List<MeshRecord>,
    val makeMesh: ((String) -> Unit)?,
    val tripo: TripoImages?,
    val editImagePrompt: ((StudioRequest) -> Unit)?,
    val researchLanding: Boolean,
    val meshPanel: @Composable ((() -> Unit)?) -> Unit,
    val meshShortcut: @Composable (ComposerOverlayAnchor) -> Unit,
    val onMeshes: (() -> Unit)?,
    val onImages: (() -> Unit)?,
    val settings: (@Composable () -> Unit)?,
    val send: () -> Unit
)

internal sealed class StudioItem(val key: String, val afterTurn: Int, val created: Long) {
    class Image(val job: StudioJob) : StudioItem("image-" + job.id, job.afterTurn, job.created)
    class Model(val job: MeshRecord) : StudioItem("mesh-" + job.id, job.afterTurn, job.created)
}

/** An existing room may contain only Studio replies. Wait for both journals before offering the empty-draft lock. */
internal fun List<StudioItem>.allowsDraftPrivacy(roomId: Int, imagesReady: Boolean, modelsReady: Boolean): Boolean =
    isEmpty() && (roomId == 0 || (roomId > 0 && imagesReady && modelsReady))

/** Preserve the creation order across both journals. Equal timestamps put the source image first. */
internal fun studioTimeline(images: List<StudioJob>, models: List<MeshRecord>): List<StudioItem> =
    (images.asReversed().map { StudioItem.Image(it) } + models.asReversed().map { StudioItem.Model(it) }).sortedBy { it.created }

@Composable
internal fun StudioReply(entry: StudioItem, studios: ChatStudios, privateMode: Boolean) {
    when (entry) {
        is StudioItem.Model -> MeshCard(entry.job, studios.mesh, inChat = true)
        is StudioItem.Image -> androidx.compose.runtime.CompositionLocalProvider(
            LocalMakeMesh provides studios.makeMesh,
            LocalTripoImages provides studios.tripo
        ) {
            StudioCard(entry.job, studios.studio, onEditPrompt = studios.editImagePrompt, privateMode = privateMode)
        }
    }
}

/** Both studios follow the same Hilt owner, room identity and privacy boundary as the transcript. */
@Composable
internal fun chatStudios(
    chatViewModel: ChatViewModel,
    chatRoom: ChatRoomV2,
    chatToolConfig: ChatMcpToolConfig,
    selectedAttachments: List<ChatAttachmentDraft>,
    imageTurn: Int,
    privateImages: Boolean,
    isLoaded: Boolean,
    hasNewerHistory: Boolean,
    startupReady: Boolean,
    imageModeAllowed: Boolean,
    researchLandingCandidate: Boolean,
    canSendText: Boolean,
    pauseVoice: (() -> Unit)?,
    listState: LazyListState,
    submitWithPermissions: () -> Unit,
    followChatBottom: () -> Unit
): ChatStudios {
    val studio = hiltViewModel<StudioSession>(key = "studio-chat-" + System.identityHashCode(chatViewModel))
    LaunchedEffect(studio, privateImages, isLoaded) {
        if (isLoaded) studio.bind(privateImages)
    }
    val studioJobs by studio.jobs.collectAsStateWithLifecycle()
    val chatImages = remember(studioJobs, chatRoom.id, chatRoom.createdAt, privateImages) {
        studioJobs.filter { it.roomId == chatRoom.id && it.roomId > 0 && it.roomCreated == chatRoom.createdAt }
    }
    val mesh = hiltViewModel<MeshSession>(key = "mesh-chat-" + System.identityHashCode(chatViewModel))
    LaunchedEffect(mesh, privateImages, isLoaded) { if (isLoaded) mesh.bind(privateImages) }
    androidx.compose.runtime.SideEffect { mesh.afterTurn = imageTurn }
    val meshJobs by mesh.records.collectAsStateWithLifecycle()
    val meshReady = isLoaded && mesh.privateMode == privateImages && !hasNewerHistory && startupReady
    val chatMeshes = remember(meshJobs, chatRoom.id, chatRoom.createdAt, privateImages, mesh.privateMode) {
        meshJobs.filter { mesh.privateMode == privateImages && it.roomId == chatRoom.id && it.roomId > 0 && it.roomCreated == chatRoom.createdAt }
    }
    // A file-only conversation already has a transcript, even before the first text message.
    val researchLanding = researchLandingCandidate && chatMeshes.isEmpty() && chatImages.isEmpty()
    LaunchedEffect(mesh.visible) {
        if (mesh.visible) pauseVoice?.invoke()
    }
    val makeMesh: ((String) -> Unit)? = if (privateImages || !meshReady) {
        null
    } else {
        { file ->
            studio.dismiss()
            mesh.showReference(file)
        }
    }
    val tripo = rememberTripoImages(studio, mesh, studioJobs, meshReady && !privateImages)
    val roomViews = remember(tripo, chatImages) {
        val ids = chatImages.mapTo(mutableSetOf()) { it.id }
        tripo?.images.orEmpty().filter { it.jobId in ids }
    }
    val imageAllowed = isLoaded &&
        !hasNewerHistory &&
        imageModeAllowed &&
        startupReady
    val imageFiles = remember(chatViewModel, selectedAttachments) {
        chatViewModel.studioReferences(selectedAttachments)
    }
    val meshPhotos = remember(selectedAttachments, imageFiles) { selectedAttachments.meshPhotos(imageFiles) }
    fun reviewMesh(target: MeshReview) {
        val text = chatViewModel.question.text.toString()
        val form = MeshDraft(
            text = meshPrompt(text),
            photos = meshPhotos.values.toList(),
            composer = true,
            original = text
        )
        mesh.review(form.takeIf { text.isNotBlank() || imageFiles.isNotEmpty() }, target)
        if (imageFiles.size > 4 || selectedAttachments.size != imageFiles.size) mesh.error = "Only the first four eligible photos are included. Local-only photos and other attachments stay in the chat draft."
    }
    // Reading an older page must never drop a slash command or route it to the text model.
    var pendingTripo by remember(chatViewModel, chatRoom.id, chatRoom.createdAt, privateImages, selectedAttachments) {
        mutableStateOf<String?>(null)
    }
    LaunchedEffect(pendingTripo, meshReady, mesh.busy, mesh.visible) {
        val command = pendingTripo ?: return@LaunchedEffect
        if (!meshReady || mesh.busy || mesh.visible) return@LaunchedEffect
        pendingTripo = null
        if (chatViewModel.question.text.toString() == command) reviewMesh(MeshReview.TRIPO)
    }
    fun openMesh() = reviewMesh(if (tripoCommand(chatViewModel.question.text.toString())) MeshReview.TRIPO else MeshReview.STUDIO)
    val canReviewImages = imageAllowed && imageFiles.size == selectedAttachments.size && imageFiles.size <= 8
    fun imageForm(explicit: Boolean): StudioForm? = studio.composer.resolve(
        text = chatViewModel.question.text.toString(),
        references = imageFiles.take(8),
        latest = StudioPolicy.lastImage(chatImages, imageTurn),
        inheritedQuality = StudioQuality.entries[(chatToolConfig.intelligenceEffort?.ordinal ?: StudioQuality.BALANCED.ordinal).coerceAtMost(StudioQuality.PRO.ordinal)],
        privateMode = privateImages,
        explicit = explicit
    )
    fun openImages(explicit: Boolean): Boolean {
        if (!imageAllowed || (!explicit && !canReviewImages)) return false
        val form = imageForm(explicit) ?: return false
        studio.show(
            StudioLaunch(
                initialForm = form,
                composer = true,
                draft = chatViewModel.question.text.toString(),
                originalFiles = imageFiles.take(8)
            )
        )
        return true
    }

    val editImagePrompt: ((StudioRequest) -> Unit)? = if (!imageAllowed) {
        null
    } else {
        { request ->
            // Preserve an unrelated draft. Reference-bearing retries need a visible review of those files.
            if (request.operation == StudioOperation.CREATE &&
                request.references.isEmpty() &&
                chatViewModel.question.text.isEmpty() &&
                selectedAttachments.isEmpty()
            ) {
                studio.composer.beginRetry(request)
                chatViewModel.question.edit {
                    replace(0, length, request.prompt)
                    selection = androidx.compose.ui.text.TextRange(length)
                }
            } else {
                studio.show(StudioLaunch(initialForm = request.retryForm()))
            }
        }
    }
    LaunchedEffect(studio, mesh, chatViewModel.question) {
        snapshotFlow { chatViewModel.question.text.isBlank() }.collect { empty ->
            if (empty) {
                studio.composer.clear()
                mesh.composerOptions = MeshOptions()
            }
        }
    }

    var pendingInline by remember(mesh, privateImages) { mutableStateOf<String?>(null) }
    val meshPanel: @Composable ((() -> Unit)?) -> Unit = { sendText ->
        if (isLoaded && mesh.privateMode == privateImages) {
            MeshStudio(
                session = mesh,
                studioImages = roomViews,
                owner = chatViewModel::prepareStudioRoom,
                onText = sendText?.takeIf {
                    canSendText &&
                        mesh.draft?.original == chatViewModel.question.text.toString() &&
                        (chatViewModel.question.text.isNotBlank() || selectedAttachments.isNotEmpty())
                },
                onConcept = { description ->
                    studio.show(StudioLaunch(prompt = description, operation = StudioOperation.CREATE))
                }
            ) { row, form ->
                chatViewModel.studioAccepted(row.roomId, row.title)
                if (row.engine?.tripo == true) {
                    mesh.returnToChat(row)
                    pendingInline = row.id
                }
                if (form.composer && chatViewModel.question.text.toString() == form.original) {
                    chatViewModel.question.edit { replace(0, length, "") }
                    studio.composer.clear()
                    meshPhotos.filterValues { it in form.photos }.keys.forEach(chatViewModel::removeSelectedFile)
                }
                followChatBottom()
            }
        }
    }
    if (!researchLanding) meshPanel(submitWithPermissions.takeIf { canSendText })
    androidx.compose.runtime.CompositionLocalProvider(LocalMakeMesh provides makeMesh, LocalTripoImages provides tripo) {
        StudioHost(
            session = studio,
            jobs = if (privateImages) chatImages else studioJobs,
            privateMode = privateImages,
            afterTurn = imageTurn,
            owner = chatViewModel::prepareStudioRoom,
            onAttach = chatViewModel::addSelectedFile,
            onText = { text ->
                studio.composer.clear()
                chatViewModel.question.edit { replace(0, length, text) }
                submitWithPermissions()
            }
        ) { launch, job ->
            chatViewModel.studioAccepted(job.roomId, job.request.prompt)
            if (launch.composer && chatViewModel.question.text.toString() == launch.draft) {
                chatViewModel.question.edit { replace(0, length, "") }
                studio.composer.clear()
                launch.originalFiles.forEach(chatViewModel::removeSelectedFile)
            }
            followChatBottom()
        }
    }
    val latestImage = chatImages.firstOrNull()
    val latestMesh = chatMeshes.firstOrNull()
    LaunchedEffect(studio.selectedJob, latestImage?.stage, latestImage?.id, mesh.detail, latestMesh?.id, latestMesh?.phase, pendingInline, hasNewerHistory) {
        val showingImage = studio.selectedJob != null && latestImage?.id == studio.selectedJob
        val showingMesh = mesh.detail != null && latestMesh?.id == mesh.detail
        val showingInline = pendingInline != null && pendingInline == mesh.inlineModel && pendingInline == latestMesh?.id
        if ((showingImage || showingMesh || showingInline) && !hasNewerHistory) {
            androidx.compose.runtime.withFrameNanos { }
            val index = listState.layoutInfo.totalItemsCount - 1
            if (index >= 0) {
                listState.scrollToItem(index)
                if (showingInline) pendingInline = null
            }
        }
    }
    val meshShortcut: @Composable (ComposerOverlayAnchor) -> Unit = { anchor ->
        MeshComposerControl(
            anchor = anchor,
            session = mesh,
            photoCount = imageFiles.size.coerceAtMost(4),
            onPauseVoice = pauseVoice,
            onReview = ::reviewMesh
        )
    }
    val settings: (@Composable () -> Unit)? = if (meshReady || canReviewImages) {
        {
            val hint by remember(chatViewModel) {
                derivedStateOf { meshHint(chatViewModel.question.text.toString()) }
            }
            if (hint && meshReady && studio.composer.editingPrompt == null) {
                LocalComposerOverlayAnchor.current?.let { meshShortcut(it) }
            } else if (canReviewImages) {
                StudioComposerControl(chatViewModel.question, studio, privateImages) { checkNotNull(imageForm(true)) }
            }
        }
    } else {
        null
    }
    return ChatStudios(
        studio, mesh, chatImages, chatMeshes, makeMesh, tripo, editImagePrompt, researchLanding, meshPanel, meshShortcut,
        onMeshes = if (meshReady) ::openMesh else null,
        onImages = if (imageAllowed) ({ openImages(true) }) else null,
        settings = settings,
        send = {
            val text = chatViewModel.question.text.toString()
            if (tripoCommand(text)) {
                if (meshReady && !mesh.busy && !mesh.visible) {
                    pendingTripo = null
                    reviewMesh(MeshReview.TRIPO)
                } else {
                    pendingTripo = text
                    if (hasNewerHistory) chatViewModel.returnToLatest()
                }
            } else if (meshReady && studio.composer.editingPrompt == null && reviewMeshInChat(text, privateImages)) {
                openMesh()
            } else if (!openImages(false)) {
                submitWithPermissions()
            }
        }
    )
}
