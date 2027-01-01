package dev.chungjungsoo.gptmobile.presentation.ui.studio

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.presentation.common.FadingDialog
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.studio.StudioDeviceVision
import dev.chungjungsoo.gptmobile.studio.StudioImage
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioOperation
import dev.chungjungsoo.gptmobile.studio.StudioPreferences
import dev.chungjungsoo.gptmobile.studio.StudioQuality
import dev.chungjungsoo.gptmobile.studio.StudioRequest
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val formSaver = Saver<StudioForm, String>(
    save = { Json.encodeToString(it) },
    restore = { encoded -> runCatching { Json.decodeFromString<StudioForm>(encoded) }.getOrNull() }
)

// Navigation flags and the form they describe must always have the same lifetime.
@Composable
private fun <T> rememberStudioPage(privateMode: Boolean, initial: T): MutableState<T> =
    if (privateMode) remember { mutableStateOf(initial) } else rememberSaveable { mutableStateOf(initial) }

@Composable
private fun rememberStudioForm(initial: StudioForm, privateMode: Boolean): MutableState<StudioForm> {
    val state = if (privateMode) remember { mutableStateOf(initial) } else rememberSaveable(stateSaver = formSaver) { mutableStateOf(initial) }
    // Discard abandoned brush files; saved versions own a separate copy in the journal.
    val activity = LocalActivity.current
    val context = LocalContext.current.applicationContext
    DisposableEffect(state.value.mask) {
        val mask = state.value.mask?.let(::File)
        onDispose {
            if (mask != null && (privateMode || activity?.isChangingConfigurations != true)) {
                CoroutineScope(Dispatchers.IO).launch {
                    if (mask.parentFile == File(context.cacheDir, "studio-masks")) mask.delete()
                }
            }
        }
    }
    return state
}

