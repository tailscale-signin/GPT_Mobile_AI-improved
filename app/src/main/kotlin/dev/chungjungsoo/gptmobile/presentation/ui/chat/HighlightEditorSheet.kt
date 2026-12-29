package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.content.Context
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.ColorUtils
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.conversation.ResponseMark
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class SheetPage { EDIT, LIST, COLOUR, CLEAR, ERASE_GROUP }

internal data class HighlightPen(val name: String, val argb: Int)

internal val highlightPens = listOf(
    HighlightPen("Yellow", 0xFFFFD600.toInt()),
    HighlightPen("Green", 0xFF66BB6A.toInt()),
    HighlightPen("Pink", 0xFFF48FB1.toInt()),
    HighlightPen("Blue", 0xFF64B5F6.toInt()),
    HighlightPen("Lavender", 0xFFB29AFF.toInt())
)

internal fun Color.highlightHex(): String = (toArgb() and 0xFFFFFF).toString(16).uppercase().padStart(6, '0')

private fun ResponseMark.pen() = highlightPens.firstOrNull { it.argb == color } ?: HighlightPen(label, color)

private val inkWell = Color(0xFF070E13)
private val soft = Color(0xFFB4C4CA)
private val hairline = Color(0x20FFFFFF)
private val white = Color(0xFFF3F7F8)
private val track = Color(0xFF394852)

/** Use the original colours for scope, even after staging edits to other passages. */
@Stable
internal class HighlightDraft(private val original: List<ResponseMark>, initialIndex: Int) {
    private var staged = original
    var index by mutableIntStateOf(initialIndex.coerceIn(original.indices))
        private set
    var mark by mutableStateOf(original[index])
        private set
    var group by mutableStateOf(false)
    val matches: List<ResponseMark> get() = original.filter { it.color == original[index].color }
    val source: ResponseMark get() = original[index]
    val targets: List<ResponseMark> get() = if (group) matches else listOf(source)

    fun colour(argb: Int, name: String) {
        mark = mark.copy(color = argb, label = name)
    }

    fun opacity(value: Int) {
        mark = mark.copy(opacity = value.coerceIn(15, 100))
    }

    fun result(): List<ResponseMark> = staged.mapIndexed { i, current ->
        if (i == index || (group && original[i].color == source.color)) {
            current.copy(color = mark.color, label = mark.label, opacity = mark.opacity)
        } else {
            current
        }
    }

