package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ViewInAr
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshQuickPanel
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshReview
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshSession
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioPopupWindow
import dev.chungjungsoo.gptmobile.presentation.ui.studio.quickMotionEnabled

/** Shared by the transcript composer and the Research start screen. No prompt or photo is copied into popup state. */
@Composable
internal fun MeshComposerControl(
    anchor: ComposerOverlayAnchor,
    session: MeshSession,
    photoCount: Int,
    onPauseVoice: (() -> Unit)?,
    onReview: (MeshReview) -> Unit
) {
    val privateMode = session.privateMode
    var requested by remember(session, anchor, privateMode) { mutableStateOf(false) }
    val expanded = requested && !anchor.open && !session.visible && !session.busy
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { requested = false }
    LaunchedEffect(expanded) { if (!expanded) requested = false }
    val duration = if (quickMotionEnabled()) 190 else 0
    val accent = MaterialTheme.colorScheme.primary
    val surface by animateColorAsState(if (expanded) accent.copy(alpha = .14f) else Color.Transparent, tween(duration), label = "3D settings")
    val angle by animateFloatAsState(if (expanded) 30f else 0f, tween(duration), label = "Cube tilt")
    IconButton(
        onClick = {
            requested = !requested
            if (requested) onPauseVoice?.invoke()
        },
        enabled = !anchor.open && !session.visible && !session.busy,
        modifier = Modifier.size(44.dp).background(surface, CircleShape).testTag("mesh.open")
            .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
    ) {
        Icon(Icons.Rounded.ViewInAr, "3D settings", Modifier.graphicsLayer { rotationY = angle }, tint = accent)
    }
    if (session.visible) return
    StudioPopupWindow(anchor, expanded, privateMode, "mesh.quick", "3D settings", onDismiss = { requested = false }) { close ->
        MeshQuickPanel(
            options = session.composerOptions,
            privateMode = privateMode,
            photoCount = photoCount,
            tripoAvailable = session.tripoAvailable,
            onChange = { if (expanded && !privateMode) session.composerOptions = it },
            onDone = close,
            onReview = { target ->
                if (expanded && requested && (!privateMode || target == MeshReview.STUDIO)) {
                    requested = false
                    onReview(target)
                }
            }
        )
    }
}
