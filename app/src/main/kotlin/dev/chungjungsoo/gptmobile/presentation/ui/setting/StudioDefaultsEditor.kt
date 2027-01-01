package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chungjungsoo.gptmobile.presentation.common.AdvancedOptions
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.designsystem.AppShapes
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.choice
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.displayLabel
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.faceChoices
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.gatewayStatus
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.matches
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.meshChoice
import dev.chungjungsoo.gptmobile.presentation.ui.studio.FreeImageSettings
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioChoiceGrid
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioForm
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioModelOptions
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioQualitySlider
import dev.chungjungsoo.gptmobile.presentation.ui.studio.studioStyles
import dev.chungjungsoo.gptmobile.presentation.ui.studio.title
import dev.chungjungsoo.gptmobile.studio.StudioDefaults
import dev.chungjungsoo.gptmobile.studio.StudioManager
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioOperation
import dev.chungjungsoo.gptmobile.studio.StudioPreferences
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import dev.chungjungsoo.gptmobile.studio.mesh.MeshEngine
import dev.chungjungsoo.gptmobile.studio.mesh.MeshManager
import dev.chungjungsoo.gptmobile.studio.mesh.MeshOptions
import java.text.NumberFormat
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

internal interface StudioCatalog {
    suspend fun models(route: StudioRoute): List<StudioModel>
    suspend fun engines(route: String): List<MeshEngine>
}

@HiltViewModel
internal class StudioCatalogViewModel @Inject constructor(
    private val images: StudioManager,
    private val meshes: MeshManager
) : ViewModel(),
    StudioCatalog {
    override suspend fun models(route: StudioRoute) = images.catalog(route, privateMode = false)
        .filter { StudioOperation.CREATE in it.operations }

    override suspend fun engines(route: String) = when (route) {
        "TRIPO" -> listOfNotNull(meshes.tripoOffer())
        else -> meshes.discover(route == "OPENROUTER").filter { "generate" in it.operations || !it.cloud && "smoke" in it.operations }
    }
}

private val defaultsSaver = Saver<StudioDefaults, String>(
    save = { Json.encodeToString(StudioDefaults.serializer(), it) },
    restore = { runCatching { Json.decodeFromString<StudioDefaults>(it) }.getOrNull() }
)

/** Merge the edited profile only. A switch changed elsewhere must never be flipped back on Save. */
internal fun StudioDefaults.edited(kind: StudioKind, draft: StudioDefaults, followOverride: Boolean? = null): StudioDefaults = when (kind) {
    StudioKind.IMAGE -> copy(image = draft.image, autoSendImages = draft.autoSendImages)
    StudioKind.MESH -> copy(mesh = draft.mesh, meshRoute = draft.meshRoute, meshProfileUid = draft.meshProfileUid, meshModelId = draft.meshModelId)
}.let { if (followOverride == null) it else it.copy(followChatQuality = followOverride) }

private data class StudioDiscovery(
    val models: List<StudioModel> = emptyList(),
    val engines: List<MeshEngine> = emptyList(),
    val checking: Boolean = false,
    val missing: Boolean = false
)

