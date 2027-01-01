package dev.chungjungsoo.gptmobile.presentation.ui.studio

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Brush
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog
import dev.chungjungsoo.gptmobile.presentation.common.FadingDialog
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.studio.StudioFiles
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioOperation
import dev.chungjungsoo.gptmobile.studio.StudioRequest
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import dev.chungjungsoo.gptmobile.studio.hostedCutout
import dev.chungjungsoo.gptmobile.studio.imageChargeSummary
import dev.chungjungsoo.gptmobile.studio.needsEndpointVerification
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class PhotoPlan(val problem: String? = null, val size: String? = null)

@Composable
private fun StudioForm.photoPlan(model: StudioModel?): PhotoPlan {
    if (model == null || model != StudioFiles.tools || references.size != 1 || operation !in model.operations) return PhotoPlan()
    val context = LocalContext.current
    val source = references.single()
    var dimensions by remember(context, source, operation) { mutableStateOf<Pair<Int, Int>?>(null) }
    var checked by remember(context, source, operation) { mutableStateOf(false) }
    LaunchedEffect(context, source, operation) {
        dimensions = withContext(Dispatchers.IO) {
            runCatching { StudioFiles.photoSize(context, source, operation) }.getOrNull()
        }
        checked = true
    }
    val size = dimensions
    return when {
        !checked -> PhotoPlan(stringResource(R.string.studio_photo_check))
        size == null -> PhotoPlan(stringResource(R.string.studio_photo_limit))
        else -> PhotoPlan(size = stringResource(R.string.studio_photo_size, size.first, size.second))
    }
}

