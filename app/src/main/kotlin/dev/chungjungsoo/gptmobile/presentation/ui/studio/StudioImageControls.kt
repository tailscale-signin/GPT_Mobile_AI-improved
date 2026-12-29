package dev.chungjungsoo.gptmobile.presentation.ui.studio

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.studio.StudioImage
import dev.chungjungsoo.gptmobile.studio.StudioOperation
import dev.chungjungsoo.gptmobile.studio.StudioRoute

/** Reuse input identity, never the old renderer or approval, for a new request with saved defaults. */
internal fun StudioForm.forImage(image: StudioImage, operation: StudioOperation?, privateMode: Boolean = false): StudioForm = copy(
    operation = operation ?: image.request.operation,
    prompt = if (operation == null) image.request.prompt else "",
    references = if (operation == null) image.request.references else listOf(image.path),
    parent = image.id,
    mask = if (operation == null) image.request.mask else null,
    localCaption = if (operation == null) image.request.localCaption else ""
).let { draft ->
    if (privateMode && draft.route != StudioRoute.DEVICE) draft.changeModel(StudioRoute.DEVICE) else draft
}

internal class StudioSelection(private val selected: MutableState<String?>, private val owner: String) {
    fun expanded(image: StudioImage): Boolean = selected.value == owner + image.id

    fun toggle(image: StudioImage) {
        selected.value = if (expanded(image)) null else owner + image.id
    }
}

internal val LocalStudioSelection = staticCompositionLocalOf<StudioSelection?> { null }

/** One selection belongs to the transcript, including its off-screen lazy items. */
@Composable
internal fun rememberStudioSelection(roomId: Int, roomCreated: Long, privateMode: Boolean): StudioSelection {
    val selected = if (privateMode) {
        remember(roomId, roomCreated) { mutableStateOf<String?>(null) }
    } else {
        rememberSaveable(roomId, roomCreated) { mutableStateOf<String?>(null) }
    }
    return remember(selected, roomId, roomCreated) { StudioSelection(selected, "$roomId/$roomCreated/") }
}

@Composable
internal fun StudioImageTarget(
    image: StudioImage,
    privateMode: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier,
    edge: Int
) {
    // Validate restored state too. A recycled slot must never open a replacement image.
    val target = "${image.roomId}/${image.jobId}/${image.id}/${image.createdAt}"
    var maximized by if (privateMode) {
        remember(target) { mutableStateOf<String?>(null) }
    } else {
        rememberSaveable(target) { mutableStateOf<String?>(null) }
    }
    // The library gives us the entire remaining height. Only the fitted picture owns taps.
    val ratio = image.width.coerceAtLeast(1).toFloat() / image.height.coerceAtLeast(1)
    Box(modifier, contentAlignment = Alignment.Center) {
        Box(contentAlignment = Alignment.Center) {
            // Siblings keep the corner's hit region out of the image gesture and its semantics.
            StudioPreview(
                image.path,
                image.request.prompt,
                Modifier.aspectRatio(ratio).testTag("studio.image")
                    .semantics { stateDescription = if (expanded) "Actions shown" else "Actions hidden" }
                    .clickable(
                        role = Role.Button,
                        onClickLabel = if (expanded) "Hide image actions" else "Show image actions",
                        onClick = onToggle
                    ),
                edge = edge
            )
            IconButton(
                onClick = { maximized = target },
                modifier = Modifier.align(AbsoluteAlignment.BottomRight).padding(6.dp).size(48.dp).testTag("studio.expand")
            ) {
                Icon(
                    Icons.Rounded.OpenInFull,
                    "View image full screen",
                    Modifier.background(Color.Black.copy(alpha = 0.72f), CircleShape).padding(9.dp).size(20.dp),
                    tint = Color.White
                )
            }
        }
    }
    if (maximized == target) StudioImageViewer(image, privateMode) { maximized = null }
}

internal const val STUDIO_REVEAL_MS = 1000

@Composable
internal fun StudioToolbarReveal(expanded: Boolean, content: @Composable () -> Unit) {
    val distance = with(LocalDensity.current) { 26.dp.roundToPx() }
    AnimatedVisibility(
        visible = expanded,
        modifier = Modifier.clipToBounds(),
        enter = if (quickMotionEnabled()) {
            expandVertically(tween(400), expandFrom = Alignment.Top) +
                slideInVertically(tween(STUDIO_REVEAL_MS)) { -distance } +
                fadeIn(tween(STUDIO_REVEAL_MS, easing = LinearEasing))
        } else {
            EnterTransition.None
        },
        exit = ExitTransition.None
    ) { content() }
}
