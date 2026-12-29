package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.model.UiDemoSpec
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

internal val LocalPreviousUiDemo = staticCompositionLocalOf<UiDemoSpec?> { null }

private fun JsonObject.str(name: String) = (get(name) as? JsonPrimitive)?.content.orEmpty()

private fun JsonObject.items() = getValue("options").jsonArray.map { it.jsonPrimitive.content }

/** Only bounded numeric selections can survive recreation. Text values never enter saved state. */
internal class UiDemoState(private val spec: UiDemoSpec) {
    private var changed: ((Map<String, UiDemoChoice>) -> Unit)? = null

    fun bind(initial: Map<String, UiDemoChoice>, observer: ((Map<String, UiDemoChoice>) -> Unit)? = null) {
        initial.forEach { (id, choice) ->
            if (choice.type != "field" && byId[id]?.str("type") == choice.type) change(id, choice.value)
        }
        changed = observer
    }

    fun choices(): Map<String, UiDemoChoice> = buildMap {
        byId.forEach { (id, item) ->
            val type = item.str("type")
            if (type in setOf("switch", "checkbox", "menu", "tabs", "slider")) put(id, UiDemoChoice(type, read(id)))
        }
    }

    private val byId = spec.elements.associateBy { it.str("id") }
    private val edits = mutableStateMapOf<String, String>()
    var overlay by mutableStateOf<JsonObject?>(null)
        private set
    var result by mutableStateOf("")
        private set

    fun read(id: String) = edits[id] ?: byId.getValue(id).str("initial")
    fun visible(item: JsonObject): Boolean {
        return UiDemoSpec.conditions(item).all { read(it.str("source")) == it.str("equals") }
    }

    fun change(id: String, value: String) {
        val item = byId.getValue(id)
        when (item.str("type")) {
            "menu", "tabs" -> if (value !in item.items()) return
            "checkbox", "switch" -> if (value.toBooleanStrictOrNull() == null) return
            "slider" -> if (value.toIntOrNull() !in 0..100) return
            "field" -> if (value.codePointCount(0, value.length) > 80) return
            else -> return
        }
        edits[id] = value
        if (item.str("type") != "field") changed?.invoke(choices())
        overlay = null
        result = ""
    }

    fun open(item: JsonObject) {
        if (visible(item) && item.str("type") in setOf("menu", "button", "sheet")) overlay = item
    }

    fun dialog(item: JsonObject) = spec.dialogs.first { it.str("id") == item.str("dialog") }
    fun confirm() {
        val current = overlay ?: return
        if (current.str("type") == "menu") return
        result = dialog(current).str("result")
        dismiss()
    }

    fun dismiss() {
        overlay = null
    }

    fun reset() {
        edits.clear()
        changed?.invoke(choices())
        dismiss()
        result = ""
    }

    fun save(): List<Int> = spec.elements.map { item ->
        val value = read(item.str("id"))
        when (item.str("type")) {
            "menu", "tabs" -> item.items().indexOf(value)
            "checkbox", "switch" -> if (value.toBoolean()) 1 else 0
            "slider" -> value.toInt()
            else -> -1
        }
    }

    fun restore(values: List<Int>) {
        if (values.size != spec.elements.size) return
        spec.elements.forEachIndexed { index, item ->
            val value = values[index]
            val selected = when (item.str("type")) {
                "menu", "tabs" -> item.items().getOrNull(value)
                "checkbox", "switch" -> (value == 1).toString().takeIf { value in 0..1 }
                "slider" -> value.toString().takeIf { value in 0..100 }
                else -> null
            }
            if (selected != null) change(item.str("id"), selected)
        }
    }
}

@Composable
private fun rememberDemoState(spec: UiDemoSpec, privateMode: Boolean, original: Boolean = false): UiDemoState {
    val host = LocalUiDemoHost.current
    val session = LocalUiDemoSession.current
    val owner = if (original) host?.parent else host?.owner
    val parent = host?.parent?.takeIf { !original && host.keepChoices }
    val stateKey = owner?.key(spec)
    val priorKey = parent?.let { previous -> host?.previous?.let { previous.key(it) } }
    fun create(): UiDemoState = UiDemoState(spec).apply {
        if (session != null && stateKey != null) {
            bind(session.read(stateKey, priorKey)) { choices -> session.write(stateKey, choices) }
        }
    }
    if (privateMode) return remember(spec.json, session, stateKey, priorKey) { create() }
    val saver = remember(spec.json, session, stateKey, priorKey) {
        listSaver<UiDemoState, Int>(save = { it.save() }, restore = { values -> create().apply { restore(values) } })
    }
    return rememberSaveable(spec.json, session, stateKey, priorKey, saver = saver) { create() }
}

