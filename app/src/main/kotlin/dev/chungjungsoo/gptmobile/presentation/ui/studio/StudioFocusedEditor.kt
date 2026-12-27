package dev.chungjungsoo.gptmobile.presentation.ui.studio

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ComposerOverlayAnchor
import dev.chungjungsoo.gptmobile.presentation.ui.chat.trackComposerAnchor
import dev.chungjungsoo.gptmobile.studio.StudioPolicy
import dev.chungjungsoo.gptmobile.studio.StudioPreferences
import dev.chungjungsoo.gptmobile.studio.StudioRoute

private val suggestions = listOf("Warmer light", "Black & white", "Closer crop")
private val warm = Regex("""\b(warm(?:er)?|sunset|golden)\b""", RegexOption.IGNORE_CASE)
private val mono = Regex("""black (and|&) white|monochrome|gr[ae]yscale""", RegexOption.IGNORE_CASE)
private val crop = Regex("""\b(closer|close[- ]?up|crop|zoom)\b""", RegexOption.IGNORE_CASE)

@Composable
internal fun StudioFocusedEditor(
    form: StudioForm,
    session: StudioSession?,
    privateMode: Boolean,
    onChange: (StudioForm) -> Unit,
    onClose: () -> Unit,
    onAdvanced: () -> Unit,
    onReview: () -> Unit,
    onLoad: (StudioRoute?) -> Unit,
    onCutout: (() -> Unit)? = null
) {
    val source = form.references.first()
    val photo = studioPhoto(source, 1600)
    val showCloud = !privateMode && StudioPreferences.observe().freeProviders
    var cloud by remember(source, showCloud) { mutableStateOf(false) }
    if (showCloud && cloud && photo.bitmap != null) {
        StudioCloudOcrDialog(photo.bitmap, privateMode, onClose = { cloud = false })
    }
    var tools by remember(source, privateMode) { mutableStateOf(false) }
    if (tools && photo.bitmap != null) {
        StudioVisionDialog(
            photo.bitmap,
            privateMode,
            onClose = { tools = false },
            onRefresh = { onLoad(StudioRoute.DEVICE) },
            onCutout = onCutout
        )
    }
    val colours = MaterialTheme.colorScheme
    val motion = quickMotionEnabled()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri?.scheme == "content") {
            onChange(form.copy(references = listOf(uri.toString()), mask = null, parent = null))
        }
    }
    val anchor = remember { ComposerOverlayAnchor() }
    val focus = remember { FocusRequester() }
    anchor.restoreEditorFocus = { focus.requestFocus() }
    var expanded by remember { mutableStateOf(false) }
    val showIcon = session != null && StudioPolicy.showImageSettings(form.prompt)
    LaunchedEffect(showIcon) { if (!showIcon) expanded = false }
    val compare = remember(form.prompt, source) { mutableStateOf(false) }
    val monochrome = remember(form.prompt) { mono.containsMatchIn(form.prompt) }
    val warmer = remember(form.prompt) { !monochrome && warm.containsMatchIn(form.prompt) }
    val closer = remember(form.prompt) { crop.containsMatchIn(form.prompt) }
    val preview = !compare.value
    val transition = tween<Float>(if (motion) 320 else 0)
    val zoom by animateFloatAsState(if (preview && closer) 1.25f else 1f, transition, label = "Edit crop")
    val saturation by animateFloatAsState(if (preview && monochrome) 0f else 1f, transition, label = "Edit saturation")
    val warmth by animateFloatAsState(if (preview && warmer) 1f else 0f, transition, label = "Edit warmth")
    val filter = remember(warmth, saturation) {
        ColorFilter.colorMatrix(
            ColorMatrix().apply {
                setToSaturation(saturation)
                this[0, 0] += warmth * 0.12f
                this[1, 1] += warmth * 0.03f
                this[2, 2] -= warmth * 0.12f
            }
        )
    }
    Column(Modifier.fillMaxSize().testTag("studio.editor"), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, "Cancel edit") }
            Column(Modifier.weight(1f)) {
                Text("Edit image", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                if (privateMode) Text(stringResource(R.string.studio_private_local), style = MaterialTheme.typography.labelSmall)
            }
            IconButton(onClick = { pick.launch(arrayOf("image/*")) }) { Icon(Icons.Rounded.PhotoLibrary, "Change photo") }
        }
        Box(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
            val bitmap = photo.bitmap
            when {
                photo.failed -> Text("Choose a different photo. This reference could not be opened.")
                bitmap == null -> CircularProgressIndicator()
                else -> {
                    val ratio = remember(form.ratio, bitmap) {
                        val w = form.ratio.substringBefore(':').toFloatOrNull()
                        val h = form.ratio.substringAfter(':').toFloatOrNull()
                        if (w != null && h != null && w > 0 && h > 0) w / h else bitmap.width.toFloat() / bitmap.height
                    }
                    Box(Modifier.aspectRatio(ratio).clip(RoundedCornerShape(18.dp))) {
                        Image(
                            bitmap.asImageBitmap(),
                            "Edit preview",
                            Modifier.fillMaxSize().graphicsLayer {
                                scaleX = zoom
                                scaleY = zoom
                                transformOrigin = TransformOrigin(0.5f, 0.35f)
                            },
                            colorFilter = filter,
                            contentScale = ContentScale.Crop
                        )
                    }
                }
            }
        }
        if (warmer || monochrome || closer) {
            TextButton(onClick = { compare.value = !compare.value }) { Text(if (preview) "Show original" else "Show edit") }
        }
        LazyRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            item {
                FilterChip(
                    selected = tools,
                    enabled = photo.bitmap != null,
                    onClick = { tools = true },
                    modifier = Modifier.testTag("studio.vision.show"),
                    label = { Text("On-device tools", style = MaterialTheme.typography.labelMedium) },
                    shape = CircleShape
                )
            }
            if (showCloud) {
                item {
                    FilterChip(
                        selected = cloud,
                        enabled = photo.bitmap != null,
                        onClick = { cloud = true },
                        modifier = Modifier.testTag("studio.ocr.cloud"),
                        label = { Text("Cloud OCR", style = MaterialTheme.typography.labelMedium) },
                        shape = CircleShape
                    )
                }
            }
            items(suggestions) { suggestion ->
                FilterChip(
                    selected = form.prompt == suggestion,
                    onClick = { onChange(form.copy(prompt = suggestion)) },
                    label = { Text(suggestion, style = MaterialTheme.typography.labelMedium) },
                    shape = CircleShape
                )
            }
        }
        Row(
            Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp).fillMaxWidth().trackComposerAnchor(anchor)
                .border(1.dp, colours.outline, RoundedCornerShape(28.dp)).padding(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onAdvanced) { Icon(Icons.Rounded.Add, "Add references and advanced settings") }
            BasicTextField(
                value = form.prompt,
                onValueChange = { onChange(form.copy(prompt = it.take(4000))) },
                modifier = Modifier.weight(1f).focusRequester(focus).testTag("studio.prompt").semantics { contentDescription = "Describe changes" },
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = colours.onSurface),
                cursorBrush = SolidColor(colours.primary),
                maxLines = 4,
                decorationBox = { editor ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (form.prompt.isEmpty()) Text("Describe changes…", color = colours.onSurfaceVariant, maxLines = 1)
                        editor()
                    }
                }
            )
            StudioQuickButton(showIcon, expanded, { expanded = !expanded })
            val enabled = form.prompt.isNotBlank() && !photo.failed
            IconButton(
                onClick = onReview,
                enabled = enabled,
                modifier = Modifier.size(46.dp).background(if (enabled) colours.primary else colours.surfaceVariant, CircleShape).testTag("studio.edit.review")
            ) { Icon(Icons.Rounded.ArrowUpward, "Review edit", tint = if (enabled) colours.onPrimary else colours.onSurfaceVariant) }
        }
    }
    if (session != null) {
        StudioQuickPopup(anchor, expanded && showIcon, form, session, privateMode, onChange, { expanded = false }, onLoad = onLoad)
    }
}
