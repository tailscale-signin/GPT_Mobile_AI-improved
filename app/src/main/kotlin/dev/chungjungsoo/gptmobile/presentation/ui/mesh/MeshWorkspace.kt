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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ViewInAr
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.studio.mesh.OrbitSample
import kotlin.math.pow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val panel = RoundedCornerShape(22.dp)

@Composable
internal fun MeshHeader(session: MeshSession, onImport: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(38.dp).background(colors.primary.copy(alpha = .12f), RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.ViewInAr, null, tint = colors.primary)
        }
        Column(Modifier.weight(1f)) {
            Text(if (session.tripoSelected) "Tripo 3D" else "3D Studio", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (session.tripoSelected) "H3.5  ·  PAID CLOUD" else "ALPHA", color = colors.primary, fontSize = 10.sp, lineHeight = 13.sp, letterSpacing = 2.sp, fontWeight = FontWeight.Bold)
        }
        TextButton(onClick = session::dismiss, enabled = !session.busy || session.checking) { Text("Close") }
    }
    val creation = session.draft?.operation == "generate"
    val library = session.draft == null && session.detail == null
    Row(
        Modifier.fillMaxWidth().background(colors.surfaceContainer, RoundedCornerShape(18.dp))
            .wrapContentWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 5.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        fun color(selected: Boolean) = if (selected) colors.primary else colors.surfaceContainer

        @Composable
        fun Tab(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
            Button(
                onClick,
                modifier = modifier,
                enabled = !session.busy,
                shape = RoundedCornerShape(14.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = color(selected), contentColor = if (selected) colors.onPrimary else colors.onSurface)
            ) { Text(label, fontWeight = FontWeight.SemiBold) }
        }
        if (session.generationEnabled && !session.privateMode) Tab("Create", creation, Modifier.testTag("mesh.create"), session::openCreation)
        if (session.generationEnabled) Tab("Import GLB", false, Modifier.testTag("mesh.import"), onImport)
        Tab("Library", library, Modifier.testTag("mesh.library")) { if (!library) session.show() }
    }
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
    val mint = Color(0xFF90EBDD)
    Column(
        Modifier.fillMaxWidth().background(
            Brush.linearGradient(listOf(Color(0xFF122E37), Color(0xFF091623), Color(0xFF101B31))),
            panel
        ).border(1.dp, mint.copy(alpha = .19f), panel).padding(18.dp)
    ) {
        Text("ON DEVICE  /  GLB", color = mint, style = MaterialTheme.typography.labelSmall, letterSpacing = 1.6.sp, fontWeight = FontWeight.Bold)
        Box(Modifier.fillMaxWidth().height(204.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.matchParentSize()) {
                drawRect(Brush.radialGradient(listOf(mint.copy(alpha = .14f), Color.Transparent), radius = size.minDimension * .65f))
                val step = 20.dp.toPx()
                val tint = mint.copy(alpha = .10f)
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
        Text("Orbit knot", color = Color.White, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text("2,016 triangles  ·  1 material", color = Color(0xFFB0C7D3), style = MaterialTheme.typography.bodyMedium)
        Button(
            onClick = onOpen,
            enabled = enabled,
            colors = ButtonDefaults.buttonColors(containerColor = mint, contentColor = Color(0xFF052328)),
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
        caption = "Paid · Text or up to four photos",
        selected = engine?.cloud == true && !engine.tripo,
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