@Composable
internal fun StudioDefaultsEditor(
    kind: StudioKind,
    saved: StudioDefaults,
    tripoEnabled: Boolean,
    catalog: StudioCatalog = hiltViewModel<StudioCatalogViewModel>(),
    onDismiss: () -> Unit
) {
    val context = LocalContext.current.applicationContext
    if (!saved.isLoaded) return
    if (!kind.enabled(saved)) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    var draft by rememberSaveable(kind, stateSaver = defaultsSaver) { mutableStateOf(saved) }
    // Null leaves the live shared preference alone when saving unrelated renderer settings.
    var followOverride by rememberSaveable(kind) { mutableStateOf<Boolean?>(null) }
    val followChatQuality = followOverride ?: saved.followChatQuality
    var confirming by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val image = kind == StudioKind.IMAGE
    val route = if (image) draft.image.route?.name else draft.meshRoute
    val blocked = route == "TRIPO" && !tripoEnabled
    val automatic = !blocked && (route == "DEVICE" || route == "HORDE" || route == "TRIPO" || route == "FREE")
    // Restoring defaults can keep the same Gateway route. Forget its failed or in-flight check too.
    var resetGeneration by remember(kind) { mutableStateOf(0) }
    var refresh by remember(kind, route, blocked, resetGeneration) { mutableStateOf(0) }
    var requestedRoute by rememberSaveable(kind, route, resetGeneration) { mutableStateOf<String?>(null) }
    var discovery by remember(kind, route, blocked, resetGeneration) { mutableStateOf(StudioDiscovery(checking = automatic)) }

    fun checkConnection() {
        if (saving || route == null || blocked) return
        requestedRoute = route
        discovery = discovery.copy(checking = true)
        refresh++
    }

    // Retain the current fields during a refresh. A cancelled request must never publish to a newer selection.
    LaunchedEffect(kind, route, refresh, blocked, resetGeneration) {
        if (route == null || blocked || !automatic && refresh == 0) return@LaunchedEffect
        val result = try {
            if (image) {
                val models = catalog.models(StudioRoute.valueOf(route))
                StudioDiscovery(models = models, missing = models.isEmpty())
            } else {
                val engines = catalog.engines(route)
                StudioDiscovery(engines = engines, missing = engines.isEmpty())
            }
        } catch (cancelled: CancellationException) {
            // A provider may time out while this editor is still active.
            ensureActive()
            discovery = discovery.copy(checking = false, missing = true)
            throw cancelled
        } catch (_: Exception) {
            discovery.copy(checking = false, missing = true)
        }
        ensureActive()
        discovery = result
    }

    val (models, engines, checking, missing) = discovery
    val model = draft.image.select(models)
    val pinnedMesh = draft.meshChoice
    val engine = when {
        pinnedMesh != null -> engines.singleOrNull { pinnedMesh.matches(it) }
        route == "OPENROUTER" -> engines.singleOrNull()
        else -> engines.firstOrNull()
    }
    val unavailable = missing || if (image) models.isNotEmpty() && model == null else engines.isNotEmpty() && pinnedMesh != null && engine == null
    // A restored draft must not bypass a previous capability check or silently repeat a network request.
    val needsRecheck = !automatic && route != null && requestedRoute == route && refresh == 0
    val problem = when {
        blocked -> "Tripo is disabled. Enable it in Plugins & Tools or choose a different connection."
        needsRecheck -> "Check the connection again to validate your restored settings."
        unavailable -> "This connection or saved model is unavailable. Check its configuration or choose another connection."
        image && model != null -> draft.image.copy(prompt = "Preview", requireSupportedOptions = true).problem(model)
        !image && draft.mesh.seed < 0 -> "Enter a valid seed."
        !image && engine != null && engine.supportsFaces && draft.mesh.faces !in engine.minFaces..engine.maxFaces -> "Choose a supported face target."
        else -> null
    }

    fun edit(next: StudioDefaults) {
        if (saving) return
        draft = next
        saveError = false
    }

    fun close() {
        if (saving) return
        if (saved.edited(kind, draft, followOverride) == saved) onDismiss() else confirming = true
    }

    fun save() {
        if (saving || discovery.checking || problem != null) return
        val selection = draft
        val follow = followOverride
        saving = true
        saveError = false
        scope.launch {
            try {
                StudioPreferences.update(context) { latest ->
                    check(kind.enabled(latest))
                    latest.edited(kind, selection, follow)
                }
                onDismiss()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                saveError = true
            } finally {
                saving = false
            }
        }
    }

    val canSave = !saving && !checking && problem == null
    val colors = MaterialTheme.colorScheme
    val warning = problem ?: if (saveError) "Could not save defaults. Try again." else null
    Dialog(onDismissRequest = ::close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().testTag("studio.editor.${kind.entry.key}"), color = colors.surface) {
            StudioEditorLayout(
                header = {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = ::close, enabled = !saving) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = colors.primary)
                        }
                        Text(kind.entry.title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                        IconButton(
                            onClick = {
                                followOverride = null
                                edit(saved.edited(kind, StudioDefaults()))
                                resetGeneration++
                            },
                            enabled = !saving
                        ) {
                            Icon(Icons.Rounded.Restore, "Restore suggested defaults", tint = colors.primary)
                        }
                    }
                },
                actions = { singleScroll ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (warning != null) {
                            val message = if (singleScroll) Modifier else Modifier.heightIn(max = 96.dp).verticalScroll(rememberScrollState())
                            Text(
                                warning,
                                modifier = message.semantics { liveRegion = LiveRegionMode.Polite },
                                color = colors.error,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                        Button(
                            onClick = ::save,
                            enabled = canSave,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("studio.defaults.save"),
                            shape = AppShapes.input
                        ) {
                            Icon(Icons.Rounded.Check, null, Modifier.padding(end = 8.dp))
                            Text(if (saving) "Saving…" else "Save defaults", style = MaterialTheme.typography.titleMedium)
                        }
                    }
                }
            ) {
                StudioPanel(
                    title = if (image) "Renderer" else "Engine",
                    icon = kind.icon,
                    modifier = Modifier.animateContentSize(animationSpec = tween(180))
                ) {
                    if (image) {
                        ImageConnection(draft.image, models, model) { edit(draft.copy(image = it)) }
                    } else {
                        MeshConnection(draft, tripoEnabled, engines, engine, ::edit)
                    }
                    if (route != null && !blocked) {
                        OutlinedButton(
                            onClick = ::checkConnection,
                            enabled = !checking && !saving,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            shape = AppShapes.input
                        ) {
                            if (checking) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp))
                            }
                            Text(
                                when {
                                    checking -> "Checking…"
                                    image || route == "OPENROUTER" -> "Check profiles and models"
                                    else -> "Check connection"
                                },
                                modifier = Modifier.padding(start = 8.dp)
                            )
                        }
                        if (models.isEmpty() && engines.isEmpty() && !checking && !missing && !needsRecheck) {
                            val pinned = if (image) draft.image.key != null else draft.meshProfileUid != null
                            if (pinned) StudioNote("Your saved selection is kept. Check the connection to change it.")
                        }
                    }
                    if (image) {
                        FreeImageSettings {
                            if (draft.image.route == StudioRoute.FREE || draft.image.route == StudioRoute.HORDE) checkConnection()
                        }
                    }
                }
                StudioPanel("Chat quality", Icons.Rounded.Tune) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("studio.followChatQuality")
                            .toggleable(followChatQuality, enabled = !saving, role = Role.Switch) {
                                followOverride = it.takeIf { choice -> choice != saved.followChatQuality }
                                saveError = false
                            },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Follow chat intelligence", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                        Switch(followChatQuality, null, enabled = !saving)
                    }
                    StudioNote(
                        if (followChatQuality) {
                            "New chat requests use the intelligence slider for image quality and 3D detail. Higher settings can take longer and cost more."
                        } else {
                            "Use saved quality settings. Turn on to follow the chat slider in both Image Studio and 3D Studio."
                        }
                    )
                }
                if (image) {
                    StudioPanel("Automatic rendering", Icons.Rounded.Tune) {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .toggleable(draft.autoSendImages, role = Role.Switch) { edit(draft.copy(autoSendImages = it)) },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Send image prompts automatically", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            Switch(draft.autoSendImages, null)
                        }
                        StudioNote("Send explicit image requests to the default renderer immediately. A selected cloud renderer may receive prompts and photos and incur charges.")
                    }
                    ImageDefaults(draft.image, model, followChatQuality) { edit(draft.copy(image = it)) }
                } else {
                    MeshDefaults(draft.mesh, draft.meshRoute, engine) { edit(draft.copy(mesh = it)) }
                }
                StudioNote("These defaults apply to new ${if (image) "images" else "models"} in any chat. Files, masks, keys and spending approvals stay separate.")
            }
            if (confirming) {
                AlertDialog(
                    onDismissRequest = { confirming = false },
                    title = { Text("Save changes?") },
                    text = { Text(warning ?: "Your new defaults have not been saved.") },
                    dismissButton = { TextButton(onClick = onDismiss) { Text("Discard") } },
                    confirmButton = {
                        if (problem == null) {
                            TextButton(onClick = {
                                confirming = false
                                save()
                            }, enabled = canSave) { Text("Save") }
                        } else {
                            TextButton(onClick = { confirming = false }) { Text("Keep editing") }
                        }
                    }
                )
            }
        }
    }
}