@Composable
internal fun UiDemoCard(
    spec: UiDemoSpec,
    identity: String,
    privateMode: Boolean,
    previous: UiDemoSpec? = LocalPreviousUiDemo.current,
    onUseDesign: ((String) -> Unit)? = null
) {
    key(identity, spec.json, privateMode) {
        val current = rememberDemoState(spec, privateMode)
        val old = previous?.takeIf { it.json != spec.json }
        val prior = old?.let { key(it.json) { rememberDemoState(it, privateMode, original = true) } }
        var original by remember(old?.json) { mutableStateOf(false) }
        val active = if (original && old != null) old else spec
        val state = if (original && prior != null) prior else current
        var expanded by remember { mutableStateOf(false) }
        var mode by remember { mutableStateOf("Preview") }
        val close = {
            if (state.overlay != null) {
                state.dismiss()
            } else {
                expanded = false
                mode = "Preview"
            }
        }

        @Composable
        fun Versions() {
            if (old != null) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(true, false).forEach { earlier ->
                        FilterChip(original == earlier, {
                            state.dismiss()
                            original = earlier
                        }, { Text(if (earlier) "Original" else "Revised") })
                    }
                }
            }
        }
        Surface(Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("nexus_ui_demo"), color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(10.dp)) {
                Text("Interactive demo · local only", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(6.dp))
                Versions()
                DemoPanel(active, state)
                FlowRow {
                    TextButton(onClick = { state.reset() }) { Text("Reset") }
                    TextButton(onClick = {
                        mode = "Source"
                        expanded = true
                        state.dismiss()
                    }) { Text("Source") }
                    TextButton(onClick = { expanded = true }) { Text("Expand") }
                }
            }
        }
        if (!expanded && state.overlay != null) BackHandler { state.dismiss() }
        if (expanded) {
            WithoutResponseSelection {
                Dialog(
                    onDismissRequest = close,
                    properties = DialogProperties(
                        usePlatformDefaultWidth = false,
                        securePolicy = if (privateMode) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit
                    )
                ) {
                    Surface(Modifier.fillMaxSize()) {
                        Column(Modifier.safeDrawingPadding().padding(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Interactive demo", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                                TextButton(onClick = close) { Text("Close") }
                            }
                            Versions()
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf("Preview", "Website", "Source").forEach { tab ->
                                    FilterChip(mode == tab, {
                                        state.dismiss()
                                        mode = tab
                                    }, { Text(tab) })
                                }
                            }
                            key(active.json, mode) {
                                when (mode) {
                                    "Website" -> UiDemoWebsite(active.json)
                                    "Source" -> UiDemoSource(
                                        active.json,
                                        privateMode,
                                        onUseDesign?.let { use ->
                                            {
                                                close()
                                                use(active.json)
                                            }
                                        }
                                    )
                                    else -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                                        TextButton(onClick = { state.reset() }) { Text("Reset") }
                                        DemoPanel(active, state)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DemoPanel(spec: UiDemoSpec, state: UiDemoState) {
    val host = MaterialTheme.colorScheme
    val scheme = remember(host, spec.theme) { uiDemoColorScheme(spec.theme, host) }
    MaterialTheme(colorScheme = scheme) {
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text(spec.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                val overlay = state.overlay
                if (overlay != null) {
                    DemoOverlay(overlay, state)
                } else {
                    spec.elements.forEach { item ->
                        if (state.visible(item)) key(item.str("id")) { DemoElement(item, state) }
                    }
                    if (state.result.isNotBlank()) {
                        Text("Demo · " + state.result, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = scheme.primary)
                    }
                }
            }
        }
    }
}

@Composable
private fun DemoOverlay(item: JsonObject, state: UiDemoState) {
    val menu = item.str("type") == "menu"
    val title = if (menu) item.str("label") else state.dialog(item).str("title")
    val sheet = item.str("type") == "sheet"
    Surface(
        Modifier.fillMaxWidth().semantics { paneTitle = title },
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = if (sheet) RoundedCornerShape(24.dp, 24.dp, 4.dp, 4.dp) else RoundedCornerShape(18.dp)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (sheet) HorizontalDivider(Modifier.fillMaxWidth(.2f).align(Alignment.CenterHorizontally), thickness = 4.dp)
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (menu) {
                item.items().forEach { option ->
                    val id = item.str("id")
                    OutlinedButton({ state.change(id, option) }, Modifier.fillMaxWidth()) {
                        Text(if (state.read(id) == option) "✓ $option" else option)
                    }
                }
            } else {
                val d = state.dialog(item)
                Text(d.str("body"))
                Text("Simulation only", style = MaterialTheme.typography.labelMedium)
                Button({ state.confirm() }, Modifier.fillMaxWidth()) { Text(d.str("confirm")) }
            }
            TextButton({ state.dismiss() }) { Text("Cancel") }
        }
    }
}

@Composable
private fun DemoElement(item: JsonObject, state: UiDemoState) {
    val id = item.str("id")
    val label = item.str("label")
    val value = state.read(id)
    val kind = item.str("type")
    val accent = MaterialTheme.colorScheme.primary
    when (kind) {
        "switch", "checkbox" -> {
            val checked = value.toBoolean()
            val isSwitch = kind == "switch"
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = if (isSwitch) Role.Switch else Role.Checkbox) { state.change(id, it.toString()) },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(label, Modifier.weight(1f))
                if (isSwitch) Switch(checked, null) else Checkbox(checked, null)
            }
        }
        "slider" -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f))
                Text("$value%", color = accent)
            }
            Slider(
                value.toFloat(),
                { state.change(id, it.roundToInt().toString()) },
                Modifier.semantics {
                    contentDescription = label
                    stateDescription = "$value%"
                },
                valueRange = 0f..100f
            )
        }
        "reading" -> {
            val size = 14f + state.read(item.str("size")).toFloat() * 0.12f
            val spacing = 1.2f + state.read(item.str("spacing")).toFloat() * 0.008f
            Text(item.str("body"), fontSize = size.sp, lineHeight = (size * spacing).sp)
        }
        "placeholder" -> OutlinedTextField(
            value = "••••••",
            onValueChange = {},
            modifier = Modifier.fillMaxWidth(),
            enabled = false,
            readOnly = true,
            label = { Text(label) },
            supportingText = { Text(stringResource(R.string.demo_protected_field)) }
        )
        "field" -> OutlinedTextField(
            value,
            { state.change(id, it) },
            Modifier.fillMaxWidth(),
            label = { Text(label) },
            singleLine = true,
            supportingText = { Text("Sample text only") }
        )
        "tabs" -> {
            Text(label, style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item.items().forEach { option ->
                    FilterChip(value == option, { state.change(id, option) }, { Text(option) })
                }
            }
        }
        "menu" -> OutlinedButton({ state.open(item) }, Modifier.fillMaxWidth()) {
            Text(label, Modifier.weight(1f))
            Text("$value ▾", Modifier.weight(1f))
        }
        "sheet", "button" -> Button({ state.open(item) }, Modifier.fillMaxWidth()) { Text(label) }
        "text" -> Text(item.str("body"))
        "divider" -> HorizontalDivider()
        "section", "hero" -> DemoHero(item)
        "waveform" -> Canvas(Modifier.fillMaxWidth().height(70.dp)) {
            val level = state.read(item.str("level")).toFloat() / 100f
            val spread = if (state.read(item.str("enabled")).toBoolean()) 1f else .55f
            repeat(85) { i ->
                val x = size.width * (i + .5f) / 85
                val envelope = sqrt(1f - abs((i - 42f) / 42f))
                val h = 1.dp.toPx() + size.height * spread * envelope * level * (.21f + .12f * sin(i * .48f) + .1f * sin(i * 2.2f))
                drawLine(accent, Offset(x, center.y - h), Offset(x, center.y + h), size.width / 140, StrokeCap.Round)
            }
        }
    }
}

