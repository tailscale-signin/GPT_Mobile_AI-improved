package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.LinkConversation
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.LocalLinkConversation
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.LocalMakeMesh
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshCard
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshDraft
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshReview
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshSession
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshStudio
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.inlineGeneration
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.meshReference
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.studioSource
import dev.chungjungsoo.gptmobile.presentation.ui.studio.ImageMeshAction
import dev.chungjungsoo.gptmobile.presentation.ui.studio.InlineImageModels
import dev.chungjungsoo.gptmobile.presentation.ui.studio.LocalImageMeshAction
import dev.chungjungsoo.gptmobile.presentation.ui.studio.LocalStudioSelection
import dev.chungjungsoo.gptmobile.presentation.ui.studio.LocalTripoImages
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioCard
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioChatDraft
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioForm
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioHost
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioLaunch
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioSelection
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioSession
import dev.chungjungsoo.gptmobile.presentation.ui.studio.TripoImages
import dev.chungjungsoo.gptmobile.presentation.ui.studio.rememberStudioSelection
import dev.chungjungsoo.gptmobile.presentation.ui.studio.rememberTripoImages
import dev.chungjungsoo.gptmobile.presentation.ui.studio.retryForm
import dev.chungjungsoo.gptmobile.studio.StudioConversation
import dev.chungjungsoo.gptmobile.studio.StudioJob
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioOperation
import dev.chungjungsoo.gptmobile.studio.StudioPolicy
import dev.chungjungsoo.gptmobile.studio.StudioPreferences
import dev.chungjungsoo.gptmobile.studio.StudioRequest
import dev.chungjungsoo.gptmobile.studio.mesh.MeshInput
import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord
import dev.chungjungsoo.gptmobile.studio.mesh.explicitMeshCommand
import dev.chungjungsoo.gptmobile.studio.mesh.meshCommand
import dev.chungjungsoo.gptmobile.studio.mesh.meshHint
import dev.chungjungsoo.gptmobile.studio.mesh.sceneReply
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

internal class ChatStudios(
    val studio: StudioSession,
    val mesh: MeshSession,
    val chatImages: List<StudioJob>,
    val chatMeshes: List<MeshRecord>,
    val makeMesh: ((String) -> Unit)?,
    val convertImage: ImageMeshAction?,
    val tripo: TripoImages?,
    val editImagePrompt: ((StudioRequest) -> Unit)?,
    val researchLanding: Boolean,
    val meshPanel: @Composable ((() -> Unit)?) -> Unit,
    val meshShortcut: @Composable (ComposerOverlayAnchor) -> Unit,
    val onMeshes: (() -> Unit)?,
    val onImages: (() -> Unit)?,
    val settings: (@Composable () -> Unit)?,
    val imageSelection: StudioSelection,
    val onIllustration: (String, List<String>) -> Unit,
    val send: () -> Unit
)

@Composable
internal fun StudioReply(entry: StudioItem, studios: ChatStudios, privateMode: Boolean) {
    when (entry) {
        is StudioItem.Model -> MeshCard(entry.job, studios.mesh, inChat = true)
        is StudioItem.Image -> androidx.compose.runtime.CompositionLocalProvider(
            LocalMakeMesh provides studios.makeMesh,
            LocalImageMeshAction provides studios.convertImage,
            LocalStudioSelection provides studios.imageSelection,
            LocalTripoImages provides studios.tripo
        ) {
            StudioCard(
                entry.job,
                studios.studio,
                onEditPrompt = studios.editImagePrompt,
                privateMode = privateMode,
                inlineModels = if (privateMode || entry.models.isEmpty()) null else InlineImageModels(studios.mesh, entry.models)
            )
        }
    }
}

/**
 * Navigation can retire an entry before its last composition runs. Observe even below STARTED
 * so an initializing entry can mount and a popped one can leave. Check the live state too,
 * since a pop can precede delivery of the collected state. Never fall back to the activity.
 */
@Composable
internal fun chatViewModelOwner(owner: ViewModelStoreOwner? = LocalViewModelStoreOwner.current): ViewModelStoreOwner? {
    val lifecycle = (owner as? LifecycleOwner)?.lifecycle ?: return owner
    val observed by key(lifecycle) { lifecycle.currentStateFlow.collectAsState() }
    return owner.takeIf { lifecycle.allowsChatStoreAccess(observed) }
}

// Validate the navigation entry at access time as well as observing its lifecycle in Compose.
internal fun Lifecycle.allowsChatStoreAccess(observed: Lifecycle.State): Boolean =
    observed.isAtLeast(Lifecycle.State.CREATED) && currentState.isAtLeast(Lifecycle.State.CREATED)

