package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material.icons.rounded.ViewInAr
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.studio.mesh.OrbitSample
import kotlin.math.pow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val panel = RoundedCornerShape(22.dp)

@Composable
internal fun MeshHeader(session: MeshSession, onImport: () -> Unit, onSearch: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val creation = session.draft?.operation == "generate"
    val guided = creation && session.draft?.mode == MeshSource.MULTI
    val library = session.draft == null && session.detail == null
    val editable = !session.busy
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(36.dp).background(colors.primary.copy(alpha = .12f), RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.ViewInAr, null, tint = colors.primary)
        }
        Text("3D Studio", Modifier.weight(1f).padding(start = 10.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        when {
            library -> IconButton(onClick = onSearch, modifier = Modifier.testTag("mesh.search"), enabled = editable) {
                Icon(Icons.Rounded.Search, "Search library")
            }
            guided -> {
                IconButton(onClick = onImport, enabled = editable, modifier = Modifier.testTag("mesh.import")) {
                    Icon(Icons.Rounded.Upload, "Import GLB")
                }
                IconButton(onClick = { session.show() }, enabled = editable, modifier = Modifier.testTag("mesh.library")) {
                    Icon(Icons.Rounded.GridView, "Library")
                }
            }
            creation -> IconButton(
                onClick = { session.page = if (session.page == MeshPage.SETTINGS) MeshPage.SOURCE else MeshPage.SETTINGS },
                enabled = editable,
                modifier = Modifier.testTag("mesh.settings")
            ) {
                Icon(
                    Icons.Rounded.Tune,
                    if (session.page == MeshPage.SETTINGS) "Back to source" else "Generation settings",
                    tint = if (session.page == MeshPage.SETTINGS) colors.primary else colors.onSurface
                )
            }
        }
        IconButton(onClick = session::dismiss, enabled = editable || session.checking, modifier = Modifier.testTag("mesh.close")) {
            Icon(Icons.Rounded.Close, "Close")
        }
    }
    if (library || guided) return
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        @Composable
        fun Tab(label: String, glyph: ImageVector, selected: Boolean, tag: String, action: () -> Unit) {
            val color = if (selected) colors.primary else colors.onSurfaceVariant
            Column(Modifier.width(IntrinsicSize.Max).testTag(tag).selectable(selected, editable, Role.Tab, onClick = action)) {
                Row(
                    Modifier.padding(horizontal = 10.dp).height(46.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(glyph, null, Modifier.size(18.dp), tint = color)
                    Text(label, style = MaterialTheme.typography.labelLarge, color = color, fontWeight = FontWeight.SemiBold)
                }
                HorizontalDivider(thickness = 2.dp, color = if (selected) colors.primary else Color.Transparent)
            }
        }
        if (session.generationEnabled && !session.privateMode) {
            Tab("Create", Icons.Rounded.AutoAwesome, creation, "mesh.create") {
                if (creation) session.page = MeshPage.SOURCE else session.openCreation()
            }
        }
        if (session.generationEnabled) Tab("Import GLB", Icons.Rounded.Upload, false, "mesh.import", onImport)
        Tab("Library", Icons.Rounded.GridView, false, "mesh.library") { session.show() }
    }
    HorizontalDivider(color = colors.outlineVariant)
}

@Composable
internal fun MeshLabel(text: String, suffix: String? = null) {
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(width = 4.dp, height = 17.dp).background(MaterialTheme.colorScheme.primary, RoundedCornerShape(3.dp)))
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (suffix != null) Text(suffix, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun MeshNote(text: String, warning: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val tint = if (warning) colors.error else colors.primary
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = tint.copy(alpha = .085f)
    ) {
        Text(text, Modifier.padding(horizontal = 14.dp, vertical = 10.dp), color = if (warning) tint else colors.onSurface, style = MaterialTheme.typography.bodySmall)
    }
}

/** Project the actual sample off the main thread. No WebView, network resource or additional GL surface. */
private fun sampleImage(): Bitmap {
    val bitmap = Bitmap.createBitmap(640, 560, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(bitmap)
    val path = Path()
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL_AND_STROKE
        strokeWidth = 1.2f
    }
    val light = OrbitSample.Point(-.55f, .65f, .54f).unit()
    val half = (light + OrbitSample.Point(0f, 0f, 1f)).unit()
    fun OrbitSample.Point.dot(p: OrbitSample.Point) = x * p.x + y * p.y + z * p.z
    fun OrbitSample.Point.u() = 320f + x * 286f
    fun OrbitSample.Point.v() = 259f - y * 286f
    OrbitSample.faces.filter { it.normal.z > 0f }.sortedBy { it.a.z + it.b.z + it.c.z }.forEach { face ->
        val n = face.normal
        val diffuse = (.38f + .62f * n.dot(light) + face.a.z * .24f).coerceIn(.02f, 1f)
        val shine = n.dot(half).coerceAtLeast(0f).pow(19) * .85f
        val rim = (1 - n.z).pow(3)
        fun channel(x: Float) = (x + 180 * shine).toInt().coerceIn(0, 255)
        paint.color = android.graphics.Color.rgb(
            channel(9 + 67 * diffuse + 48 * rim),
            channel(47 + 190 * diffuse + 113 * rim),
            channel(83 + 136 * diffuse + 156 * rim)
        )
        path.reset()
        path.moveTo(face.a.u(), face.a.v())
        path.lineTo(face.b.u(), face.b.v())
        path.lineTo(face.c.u(), face.c.v())
        path.close()
        canvas.drawPath(path, paint)
    }
    return bitmap
}

