package dev.chungjungsoo.gptmobile.presentation.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Highlight
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveRunId
import dev.chungjungsoo.gptmobile.data.model.FavoriteFolders
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog as AlertDialog
import dev.chungjungsoo.gptmobile.presentation.common.FadingDialog as Dialog
import dev.chungjungsoo.gptmobile.presentation.common.FadingDropdownMenu as DropdownMenu
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.util.getPlatformName
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FavoritesTopBar(query: String, onQuery: (String) -> Unit, onSettings: () -> Unit) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
        title = {
            OutlinedTextField(
                value = query,
                onValueChange = onQuery,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = {
                    keyboard?.hide()
                    // Clearing focus alone can immediately reopen the first field in keyboard mode.
                    if (!focus.moveFocus(FocusDirection.Next)) focus.clearFocus()
                }),
                placeholder = { Text(stringResource(R.string.search_favorites), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                trailingIcon = if (query.isNotEmpty()) {
                    { IconButton(onClick = { onQuery("") }) { Icon(Icons.Rounded.Close, stringResource(R.string.clear)) } }
                } else {
                    null
                },
                shape = RoundedCornerShape(28.dp),
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("favorite_search")
            )
        },
        actions = {
            IconButton(onClick = onSettings) { Icon(Icons.Rounded.Settings, stringResource(R.string.settings)) }
        }
    )
}

private enum class FavoriteAction { OPEN, HIGHLIGHT, TOOLS, COPY_TEXT, COPY_MARKDOWN }
private data class FavoriteDetail(val reply: FavoritePreview, val action: FavoriteAction)