/** Both studios follow the same Hilt owner, room identity and privacy boundary as the transcript. */
@Composable
internal fun chatStudios(
    chatViewModel: ChatViewModel,
    studio: StudioSession,
    mesh: MeshSession,
    chatRoom: ChatRoomV2,
    chatToolConfig: ChatMcpToolConfig,
    selectedAttachments: List<ChatAttachmentDraft>,
    imageTurn: Int,
    privateImages: Boolean,
    isLoaded: Boolean,
    hasNewerHistory: Boolean,
    startupReady: Boolean,
    imageModeAllowed: Boolean,
    surface: StudioSurface,
    latestPrompt: String,
    latestAnswer: String,
    latestSeconds: Long,
    researchLandingCandidate: Boolean,
    canSendText: Boolean,
    pauseVoice: (() -> Unit)?,
    listState: LazyListState,
    submitWithPermissions: () -> Unit,
    followChatBottom: () -> Unit
): ChatStudios {
    val context = androidx.compose.ui.platform.LocalContext.current
    fun notice(reason: String) = android.widget.Toast.makeText(context, reason, android.widget.Toast.LENGTH_LONG).show()
    val imageSelection = rememberStudioSelection(chatRoom.id, chatRoom.createdAt, privateImages)
    val defaults = StudioPreferences.observe()
    val turn = StudioTurn(surface, chatToolConfig.intelligenceEffort, defaults)
    LaunchedEffect(studio, privateImages, isLoaded) {
        if (isLoaded) studio.bind(privateImages)
    }
    val studioJobs by studio.jobs.collectAsStateWithLifecycle()
    val chatImages = remember(studioJobs, chatRoom.id, chatRoom.createdAt, privateImages) {
        studioJobs.filter { it.roomId == chatRoom.id && it.roomId > 0 && it.roomCreated == chatRoom.createdAt }
    }
    LaunchedEffect(mesh, privateImages, isLoaded) { if (isLoaded) mesh.bind(privateImages) }
    LaunchedEffect(mesh, chatRoom.id, chatRoom.createdAt, mesh.historyReady, privateImages) {
        mesh.bindLinkRoom(chatRoom.id, chatRoom.createdAt)
        if (!privateImages) mesh.restoreInline(chatRoom.id, chatRoom.createdAt)
    }
    androidx.compose.runtime.SideEffect { mesh.afterTurn = imageTurn }
    val meshJobs by mesh.records.collectAsStateWithLifecycle()
    LaunchedEffect(mesh, defaults, privateImages) { mesh.applyDefaults(defaults) }
    val meshReady = defaults.meshEnabled && imageModeAllowed && isLoaded && mesh.privateMode == privateImages && !hasNewerHistory && startupReady
    val chatMeshes = remember(meshJobs, chatRoom.id, chatRoom.createdAt, privateImages, mesh.privateMode) {
        meshJobs.filter { mesh.privateMode == privateImages && it.roomId == chatRoom.id && it.roomId > 0 && it.roomCreated == chatRoom.createdAt }
    }
    // A file-only conversation already has a transcript, even before the first text message.
    val researchLanding = researchLandingCandidate && chatMeshes.isEmpty() && chatImages.isEmpty()
    LaunchedEffect(mesh.visible) {
        if (mesh.visible) pauseVoice?.invoke()
    }
    val makeMesh: ((String) -> Unit)? = if (!turn.canGenerateModel || !meshReady) {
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
    val imageAllowed = defaults.imageEnabled &&
        isLoaded &&
        !hasNewerHistory &&
        imageModeAllowed &&
        startupReady
    val imageFiles = remember(chatViewModel, selectedAttachments) {
        chatViewModel.studioReferences(selectedAttachments)
    }
    val meshPhotos = remember(selectedAttachments, imageFiles) { selectedAttachments.meshPhotos(imageFiles) }
    fun reviewMesh(target: MeshReview) {
        val text = chatViewModel.question.text.toString()
        val form = turn.meshDraft(
            text,
            meshPhotos.values.toList(),
            selectedAttachments.isNotEmpty(),
            chatImages.firstOrNull()?.takeIf { studio.publicLibrary },
            imageTurn,
            imageSelection::expanded
        )
        val review = (form ?: MeshDraft()).copy(options = mesh.composerOptions)
        mesh.review(turn.meshQuality(review), target, preserveOptions = true)
        if (imageFiles.size > 4 || selectedAttachments.size != imageFiles.size) mesh.error = "Only the first four eligible photos are included. Local-only photos and other attachments stay in the chat draft."
    }
    // Reading an older page must never drop a slash command or route it to the text model.
    var pendingTripo by remember(chatViewModel, chatRoom.id, chatRoom.createdAt, privateImages, selectedAttachments) {
        mutableStateOf<String?>(null)
    }
    LaunchedEffect(pendingTripo, meshReady, mesh.busy, mesh.visible, defaults.meshEnabled) {
        if (!defaults.meshEnabled) pendingTripo = null
        val command = pendingTripo ?: return@LaunchedEffect
        if (!meshReady || mesh.busy || mesh.visible) return@LaunchedEffect
        pendingTripo = null
        if (chatViewModel.question.text.toString() == command) reviewMesh(MeshReview.TRIPO)
    }
    fun openMesh() = reviewMesh(if (tripoCommand(chatViewModel.question.text.toString())) MeshReview.TRIPO else MeshReview.STUDIO)
    val canReviewImages = imageAllowed && imageFiles.size == selectedAttachments.size && imageFiles.size <= 8
    fun imageForm(explicit: Boolean): StudioForm? = turn.image(
        studio.composer,
        chatViewModel.question.text.toString(),
        imageFiles.take(8),
        StudioPolicy.lastImage(chatImages, imageTurn),
        explicit
    )
    fun reviewIllustration(
        prompt: String,
        caption: String,
        draft: String?,
        references: List<String> = emptyList(),
        continuation: StudioChatDraft? = null,
        referenceModel: StudioModel? = null
    ) {
        if (!imageAllowed || studio.submitting) {
            notice(if (!defaults.imageEnabled) "Enable Image Studio in Plugins & Tools." else "Image Studio is unavailable in this chat right now.")
            return
        }
        val files = if (draft == null) references else imageFiles
        val source = continuation ?: if (draft == null) StudioChatDraft() else studio.composer
        val draftForm = turn.image(source, prompt, files, null, true) ?: return
        val form = if (referenceModel == null) draftForm else draftForm.changeModel(referenceModel.route, referenceModel.key)
        pauseVoice?.invoke()
        studio.show(
            StudioLaunch(
                initialForm = form.copy(prompt = prompt, localCaption = caption),
                reviewFirst = true,
                composer = draft != null,
                draft = draft.orEmpty(),
                originalFiles = files
            )
        )
    }
    studio.pendingQuestion?.let { plan ->
        val owner = plan.forRoom(chatRoom.id, chatRoom.createdAt)
        val valid = owner != null &&
            !hasNewerHistory &&
            (
                if (plan.waiting) {
                    imageTurn == plan.previousTurn || latestPrompt.trim() == plan.brief.answerRequest()
                } else {
                    chatViewModel.question.text.toString() == plan.original
                }
                )
        if (!valid || defaults.isLoaded && !defaults.imageEnabled) {
            LaunchedEffect(plan, valid, defaults.imageEnabled) {
                if (studio.pendingQuestion === plan) studio.pendingQuestion = null
            }
        } else if (owner !== plan) {
            androidx.compose.runtime.SideEffect {
                if (studio.pendingQuestion === plan) studio.pendingQuestion = owner
            }
        } else if (imageAllowed) {
            val answer = latestAnswer.takeIf {
                plan.answered(imageTurn, latestPrompt, it) ||
                    !plan.waiting &&
                    StudioConversation.reusable(plan.brief, latestPrompt, it, System.currentTimeMillis() / 1000 - latestSeconds)
            }
            StudioQuestionReview(
                plan,
                answer,
                privateImages,
                canSendText,
                selectedAttachments.isNotEmpty(),
                onDismiss = { studio.pendingQuestion = null },
                onAsk = { request, illustrate ->
                    if (studio.pendingQuestion === plan && canSendText && selectedAttachments.isEmpty() && chatViewModel.question.text.toString() == plan.original) {
                        studio.pendingQuestion = if (illustrate) plan.copy(illustration = studio.composer.illustrationDraft()) else null
                        chatViewModel.question.edit { replace(0, length, request) }
                        submitWithPermissions()
                    }
                },
                onImage = { prompt, caption ->
                    if (studio.pendingQuestion === plan && !studio.submitting) {
                        studio.pendingQuestion = null
                        reviewIllustration(prompt, caption, plan.original.takeUnless { plan.waiting }, continuation = plan.illustration)
                    }
                }
            )
        }
    }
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
    LaunchedEffect(studio, mesh, chatViewModel.question, defaults.mesh) {
        snapshotFlow { chatViewModel.question.text.isBlank() }.collect { empty ->
            if (empty) {
                studio.composer.clear()
                mesh.composerOptions = turn.meshOptions ?: defaults.mesh
            }
        }
    }

    var pendingInline by remember(mesh, privateImages, chatRoom.id, chatRoom.createdAt) { mutableStateOf<String?>(null) }
    val convert = if (makeMesh == null || privateImages || chatRoom.id <= 0) {
        null
    } else {
        ImageMeshAction(
            !mesh.busy && !studio.submitting,
            mesh.preparingImage,
            if (mesh.connectingImage) mesh::cancelImageConnection else null
        ) { image ->
            if (!mesh.busy && !studio.submitting && studio.publicLibrary) {
                val source = image.studioSource(studio.jobs.value)
                if (source == null) {
                    notice("Wait for the finished image before making a model.")
                } else if (source.roomId != chatRoom.id || source.roomCreated != chatRoom.createdAt) {
                    // Library results from another conversation still require manual review.
                    makeMesh(image.path)
                } else {
                    pauseVoice?.invoke()
                    studio.dismiss()
                    mesh.convertImage(
                        image,
                        turn.meshQuality(image.meshReference(mesh.composerOptions)).options,
                        { image.studioSource(studio.jobs.value).takeIf { studio.publicLibrary } },
                        chatViewModel::prepareStudioRoom,
                        accepted = { row ->
                            chatViewModel.studioAccepted(row.roomId, row.title)
                            // The model will replace this image in place. Do not scroll past it.
                            if (imageSelection.expanded(image)) imageSelection.toggle(image)
                        },
                        failed = ::notice
                    )
                }
            }
        }
    }
    val meshPanel: @Composable ((() -> Unit)?) -> Unit = { sendText ->
        if (isLoaded && mesh.privateMode == privateImages) {
            val conversation = if (defaults.linkEnabled && mesh.linkId != null && meshReady && !privateImages && !turn.privateMode) {
                val canDraft = canSendText && selectedAttachments.isEmpty() && chatViewModel.question.text.isEmpty()
                val composeDraft: ((String) -> Unit)? = if (!canDraft) {
                    null
                } else {
                    { text ->
                        if (!mesh.privateMode && mesh.visible && mesh.linkId != null && chatViewModel.question.text.isEmpty()) {
                            chatViewModel.question.edit {
                                replace(0, length, text)
                                selection = androidx.compose.ui.text.TextRange(length)
                            }
                            mesh.dismiss()
                        }
                    }
                }
                LinkConversation(sceneReply(latestAnswer), composeDraft)
            } else {
                null
            }
            androidx.compose.runtime.CompositionLocalProvider(LocalLinkConversation provides conversation) {
                MeshStudio(
                    session = mesh,
                    studioImages = roomViews,
                    owner = chatViewModel::prepareStudioRoom,
                    onText = sendText?.takeIf {
                        canSendText &&
                            mesh.draft?.original == chatViewModel.question.text.toString() &&
                            (chatViewModel.question.text.isNotBlank() || selectedAttachments.isNotEmpty())
                    },
                    onConcept = if (imageAllowed) ({ description -> reviewIllustration(description, "", null) }) else null,
                    gatewayReferences = if (imageAllowed && !privateImages && !studio.submitting) studio::gatewayReferences else null,
                    onGatewayReference = { description, model -> reviewIllustration(description, "", null, referenceModel = model) }
                ) { row, form ->
                    chatViewModel.studioAccepted(row.roomId, row.title)
                    if (row.inlineGeneration) {
                        mesh.returnToChat(row)
                        if (!row.imageShortcut) pendingInline = row.id
                    }
                    if (form.composer && chatViewModel.question.text.toString() == form.original) {
                        chatViewModel.question.edit { replace(0, length, "") }
                        studio.composer.clear()
                        meshPhotos.filterValues { it in form.photos }.keys.forEach(chatViewModel::removeSelectedFile)
                    }
                    if (!row.imageShortcut) followChatBottom()
                }
            }
        }
    }
    if (!researchLanding) meshPanel(submitWithPermissions.takeIf { canSendText })
    androidx.compose.runtime.CompositionLocalProvider(LocalMakeMesh provides makeMesh, LocalImageMeshAction provides convert, LocalTripoImages provides tripo) {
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
    // A still-selected last image must not pull the chat down when an older photo changes phase.
    LaunchedEffect(studio.selectedJob, latestImage?.stage, latestImage?.id, hasNewerHistory) {
        if (studio.selectedJob != null && latestImage?.id == studio.selectedJob && !hasNewerHistory) {
            androidx.compose.runtime.withFrameNanos { }
            val index = listState.layoutInfo.totalItemsCount - 1
            if (index >= 0) listState.scrollToItem(index)
        }
    }
    LaunchedEffect(mesh.detail, latestMesh?.id, latestMesh?.phase, pendingInline, hasNewerHistory) {
        if (latestMesh?.imageShortcut == true) return@LaunchedEffect
        val showingMesh = mesh.detail != null && latestMesh?.id == mesh.detail
        val showingInline = pendingInline != null && pendingInline == mesh.inlineModel && pendingInline == latestMesh?.id
        if ((showingMesh || showingInline) && !hasNewerHistory) {
            androidx.compose.runtime.withFrameNanos { }
            val index = listState.layoutInfo.totalItemsCount - 1
            if (index >= 0) {
                listState.scrollToItem(index)
                if (showingInline) pendingInline = null
            }
        }
    }
    val meshShortcut: @Composable (ComposerOverlayAnchor) -> Unit = { anchor ->
        if (meshReady) {
            MeshComposerControl(
                anchor = anchor,
                session = mesh,
                photoCount = imageFiles.size.coerceAtMost(4),
                onPauseVoice = pauseVoice,
                onReview = ::reviewMesh
            )
        }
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
        studio, mesh, chatImages, chatMeshes, makeMesh, convert, tripo, editImagePrompt, researchLanding, meshPanel, meshShortcut,
        onMeshes = if (meshReady) ::openMesh else null,
        onImages = if (imageAllowed) ({ openImages(true) }) else null,
        settings = settings,
        imageSelection = imageSelection,
        onIllustration = { prompt, references -> reviewIllustration(prompt, "", null, references) },
        send = {
            val text = chatViewModel.question.text.toString()
            val model = studio.composer.editingPrompt == null && reviewMeshInChat(text, privateImages)
            val brief = if (!model && studio.composer.editingPrompt == null) StudioConversation.mixed(text) else null
            val image = !model &&
                (
                    brief != null ||
                        studio.composer.editingPrompt != null ||
                        StudioPolicy.intent(text, imageFiles.isNotEmpty() || StudioPolicy.lastImage(chatImages, imageTurn) != null) != null
                    )
            if (privateImages && !model && dev.chungjungsoo.gptmobile.studio.mesh.meshCommand(text)) {
                notice("Private chat supports local 3D viewing only.")
            } else if (model && !defaults.meshEnabled || image && !defaults.imageEnabled) {
                notice(
                    if (!defaults.isLoaded) {
                        "Loading studio settings…"
                    } else if (model) {
                        "Enable 3D Studio in Plugins & Tools."
                    } else {
                        "Enable Image Studio in Plugins & Tools."
                    }
                )
            } else if (tripoCommand(text)) {
                if (meshReady && !mesh.busy && !mesh.visible) {
                    pendingTripo = null
                    reviewMesh(MeshReview.TRIPO)
                } else {
                    pendingTripo = text
                    if (hasNewerHistory) chatViewModel.returnToLatest()
                }
            } else if (model && meshReady) {
                openMesh()
            } else if (model || image && !imageAllowed) {
                if (hasNewerHistory) chatViewModel.returnToLatest()
                notice("Return to the latest message and retry when the chat is ready.")
            } else if (image && !canReviewImages) {
                notice("Keep up to eight eligible photos in the draft to review this image.")
            } else if (brief != null) {
                pauseVoice?.invoke()
                studio.pendingQuestion = StudioQuestion(brief, text, imageTurn, chatRoom.id, chatRoom.createdAt)
            } else if (image && defaults.autoSendImages && brief == null && studio.composer.editingPrompt == null) {
                val form = imageForm(false)
                if (form == null) {
                    notice("The default image renderer is unavailable.")
                } else {
                    pauseVoice?.invoke()
                    val originalFiles = imageFiles.toList()
                    studio.autoSubmit(form, imageTurn, chatViewModel::prepareStudioRoom, accepted = { job ->
                        chatViewModel.studioAccepted(job.roomId, job.request.prompt)
                        if (chatViewModel.question.text.toString() == text) {
                            chatViewModel.question.edit { replace(0, length, "") }
                            studio.composer.clear()
                            originalFiles.forEach(chatViewModel::removeSelectedFile)
                        }
                        followChatBottom()
                    }, failed = { notice(it) })
                }
            } else if (!openImages(false)) {
                submitWithPermissions()
            }
        }
    )
}