/** Keep one scroll owner even when the keyboard leaves too little height for fixed controls. */
@Composable
private fun StudioEditorLayout(
    header: @Composable () -> Unit,
    actions: @Composable (Boolean) -> Unit,
    fields: @Composable () -> Unit
) {
    BoxWithConstraints(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
        val singleScroll = maxHeight < 360.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val page = Modifier.widthIn(max = 680.dp).fillMaxWidth()
        val scroll = rememberScrollState()
        Column(if (singleScroll) page.verticalScroll(scroll) else page.fillMaxHeight()) {
            header()
            val body = if (singleScroll) Modifier else Modifier.weight(1f).verticalScroll(scroll)
            Column(
                body.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                fields()
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            actions(singleScroll)
        }
    }
}

@Composable
private fun StudioPanel(title: String, icon: ImageVector, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = AppShapes.panel, color = colors.surfaceContainerLow) {
        Column(modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(icon, null, Modifier.size(24.dp), tint = colors.primary)
                Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            content()
        }
    }
}

@Composable
private fun StudioNote(message: String) {
    Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun StudioSelect(
    label: String,
    selection: String,
    options: List<String>,
    selectedIndex: Int = options.indexOf(selection),
    onSelect: (Int) -> Unit
) {
    var expanded by remember(label, options) { mutableStateOf(false) }
    val rotation by animateFloatAsState(if (expanded) 180f else 0f, animationSpec = tween(160), label = "Studio selector")
    val colors = MaterialTheme.colorScheme
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(AppShapes.input)
                .background(colors.surfaceContainerHigh)
                .clickable(role = Role.Button) { expanded = true }
                .heightIn(min = 56.dp)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                Text(selection, style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
            }
            Icon(Icons.Rounded.ExpandMore, null, Modifier.rotate(rotation), tint = colors.onSurfaceVariant)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEachIndexed { index, value ->
                DropdownMenuItem(
                    text = { Text(value, color = if (index == selectedIndex) colors.primary else colors.onSurface) },
                    onClick = {
                        expanded = false
                        onSelect(index)
                    },
                    modifier = Modifier.semantics { selected = index == selectedIndex },
                    trailingIcon = if (index == selectedIndex) {
                        { Icon(Icons.Rounded.Check, null, tint = colors.primary) }
                    } else {
                        null
                    }
                )
            }
        }
    }
}