@Composable
internal fun FavoritesTab(model: HomeViewModel, profiles: List<PlatformV2>, onChat: (ChatRoomV2, Int?) -> Unit) {
    val state by model.favoriteState.collectAsStateWithLifecycle()
    val groups by model.favoriteGroups.collectAsStateWithLifecycle()
    val selected by model.selectedFavoriteGroup.collectAsStateWithLifecycle()
    val assignments by model.messageGroups.collectAsStateWithLifecycle()
    val query by model.favoriteSearchQuery.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var detail by remember { mutableStateOf<FavoriteDetail?>(null) }
    var pending by remember { mutableStateOf<Job?>(null) }
    var removingId by rememberSaveable { mutableStateOf<Int?>(null) }
    var creatingFor by rememberSaveable { mutableStateOf<Int?>(null) }
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    LaunchedEffect(selected, query, state.pageNumber) {
        pending?.cancel()
        listState.scrollToItem(0)
    }

    fun act(message: MessageV2, action: FavoriteAction) {
        pending?.cancel()
        pending = scope.launch {
            val full = model.openFavorite(message) ?: return@launch
            when (action) {
                FavoriteAction.COPY_TEXT, FavoriteAction.COPY_MARKDOWN -> copyFavorite(context, full.message, action == FavoriteAction.COPY_MARKDOWN)
                else -> detail = FavoriteDetail(full, action)
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        FavoriteFolderStrip(groups, selected, model::selectFavoriteGroup, { creatingFor = 0 }, { renaming = selected }, { deleting = selected })
        if (state.loading || state.selection == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (state.error != null) {
                    item {
                        Column(Modifier.fillParentMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(state.error.orEmpty(), color = MaterialTheme.colorScheme.error)
                            TextButton(onClick = model::retryFavoritePage) { Text(stringResource(R.string.retry)) }
                        }
                    }
                } else if (state.page.messages.isEmpty()) {
                    item {
                        FavoriteEmptyState(query, selected, state.pageNumber > 1 || state.page.next != null)
                    }
                }
                items(state.page.messages, key = { it.id }) { message ->
                    FavoriteReplyCard(
                        message = message,
                        platform = profiles.getPlatformName(message.platformType.orEmpty()),
                        group = assignments[message.id],
                        groups = groups,
                        loadPreview = model::loadFavoritePreview,
                        detailOpen = detail?.reply?.message?.id == message.id,
                        onOpen = { act(message, FavoriteAction.OPEN) },
                        onHighlight = { act(message, FavoriteAction.HIGHLIGHT) },
                        onTools = { act(message, FavoriteAction.TOOLS) },
                        onCopy = { act(message, if (it) FavoriteAction.COPY_MARKDOWN else FavoriteAction.COPY_TEXT) },
                        onRemove = { removingId = message.id },
                        onAssign = { model.assignFavoriteMessageGroup(message.id, it) },
                        onCreate = { creatingFor = message.id }
                    )
                }
                if (state.pageNumber > 1 || state.page.next != null) {
                    item {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            TextButton(enabled = state.pageNumber > 1, onClick = model::previousFavoritePage) { Text("Previous") }
                            Text("Page ${state.pageNumber}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            TextButton(enabled = state.page.next != null, onClick = model::nextFavoritePage) { Text(stringResource(R.string.next)) }
                        }
                    }
                }
            }
        }
    }

    detail?.let { opened ->
        val message = opened.reply.message
        val runId = message.effectiveRunId()
        val tools = if (opened.reply.persistHighlights && !runId.isNullOrBlank()) {
            remember(message.chatId, runId) { model.favoriteTools(message.chatId, runId) }.collectAsStateWithLifecycle(initialValue = emptyList()).value
        } else {
            emptyList()
        }
        Dialog(onDismissRequest = { detail = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize().systemBarsPadding(), color = MaterialTheme.colorScheme.surface) {
                Column {
                    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { detail = null }) { Icon(Icons.Rounded.Close, stringResource(R.string.close)) }
                        Text(profiles.getPlatformName(message.platformType.orEmpty()), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.primary)
                        FavoriteFolderButton(groups, assignments[message.id], { model.assignFavoriteMessageGroup(message.id, it) }, { creatingFor = message.id })
                        IconButton(onClick = {
                            model.getChatRoom(message.chatId) { room ->
                                if (room != null && detail == opened) {
                                    detail = null
                                    onChat(room, message.id)
                                }
                            }
                        }) { Icon(Icons.Rounded.ChatBubbleOutline, "View in chat") }
                        IconButton(onClick = { removingId = message.id }) { Icon(Icons.Rounded.Star, stringResource(R.string.unfavorite)) }
                    }
                    HorizontalDivider()
                    FavoriteReplyContent(message, opened.reply.persistHighlights, tools, opened.action == FavoriteAction.HIGHLIGHT, opened.action == FavoriteAction.TOOLS)
                }
            }
        }
    }

    if (creatingFor != null || renaming != null) {
        val original = renaming
        val dismiss = {
            creatingFor = null
            renaming = null
        }
        FavoriteFolderDialog(original, groups, dismiss) { name ->
            if (original == null) model.addFavoriteGroup(name, creatingFor?.takeIf { it > 0 }) else model.renameFavoriteGroup(original, name)
            dismiss()
        }
    }
    deleting?.let { name ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete “$name”?") },
            text = { Text("Saved replies will stay in All.") },
            confirmButton = {
                TextButton(onClick = {
                    model.deleteFavoriteGroup(name)
                    deleting = null
                }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.cancel)) } }
        )
    }
    removingId?.let { id ->
        AlertDialog(
            onDismissRequest = { removingId = null },
            title = { Text(stringResource(R.string.unfavorite_confirm_title)) },
            text = { Text("The original reply will stay in your chat.") },
            confirmButton = {
                TextButton(onClick = {
                    model.toggleFavorite(id, false)
                    detail = null
                    removingId = null
                }) { Text(stringResource(R.string.remove)) }
            },
            dismissButton = { TextButton(onClick = { removingId = null }) { Text(stringResource(R.string.cancel)) } }
        )
    }
}

