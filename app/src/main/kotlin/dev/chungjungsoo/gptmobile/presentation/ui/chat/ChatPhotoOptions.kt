package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.TextSnippet
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

internal class ChatPhotoActions(
    val destination: StateFlow<ChatPhotoDestination>,
    val reuse: (ChatAttachment) -> Unit,
    val analyze: suspend (ChatAttachment, Boolean) -> String,
    val insert: (ChatAttachment, String) -> Unit,
    val setup: () -> Unit
)

internal val LocalChatPhotoActions = staticCompositionLocalOf<ChatPhotoActions?> { null }

private fun List<ChatAttachmentDraft>.readyPhotos(): List<ChatAttachment> =
    filter { it.status == ChatAttachmentDraft.Status.Ready }.mapNotNull { it.attachment?.takeIf(ChatAttachment::isChatPhoto) }

/** Run after permission callbacks, immediately before the ordinary submission path. */
@Composable
internal fun confirmPhotoRecipients(drafts: List<ChatAttachmentDraft>, send: () -> Unit): () -> Unit {
    val actions = LocalChatPhotoActions.current ?: return send
    if (drafts.none { it.isChatPhoto() }) return send
    val destination by actions.destination.collectAsStateWithLifecycle()
    val photos = remember(drafts) { drafts.readyPhotos() }
    var confirm by remember(destination, drafts) { mutableStateOf(false) }
    val close = { confirm = false }
    if (confirm && photos.isNotEmpty()) {
        if (destination.allowPhoto) {
            AlertDialog(
                onDismissRequest = close,
                title = { Text("Send to ${destination.recipientCount} profiles?") },
                text = { Text("These profiles will receive the attached photos and your message.\n\n${destination.detail}") },
                confirmButton = {
                    TextButton(onClick = {
                        close()
                        if (actions.destination.value == destination) send()
                    }) { Text("Send photos") }
                },
                dismissButton = { TextButton(onClick = close) { Text("Cancel") } }
            )
        } else {
            ChatPhotoOptions(photos.first(), destination, actions, close)
        }
    }
    return {
        if (actions.destination.value == destination && photos.isNotEmpty() && drafts.all { it.status == ChatAttachmentDraft.Status.Ready }) {
            if (!destination.allowPhoto || destination.recipientCount > 1) confirm = true else send()
        }
    }
}