@Composable
internal fun StudioComposer(
    form: StudioForm,
    models: List<StudioModel>,
    privateMode: Boolean,
    loading: Boolean,
    onChange: (StudioForm) -> Unit,
    onRefresh: () -> Unit,
    onSubmit: (StudioRequest) -> Unit,
    onSendAsText: ((String) -> Unit)?,
    onLookup: ((String) -> Unit)? = null,
    session: StudioSession? = null
) {
    var marketOpen by rememberSaveable { mutableStateOf(false) }
    val options = remember(models, form.route, privateMode) { form.available(models, privateMode) }
    val pickerOptions = remember(options, models, form.route, privateMode, onLookup != null) {
        if (!privateMode && form.route == StudioRoute.OPENROUTER && onLookup != null) {
            (options + models.filter { it.needsEndpointVerification }).distinctBy { it.key }
        } else {
            options
        }
    }
    val current = form.select(options)
    val photo = form.photoPlan(current)
    val problem = form.problem(current) ?: photo.problem
    var selectModel by rememberSaveable { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<StudioRequest?>(null) }
    val colours = MaterialTheme.colorScheme
    val tools = current?.id == "device-tools" && current.route == StudioRoute.DEVICE && form.operation in current.operations
    Column(Modifier.fillMaxWidth()) {
        LazyColumn(
            modifier = Modifier.weight(1f).testTag("studio.controls"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                StudioChoices(StudioOperation.entries.map { it.title }, form.operation.title) { title ->
                    val mode = StudioOperation.entries.first { it.title == title }
                    onChange(form.copy(operation = mode))
                }
            }
            if (!tools) {
                item {
                    OutlinedTextField(
                        value = form.prompt,
                        onValueChange = { onChange(form.copy(prompt = it.take(4000))) },
                        modifier = Modifier.fillMaxWidth().testTag("studio.prompt"),
                        shape = RoundedCornerShape(22.dp),
                        label = {
                            Text(
                                if (current?.hostedCutout == true) {
                                    "Pixelbin asset path"
                                } else if (form.operation == StudioOperation.CREATE) {
                                    "Description"
                                } else {
                                    "Instructions"
                                }
                            )
                        },
                        placeholder = { Text(if (current?.hostedCutout == true) "props/gate.png" else form.operation.hint) },
                        minLines = 3,
                        maxLines = 6
                    )
                }
            }
            item(key = "localCaption") {
                var editing by rememberSaveable { mutableStateOf(form.localCaption.isNotBlank()) }
                if (editing || form.localCaption.isNotBlank()) {
                    OutlinedTextField(
                        value = form.localCaption,
                        onValueChange = { onChange(form.copy(localCaption = it.take(240))) },
                        modifier = Modifier.fillMaxWidth().testTag("studio.localCaption"),
                        shape = RoundedCornerShape(18.dp),
                        label = { Text("Caption · added on device") },
                        supportingText = { Text("${form.localCaption.length}/240") },
                        maxLines = 4
                    )
                } else {
                    TextButton(onClick = { editing = true }, modifier = Modifier.testTag("studio.addCaption")) {
                        Text("Add caption")
                    }
                }
            }
            if (onSendAsText != null) {
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { onSendAsText(form.prompt) }, enabled = !loading && form.prompt.isNotBlank()) { Text("Send as text") }
                    }
                }
            }
            if (form.references.isNotEmpty() || form.operation != StudioOperation.CREATE || current != null && current.maxReferences > 0) {
                item { StudioReferences(form, current, privateMode, onChange) }
            }
            item {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = colours.primary.copy(alpha = 0.055f),
                    border = BorderStroke(1.dp, colours.primary.copy(alpha = 0.16f))
                ) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Render with", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            IconButton(enabled = !loading, onClick = onRefresh) { Icon(Icons.Rounded.Refresh, "Refresh models") }
                        }
                        if (!privateMode) {
                            StudioChoices(listOf("Auto") + StudioRoute.entries.map { it.title }, form.route?.title ?: "Auto", !loading) { title ->
                                val route = StudioRoute.entries.find { it.title == title }
                                if (route != form.route) onChange(form.switchRenderer(route))
                            }
                        }
                        if (!privateMode && form.route == StudioRoute.FREE) FreeImageSettings(onRefresh)
                        if (!privateMode && session != null && (form.route == null || form.route == StudioRoute.GATEWAY)) {
                            TextButton(onClick = { marketOpen = true }) { Text("Gateway model marketplace") }
                        }
                        FreeEstimate(current, form)
                        val enabled = pickerOptions.isNotEmpty() && !loading
                        Row(
                            Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable(enabled = enabled) { selectModel = true }.padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(current?.label ?: "Choose a model", fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (current != null) Text(current.subtitle(), style = MaterialTheme.typography.bodySmall, color = colours.onSurfaceVariant)
                            }
                            if (enabled) Icon(Icons.Rounded.ExpandMore, "Choose model")
                        }
                        val explanation = when {
                            tools -> stringResource(R.string.studio_photo_limits)
                            current == null && !loading -> when (form.route) {
                                StudioRoute.OPENROUTER, StudioRoute.GEMINI -> "Enable a profile with a compatible model, then refresh."
                                StudioRoute.GATEWAY -> "Connect to the PC on its trusted network. Enable key-free network access and Image Rendering on the Gateway, then refresh."
                                StudioRoute.FREE -> "Enable a compatible free profile or select another renderer."
                                StudioRoute.HORDE -> "AI Horde needs a text prompt in Create mode."
                                else -> "For generation, install the on-device image engine in Plugins and import a compatible Stable Diffusion model. Enhance, Upscale and Remove background also work with built-in photo tools."
                            }
                            privateMode -> "Private images stay in this session unless you save or share them."
                            form.route == null -> "Auto uses models and photo tools on this device. Select Gateway to render on your PC."
                            form.route == StudioRoute.HORDE -> "Public community workers receive this prompt. Never include sensitive information."
                            current?.cloud == true -> "Prompts and selected photos are sent to ${current.route.title}."
                            current?.id == "device-subject" -> "Magic Touch extracts the subject at the centre of the image on this phone."
                            current?.route == StudioRoute.DEVICE -> "This model renders a 512 × 512 square and centre-crops photos."
                            else -> null
                        }
                        if (explanation != null) Text(explanation, Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.bodySmall, color = colours.onSurfaceVariant)
                    }
                }
            }
            if (current != null && !tools && form.operation in current.operations) {
                item {
                    Text("Style", style = MaterialTheme.typography.titleSmall)
                    StudioChoices(listOf("Original") + studioStyles, form.style.ifEmpty { "Original" }) { choice ->
                        onChange(form.copy(style = choice.takeUnless { it == "Original" }.orEmpty()))
                    }
                }
                if (form.unsupportedOption(current) != null) {
                    item {
                        TextButton(onClick = { onChange(form.resetIncompatible(current)) }) {
                            Text("Reset unsupported settings · " + form.incompatibleSettings(current).joinToString())
                        }
                    }
                }
                item { StudioSettings(form, current, onChange) }
            }
        }
        Surface(color = colours.surface, tonalElevation = 2.dp) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                photo.size?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
                if (!loading && problem != null) Text(problem, style = MaterialTheme.typography.bodySmall, color = colours.onSurfaceVariant)
                Button(
                    onClick = {
                        if (current != null && problem == null && !loading) {
                            val request = form.request(current)
                            if (current.cloud) confirm = request else onSubmit(request)
                        }
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).testTag("studio.submit"),
                    enabled = !loading && problem == null
                ) {
                    Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(18.dp))
                    Text(
                        if (loading) "Working…" else listOfNotNull(form.operation.title, current?.route?.title).joinToString("  ·  "),
                        Modifier.padding(start = 8.dp),
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
    if (marketOpen && session != null && !privateMode) {
        GatewayImageMarketDialog(
            session,
            onDismiss = { marketOpen = false },
            onRefresh = onRefresh,
            selectedKey = form.key,
            onSelect = { model ->
                onChange(form.switchRenderer(model.route, model.key))
                marketOpen = false
            },
            onChooseModel = {
                marketOpen = false
                onRefresh()
                selectModel = true
            }
        )
    }
    if (selectModel) {
        ModelPicker(
            pickerOptions,
            current,
            form.operation,
            privateMode,
            onDismiss = { selectModel = false },
            loading = loading,
            onLookup = onLookup
        ) { model ->
            // Pin the current recommendation without resetting its compatible output options.
            onChange(form.switchRenderer(model.route, model.key))
            selectModel = false
        }
    }
    confirm?.let { request ->
        val route = if (request.model.route == StudioRoute.FREE) request.model.label else request.model.route.title
        FadingAlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Send to $route?") },
            text = {
                val content = if (request.references.isEmpty() && request.parentId == null) "your prompt" else "your prompt and the selected photos"
                val charge = if (request.model.route == StudioRoute.FREE) {
                    request.freeNotice()
                } else if (request.model.route == StudioRoute.HORDE) {
                    "A volunteer worker will process it."
                } else {
                    val refs = maxOf(request.references.size, if (request.parentId == null) 0 else 1)
                    stringResource(R.string.studio_charge_notice) + " " + request.model.imageChargeSummary(request.count, refs, request.resolution, request.quality)
                }
                Text("$route will receive $content. $charge")
            },
            confirmButton = {
                TextButton(
                    enabled = !loading && current == request.model && !privateMode,
                    onClick = {
                        confirm = null
                        onSubmit(request)
                    }
                ) { Text("Send and render") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } }
        )
    }
}