    fun moveTo(position: Int) {
        staged = result()
        index = position.mod(staged.size)
        mark = staged[index]
        group = false
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HighlightEditorSheet(
    entries: List<HighlightEntry>,
    initialIndex: Int,
    isNew: Boolean,
    showList: Boolean,
    onDismiss: () -> Unit,
    onSave: (edits: List<ResponseMark>, erased: List<ResponseMark>) -> Unit,
    onJump: (ResponseMark) -> Unit,
    retainPalette: Boolean = false
) {
    if (entries.isEmpty()) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    val draft = remember(entries, initialIndex) { HighlightDraft(entries.map { it.mark }, initialIndex) }
    var page by remember(draft, showList) { mutableStateOf(if (showList) SheetPage.LIST else SheetPage.EDIT) }
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val persistent = retainPalette && chatRenderCacheRetentionAllowed()
    var saved by remember(persistent) { mutableStateOf<List<HighlightPen>>(emptyList()) }
    var custom by remember(draft) { mutableStateOf<List<HighlightPen>>(emptyList()) }
    LaunchedEffect(context, persistent) {
        if (!persistent) return@LaunchedEffect
        saved = withContext(Dispatchers.IO) {
            if (!chatRenderCacheRetentionAllowed()) return@withContext emptyList()
            context.getSharedPreferences("highlight_palette", Context.MODE_PRIVATE).all.mapNotNull { (name, value) ->
                (value as? Int)?.let { HighlightPen(name, it) }
            }
        }
    }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var finishing by remember { mutableStateOf(false) }
    fun finish(action: () -> Unit) {
        if (finishing) return
        finishing = true
        scope.launch {
            sheet.hide()
            action()
        }.invokeOnCompletion { finishing = false }
    }

    // Save the whole draft in one operation, even when the last action is Erase.
    // Hand it off before hiding the sheet so a cancelled animation cannot lose it.
    fun save(erased: List<ResponseMark> = emptyList()) {
        if (finishing) return
        finishing = true
        onSave(draft.result(), erased)
    }
    fun closePage() {
        when (page) {
            SheetPage.CLEAR -> page = SheetPage.LIST
            SheetPage.ERASE_GROUP, SheetPage.COLOUR -> page = SheetPage.EDIT
            else -> finish(onDismiss)
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheet,
        modifier = Modifier.testTag("highlighter_sheet"),
        sheetMaxWidth = 716.dp,
        containerColor = Color(0xFF10191F),
        contentColor = white,
        scrimColor = Color(0x82000408),
        shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
        dragHandle = null
    ) {
        BoxWithConstraints {
            val landscape = maxWidth >= 580.dp && maxHeight <= 590.dp
            val compact = maxHeight <= 745.dp
            Column(
                Modifier.fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color(0xFF162229), Color(0xFF111B21), Color(0xFF10191F))))
                    .padding(horizontal = if (maxWidth < 376.dp) 16.dp else 22.dp)
            ) {
                Spacer(Modifier.padding(top = 9.dp).align(Alignment.CenterHorizontally).size(40.dp, 4.dp).background(Color(0xFF52626B), CircleShape))
                val title = when (page) {
                    SheetPage.LIST -> R.string.highlighter_list
                    SheetPage.COLOUR -> R.string.highlighter_custom
                    SheetPage.CLEAR, SheetPage.ERASE_GROUP -> R.string.highlighter_confirm_erase
                    SheetPage.EDIT -> if (isNew) R.string.highlighter_new else R.string.highlighter_edit
                }
                Row(Modifier.padding(vertical = if (compact) 1.dp else 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (page == SheetPage.COLOUR) {
                        IconButton(onClick = ::closePage) {
                            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, stringResource(R.string.back))
                        }
                    }
                    Text(stringResource(title), Modifier.weight(1f).semantics { heading() }, fontSize = 23.sp, letterSpacing = (-.7).sp, fontWeight = FontWeight.Bold)
                    IconButton(::closePage, Modifier.testTag("highlighter_close")) {
                        Box(Modifier.size(36.dp).background(Color(0x0DFFFFFF), CircleShape), contentAlignment = Alignment.Center) {
                            Icon(Icons.Rounded.Close, stringResource(R.string.close), Modifier.size(19.dp))
                        }
                    }
                }
                val groupName = draft.source.pen().let { if (it in highlightPens) it.name.lowercase() else it.name }
                when (page) {
                    SheetPage.EDIT -> {
                        EditorFields(draft, entries, isNew, compact, landscape, groupName) { page = SheetPage.COLOUR }
                        Actions(compact) {
                            if (!isNew) {
                                val eraseLabel = if (draft.group) stringResource(R.string.highlighter_erase_count, draft.targets.size) else stringResource(R.string.response_erase_highlight)
                                Eraser(eraseLabel, "highlighter_erase") {
                                    if (draft.group) page = SheetPage.ERASE_GROUP else save(draft.targets)
                                }
                            }
                            Primary(stringResource(if (isNew) R.string.highlighter_add else R.string.done), "highlighter_done") {
                                save()
                            }
                        }
                    }
                    SheetPage.LIST -> {
                        Text(stringResource(R.string.highlighter_list_hint), color = soft, fontSize = 14.sp, lineHeight = 21.sp)
                        LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 396.dp)) {
                            itemsIndexed(entries) { index, entry ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Row(
                                        Modifier.weight(1f).testTag("highlighter_jump_$index")
                                            .clickable { finish { onJump(entry.mark) } }.padding(vertical = 16.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        Spacer(Modifier.size(13.dp).background(Color(entry.mark.color), CircleShape))
                                        Text(entry.text, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 15.sp)
                                    }
                                    IconButton(
                                        onClick = {
                                            draft.moveTo(index)
                                            page = SheetPage.EDIT
                                        },
                                        modifier = Modifier.testTag("highlighter_edit_$index")
                                    ) {
                                        Icon(Icons.Rounded.Edit, stringResource(R.string.highlighter_edit_passage, index + 1), Modifier.size(18.dp), tint = Color(0xFF94C5C6))
                                    }
                                }
                                HorizontalDivider(color = hairline)
                            }
                        }
                        Actions(compact) {
                            Eraser(stringResource(R.string.highlighter_clear), "highlighter_clear_all", Modifier.weight(1f)) { page = SheetPage.CLEAR }
                        }
                    }
                    SheetPage.COLOUR -> {
                        val history = (custom + saved + highlightPens.last()).distinctBy { it.argb }
                        ColourEditor(draft.mark, history, compact) { pen ->
                            draft.colour(pen.argb, pen.name)
                            if (pen !in highlightPens) {
                                custom = listOf(pen) + custom.filterNot { it.argb == pen.argb || it.name == pen.name }
                                if (persistent) {
                                    scope.launch(Dispatchers.IO) {
                                        val prefs = context.getSharedPreferences("highlight_palette", Context.MODE_PRIVATE)
                                        if (chatRenderCacheRetentionAllowed()) prefs.edit().putInt(pen.name, pen.argb).apply()
                                    }
                                }
                            }
                            page = SheetPage.EDIT
                        }
                    }
                    SheetPage.CLEAR, SheetPage.ERASE_GROUP -> {
                        val all = page == SheetPage.CLEAR
                        val warning = if (all) stringResource(R.string.highlighter_clear_warning) else stringResource(R.string.highlighter_group_warning, draft.matches.size, groupName)
                        Text(warning, Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), color = soft, fontSize = 16.sp)
                        Actions(compact) {
                            ActionButton(stringResource(R.string.cancel), Modifier, ::closePage)
                            Primary(stringResource(R.string.response_erase_highlight), "highlighter_confirm_erase", warning = true) {
                                save(if (all) entries.map { it.mark } else draft.targets)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(if (compact) 14.dp else 22.dp))
            }
        }
    }
}