@Composable
internal fun DraftPhotoRow(
    drafts: List<ChatAttachmentDraft>,
    remove: (String) -> Unit,
    retry: ((String) -> Unit)?,
    offerTools: Boolean
) {
    val actions = LocalChatPhotoActions.current?.takeIf { offerTools }
    val photos = remember(drafts) { drafts.readyPhotos() }
    var opened by remember(photos) { mutableIntStateOf(-1) }
    var options by remember(photos) { mutableStateOf<ChatAttachment?>(null) }
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        LazyRow(Modifier.weight(1f, fill = false), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            itemsIndexed(drafts) { i, item ->
                if (!item.isChatPhoto()) {
                    FileThumbnail(item, { remove(item.sourceFilePath) }, { retry?.invoke(item.sourceFilePath) })
                } else {
                    val label = "Photo ${i + 1} of ${drafts.size}"
                    val attachment = item.attachment
                    val ready = item.status == ChatAttachmentDraft.Status.Ready && attachment != null
                    Box(Modifier.size(92.dp, 88.dp)) {
                        Box(
                            Modifier.align(Alignment.BottomStart).size(78.dp).clip(RoundedCornerShape(16.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .testTag("draft_photo_$i")
                                .clickable(enabled = ready, role = Role.Button, onClickLabel = "Open photo") {
                                    if (attachment != null) opened = photos.indexOf(attachment)
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            when {
                                ready -> ChatPhotoPreview(attachment, "$label ready", Modifier.size(78.dp))
                                item.status == ChatAttachmentDraft.Status.Failed -> {
                                    if (retry != null) {
                                        IconButton(onClick = { retry(item.sourceFilePath) }, modifier = Modifier.align(Alignment.BottomStart)) {
                                            Icon(Icons.Rounded.Refresh, "Retry $label")
                                        }
                                    } else {
                                        Text("Failed", style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                                else -> CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                            }
                        }
                        IconButton(
                            onClick = { remove(item.sourceFilePath) },
                            modifier = Modifier.size(48.dp).align(Alignment.TopEnd)
                        ) {
                            Icon(Icons.Rounded.Close, "Remove $label", Modifier.size(24.dp).background(Color.Black.copy(alpha = .82f), CircleShape).padding(4.dp), tint = Color.White)
                        }
                    }
                }
            }
        }
        if (actions != null && photos.isNotEmpty()) {
            val dest by actions.destination.collectAsStateWithLifecycle()
            val colors = MaterialTheme.colorScheme
            val color = if (dest.allowPhoto) colors.primary else colors.error
            Column(Modifier.weight(1.6f)) {
                Text(
                    if (dest.allowPhoto) "Ready · ${dest.title} · ${dest.detail}" else dest.detail,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    Modifier.heightIn(min = 48.dp).testTag("chat_photo_options")
                        .clickable(role = Role.Button) { options = photos.first() },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Photo options", color = color, style = MaterialTheme.typography.labelLarge)
                    Icon(Icons.Rounded.KeyboardArrowDown, null, tint = color)
                }
            }
            options?.let { photo ->
                ChatPhotoOptions(photo, dest, actions) { options = null }
            }
        }
    }
    drafts.firstOrNull { it.isChatPhoto() && it.status != ChatAttachmentDraft.Status.Ready }?.let { item ->
        Text(
            if (item.status == ChatAttachmentDraft.Status.Failed) item.errorMessage ?: "Photo unavailable. Retry or remove it." else "Preparing photo…",
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.labelMedium,
            color = if (item.status == ChatAttachmentDraft.Status.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    if (opened in photos.indices) {
        ChatPhotoViewer(photos, opened, { opened = -1 }, "Photo options", actions?.let { { item -> options = item } })
    }
}

private enum class PhotoAction { ROUTE, READ, DESCRIBE }

@Composable
private fun PhotoChoice(
    icon: ImageVector,
    title: String,
    detail: String,
    selected: Boolean,
    enabled: Boolean = true,
    select: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val content = when {
        !enabled -> colors.onSurfaceVariant
        selected -> colors.primary
        else -> colors.onSurface
    }
    Surface(
        color = if (selected) colors.primary.copy(alpha = .12f) else colors.surfaceContainerHigh,
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            Modifier.selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = select)
                .heightIn(min = 64.dp).padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, null, tint = content)
            Column(Modifier.weight(1f)) {
                Text(title, color = content, fontWeight = FontWeight.Medium)
                Text(detail, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            if (selected) Icon(Icons.Rounded.CheckCircle, null)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatPhotoOptions(
    photo: ChatAttachment,
    destination: ChatPhotoDestination,
    actions: ChatPhotoActions,
    close: () -> Unit
) {
    // Local results and user edits must never be serialized into the saved-state bundle.
    var selected by remember(photo, destination) { mutableStateOf(if (destination.allowPhoto) PhotoAction.ROUTE else PhotoAction.READ) }
    var running by remember(photo) { mutableStateOf(false) }
    var result by remember(photo) { mutableStateOf<String?>(null) }
    var described by remember(photo) { mutableStateOf(false) }
    var error by remember(photo) { mutableStateOf<String?>(null) }
    var setup by remember(photo) { mutableStateOf(false) }
    var copied by remember(photo) { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun analyze() {
        if (running) return
        if (selected == PhotoAction.ROUTE) {
            close()
            return
        }
        described = selected == PhotoAction.DESCRIBE
        error = null
        setup = false
        running = true
        scope.launch {
            try {
                val text = actions.analyze(photo, described)
                if (text.isNotBlank()) {
                    result = text
                } else if (described) {
                    error = "No description was returned. Try another photo."
                } else {
                    error = "No text found. Try Describe photo to identify the scene."
                    selected = PhotoAction.DESCRIBE
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (missing: ChatPhotoSetupRequired) {
                setup = true
                error = missing.message
            } catch (_: Exception) {
                error = "Couldn’t read this photo on your phone. Retry or choose another photo."
            } finally {
                running = false
            }
        }
    }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            modifier = Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ChatPhotoPreview(photo, "Selected photo", Modifier.size(56.dp).clip(RoundedCornerShape(14.dp)))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (result == null) {
                            "Photo options"
                        } else if (described) {
                            "Photo description"
                        } else {
                            "Text from photo"
                        },
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.semantics { heading() }
                    )
                    Text(if (result != null || running) "On this phone" else "Choose how to use this photo", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
                IconButton(onClick = close) { Icon(Icons.Rounded.Close, "Close photo options") }
            }
            val text = result
            if (text != null) {
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        result = it
                        copied = false
                    },
                    modifier = Modifier.fillMaxWidth().testTag("photo_local_result"),
                    label = { Text("Edit result") },
                    minLines = 3,
                    maxLines = 8,
                    shape = RoundedCornerShape(16.dp)
                )
                Text("Insert this text and remove all attachments from the draft. Review it before sending.", style = MaterialTheme.typography.bodyMedium)
                Button(
                    onClick = {
                        actions.insert(photo, text)
                        close()
                    },
                    enabled = text.isNotBlank(),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) { Text("Insert text only") }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    TextButton(onClick = {
                        val clip = ClipData.newPlainText("Photo text", text)
                        clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
                        copied = true
                    }, enabled = text.isNotBlank()) { Text(if (copied) "Copied" else "Copy result") }
                    TextButton(onClick = close) { Text("Discard") }
                }
            } else if (running) {
                Row(Modifier.padding(vertical = 20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    Text(if (described) "Describing photo on your phone…" else "Reading text on your phone…", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
                TextButton(onClick = close) { Text("Cancel") }
            } else {
                Text(if (destination.title == "On this phone") "Ask a question" else "Send photo", style = MaterialTheme.typography.labelLarge)
                PhotoChoice(
                    when (destination.title) {
                        "Gateway" -> Icons.Rounded.Computer
                        "On this phone" -> Icons.Rounded.PhoneAndroid
                        else -> Icons.Rounded.CloudQueue
                    },
                    destination.title,
                    destination.detail,
                    selected == PhotoAction.ROUTE,
                    destination.allowPhoto
                ) { selected = PhotoAction.ROUTE }
                Text("Keep photo on phone", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 4.dp))
                PhotoChoice(Icons.AutoMirrored.Rounded.TextSnippet, "Read text only", "Extract words with OCR", selected == PhotoAction.READ) { selected = PhotoAction.READ }
                PhotoChoice(Icons.Rounded.Visibility, "Describe photo", "Identify objects and scenes", selected == PhotoAction.DESCRIBE) { selected = PhotoAction.DESCRIBE }
                error?.let { message ->
                    Text(message, color = MaterialTheme.colorScheme.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
                if (setup) {
                    TextButton(onClick = {
                        close()
                        actions.setup()
                    }) { Text("Set up local vision") }
                }
                Text(
                    if (selected == PhotoAction.ROUTE) "Tap Send in the chat when you’re ready." else "Review the result here. The photo stays on your phone.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(onClick = ::analyze, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(
                        when (selected) {
                            PhotoAction.ROUTE -> "Done"
                            PhotoAction.READ -> "Read text on phone"
                            PhotoAction.DESCRIBE -> "Describe on phone"
                        }
                    )
                }
            }
        }
    }
}
