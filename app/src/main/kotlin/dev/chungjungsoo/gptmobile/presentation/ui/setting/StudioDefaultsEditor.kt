package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.faceChoices
import dev.chungjungsoo.gptmobile.presentation.ui.studio.FreeImageSettings
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioChoices
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioForm
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioSettings
import dev.chungjungsoo.gptmobile.presentation.ui.studio.studioStyles
import dev.chungjungsoo.gptmobile.presentation.ui.studio.title
import dev.chungjungsoo.gptmobile.studio.StudioDefaults
import dev.chungjungsoo.gptmobile.studio.StudioManager
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioOperation
import dev.chungjungsoo.gptmobile.studio.StudioPreferences
import dev.chungjungsoo.gptmobile.studio.StudioQuality
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import dev.chungjungsoo.gptmobile.studio.mesh.MeshEngine
import dev.chungjungsoo.gptmobile.studio.mesh.MeshManager
import dev.chungjungsoo.gptmobile.studio.mesh.MeshOptions
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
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
        else -> meshes.discover(route == "OPENROUTER").filter { "generate" in it.operations }
    }
}

private val defaultsSaver = Saver<StudioDefaults, String>(
    save = { Json.encodeToString(StudioDefaults.serializer(), it) },
    restore = { runCatching { Json.decodeFromString<StudioDefaults>(it) }.getOrNull() }
)