@Composable
internal fun StudioDialog(
    onDismiss: () -> Unit,
    images: List<StudioImage>,
    models: List<StudioModel>,
    loading: Boolean,
    error: String?,
    onLoad: (StudioRoute) -> Unit,
    onSubmit: (StudioRequest) -> Unit,
    onUpdate: (StudioImage) -> Unit,
    onDelete: (StudioImage) -> Unit,
    startInLibrary: Boolean = false,
    initialPrompt: String = "",
    initialImageId: String? = null,
    initialOperation: StudioOperation = StudioOperation.CREATE,
    initialReferences: List<String> = emptyList(),
    initialQuality: StudioQuality = StudioQuality.BALANCED,
    privateMode: Boolean = false,
    onUseInChat: ((File) -> Unit)? = null,
    onSendAsText: ((String) -> Unit)? = null,
    jobsContent: @Composable () -> Unit = {},
    onAutoLoad: (() -> Unit)? = null,
    initialForm: StudioForm? = null,
    session: StudioSession? = null,
    reviewFirst: Boolean = false
) {
    val imageEnabled = StudioPreferences.observe().imageEnabled
    var library by rememberStudioPage(privateMode, startInLibrary)
    var detailId by rememberStudioPage(privateMode, initialImageId.takeIf { startInLibrary })
    var lastDetail by rememberStudioPage<String?>(privateMode, null)
    val initial = remember {
        if (initialForm != null) return@remember initialForm
        val source = images.find { it.id == initialImageId && !startInLibrary }
        source?.draft(if (initialOperation == StudioOperation.CREATE) StudioOperation.EDIT else initialOperation)
            ?.copy(prompt = initialPrompt, quality = initialQuality)
            ?: StudioForm(
                route = StudioRoute.DEVICE.takeIf { privateMode },
                prompt = initialPrompt,
                operation = initialOperation,
                references = initialReferences,
                parent = initialImageId.takeUnless { startInLibrary },
                quality = initialQuality
            )
    }
    // Browsing a result must not replace a draft the user was already composing.
    val composer = rememberStudioForm(initial, privateMode)
    val action = rememberStudioForm(StudioForm(), privateMode)
    var draft by if (lastDetail == null) composer else action
    val detail = images.firstOrNull { it.id == detailId }
    val holder = rememberSaveableStateHolder()
    val editable = draft.operation == StudioOperation.EDIT && draft.references.size == 1
    var editor by rememberStudioPage(privateMode, editable && (!reviewFirst || draft.prompt.isBlank()))
    var review by rememberStudioPage(privateMode, reviewFirst && !editor && draft.prompt.isNotBlank())
    var cutoutReview by rememberStudioPage(privateMode, false)
    var advanced by rememberStudioPage(privateMode, false)
    fun returnToLibrary(id: String? = null) {
        detailId = id
        lastDetail = null
        action.value = StudioForm()
        cutoutReview = false
        advanced = false
        editor = false
        review = false
        library = true
    }
    val nested = detail != null || library != startInLibrary || lastDetail != null || advanced
    val back: () -> Unit = {
        when {
            detail != null -> if (startInLibrary && initialImageId != null) onDismiss() else detailId = null
            advanced -> {
                advanced = false
                editor = editor && editable
                review = !editor && draft.prompt.isNotBlank()
            }
            !library && lastDetail != null -> returnToLibrary(lastDetail)
            library != startInLibrary -> library = startInLibrary
            else -> onDismiss()
        }
    }
    val load: (StudioRoute?) -> Unit = { route ->
        when {
            privateMode -> onLoad(StudioRoute.DEVICE)
            route == StudioRoute.OPENROUTER && session != null -> session.load(route, draft.key.takeIf { draft.route == route })
            route == null && onAutoLoad != null -> onAutoLoad()
            else -> onLoad(route ?: StudioRoute.DEVICE)
        }
    }
    if (!imageEnabled && !library) {
        LaunchedEffect(Unit) { if (startInLibrary) returnToLibrary() else onDismiss() }
        return
    }
    val destination = if (cutoutReview) StudioRoute.DEVICE else draft.route
    if (!library) {
        LaunchedEffect(destination, privateMode, cutoutReview) {
            if (cutoutReview ||
                destination == null ||
                models.none { it.route == destination } ||
                (destination == StudioRoute.OPENROUTER && draft.key != null && models.none { it.key == draft.key && it.unavailableReason.isBlank() })
            ) {
                load(destination)
            }
        }
    }
    if (!library && !advanced && review) {
        // Keep the editor draft intact when the user backs out of a one-shot cutout.
        val candidate = if (cutoutReview) {
            draft.changeModel(StudioRoute.DEVICE, StudioDeviceVision.model.key).copy(
                operation = StudioOperation.REMOVE_BACKGROUND,
                prompt = "Remove the background around the center subject.",
                mask = null,
                style = ""
            )
        } else {
            draft
        }
        StudioReview(
            candidate,
            models,
            privateMode,
            loading,
            error,
            onClose = {
                cutoutReview = false
                if (editor) review = false else back()
            },
            onAdvanced = {
                draft = candidate
                cutoutReview = false
                review = false
                advanced = true
            },
            onSubmit = onSubmit,
            onSendAsText = onSendAsText
        )
        return
    }
    FadingDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            securePolicy = if (privateMode) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit
        )
    ) {
        BackHandler(enabled = nested || loading, onBack = back)
        Surface(Modifier.fillMaxSize().testTag("studio.dialog")) {
            Column(Modifier.systemBarsPadding().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                Column(Modifier.widthIn(max = 840.dp).fillMaxWidth().weight(1f)) content@{
                    if (!library && !advanced && editor && editable) {
                        StudioFocusedEditor(
                            draft,
                            session,
                            privateMode,
                            onChange = { draft = it },
                            onClose = back,
                            onAdvanced = { advanced = true },
                            onReview = { review = true },
                            onCutout = {
                                cutoutReview = true
                                review = true
                            },
                            onLoad = load
                        )
                        return@content
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (detail == null || initialImageId == null) {
                            IconButton(onClick = back) {
                                if (nested) Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Go back") else Icon(Icons.Rounded.Close, "Close Image Studio")
                            }
                        }
                        Column(Modifier.weight(1f).padding(start = if (detail != null && initialImageId != null) 8.dp else 0.dp)) {
                            Text(
                                if (detail != null) {
                                    "Image"
                                } else if (library) {
                                    "Images"
                                } else {
                                    "Image Studio"
                                },
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            if (privateMode) Text(stringResource(R.string.studio_private_local), style = MaterialTheme.typography.labelSmall)
                        }
                        if (advanced && !library) {
                            TextButton(onClick = back) { Text("Done") }
                        } else if (detail == null && imageEnabled) {
                            TextButton(onClick = {
                                if (library) library = false else returnToLibrary()
                            }) {
                                Icon(if (library) Icons.Rounded.Add else Icons.Rounded.PhotoLibrary, null)
                                Text(if (library) "Create" else "Library", Modifier.padding(start = 6.dp))
                            }
                        } else {
                            IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "Close Image Studio") }
                        }
                    }
                    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (!error.isNullOrBlank()) {
                        Text(error, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, maxLines = 4)
                    }
                    when {
                        detail != null -> StudioDetail(
                            detail,
                            images,
                            privateMode,
                            onOpen = { detailId = it.id },
                            onUpdate = onUpdate,
                            onDelete = {
                                onDelete(detail)
                                detailId = null
                            },
                            onUseInChat = onUseInChat,
                            onDraft = { form ->
                                lastDetail = detail.id
                                detailId = null
                                action.value = form
                                editor = form.operation == StudioOperation.EDIT && form.references.size == 1
                                review = !editor && form.prompt.isNotBlank()
                                advanced = false
                                library = false
                            }
                        )
                        library -> holder.SaveableStateProvider("library") {
                            jobsContent()
                            StudioLibrary(images, privateMode, onUpdate, onOpen = { detailId = it.id }, onCreate = { library = false })
                        }
                        else -> {
                            val refresh: () -> Unit = { load(draft.route) }
                            StudioComposer(
                                draft,
                                models,
                                privateMode,
                                loading,
                                { draft = it },
                                refresh,
                                onSubmit,
                                onSendAsText,
                                onLookup = if (privateMode || session == null) null else session::lookupImageModel,
                                session = session
                            )
                        }
                    }
                }
            }
        }
    }
}