private fun StudioModel.subtitle() = listOf(route.title, provider, price).filter { it.isNotBlank() }.distinct().joinToString(" · ")

@Composable
private fun StudioReferences(form: StudioForm, model: StudioModel?, privateMode: Boolean, onChange: (StudioForm) -> Unit) {
    var brush by rememberSaveable { mutableStateOf(false) }
    var warning by remember { mutableStateOf<String?>(null) }
    val max = minOf(8, model?.maxReferences ?: 8)
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { list ->
        val uris = list.filter { it.scheme == "content" }.map { it.toString() }
        val next = (form.references + uris).distinct()
        warning = when {
            list.size != uris.size -> "Choose photos from an Android document provider."
            next.size > max -> "This model accepts up to $max photos. Remove photos or select fewer."
            else -> null
        }
        if (warning == null && list.isNotEmpty()) onChange(form.copy(references = next))
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (form.references.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                itemsIndexed(form.references) { index, photo ->
                    Box(Modifier.size(100.dp).clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
                        StudioPreview(photo, "Reference ${index + 1}", Modifier.matchParentSize(), edge = 280, scale = ContentScale.Crop)
                        IconButton(
                            onClick = {
                                onChange(form.removeReference(index))
                                warning = null
                            },
                            modifier = Modifier.align(Alignment.TopEnd).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.88f), CircleShape)
                        ) { Icon(Icons.Rounded.Close, "Remove reference ${index + 1}") }
                    }
                }
            }
        }
        if (form.references.size < max) {
            OutlinedButton(onClick = { pick.launch(arrayOf("image/*")) }) {
                Icon(Icons.Rounded.AddPhotoAlternate, null)
                Text(if (form.references.isEmpty()) "Add photo" else "Add references", Modifier.padding(start = 8.dp))
            }
        }
        if (warning != null) Text(warning.orEmpty(), color = MaterialTheme.colorScheme.error)
        if (form.operation == StudioOperation.INPAINT && form.references.isNotEmpty()) {
            OutlinedButton(onClick = { brush = true }) {
                Icon(Icons.Rounded.Brush, null)
                Text(if (form.mask == null) "Paint area" else "Repaint selection", Modifier.padding(start = 8.dp))
            }
            if (brush) {
                StudioBrush(form.references.first(), privateMode, onClose = { brush = false }) {
                    onChange(form.copy(mask = it))
                    brush = false
                }
            }
        }
    }
}