@Composable
private fun ColumnScope.EditorFields(
    draft: HighlightDraft,
    entries: List<HighlightEntry>,
    isNew: Boolean,
    compact: Boolean,
    landscape: Boolean,
    groupName: String,
    onCustom: () -> Unit
) {
    val current = draft.mark
    val fill = highlightFill(current, MaterialTheme.colorScheme.background)
    val preview: @Composable () -> Unit = {
        val canNavigate = !isNew && entries.size > 1
        Row(
            Modifier.fillMaxWidth().background(inkWell, RoundedCornerShape(17.dp))
                .border(1.dp, Color(0x0BFFFFFF), RoundedCornerShape(17.dp))
                .heightIn(min = if (compact) 70.dp else 83.dp).padding(vertical = 9.dp, horizontal = if (canNavigate) 2.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (canNavigate) {
                IconButton({ draft.moveTo(draft.index - 1) }, Modifier.testTag("highlighter_previous")) {
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, stringResource(R.string.highlighter_previous), tint = soft)
                }
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                androidx.compose.runtime.key(draft.index) {
                    Text(
                        entries[draft.index].text,
                        Modifier.testTag("highlighter_preview").heightIn(max = 112.dp).verticalScroll(rememberScrollState())
                            .background(fill, RoundedCornerShape(4.dp)).padding(horizontal = 2.dp),
                        color = highlightInk(fill),
                        textAlign = TextAlign.Center,
                        fontSize = 17.sp,
                        lineHeight = 23.sp
                    )
                }
            }
            if (canNavigate) {
                IconButton({ draft.moveTo(draft.index + 1) }, Modifier.testTag("highlighter_next")) {
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, stringResource(R.string.highlighter_next), tint = soft)
                }
            }
        }
    }
    val palette: @Composable () -> Unit = {
        val active = current.pen()
        var fifth by remember(draft) { mutableStateOf(highlightPens.last()) }
        val fixed = highlightPens.take(4)
        val last = active.takeIf { it !in fixed } ?: fifth
        LaunchedEffect(last) { fifth = last }
        val nameColour = Color(active.argb)
        val labelTint = if (highlightInk(nameColour) == Color.White) .5f else .84f
        FieldLabel(stringResource(R.string.highlighter_colour), active.name, nameColour.copy(alpha = labelTint).compositeOver(Color.White))
        Row(
            Modifier.fillMaxWidth().selectableGroup().height(if (compact) 96.dp else 111.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            (fixed + last).forEach { pen ->
                HighlightMarkerPen(
                    colour = Color(pen.argb),
                    label = pen.name,
                    selected = pen.argb == current.color,
                    onSelect = { draft.colour(pen.argb, pen.name) },
                    modifier = Modifier.weight(1f).height(if (compact) 94.dp else 105.dp)
                )
            }
            val description = stringResource(R.string.highlighter_custom)
            Column(
                Modifier.weight(1f).testTag("highlighter_custom").semantics { contentDescription = description }
                    .clickable(role = Role.Button, onClick = onCustom).padding(vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                val rainbow = Brush.sweepGradient(
                    listOf(Color(0xFF70EB9C), Color(0xFF49D8F3), Color(0xFF7786FF), Color(0xFFD480FE), Color(0xFFFF7371), Color(0xFFFFDE6E), Color(0xFF70EB9C))
                )
                Box(Modifier.size(36.dp).border(3.dp, rainbow, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
                }
                Text(stringResource(R.string.custom), color = soft, fontSize = 11.sp, lineHeight = 15.sp, textAlign = TextAlign.Center)
            }
        }
        HorizontalDivider(color = hairline)
    }
    val opacity: @Composable () -> Unit = {
        val colour = Color(current.color)
        val title = stringResource(R.string.highlighter_opacity)
        FieldLabel(title, "${current.opacity}%")
        InkSlider(
            title,
            "highlighter_opacity",
            current.opacity.toFloat(),
            15f..100f,
            colour,
            Brush.horizontalGradient(listOf(colour.copy(alpha = .38f).compositeOver(Color(0xFF040A0E)), colour)),
            showProgress = true
        ) { draft.opacity(it.roundToInt()) }
    }
    val bulk: @Composable () -> Unit = {
        val count = draft.matches.size
        if (!isNew && count > 1) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("highlighter_bulk")
                    .toggleable(value = draft.group, role = Role.Switch, onValueChange = { draft.group = it }),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text(stringResource(R.string.highlighter_group, count, groupName), Modifier.weight(1f), fontSize = 14.sp)
                val tint by animateColorAsState(if (draft.group) MaterialTheme.colorScheme.primary else track, tween(180), label = "Group tint")
                val position by animateDpAsState(if (draft.group) 19.dp else 0.dp, tween(220), label = "Group switch")
                Box(Modifier.size(45.dp, 26.dp).background(tint, CircleShape).padding(4.dp)) {
                    Spacer(Modifier.offset(x = position).size(18.dp).background(if (draft.group) highlightInk(tint) else Color(0xFFD0DCE1), CircleShape))
                }
            }
        }
    }
    val flow = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
    if (landscape) {
        Row(flow, horizontalArrangement = Arrangement.spacedBy(32.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                preview()
                opacity()
            }
            Column(Modifier.weight(1f)) {
                palette()
                bulk()
            }
        }
    } else {
        Column(flow) {
            preview()
            Spacer(Modifier.height(if (compact) 16.dp else 21.dp))
            palette()
            Spacer(Modifier.height(if (compact) 14.dp else 18.dp))
            opacity()
            bulk()
        }
    }
}