@Composable
internal fun MeshSampleCard(enabled: Boolean, onOpen: () -> Unit) {
    val art by produceState<Bitmap?>(null) { value = withContext(Dispatchers.Default) { sampleImage() } }
    val colors = MaterialTheme.colorScheme
    val accent = colors.primary
    Column(
        Modifier.fillMaxWidth().background(
            Brush.linearGradient(listOf(colors.surfaceContainerHigh, colors.surfaceContainerLow)),
            panel
        ).border(1.dp, accent.copy(alpha = .19f), panel).padding(18.dp)
    ) {
        Text("ON DEVICE  /  GLB", color = accent, style = MaterialTheme.typography.labelSmall, letterSpacing = 1.6.sp, fontWeight = FontWeight.Bold)
        Box(Modifier.fillMaxWidth().height(204.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.matchParentSize()) {
                drawRect(Brush.radialGradient(listOf(accent.copy(alpha = .14f), Color.Transparent), radius = size.minDimension * .65f))
                val step = 20.dp.toPx()
                val tint = accent.copy(alpha = .10f)
                val floor = size.height * .83f
                for (i in -9..9) {
                    val x = center.x + i * step
                    drawLine(tint, Offset(x, floor - step), Offset(center.x + (x - center.x) * 1.4f, size.height), 1f)
                }
                for (i in 0..4) {
                    val y = floor - step + i * i * step * .16f
                    drawLine(tint, Offset(0f, y), Offset(size.width, y), 1f)
                }
            }
            art?.let { Image(it.asImageBitmap(), "Faceted teal trefoil knot", Modifier.matchParentSize()) }
        }
        Text("Orbit knot", color = colors.onSurface, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text("2,016 triangles  ·  1 material", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        Button(
            onClick = onOpen,
            enabled = enabled,
            colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = colors.onPrimary),
            modifier = Modifier.fillMaxWidth().padding(top = 14.dp).testTag("mesh.sample"),
            shape = RoundedCornerShape(14.dp)
        ) { Text("Open sample", fontWeight = FontWeight.SemiBold) }
    }
}

@Composable
internal fun MeshConnections(session: MeshSession, generate: Boolean, gateway: () -> Unit) {
    if (session.privateMode) return
    val colors = MaterialTheme.colorScheme
    val engine = session.engine
    MeshLabel(
        "Processing",
        when {
            session.checking -> "Checking…"
            engine == null -> null
            engine.cloud -> "Paid cloud"
            else -> "Local PC"
        }
    )
    session.cloudNotice?.let {
        Column(
            Modifier.fillMaxWidth().background(colors.surfaceContainer, panel).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text("OpenRouter unavailable", color = colors.primary, style = MaterialTheme.typography.titleSmall)
            Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("mesh.privacy"))
        }
    }
    @Composable
    fun Connection(tag: String, label: String, caption: String, selected: Boolean, remote: Boolean, onClick: () -> Unit) {
        Surface(
            selected = selected,
            onClick = onClick,
            enabled = !session.busy,
            modifier = Modifier.fillMaxWidth().testTag(tag),
            color = if (selected) colors.primary.copy(alpha = .11f) else colors.surfaceContainer,
            contentColor = colors.onSurface,
            border = BorderStroke(1.dp, if (selected) colors.primary else colors.outlineVariant),
            shape = RoundedCornerShape(17.dp)
        ) {
            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Icon(if (remote) Icons.Rounded.Cloud else Icons.Rounded.Computer, null, tint = colors.primary)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(caption, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    if (selected && engine != null && engine.name != label) {
                        Text(engine.name, color = colors.primary, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
    Connection(
        tag = "mesh.gateway",
        label = when {
            session.cloudNotice != null -> "Use Gateway"
            engine?.cloud == false -> "Refresh Gateway"
            else -> "Check Gateway"
        },
        caption = if (generate) "Local PC · One photo · TRELLIS.2" else "Local PC · Blender",
        selected = engine?.cloud == false,
        remote = false,
        onClick = gateway
    )
    if (!generate) return
    Connection(
        tag = "mesh.cloud",
        label = if (session.cloudEnabled && !session.tripoSelected) "OpenRouter on" else "OpenRouter",
        caption = "Paid · Browse 3D models and pricing",
        selected = session.cloudEnabled && !session.tripoSelected,
        remote = true,
        onClick = session::toggleCloud
    )
    if (!session.tripoAvailable) return
    Connection(
        tag = "mesh.tripo",
        label = "Tripo",
        caption = "Remote profile · Paid · H3.5",
        selected = session.tripoSelected,
        remote = true,
        onClick = session::toggleTripo
    )
}