@Composable
private fun ModelPicker(
    models: List<StudioModel>,
    active: StudioModel?,
    operation: StudioOperation,
    privateMode: Boolean,
    onDismiss: () -> Unit,
    loading: Boolean = false,
    onLookup: ((String) -> Unit)? = null,
    onSelect: (StudioModel) -> Unit
) {
    var search by rememberSaveable { mutableStateOf("") }
    val matches = remember(search, models) {
        models.filter { it.label.contains(search.trim(), true) || it.id.contains(search.trim(), true) || it.provider.contains(search.trim(), true) }
    }
    FadingDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            securePolicy = if (privateMode) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit
        )
    ) {
        Surface(
            modifier = Modifier.padding(horizontal = 20.dp).widthIn(max = 520.dp).fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge
        ) {
            Column(Modifier.imePadding().padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Image models", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "Close model list") }
                }
                OutlinedTextField(
                    search,
                    { search = it.take(120) },
                    singleLine = true,
                    placeholder = { Text("Find a model or provider") },
                    leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = CircleShape
                )
                LazyColumn(Modifier.weight(1f, fill = false)) {
                    if (matches.isEmpty()) item { Text("No matching models", Modifier.padding(14.dp)) }
                    items(matches, key = { it.key }) { model ->
                        val supported = operation in model.operations && model.unavailableReason.isBlank()
                        val verify = !privateMode && onLookup != null && model.needsEndpointVerification
                        val shade = if (active?.key == model.key) MaterialTheme.colorScheme.primary.copy(alpha = 0.1f) else MaterialTheme.colorScheme.surface
                        Column(
                            Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(shade)
                                .clickable(enabled = !loading && (supported || verify)) {
                                    if (verify) {
                                        search = model.id
                                        onLookup?.invoke(model.id)
                                    } else {
                                        onSelect(model)
                                    }
                                }.padding(horizontal = 10.dp, vertical = 12.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(model.label, Modifier.weight(1f), fontWeight = FontWeight.Medium)
                                if (active?.key == model.key) Icon(Icons.Rounded.Check, "Selected model")
                            }
                            val support = when {
                                verify -> if (loading) "Verifying endpoint…" else "Tap to verify endpoint"
                                supported -> "Up to ${minOf(model.maxReferences, 8)} references"
                                else -> "Unavailable for ${operation.title}"
                            }
                            Text("${model.subtitle()} · $support", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

/** A single, explicit review is the cloud consent step. Advanced keeps the same editable draft. */
@Composable
internal fun StudioReview(
    form: StudioForm,
    models: List<StudioModel>,
    privateMode: Boolean,
    loading: Boolean,
    error: String?,
    onClose: () -> Unit,
    onAdvanced: () -> Unit,
    onSubmit: (StudioRequest) -> Unit,
    onSendAsText: ((String) -> Unit)?
) {
    val model = form.select(form.available(models, privateMode))
    val photo = form.photoPlan(model)
    val problem = form.problem(model) ?: photo.problem
    val title = if (form.operation == StudioOperation.EDIT) "Review edit" else form.operation.title + " image"
    val colours = MaterialTheme.colorScheme
    StudioPanel(title, onClose, privateMode) {
        if (form.references.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(form.references) { index, source ->
                    StudioPreview(source, "Selected photo ${index + 1}", Modifier.size(60.dp).clip(RoundedCornerShape(14.dp)), edge = 180, scale = ContentScale.Crop)
                }
            }
        }
        if (form.prompt.isNotEmpty()) Text(form.prompt, Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodyLarge)
        if (form.localCaption.isNotBlank()) {
            Text("Caption added on device", style = MaterialTheme.typography.labelMedium, color = colours.primary)
            Text(form.localCaption, Modifier.padding(bottom = 12.dp))
        }
        Surface(
            onClick = onAdvanced,
            color = colours.surfaceContainerHigh,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().testTag("studio.review.advanced")
        ) {
            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        if (model == null) "Choose a model" else "${model.route.title} · ${model.label}",
                        style = MaterialTheme.typography.titleSmall
                    )
                    val res = if (form.custom) "${form.width} × ${form.height}" else form.resolution
                    val settings = listOf(
                        form.ratio.takeUnless { form.custom }.orEmpty(),
                        res,
                        form.style.ifEmpty { "Original" },
                        form.quality.name.lowercase().replaceFirstChar { it.uppercase() },
                        if (form.count > 1) "${form.count} images" else ""
                    )
                    Text(settings.filter(String::isNotBlank).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                    Text("Advanced settings", color = colours.primary, style = MaterialTheme.typography.labelMedium)
                }
                Icon(Icons.Rounded.ExpandMore, null)
            }
        }
        if (model?.cloud == true) {
            val content = if (form.references.isEmpty() && form.parent == null) "your prompt" else "your prompt and the selected photos"
            FreeEstimate(model, form)
            val charge = if (model.route == StudioRoute.FREE) {
                "Review the selected profile and its billing limits."
            } else if (model.route == StudioRoute.HORDE) {
                "Public community workers can read this prompt. Avoid sensitive information."
            } else {
                stringResource(R.string.studio_charge_notice) + " " + form.chargeSummary(model)
            }
            Text("${model.route.title} will receive $content. $charge", Modifier.padding(top = 14.dp), style = MaterialTheme.typography.bodyMedium)
        } else if (privateMode) {
            Text(stringResource(R.string.studio_private_local), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodyMedium)
        }
        photo.size?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
        val warning = error ?: problem.takeUnless { loading }
        if (!warning.isNullOrBlank()) Text(warning, Modifier.padding(top = 12.dp), color = colours.error, style = MaterialTheme.typography.bodyMedium)
        Button(
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp).heightIn(min = 50.dp).testTag("studio.submit"),
            enabled = !loading && model != null && problem == null && (!privateMode || !model.cloud),
            onClick = {
                if (model != null && problem == null && !loading && (!privateMode || !model.cloud)) onSubmit(form.request(model))
            }
        ) {
            Text(
                if (loading) {
                    "Working…"
                } else if (model?.cloud == true) {
                    "Send and render"
                } else {
                    title.removePrefix("Review ").replaceFirstChar { it.uppercase() }
                }
            )
        }
        if (onSendAsText != null) {
            TextButton(onClick = { onSendAsText(form.prompt) }, enabled = !loading && form.prompt.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                Text("Send as text")
            }
        }
    }
}