@Composable
private fun FieldLabel(label: String, value: String = "", tint: Color = Color(0xFFD0DFE3)) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        if (value.isNotEmpty()) {
            Text(value, Modifier.padding(start = 10.dp), color = tint, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InkSlider(
    title: String,
    tag: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    thumb: Color,
    gradient: Brush,
    showProgress: Boolean = false,
    onChange: (Float) -> Unit
) {
    Slider(
        value = value,
        valueRange = range,
        // Slider accessibility actions can supply NaN even with a bounded range.
        onValueChange = { if (it.isFinite()) onChange(it.coerceIn(range)) },
        modifier = Modifier.fillMaxWidth().testTag(tag).semantics { contentDescription = title },
        thumb = {
            Spacer(Modifier.size(23.dp).background(thumb, CircleShape).border(3.dp, Color.White, CircleShape))
        },
        track = {
            val fraction = if (showProgress) (value - range.start) / (range.endInclusive - range.start) else 1f
            Box(Modifier.fillMaxWidth().height(7.dp).background(track, CircleShape)) {
                Spacer(Modifier.fillMaxWidth(fraction).height(7.dp).background(gradient, CircleShape))
            }
        }
    )
}

private fun String.parseInk(): Int? {
    val rgb = removePrefix("#")
    if (rgb.length != 6 || rgb.any { it !in "0123456789abcdefABCDEF" }) return null
    return rgb.toInt(16) or 0xFF000000.toInt()
}

private fun Int.hsl(): FloatArray = FloatArray(3).also { ColorUtils.colorToHSL(this, it) }

@Composable
private fun ColumnScope.ColourEditor(mark: ResponseMark, history: List<HighlightPen>, compact: Boolean, onSelect: (HighlightPen) -> Unit) {
    val initial = remember(mark) { mark.pen().takeUnless { it in highlightPens } ?: HighlightPen("", 0xFF8EE8DD.toInt()) }
    // Keep custom labels out of saved instance state, including temporary chats.
    var name by remember(initial) { mutableStateOf(initial.name) }
    var hex by remember(initial) { mutableStateOf("#" + Color(initial.argb).highlightHex()) }
    var hsl by remember(initial) { mutableStateOf(initial.argb.hsl()) }
    val argb = hex.parseInk()
    val colour = Color(argb ?: ColorUtils.HSLToColor(hsl))
    val mid = Color.hsl(hsl[0], hsl[1], .5f)
    fun change(hue: Float? = null, lightness: Float = hsl[2]) {
        // Lightness keeps neutral ink grey. Moving Hue opts back into colour.
        val saturation = if (hue != null && hsl[1] == 0f) .86f else hsl[1]
        hsl = floatArrayOf(hue ?: hsl[0], saturation, lightness)
        hex = "#" + Color(ColorUtils.HSLToColor(hsl)).highlightHex()
    }
    Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())) {
        if (history.size > 1) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
                history.forEach { pen ->
                    IconButton(onClick = {
                        name = pen.name
                        hex = "#" + Color(pen.argb).highlightHex()
                        hsl = pen.argb.hsl()
                    }) {
                        Spacer(Modifier.size(25.dp).background(Color(pen.argb), CircleShape).semantics { contentDescription = pen.name })
                    }
                }
            }
        }
        Box(
            Modifier.fillMaxWidth().height(82.dp).background(colour, RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center
        ) {
            Text("Aa", color = highlightInk(colour), fontSize = 23.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(16.dp))
        val hue = stringResource(R.string.highlighter_hue)
        val lightness = stringResource(R.string.highlighter_lightness)
        FieldLabel(hue)
        InkSlider(
            hue,
            "highlighter_hue",
            hsl[0],
            0f..360f,
            mid,
            Brush.horizontalGradient((0..360 step 60).map { Color.hsl(it.toFloat(), 1f, .6f) })
        ) { change(hue = it) }
        FieldLabel(lightness)
        InkSlider(lightness, "highlighter_lightness", hsl[2], 0f..1f, colour, Brush.horizontalGradient(listOf(Color.Black, mid, Color.White))) {
            change(lightness = it)
        }
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            InkInput(stringResource(R.string.name), name, "highlighter_custom_name", Modifier.weight(1.3f)) { name = it.take(40) }
            InkInput(stringResource(R.string.highlighter_hex), hex, "highlighter_custom_hex", Modifier.weight(1f)) {
                // Preserve a pasted #AARRGGBB so the six-digit validator can reject it.
                hex = it.trim().take(9)
                hex.parseInk()?.let { rgb -> hsl = rgb.hsl() }
            }
        }
        if (argb == null) Text(stringResource(R.string.highlighter_invalid_hex), Modifier.padding(top = 10.dp), color = Color(0xFFFDA3B2), fontSize = 14.sp)
    }
    Actions(compact) {
        Primary(stringResource(R.string.highlighter_use_colour), "highlighter_use_colour", enabled = argb != null) {
            if (argb != null) onSelect(highlightPens.firstOrNull { it.argb == argb } ?: HighlightPen(name.trim().ifBlank { "#" + colour.highlightHex() }, argb))
        }
    }
}