@Composable
private fun ImageConnection(form: StudioForm, models: List<StudioModel>, model: StudioModel?, onChange: (StudioForm) -> Unit) {
    val options = listOf("Auto · Gateway or device") + StudioRoute.entries.map { it.title }
    StudioSelect("Connection", form.route?.title ?: options.first(), options) { index ->
        val next = StudioRoute.entries.getOrNull(index - 1)
        if (form.route != next) onChange(form.changeModel(next))
    }
    StudioNote(
        when (form.route) {
            null -> "Use your Gateway or this device. Cloud providers are never selected automatically."
            StudioRoute.DEVICE -> "Install the on-device engine and import a compatible model."
            StudioRoute.FREE -> "Add a free provider below, then check for models. Only enabled profiles appear."
            StudioRoute.HORDE -> "Public community workers can see your request."
            StudioRoute.GATEWAY -> "Check your Gateway for available models."
            else -> "Choose an enabled profile. Review every cloud job before sending."
        }
    )
    if (models.isNotEmpty()) {
        val plans = listOf("Recommended") + models.map { it.label }
        val index = if (form.key == null) 0 else model?.let { models.indexOf(it) + 1 } ?: -1
        StudioSelect("Profile and model", plans.getOrNull(index) ?: "Select a model", plans, index) {
            val next = models.getOrNull(it - 1)?.key
            if (form.key != next) onChange(form.copy(key = next))
        }
        if (form.key == null && model != null) StudioNote("Recommended model · ${model.label}")
    }
}

