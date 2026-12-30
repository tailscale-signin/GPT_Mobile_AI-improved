package dev.chungjungsoo.gptmobile.presentation.ui.studio

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.CropFree
import androidx.compose.material.icons.outlined.ViewInAr
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.studio.StudioJob
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import dev.chungjungsoo.gptmobile.studio.StudioQuality
import dev.chungjungsoo.gptmobile.studio.StudioPromptPreparation
import dev.chungjungsoo.gptmobile.studio.estimateImageCharges

internal enum class QuickPage(val title: String) {
    MAIN("Image settings"),
    MODELS("Render with"),
    RATIO("Aspect ratio"),
    RESOLUTION("Resolution")
}

private val looks = listOf(
    "" to R.drawable.studio_style_original,
    "Cinematic" to R.drawable.studio_style_cinematic,
    "Illustration" to R.drawable.studio_style_illustration,
    "Anime" to R.drawable.studio_style_anime
)

@Composable
internal fun StudioQuickPanel(
    form: StudioForm,
    privateMode: Boolean,
    models: List<StudioModel>,
    loading: Boolean,
    error: String?,
    page: QuickPage,
    onPage: (QuickPage) -> Unit,
    onLoad: (StudioRoute?) -> Unit,
    onChange: (StudioForm) -> Unit,
    onDismiss: () -> Unit,
    onLookup: ((String) -> Unit)? = null,
    history: List<StudioJob> = emptyList(),
    onDiscoverCloud: (() -> Unit)? = null
) {
    val colours = MaterialTheme.colorScheme
    val effective = if (privateMode && form.route != StudioRoute.DEVICE) form.changeModel(StudioRoute.DEVICE) else form
    val selected = remember(effective.key, effective.route, effective.operation, effective.references.size, effective.parent, models, privateMode) {
        effective.select(effective.available(models, privateMode))?.takeIf(effective::supportsQuickModel)
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(23.dp),
        color = colours.primary.copy(alpha = .055f).compositeOver(colours.surface),
        contentColor = colours.onSurface,
        border = BorderStroke(1.dp, colours.outlineVariant),
        shadowElevation = 8.dp
    ) {
        BoxWithConstraints {
            val narrow = maxWidth < 330.dp
            val compact = maxHeight < 365.dp
            Column(Modifier.fillMaxWidth().padding(horizontal = if (narrow) 12.dp else 15.dp)) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = if (compact) 42.dp else 50.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (page == QuickPage.MAIN) {
                        StudioQuickGlyph(false)
                        Spacer(Modifier.width(10.dp))
                    } else {
                        IconButton({ onPage(QuickPage.MAIN) }, Modifier.size(42.dp)) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to image settings", tint = colours.primary)
                        }
                    }
                    Text(
                        page.title,
                        Modifier.weight(1f),
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "Done",
                        Modifier.testTag("studio.quick.done").clip(CircleShape)
                            .clickable(role = Role.Button, onClick = onDismiss).padding(horizontal = 6.dp, vertical = 11.dp),
                        color = colours.primary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                if (page == QuickPage.MODELS) {
                    StudioQuickModels(effective, privateMode, models, loading, error, onLoad, onLookup, history, onDiscoverCloud) {
                        onChange(it)
                        onPage(QuickPage.MAIN)
                    }
                } else {
                    key(page) {
                        Column(
                            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
                                .padding(bottom = if (compact) 10.dp else 15.dp)
                        ) {
                            when (page) {
                                QuickPage.MAIN -> QuickOverview(effective, selected, loading, narrow, compact, onPage, onChange)
                                QuickPage.RATIO, QuickPage.RESOLUTION -> QuickSizes(effective, selected, page == QuickPage.RATIO) {
                                    onChange(it)
                                    onPage(QuickPage.MAIN)
                                }
                                QuickPage.MODELS -> Unit
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickOverview(
    form: StudioForm,
    model: StudioModel?,
    loading: Boolean,
    narrow: Boolean,
    compact: Boolean,
    onPage: (QuickPage) -> Unit,
    onChange: (StudioForm) -> Unit
) {
    val colours = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).testTag("studio.quick.model")
            .clickable(role = Role.Button) { onPage(QuickPage.MODELS) },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(Icons.Outlined.ViewInAr, null, Modifier.size(20.dp), tint = colours.onSurfaceVariant)
        val shortName = when {
            form.route == null -> "Auto"
            model != null -> model.label.substringBefore(" · ").substringAfter(": ")
            loading -> "Loading…"
            else -> "Choose a model"
        }
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(shortName) }
                withStyle(SpanStyle(color = colours.onSurfaceVariant)) { append(" · " + (form.route?.title ?: "Local only")) }
            },
            Modifier.weight(1f),
            fontSize = if (narrow) 13.sp else 15.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Icon(Icons.Rounded.ExpandMore, null, Modifier.size(20.dp))
    }
    HorizontalDivider(color = colours.onSurface.copy(alpha = .15f))
    if (model == null && !loading) {
        Text(
            "No compatible model. Tap above to choose another.",
            Modifier.padding(top = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = colours.onSurfaceVariant
        )
    }
    if (model?.id == "device-tools") {
        Text(form.operation.title, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodyMedium)
        return
    }
    Row(
        Modifier.fillMaxWidth().padding(top = if (compact) 9.dp else 15.dp),
        horizontalArrangement = Arrangement.spacedBy(if (narrow) 6.dp else 9.dp)
    ) {
        looks.forEach { (style, illustration) ->
            val active = form.style == style
            val name = style.ifBlank { "Original" }
            Column(
                Modifier.weight(1f).testTag("studio.quick.style.$name")
                    .selectable(selected = active, role = Role.RadioButton) { onChange(form.copy(style = style)) },
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                val shape = RoundedCornerShape(12.dp)
                Box(
                    Modifier.fillMaxWidth().heightIn(max = if (compact) 54.dp else 94.dp).aspectRatio(1f).clip(shape)
                        .then(if (active) Modifier.border(2.dp, colours.primary, shape) else Modifier)
                ) {
                    Image(painterResource(illustration), null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                    if (active) {
                        Icon(
                            Icons.Rounded.Check,
                            null,
                            Modifier.align(Alignment.TopEnd).padding(5.dp).size(18.dp).background(colours.primary, CircleShape).padding(2.dp),
                            tint = colours.onPrimary
                        )
                    }
                }
                Text(
                    name,
                    Modifier.padding(top = 5.dp),
                    fontSize = if (narrow) 11.sp else 12.5.sp,
                    lineHeight = 16.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = if (active) colours.primary else colours.onSurface
                )
            }
        }
    }
    if (model != null && (model.supportsSteps || model.qualities.size > 1 || model.resolutions.size > 1 || StudioPromptPreparation.supportsRefinement(model))) {
        Spacer(Modifier.height(if (compact) 8.dp else 15.dp))
        StudioQuickQuality(form.quality) { onChange(form.copy(quality = it)) }
    }
    if (model != null && StudioPromptPreparation.supportsRefinement(model)) {
        if (form.quality in setOf(StudioQuality.PRO, StudioQuality.ULTRA)) {
            Text(
                "Local prompt refinement · preserves your description",
                Modifier.padding(top = 6.dp),
                style = MaterialTheme.typography.bodySmall,
                color = colours.onSurfaceVariant
            )
        }
        if (model.maxCount > 1 && (form.count > 1 || form.quality in setOf(StudioQuality.PRO, StudioQuality.ULTRA))) {
            Text("Image candidates", Modifier.padding(top = 10.dp), style = MaterialTheme.typography.labelLarge)
            Row(Modifier.fillMaxWidth().padding(top = 5.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                (1..model.maxCount.coerceAtMost(4)).forEach { count ->
                    val active = form.count == count
                    val shape = RoundedCornerShape(12.dp)
                    Box(
                        Modifier.weight(1f).heightIn(min = 44.dp).clip(shape)
                            .border(1.dp, if (active) colours.primary else colours.outlineVariant, shape)
                            .testTag("studio.quick.candidates.$count")
                            .selectable(active, role = Role.RadioButton) { onChange(form.copy(count = count)) },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(count.toString(), color = if (active) colours.primary else colours.onSurface)
                    }
                }
            }
            val referenceCount = if (form.parent != null && form.references.isEmpty()) 1 else form.references.size
            val estimate = model.estimateImageCharges(form.count, referenceCount, form.resolution)
            val subtotal = estimate.knownSubtotal
            Text(
                when {
                    subtotal != null -> "Known charges US$" + subtotal.stripTrailingZeros().toPlainString() + " · not a final quote"
                    model.cloud -> "Multiple images may increase provider charges."
                    else -> "Multiple images take more rendering time."
                },
                Modifier.padding(top = 5.dp),
                style = MaterialTheme.typography.bodySmall,
                color = colours.onSurfaceVariant
            )
            if (referenceCount > 0 && model.cloud && estimate.referenceUsd == null) {
                Text("Reference charges not estimated.", style = MaterialTheme.typography.bodySmall, color = colours.onSurfaceVariant)
            }
        }
    }
    if (model != null && (model.ratios.isNotEmpty() || model.resolutions.isNotEmpty())) {
        Row(
            Modifier.fillMaxWidth().padding(top = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (model.ratios.isNotEmpty()) {
                val ratio = form.ratio.takeIf { it in model.ratios } ?: model.ratios.singleOrNull().orEmpty()
                val label = if (ratio.isEmpty()) {
                    "Auto"
                } else if (narrow) {
                    ratio
                } else {
                    "$ratio ${ratioLabel(ratio)}"
                }
                QuickSizeButton(QuickPage.RATIO, label, model.ratios.size > 1, onPage) { RatioOutline(ratio) }
            }
            if (model.resolutions.isNotEmpty()) {
                val label = form.resolution.takeIf { it in model.resolutions } ?: model.resolutions.singleOrNull() ?: "Auto"
                QuickSizeButton(QuickPage.RESOLUTION, label, model.resolutions.size > 1, onPage) {
                    Icon(Icons.Outlined.CropFree, null, Modifier.size(19.dp))
                }
            }
        }
    }
}

private fun ratioLabel(ratio: String): String = when (ratio) {
    "1:1" -> "Square"
    "9:16" -> "Story"
    "16:9" -> "Wide"
    "21:9" -> "Cinema"
    else -> if (ratioValue(ratio) < 1f) "Portrait" else "Landscape"
}

private fun ratioValue(ratio: String): Float {
    val width = ratio.substringBefore(':').toFloatOrNull() ?: return 1f
    val height = ratio.substringAfter(':').toFloatOrNull() ?: return 1f
    return if (width > 0 && height > 0) width / height else 1f
}

@Composable
private fun RatioOutline(ratio: String) {
    val scale = ratioValue(ratio).coerceIn(.5f, 2f)
    Spacer(
        Modifier.size(16.dp * minOf(1f, scale), 16.dp / maxOf(1f, scale))
            .border(1.6.dp, MaterialTheme.colorScheme.onSurface, RoundedCornerShape(3.dp))
    )
}

@Composable
private fun RowScope.QuickSizeButton(
    page: QuickPage,
    label: String,
    enabled: Boolean,
    onPage: (QuickPage) -> Unit,
    icon: @Composable () -> Unit
) {
    val shape = RoundedCornerShape(13.dp)
    val colours = MaterialTheme.colorScheme
    Row(
        Modifier.weight(1f).heightIn(min = 44.dp).clip(shape).background(colours.onSurface.copy(alpha = .04f))
            .border(1.dp, colours.outlineVariant, shape).testTag("studio.quick.${page.name.lowercase()}")
            .semantics { contentDescription = "${page.title} $label" }
            .clickable(enabled = enabled, role = Role.Button) { onPage(page) }
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        icon()
        Text(label, Modifier.weight(1f), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (enabled) Icon(Icons.Rounded.ExpandMore, null, Modifier.size(18.dp))
    }
}

@Composable
private fun QuickSizes(form: StudioForm, model: StudioModel?, ratio: Boolean, onChange: (StudioForm) -> Unit) {
    val columns = if (ratio) 2 else 1
    val values = if (ratio) model?.ratios else model?.resolutions
    val active = if (ratio) form.ratio else form.resolution
    val colours = MaterialTheme.colorScheme
    (listOf("") + values.orEmpty()).distinct().chunked(columns).forEach { pair ->
        Row(Modifier.fillMaxWidth().padding(top = 7.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            pair.forEach { choice ->
                val selected = choice == active
                val shape = RoundedCornerShape(13.dp)
                Row(
                    Modifier.weight(1f).heightIn(min = 46.dp).clip(shape)
                        .border(1.dp, if (selected) colours.primary else colours.outlineVariant, shape)
                        .selectable(selected, role = Role.RadioButton) {
                            onChange(if (ratio) form.copy(ratio = choice, custom = false) else form.copy(resolution = choice, custom = false))
                        }.padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    if (ratio) RatioOutline(choice) else Icon(Icons.Outlined.CropFree, null, Modifier.size(18.dp))
                    Text(choice.ifEmpty { "Auto" }, Modifier.weight(1f), color = if (selected) colours.primary else colours.onSurface)
                    if (selected) Icon(Icons.Rounded.Check, null, Modifier.size(17.dp), tint = colours.primary)
                }
            }
            if (pair.size < columns) Spacer(Modifier.weight(1f))
        }
    }
}