@Composable
internal fun FavoriteEmptyState(query: String, folder: String, otherPages: Boolean) {
    val message = when {
        otherPages -> "No saved replies on this page."
        query.isNotBlank() -> stringResource(R.string.no_favorites_found)
        folder != FavoriteFolders.ALL -> "No replies in this folder yet."
        else -> "Tap the star on a reply to save it here."
    }
    Text(message, Modifier.fillMaxWidth().padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
}

@Composable
internal fun FavoriteFolderStrip(
    groups: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
    onCreate: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    val scroll = rememberLazyListState()
    LaunchedEffect(selected, groups) {
        val index = groups.indexOf(selected)
        if (index >= 0 && scroll.layoutInfo.visibleItemsInfo.none { it.index == index }) scroll.scrollToItem(index)
    }
    Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        LazyRow(Modifier.weight(1f), state = scroll, horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = 16.dp)) {
            items(groups, key = { it }) { group ->
                FilterChip(
                    selected = group == selected,
                    onClick = { onSelect(group) },
                    shape = RoundedCornerShape(24.dp),
                    label = { Text(group, Modifier.widthIn(max = 152.dp), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                )
            }
        }
        IconButton(onClick = onCreate) { Icon(Icons.Rounded.CreateNewFolder, "New folder") }
        if (selected != FavoriteFolders.ALL) {
            Box {
                var menu by remember(selected) { mutableStateOf(false) }
                IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "Manage folder") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem(text = { Text("Rename folder") }, onClick = {
                        menu = false
                        onRename()
                    })
                    DropdownMenuItem(text = { Text("Delete folder") }, onClick = {
                        menu = false
                        onDelete()
                    })
                }
            }
        }
    }
}

@Composable
internal fun FavoriteReplyCard(
    message: MessageV2,
    platform: String,
    group: String?,
    groups: List<String>,
    loadPreview: suspend (MessageV2) -> FavoritePreview?,
    detailOpen: Boolean = false,
    onOpen: () -> Unit,
    onHighlight: () -> Unit,
    onTools: () -> Unit,
    onCopy: (Boolean) -> Unit,
    onRemove: () -> Unit,
    onAssign: (String?) -> Unit,
    onCreate: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val date = remember(message.createdAt) { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(message.createdAt * 1000L)) }
    Card(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth().testTag("favorite_reply_${message.id}"),
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.24f)),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerLow)
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(platform, style = MaterialTheme.typography.titleSmall, color = colors.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (group == null) date else "$date · $group", style = MaterialTheme.typography.labelSmall, color = colors.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = onRemove) { Icon(Icons.Rounded.Star, stringResource(R.string.unfavorite), tint = colors.primary) }
            }
            key(detailOpen) { FavoriteCardPreview(message, loadPreview) }
            HorizontalDivider(Modifier.padding(top = 12.dp), color = colors.primary.copy(alpha = .15f))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onHighlight) { Icon(Icons.Rounded.Highlight, stringResource(R.string.response_highlight), tint = colors.primary) }
                IconButton(onClick = onTools) { Icon(Icons.Rounded.Build, "Highlight tools", tint = colors.primary) }
                FavoriteCopyButton(onCopy)
                FavoriteFolderButton(groups, group, onAssign, onCreate)
            }
        }
    }
}

@Composable
private fun FavoriteFolderButton(groups: List<String>, current: String?, onAssign: (String?) -> Unit, onCreate: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.Folder, "Assign to folder", tint = MaterialTheme.colorScheme.primary) }
        DropdownMenu(menu, { menu = false }) {
            (listOf<String?>(null) + groups.filterNot { it == FavoriteFolders.ALL }).forEach { group ->
                DropdownMenuItem(
                    text = { Text(group ?: "No folder") },
                    trailingIcon = { if (group == current) Icon(Icons.Rounded.Check, null) },
                    onClick = {
                        menu = false
                        onAssign(group)
                    }
                )
            }
            DropdownMenuItem(text = { Text("New folder") }, onClick = {
                menu = false
                onCreate()
            })
        }
    }
}

@Composable
private fun FavoriteFolderDialog(original: String?, groups: List<String>, dismiss: () -> Unit, commit: (String) -> Unit) {
    var name by rememberSaveable(original) { mutableStateOf(original.orEmpty()) }
    val valid = FavoriteFolders.validName(name, groups, original)
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(if (original == null) "New folder" else "Rename folder") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Folder name") },
                singleLine = true,
                isError = !valid && name.isNotBlank() && name != original,
                supportingText = { if (!valid && name.isNotBlank() && name != original) Text("Choose a unique name.") }
            )
        },
        confirmButton = { TextButton(enabled = valid, onClick = { commit(name.trim()) }) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.cancel)) } }
    )
}