@Composable
private fun InkInput(label: String, text: String, tag: String, modifier: Modifier, onChange: (String) -> Unit) {
    val focus = LocalFocusManager.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        BasicTextField(
            value = text,
            onValueChange = onChange,
            modifier = Modifier.fillMaxWidth().testTag(tag).semantics { contentDescription = label }
                .background(inkWell, RoundedCornerShape(12.dp)).border(1.dp, hairline, RoundedCornerShape(12.dp)).padding(12.dp),
            textStyle = TextStyle(color = white, fontSize = 16.sp, fontWeight = FontWeight.Bold),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Done),
            // Release the caret so the keyboard cannot scroll the sheet back over the sliders.
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            singleLine = true,
            decorationBox = { field ->
                Box {
                    if (text.isEmpty()) Text(stringResource(R.string.custom), color = soft, fontSize = 16.sp)
                    field()
                }
            }
        )
    }
}

@Composable
private fun Actions(compact: Boolean, content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = if (compact) 9.dp else 15.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

@Composable
private fun RowScope.Primary(
    text: String,
    tag: String,
    enabled: Boolean = true,
    warning: Boolean = false,
    onClick: () -> Unit
) {
    val fill = if (warning) Color(0xFFFFB0B4) else MaterialTheme.colorScheme.primary
    val foreground = highlightInk(fill)
    Row(
        Modifier.weight(1f).testTag(tag).background(fill.copy(alpha = if (enabled) 1f else .45f), CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick).heightIn(min = 51.dp).padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (!warning) Icon(Icons.Rounded.Check, null, Modifier.size(19.dp), foreground)
        Text(text, color = foreground, fontWeight = FontWeight.Bold, fontSize = 16.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun Eraser(label: String, tag: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    ActionButton(label, modifier.testTag(tag), onClick) {
        val path = remember {
            PathParser().parsePathString(
                "M3 13L13 3Q14.5 1.5 16 3L21 8Q22.5 9.5 21 11L12 20H8L3 15Q2 14 3 13ZM7 9L15.2 17.1M11 20H21"
            ).toPath()
        }
        Canvas(Modifier.size(19.dp)) {
            scale(size.width / 24f, pivot = androidx.compose.ui.geometry.Offset.Zero) {
                drawPath(path, Color(0xFFC8D7DD), style = Stroke(2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

@Composable
private fun ActionButton(text: String, modifier: Modifier, onClick: () -> Unit, icon: @Composable () -> Unit = {}) {
    Row(
        modifier.border(1.dp, hairline, CircleShape).background(Color(0x08FFFFFF), CircleShape)
            .clickable(role = Role.Button, onClick = onClick).heightIn(min = 51.dp).padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        icon()
        Text(text, fontSize = 15.sp)
    }
}