@Composable
private fun DemoHero(item: JsonObject) {
    val art = item.str("art")
    val accent = MaterialTheme.colorScheme.primary

    @Composable
    fun Copy(modifier: Modifier) {
        Column(modifier) {
            Text(item.str("heading"), style = if (art.isEmpty()) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineLarge)
            Text(item.str("body"), Modifier.padding(top = 8.dp))
        }
    }

    @Composable
    fun Art(modifier: Modifier) {
        Canvas(modifier.height(160.dp)) {
            val r = size.minDimension / 2
            repeat(36) { n ->
                val t = n * .174533f
                val offset = if (art == "orbit") Offset(cos(t) * r * .55f, sin(t) * r * .38f) else Offset(0f, (n - 18) * r * .018f)
                val dims = Size(if (art == "orbit") r * .8f else r * 1.25f, r * .45f)
                val pivot = center + offset
                rotate(if (art == "orbit") n * 10f + 26 else n * 2f, pivot) {
                    val origin = pivot - Offset(dims.width / 2, dims.height / 2)
                    if (art == "prism") drawRect(accent, origin, dims, style = Stroke(1.dp.toPx())) else drawOval(accent, origin, dims, style = Stroke(1.dp.toPx()))
                }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (art.isNotEmpty() && maxWidth >= 390.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Copy(Modifier.weight(1f))
                Art(Modifier.weight(1f))
            }
        } else {
            Column {
                Copy(Modifier.fillMaxWidth())
                if (art.isNotEmpty()) Art(Modifier.fillMaxWidth())
            }
        }
    }
}