/** Merge the edited profile only. A switch changed elsewhere must never be flipped back on Save. */
internal fun StudioDefaults.edited(kind: StudioKind, draft: StudioDefaults): StudioDefaults = when (kind) {
    StudioKind.IMAGE -> copy(image = draft.image)
    StudioKind.MESH -> copy(mesh = draft.mesh, meshRoute = draft.meshRoute, meshProfileUid = draft.meshProfileUid)
}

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
    var confirming by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var models by remember { mutableStateOf(emptyList<StudioModel>()) }
    var engines by remember { mutableStateOf(emptyList<MeshEngine>()) }
    var missing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val image = kind == StudioKind.IMAGE
    val route = if (image) draft.image.route?.name else draft.meshRoute
    val blocked = route == "TRIPO" && !tripoEnabled
    val model = draft.image.select(models)
    val engine = draft.meshProfileUid?.let { uid -> engines.singleOrNull { it.uid == uid } } ?: engines.firstOrNull().takeIf { draft.meshProfileUid == null }
    val unavailable = missing || if (image) models.isNotEmpty() && model == null else engines.isNotEmpty() && engine == null
    var refresh by remember(route) { mutableStateOf(0) }

    // Discovery is opt-in for network endpoints. Merely opening Settings never contacts a remote.
    LaunchedEffect(route, refresh, blocked) {
        models = emptyList()
        engines = emptyList()
        missing = false
        checking = false
        if (route == null || blocked || refresh == 0 && route !in listOf("DEVICE", "HORDE", "TRIPO", "FREE")) return@LaunchedEffect
        checking = true
        try {
            if (image) {
                models = catalog.models(StudioRoute.valueOf(route))
                missing = models.isEmpty()
            } else {
                engines = catalog.engines(route)
                missing = engines.isEmpty()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            missing = true
        } finally {
            checking = false
        }
    }

    val problem = when {
        blocked -> "Tripo is disabled. Enable it in Plugins & Tools or choose a different connection."
        unavailable -> "This connection or saved model is unavailable. Check its configuration, refresh or choose another connection."
        image && model != null -> draft.image.copy(prompt = "Preview", requireSupportedOptions = true).problem(model)
        !image && draft.mesh.seed < 0 -> "Enter a valid seed."
        !image && engine != null && draft.mesh.faces !in engine.minFaces..engine.maxFaces -> "Choose a supported face target."
        else -> null
    }
    fun close() {
        if (saving) return
        if (saved.edited(kind, draft) == saved) onDismiss() else confirming = true
    }

    fun save() {
        if (saving || checking || problem != null) return
        val selection = draft
        saving = true
        saveError = false
        scope.launch {
            try {
                StudioPreferences.update(context) { latest ->
                    check(kind.enabled(latest))
                    latest.edited(kind, selection)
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

    val accent = kind.accent()
    val colors = MaterialTheme.colorScheme
    val onAccent = if (accent.luminance() > .45f) Color.Black else Color.White
    Dialog(onDismissRequest = ::close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        MaterialTheme(colorScheme = colors.copy(primary = accent, onPrimary = onAccent)) {
            Surface(Modifier.fillMaxSize().testTag("studio.editor.${kind.entry.key}"), color = colors.surface) {
                Column(Modifier.fillMaxSize().imePadding()) {
                    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = ::close) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                        Column(Modifier.weight(1f)) {
                            Text(kind.entry.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            StudioHint("Default settings")
                        }
                        IconButton(onClick = { draft = saved.edited(kind, StudioDefaults()) }, enabled = !saving) {
                            Icon(Icons.Rounded.Restore, "Restore suggested defaults")
                        }
                    }
                    Column(
                        Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            Modifier.fillMaxWidth().background(
                                Brush.horizontalGradient(listOf(accent.copy(alpha = .20f), accent.copy(alpha = .05f))),
                                RoundedCornerShape(18.dp)
                            ).padding(15.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text("Always use these settings", color = accent, fontWeight = FontWeight.Bold)
                                Text("Every new ${if (image) "image" else "model"} starts here, in any chat.", style = MaterialTheme.typography.bodyMedium)
                            }
                            Icon(kind.icon, null, Modifier.size(48.dp), tint = accent)
                        }
                        StudioHeading(if (image) "Renderer" else "Engine")
                        StudioGroup {
                            if (image) {
                                FreeImageSettings { refresh++ }
                                val options = listOf("Auto · Gateway or device") + StudioRoute.entries.map { it.title }
                                StudioSelect("Connection", draft.image.route?.title ?: options.first(), options) { idx ->
                                    val next = StudioRoute.entries.getOrNull(idx - 1)
                                    if (draft.image.route != next) draft = draft.copy(image = draft.image.changeModel(next))
                                }
                                StudioHint(
                                    when (draft.image.route) {
                                        null -> "Use a paired Gateway or this device. Never switch to cloud automatically."
                                        StudioRoute.DEVICE -> "Install the on-device image engine and import a compatible model."
                                        StudioRoute.FREE -> "Add a provider above and refresh. Only enabled profiles appear."
                                        StudioRoute.HORDE -> "Public community workers can see your request."
                                        else -> "Select a compatible model from an enabled profile. Review every cloud job before sending."
                                    }
                                )
                                if (models.isNotEmpty()) {
                                    val plans = listOf("Recommended") + models.map { it.label }
                                    val label = if (draft.image.key == null) plans.first() else model?.label ?: "Select a model"
                                    StudioSelect("Profile and model", label, plans) {
                                        val next = models.getOrNull(it - 1)?.key
                                        if (draft.image.key != next) draft = draft.copy(image = draft.image.changeModel(draft.image.route, next))
                                    }
                                    if (draft.image.key == null && model != null) StudioHint("Currently recommended · ${model.label}")
                                }
                            } else {
                                val routes = listOf("GATEWAY", "OPENROUTER") + if (tripoEnabled || blocked) listOf("TRIPO") else emptyList()
                                StudioSelect("Connection", meshRouteLabel(draft.meshRoute), routes.map(::meshRouteLabel)) {
                                    if (draft.meshRoute != routes[it]) {
                                        draft = draft.copy(meshRoute = routes[it], meshProfileUid = null, mesh = draft.mesh.copy(seed = draft.mesh.seed.coerceAtLeast(0)))
                                    }
                                }
                                StudioHint(
                                    when (draft.meshRoute) {
                                        "TRIPO" -> "H3.5 Standard · Text or 1–4 ordered views. A configured key and paid review are required."
                                        "OPENROUTER" -> "HY 3D 3.6 · Text or supported views."
                                        else -> "TRELLIS.2 INT8 · One reference image."
                                    }
                                )
                                if (engines.isNotEmpty() && route != "TRIPO") {
                                    val plans = listOf("Choose before sending") + engines.map { it.name }
                                    val label = if (draft.meshProfileUid == null) plans.first() else engine?.name ?: "Select a profile"
                                    StudioSelect("Saved profile", label, plans) {
                                        draft = draft.copy(meshProfileUid = engines.getOrNull(it - 1)?.uid)
                                    }
                                }
                            }
                            if (route != null && !blocked) {
                                TextButton(onClick = { refresh++ }, enabled = !checking) {
                                    Text(
                                        if (checking) {
                                            "Checking…"
                                        } else if (image) {
                                            "Check profiles and models"
                                        } else {
                                            "Check connection"
                                        }
                                    )
                                }
                                if (models.isEmpty() && engines.isEmpty() && !checking && !missing && !blocked) {
                                    val pinned = if (image) draft.image.key != null else draft.meshProfileUid != null
                                    StudioHint(if (pinned) "Saved selection retained. Check the connection to change it." else "Check to pin a specific profile. Otherwise review the available selection before sending.")
                                }
                            }
                        }
                        if (image) {
                            ImageDefaults(draft.image, model) { draft = draft.copy(image = it) }
                        } else {
                            MeshDefaults(draft.mesh, draft.meshRoute, engine) { draft = draft.copy(mesh = it) }
                        }
                        StudioHint("Defaults never include reference files, masks, access keys or permission to spend credits.")
                    }
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val warning = problem ?: if (saveError) "Could not save defaults. Try again." else null
                        if (warning != null) Text(warning, color = colors.error, style = MaterialTheme.typography.bodySmall)
                        Button(
                            onClick = ::save,
                            enabled = !saving && !checking && problem == null,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).testTag("studio.defaults.save"),
                            shape = RoundedCornerShape(17.dp)
                        ) {
                            Icon(Icons.Rounded.Check, null, Modifier.padding(end = 8.dp))
                            Text("Save defaults", fontWeight = FontWeight.Bold)
                        }
                    }
                }
                if (confirming) {
                    AlertDialog(
                        onDismissRequest = { confirming = false },
                        title = { Text("Save changes?") },
                        text = { Text("Your new defaults have not been saved.") },
                        dismissButton = { TextButton(onClick = onDismiss) { Text("Discard") } },
                        confirmButton = {
                            TextButton(onClick = {
                                confirming = false
                                save()
                            }, enabled = !checking && problem == null) { Text("Save") }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun StudioGroup(content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(19.dp),
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.outlineVariant)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
    }
}

@Composable
private fun StudioSelect(label: String, selection: String, options: List<String>, onSelect: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Text(label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
    Box {
        Surface(
            modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { expanded = true },
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(selection, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Icon(Icons.Rounded.ExpandMore, label)
            }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEachIndexed { index, value ->
                DropdownMenuItem(text = { Text(value) }, onClick = {
                    expanded = false
                    onSelect(index)
                })
            }
        }
    }
}

@Composable
private fun ImageDefaults(form: StudioForm, model: StudioModel?, onChange: (StudioForm) -> Unit) {
    StudioHeading("Image output")
    StudioGroup {
        val styles = listOf("Original") + studioStyles
        val qualities = StudioQuality.entries.map { it.name.lowercase().replaceFirstChar { c -> c.titlecase() } }
        if (model == null || model.qualities.size <= 1 && !model.supportsSteps && model.resolutions.size <= 1) {
            StudioSelect("Quality", qualities[form.quality.ordinal], qualities) { onChange(form.copy(quality = StudioQuality.entries[it])) }
        }
        StudioHint("Independent of chat intelligence.")
        if (model != null) {
            StudioSettings(form, model, onChange)
        } else if (!form.custom && form.route !in setOf(StudioRoute.DEVICE, StudioRoute.HORDE)) {
            Text("Aspect ratio", style = MaterialTheme.typography.titleSmall)
            val ratios = listOf("Auto", "1:1", "4:5", "3:2", "16:9", "9:16") + listOfNotNull(form.ratio.takeIf { it.isNotBlank() })
            StudioChoices(ratios.distinct(), form.ratio.ifBlank { "Auto" }) {
                onChange(form.copy(ratio = if (it == "Auto") "" else it))
            }
        }
        StudioSelect("Style", form.style.ifBlank { "Original" }, styles) { onChange(form.copy(style = if (it == 0) "" else styles[it])) }
        if (model == null && !form.custom && form.route !in setOf(StudioRoute.DEVICE, StudioRoute.HORDE)) {
            val resolutions = when (form.route) {
                StudioRoute.GEMINI -> listOf("1K", "2K", "4K")
                StudioRoute.OPENROUTER -> listOf("512", "1K", "2K", "4K")
                else -> listOf("512", "768", "1K", "1.5K")
            }
            val options = (listOf("") + resolutions + form.resolution).distinct()
            val labels = options.map {
                when (it) {
                    "" -> "Auto"
                    "1K" -> "1024 px"
                    "1.5K" -> "1536 px"
                    "2K" -> "2048 px"
                    "4K" -> "4096 px"
                    else -> if (it.toIntOrNull() != null) "$it px" else it
                }
            }
            StudioSelect("Resolution", labels[options.indexOf(form.resolution)], labels) {
                onChange(form.copy(resolution = options[it]))
            }
            if (form.route != StudioRoute.GEMINI) {
                Text("Images per request", style = MaterialTheme.typography.titleSmall)
                StudioChoices(listOf("1", "2", "3", "4"), form.count.toString()) { onChange(form.copy(count = it.toInt())) }
            }
            StudioHint("Check model limits before sending. Unsupported settings need review.")
        }
        if (model == null) StudioHint("Select a model to see supported advanced settings.")
    }
}

@Composable
private fun MeshDefaults(options: MeshOptions, route: String, engine: MeshEngine?, onChange: (MeshOptions) -> Unit) {
    val gateway = route == "GATEWAY"
    StudioHeading("Model output")
    StudioGroup {
        val targets = engine?.faceChoices(options.faces) ?: listOf(10000, 20000, 50000, 100000)
        if (targets.isNotEmpty()) {
            StudioSelect("Target faces", options.faces.toString(), targets.map { it.toString() }) { onChange(options.copy(faces = targets[it])) }
        }
        StudioHint("GLB model · Confirm limits with the selected engine.")
        if (gateway) {
            Text("Texture size (px)", style = MaterialTheme.typography.titleSmall)
            StudioChoices(listOf("512", "1024", "2048"), options.texture.toString()) { onChange(options.copy(texture = it.toInt())) }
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
                modifier = Modifier.fillMaxWidth()
            )
        } else if (engine?.pbr != false) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(options.pbr, role = Role.Switch) { onChange(options.copy(pbr = it)) },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("PBR materials", style = MaterialTheme.typography.titleSmall)
                    StudioHint("Use when supported by this engine")
                }
                Switch(options.pbr, null)
            }
        }
    }
    if (gateway) {
        var expanded by rememberSaveable { mutableStateOf(false) }
        StudioGroup {
            TextButton(onClick = { expanded = !expanded }) {
                Text("Turntable & rendering", Modifier.weight(1f))
                Icon(Icons.Rounded.ExpandMore, null)
            }
            if (expanded) {
                Text("Render device", style = MaterialTheme.typography.titleSmall)
                StudioChoices(listOf("AUTO", "GPU", "CPU"), options.device.uppercase()) { onChange(options.copy(device = it.lowercase())) }
                Text("Samples", style = MaterialTheme.typography.titleSmall)
                StudioChoices(listOf("4", "16", "32"), options.samples.toString()) { onChange(options.copy(samples = it.toInt())) }
                Text("Frames in PNG sequence", style = MaterialTheme.typography.titleSmall)
                StudioChoices(listOf("8", "16", "24", "48"), options.frames.toString()) { onChange(options.copy(frames = it.toInt())) }
            }
        }
    }
}