@Composable
private fun MeshConnection(
    draft: StudioDefaults,
    tripoEnabled: Boolean,
    engines: List<MeshEngine>,
    engine: MeshEngine?,
    onChange: (StudioDefaults) -> Unit
) {
    val routes = listOf("GATEWAY", "OPENROUTER") + if (tripoEnabled || draft.meshRoute == "TRIPO") listOf("TRIPO") else emptyList()
    StudioSelect("Connection", meshRouteLabel(draft.meshRoute), routes.map(::meshRouteLabel)) {
        if (draft.meshRoute != routes[it]) {
            onChange(draft.copy(meshRoute = routes[it], meshProfileUid = null, meshModelId = null, mesh = draft.mesh.copy(seed = draft.mesh.seed.coerceAtLeast(0))))
        }
    }
    StudioNote(
        when (draft.meshRoute) {
            "TRIPO" -> "H3.5 Standard accepts text or 1–4 ordered views. Requires a key and review of paid usage."
            "OPENROUTER" -> "Check for compatible GLB models on your Global profiles. You’ll review the price before each job."
            else -> "Choose a compatible TRELLIS.2 model from the Gateway’s ComfyUI diffusion_models folder. Each model needs its own GPU test."
        }
    )
    if (engines.isNotEmpty() && draft.meshRoute != "TRIPO") {
        val cloud = draft.meshRoute == "OPENROUTER"
        val plans = listOf("Choose before sending") + engines.map {
            if (cloud) "${it.displayLabel} · ${it.modelId}" else "${it.displayLabel} · ${it.gatewayStatus}"
        }
        val index = if (draft.meshProfileUid == null) 0 else engine?.let { engines.indexOf(it) + 1 } ?: -1
        val label = "Profile and 3D model"
        StudioSelect(label, plans.getOrNull(index) ?: "Choose another", plans, index) {
            val selection = engines.getOrNull(it - 1)?.choice
            onChange(draft.copy(meshProfileUid = selection?.uid, meshModelId = selection?.modelId))
        }
    }
}

private fun StudioForm.resetUnsupportedOptions(model: StudioModel): StudioForm {
    val useSize = custom && model.supportsSize
    return copy(
        custom = useSize,
        ratio = ratio.takeIf { useSize || it in model.ratios }.orEmpty(),
        resolution = resolution.takeIf { useSize || it in model.resolutions }.orEmpty(),
        count = count.coerceIn(1, model.maxCount.coerceIn(1, 4)),
        negative = negative.takeIf { model.supportsNegative }.orEmpty(),
        seed = seed.takeIf { model.supportsSeed }.orEmpty(),
        steps = steps.takeIf { model.supportsSteps }.orEmpty(),
        guidance = guidance.takeIf { model.supportsGuidance }.orEmpty()
    )
}

@Composable
private fun ImageDefaults(form: StudioForm, model: StudioModel?, followChatQuality: Boolean, onChange: (StudioForm) -> Unit) {
    StudioPanel("Image output", Icons.Rounded.Tune) {
        val styles = listOf("Original") + studioStyles
        if (model != null && form.copy(requireSupportedOptions = true).unsupportedOption(model) != null) {
            TextButton(onClick = { onChange(form.resetUnsupportedOptions(model)) }) {
                Text("Reset unsupported options")
            }
        }
        StudioQualitySlider(form, onChange)
        if (followChatQuality) {
            StudioNote("This sets image quality when chat intelligence is unavailable.")
        }
        StudioSelect("Style", form.style.ifBlank { "Original" }, styles) {
            onChange(form.copy(style = if (it == 0) "" else styles[it]))
        }
        if (model != null) {
            StudioModelOptions(form, model, editingDefaults = true, onChange = onChange)
        } else if (!form.custom && form.route !in setOf(StudioRoute.DEVICE, StudioRoute.HORDE)) {
            Text("Aspect ratio", style = MaterialTheme.typography.titleSmall)
            val ratios = listOf("Auto", "1:1", "4:5", "3:2", "16:9", "9:16") + listOfNotNull(form.ratio.takeIf { it.isNotBlank() })
            StudioChoiceGrid(ratios.distinct(), form.ratio.ifBlank { "Auto" }) {
                onChange(form.copy(ratio = if (it == "Auto") "" else it))
            }
            val resolutions = when (form.route) {
                StudioRoute.GEMINI -> listOf("1K", "2K", "4K")
                StudioRoute.OPENROUTER -> listOf("512", "1K", "2K", "4K")
                else -> listOf("512", "768", "1K", "1.5K")
            }
            val options = (listOf("") + resolutions + form.resolution).distinct()
            val labels = options.map {
                when (it) {
                    "" -> "Auto"
                    "1K" -> "1K · 1024 px"
                    "1.5K" -> "1.5K · 1536 px"
                    "2K" -> "2K · 2048 px"
                    "4K" -> "4K · 4096 px"
                    else -> if (it.toIntOrNull() != null) "$it px" else it
                }
            }
            val index = options.indexOf(form.resolution)
            StudioSelect("Resolution", labels[index], labels, index) {
                onChange(form.copy(resolution = options[it]))
            }
            if (form.route != StudioRoute.GEMINI) {
                Text("Images per request", style = MaterialTheme.typography.titleSmall)
                StudioChoiceGrid(listOf("1", "2", "3", "4"), form.count.toString()) { onChange(form.copy(count = it.toInt())) }
            }
        }
        if (model == null && form.route != null) StudioNote("Select a model to see its limits and advanced settings.")
    }
}

