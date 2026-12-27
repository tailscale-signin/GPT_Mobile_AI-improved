package dev.chungjungsoo.gptmobile.presentation.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CollectionsBookmark
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Highlight
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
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
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.FavoriteFolders
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog as AlertDialog
import dev.chungjungsoo.gptmobile.presentation.common.FadingDialog as Dialog
import dev.chungjungsoo.gptmobile.presentation.common.FadingDropdownMenu as DropdownMenu
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.ui.chat.HighlightIsolationHost
import dev.chungjungsoo.gptmobile.util.getPlatformName
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
                shape = CircleShape,
                colors = OutlinedTextFieldDefaults.colors(
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .4f),
                    focusedBorderColor = MaterialTheme.colorScheme.primary
                ),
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
private data class FavoriteDetail(val request: MessageV2, val reply: FavoritePreview, val action: FavoriteAction, val isolationColor: Int?)

@Composable
internal fun FavoritesTab(model: HomeViewModel, profiles: List<PlatformV2>, onChat: (ChatRoomV2, Int?) -> Unit) {
    val state by model.favoriteState.collectAsStateWithLifecycle()
    val settings by model.featureSettings.collectAsStateWithLifecycle()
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
    val messages = state.page.messages
    val highlights = rememberFavoriteHighlights(messages, model::loadFavoritePreview)
    val palette = favoritePalette(messages.flatMap { highlights[it.id]?.inks.orEmpty() })
    var filter by rememberSaveable(selected, query, state.pageNumber) { mutableStateOf<Int?>(null) }
    val (filtered, activeFilter, checkingInk) = favoriteInkResults(messages, highlights, filter)
    val paged = state.pageNumber > 1 || state.page.next != null
    val pageReady = !state.loading && state.selection != null && state.error == null
    if (pageReady && filter != null && activeFilter == null) {
        SideEffect { filter = null }
    }
    LaunchedEffect(selected, query, state.pageNumber, filter) {
        pending?.cancel()
        listState.scrollToItem(0)
    }

    fun act(message: MessageV2, action: FavoriteAction, color: Int? = null) {
        pending?.cancel()
        pending = scope.launch {
            val full = model.openFavorite(message) ?: return@launch
            if (!full.isCurrentFavorite(message, model.favoriteState.value.page.messages)) return@launch
            when (action) {
                FavoriteAction.COPY_TEXT, FavoriteAction.COPY_MARKDOWN -> {
                    val github = message.chatId in settings.conversationGitHub
                    val presentation = withContext(Dispatchers.Default) { full.message.favoritePresentation(github) }
                    if (full.isCurrentFavorite(message, model.favoriteState.value.page.messages)) {
                        copyFavorite(context, presentation, full.voiceDetails, action == FavoriteAction.COPY_MARKDOWN)
                    }
                }
                else -> detail = FavoriteDetail(message, full, action, color?.takeIf { full.persistHighlights })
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
                if (state.error == null) {
                    item(key = "palette") {
                        if (checkingInk) LinearProgressIndicator(Modifier.fillMaxWidth().testTag("favorite_ink_loading"))
                        FavoritePaletteHeader(
                            count = filtered.size,
                            page = state.pageNumber.takeIf { paged },
                            inks = palette,
                            filter = activeFilter,
                            onFilter = { filter = it }
                        )
                    }
                }
                if (state.error != null) {
                    item {
                        Column(Modifier.fillParentMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(state.error.orEmpty(), color = MaterialTheme.colorScheme.error)
                            TextButton(onClick = model::retryFavoritePage) { Text(stringResource(R.string.retry)) }
                        }
                    }
                } else if (messages.isEmpty()) {
                    item {
                        FavoriteEmptyState(query, selected, paged)
                    }
                }
                items(filtered, key = { it.id }) { message ->
                    FavoriteReplyCard(
                        message = message,
                        platform = profiles.getPlatformName(message.platformType.orEmpty()),
                        group = assignments[message.id],
                        groups = groups,
                        loadPreview = model::loadFavoritePreview,
                        settings = settings,
                        highlights = highlights[message.id] ?: FavoriteHighlights(),
                        filter = activeFilter,
                        onIsolate = { act(message, FavoriteAction.OPEN, it) },
                        onOpen = { act(message, FavoriteAction.OPEN) },
                        onHighlight = { act(message, FavoriteAction.HIGHLIGHT) },
                        onTools = { act(message, FavoriteAction.TOOLS) },
                        onCopy = { act(message, if (it) FavoriteAction.COPY_MARKDOWN else FavoriteAction.COPY_TEXT) },
                        onRemove = { removingId = message.id },
                        onAssign = { model.assignFavoriteMessageGroup(message.id, it) },
                        onCreate = { creatingFor = message.id }
                    )
                }
                if (paged) {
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
        if (!opened.reply.isCurrentFavorite(opened.request, messages)) {
            // Dispose the dialog and its tools stream immediately on deletion, retry or a privacy change.
            SideEffect { detail = null }
            return@let
        }
        val message = opened.reply.message
        val runId = message.effectiveRunId()
        val tools = if (opened.reply.persistHighlights && !runId.isNullOrBlank()) {
            remember(message.chatId, runId) { model.favoriteTools(message.chatId, runId) }.collectAsStateWithLifecycle(initialValue = emptyList()).value
        } else {
            emptyList()
        }
        Dialog(onDismissRequest = { detail = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            HighlightIsolationHost {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    Column(Modifier.systemBarsPadding()) {
                        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { detail = null }) { Icon(Icons.Rounded.Close, stringResource(R.string.close)) }
                            Text(profiles.getPlatformName(message.platformType.orEmpty()), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.primary)
                            FavoriteFolderButton(groups, assignments[message.id], { model.assignFavoriteMessageGroup(message.id, it) }, { creatingFor = message.id })
                            IconButton(onClick = {
                                model.getChatRoom(message.chatId) { room ->
                                    if (room != null && detail == opened && opened.reply.isCurrentFavorite(opened.request, model.favoriteState.value.page.messages)) {
                                        detail = null
                                        onChat(room, message.id)
                                    }
                                }
                            }) { Icon(Icons.Rounded.ChatBubbleOutline, "View in chat") }
                            IconButton(onClick = { removingId = message.id }) { Icon(Icons.Rounded.Star, stringResource(R.string.unfavorite)) }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .35f))
                        FavoriteReplyContent(
                            message = message,
                            persistent = opened.reply.persistHighlights,
                            settings = settings,
                            originalSource = opened.reply.originalSource,
                            voiceDetails = opened.reply.voiceDetails,
                            loadCombinedBlocks = model::favoriteDocumentBlocks,
                            tools = tools,
                            startHighlight = opened.action == FavoriteAction.HIGHLIGHT,
                            startTools = opened.action == FavoriteAction.TOOLS,
                            initialIsolationColor = opened.isolationColor
                        )
                    }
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
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Box(
            Modifier.size(72.dp).background(
                Brush.linearGradient(listOf(colors.primary.copy(alpha = .20f), colors.primary.copy(alpha = .04f))),
                CircleShape
            ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                when {
                    query.isNotBlank() -> Icons.Rounded.Search
                    folder == FavoriteFolders.ALL -> Icons.Rounded.CollectionsBookmark
                    else -> Icons.Rounded.FolderOpen
                },
                null,
                Modifier.size(32.dp)
            )
        }
        Text(message, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
    }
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
                    shape = CircleShape,
                    leadingIcon = if (group == selected) {
                        { Icon(if (group == FavoriteFolders.ALL) Icons.Rounded.Star else Icons.Rounded.FolderOpen, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onPrimary) }
                    } else {
                        null
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        labelColor = MaterialTheme.colorScheme.onSurfaceVariant
                    ),
                    border = null,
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
    settings: AppFeatureSettings = AppFeatureSettings(),
    highlights: FavoriteHighlights? = null,
    filter: Int? = null,
    onIsolate: ((Int) -> Unit)? = null,
    onOpen: () -> Unit,
    onHighlight: () -> Unit,
    onTools: () -> Unit,
    onCopy: (Boolean) -> Unit,
    onRemove: () -> Unit,
    onAssign: (String?) -> Unit,
    onCreate: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val info = highlights ?: rememberFavoriteHighlights(listOf(message), loadPreview)[message.id] ?: FavoriteHighlights()
    val activeInk = filter?.let { color -> info.inks.firstOrNull { it.color == color } }
    val github = message.chatId in settings.conversationGitHub
    val immediate = remember(message, github) { message.hasImmediateFavoriteText(github) }
    var actions by remember(message, github) { mutableStateOf(FavoriteActions(immediate, immediate)) }
    if (!immediate) {
        // Resolve ambiguous snippets against the same selected answer as the reader.
        LaunchedEffect(message, github) {
            val full = loadPreview(message) ?: return@LaunchedEffect
            actions = withContext(Dispatchers.Default) {
                full.message.favoritePresentation(github).actions(full.voiceDetails, full.originalSource)
            }
        }
    }
    val date = remember(message.createdAt) { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(message.createdAt * 1000L)) }
    Card(
        onClick = {
            if (activeInk != null && onIsolate != null) onIsolate(activeInk.color) else onOpen()
        },
        modifier = Modifier.fillMaxWidth().testTag("favorite_reply_${message.id}"),
        shape = RoundedCornerShape(24.dp),
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = .35f)),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerLow)
    ) {
        Column(
            Modifier.fillMaxWidth()
                .background(Brush.linearGradient(listOf(colors.primary.copy(alpha = .065f), Color.Transparent)))
                .padding(horizontal = 16.dp, vertical = 6.dp)
        ) {
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(36.dp).background(colors.primary.copy(alpha = .13f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.ChatBubbleOutline, null, Modifier.size(18.dp))
                }
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Text(platform, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (group == null) date else "$date  ·  $group", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = onRemove) { Icon(Icons.Rounded.Star, stringResource(R.string.unfavorite), tint = colors.primary) }
            }
            FavoriteCardPreview(message, info, onIsolate = onIsolate, settings = settings, load = loadPreview)
            FavoriteInkRow(message.id, info.inks, activeInk) { color -> onIsolate?.invoke(color) ?: onOpen() }
            HorizontalDivider(Modifier.padding(top = if (info.inks.isEmpty()) 14.dp else 2.dp), color = colors.outlineVariant.copy(alpha = .28f))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                if (actions.highlight) {
                    // Reserve the other touch targets before measuring the label.
                    BoxWithConstraints(Modifier.weight(1f, fill = false)) {
                        val label = stringResource(R.string.response_highlight)
                        if (maxWidth >= 48.dp + 80.dp * LocalDensity.current.fontScale) {
                            FilledTonalButton(onClick = onHighlight, contentPadding = PaddingValues(horizontal = 12.dp)) {
                                Icon(Icons.Rounded.Highlight, null, Modifier.size(18.dp))
                                Text(label, Modifier.padding(start = 6.dp), maxLines = 1)
                            }
                        } else {
                            FilledTonalIconButton(onClick = onHighlight) { Icon(Icons.Rounded.Highlight, label) }
                        }
                    }
                }
                IconButton(onClick = onTools) { Icon(Icons.Rounded.Build, stringResource(R.string.highlighter_tool_activity), tint = colors.primary) }
                if (actions.copy) FavoriteCopyButton(onCopy)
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