@Composable
private fun MeshDefaults(options: MeshOptions, route: String, engine: MeshEngine?, onChange: (MeshOptions) -> Unit) {
    val gateway = route == "GATEWAY"
    StudioPanel("Model output", Icons.Rounded.Tune) {
        val targets = engine?.faceChoices(options.faces) ?: listOf(10000, 20000, 50000, 100000)
        if (targets.isNotEmpty()) {
            val numbers = remember(LocalConfiguration.current) { NumberFormat.getIntegerInstance() }
            StudioSelect("Target faces", numbers.format(options.faces), targets.map { numbers.format(it) }) {
                onChange(options.copy(faces = targets[it]))
            }
        }
        StudioNote(if (engine?.supportsFaces == false) "GLB · This model sets its own face count." else "Export as GLB. Check the engine for supported face counts.")
        if (gateway) {
            Text("Texture size (px)", style = MaterialTheme.typography.titleSmall)
            StudioChoiceGrid(listOf("512", "1024", "2048"), options.texture.toString()) { onChange(options.copy(texture = it.toInt())) }
            var seed by rememberSaveable { mutableStateOf(options.seed.toString()) }
            LaunchedEffect(options.seed) { if (options.seed >= 0 && seed.toIntOrNull() != options.seed) seed = options.seed.toString() }
            OutlinedTextField(
                value = seed,
                onValueChange = { value ->
                    if (value.length <= 10 && value.all { it in '0'..'9' }) {
                        seed = value
                        onChange(options.copy(seed = value.toIntOrNull() ?: -1))
                    }
                },
                singleLine = true,
                label = { Text("Seed") },
                isError = options.seed < 0,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth().testTag("studio.mesh.seed")
            )
        } else if (engine?.pbr != false) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(options.pbr, role = Role.Switch) { onChange(options.copy(pbr = it)) },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("PBR materials", style = MaterialTheme.typography.titleSmall)
                    StudioNote("Use when supported by this engine")
                }
                Switch(options.pbr, null)
            }
        }
        if (gateway) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            AdvancedOptions("Turntable & rendering") {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Render device", style = MaterialTheme.typography.titleSmall)
                    StudioChoiceGrid(listOf("AUTO", "GPU", "CPU"), options.device.uppercase()) { onChange(options.copy(device = it.lowercase())) }
                    Text("Samples", style = MaterialTheme.typography.titleSmall)
                    StudioChoiceGrid(listOf("4", "16", "32"), options.samples.toString()) { onChange(options.copy(samples = it.toInt())) }
                    Text("Frames in PNG sequence", style = MaterialTheme.typography.titleSmall)
                    StudioChoiceGrid(listOf("8", "16", "24", "48"), options.frames.toString()) { onChange(options.copy(frames = it.toInt())) }
                }
            }
        }
    }
}
