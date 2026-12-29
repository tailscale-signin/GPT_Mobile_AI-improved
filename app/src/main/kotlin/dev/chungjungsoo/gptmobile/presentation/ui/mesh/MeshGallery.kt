package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material.icons.rounded.ViewInAr
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioUsage
import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord

internal enum class GallerySort(val label: String) { NEWEST("Newest first"), OLDEST("Oldest first"), NAME("Name A–Z") }

internal data class GalleryFilter(
    val shelf: MeshShelf = MeshShelf.ALL,
    val favourites: Boolean = false,
    val query: String = "",
    val sort: GallerySort = GallerySort.NEWEST
) {
    fun matches(records: List<MeshRecord>): List<MeshRecord> {
        val needle = query.trim()
        val result = records.filter {
            shelf.includes(it) &&
                (!favourites || it.favourite) &&
                (needle.isEmpty() || "${it.title} ${it.collection} ${it.extension}".contains(needle, ignoreCase = true))
        }
        return when (sort) {
            GallerySort.NEWEST -> result.sortedByDescending { it.created }
            GallerySort.OLDEST -> result.sortedBy { it.created }
            GallerySort.NAME -> result.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
        }
    }
}

internal fun List<MeshRecord>.galleryHero(lastOpened: String?): MeshRecord? {
    fun MeshRecord.ready() = phase == "done" && extension == "glb"
    return firstOrNull { it.id == lastOpened && it.ready() } ?: filter { it.ready() }.maxByOrNull { it.created }
}

/** Hoisted above detail and creation. Queries, thumbnails and scroll offsets never enter a saved state bundle. */
internal class MeshGalleryState {
    var lastOpened: String? = null
    val thumbnails by lazy { LruCache<String, GalleryThumbnail>(16) }
    val grid by lazy { LazyGridState() }
    var filter by mutableStateOf(GalleryFilter())
        private set
    var searching by mutableStateOf(false)
        private set
    var focusSearch = false

    fun select(value: GalleryFilter) {
        filter = value
        grid.requestScrollToItem(0)
    }

    fun toggleSearch() {
        searching = !searching
        focusSearch = searching
        select(filter.copy(query = ""))
    }

    fun close() {
        searching = false
        focusSearch = false
        select(GalleryFilter())
        thumbnails.evictAll()
    }
}

@Composable
internal fun TrackOpenedModel(gallery: MeshGalleryState, selected: MeshRecord?) {
    if (selected?.phase == "done" && selected.extension == "glb") {
        SideEffect { gallery.lastOpened = selected.id }
    }
    DisposableEffect(gallery) {
        onDispose { gallery.close() }
    }
}

@Composable
internal fun MeshGallery(
    session: MeshSession,
    records: List<MeshRecord>,
    onImport: () -> Unit,
    onSample: () -> Unit,
    modifier: Modifier = Modifier,
    state: MeshGalleryState = remember(session, session.privateMode) { MeshGalleryState() }
) {
    val filter = state.filter
    val visible = remember(records, filter) { filter.matches(records) }
    val hero = remember(records, state.lastOpened, filter, state.searching) {
        if (!state.searching && !filter.favourites && filter.shelf == MeshShelf.ALL) records.galleryHero(state.lastOpened) else null
    }
    val rows = remember(visible, hero) { if (hero == null) visible else visible.filterNot { it.id == hero.id } }
    Column(modifier) {
        if (state.searching) GallerySearch(state)
        LazyVerticalGrid(
            columns = GridCells.Adaptive(138.dp),
            state = state.grid,
            modifier = Modifier.fillMaxWidth().weight(1f).testTag("mesh.gallery"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item("library", span = { GridItemSpan(maxLineSpan) }) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Library", Modifier.testTag("mesh.library"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    if (records.isNotEmpty() && !session.privateMode) {
                        StudioUsage(records.map { it.id + it.file }, mesh = true)
                    }
                }
            }
            if (records.isEmpty()) {
                item("empty", span = { GridItemSpan(maxLineSpan) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (!session.historyReady && session.error == null) {
                            Text("Loading models…")
                        } else if (session.generationEnabled) {
                            MeshSampleCard(!session.busy, onSample)
                            Text("Open the sample or import a self-contained GLB to inspect its materials, lighting and geometry.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            Text("No saved models. Enable 3D Studio in Plugins & Tools to import a GLB or create a model.")
                        }
                    }
                }
            } else {
                if (hero != null) {
                    item("hero", span = { GridItemSpan(maxLineSpan) }) {
                        GalleryHero(hero, state, session)
                    }
                }
                item("tabs", span = { GridItemSpan(maxLineSpan) }) { GalleryTabs(state, records, session.privateMode) }
                if (visible.isEmpty()) {
                    item("no-matches", span = { GridItemSpan(maxLineSpan) }) {
                        Column {
                            Text("No matching assets.")
                            TextButton(onClick = { state.select(GalleryFilter()) }) { Text("Clear filters") }
                        }
                    }
                }
                items(rows, key = { it.id }, span = { GridItemSpan(if (it.file.isBlank()) maxLineSpan else 1) }) { row ->
                    if (row.file.isBlank()) MeshCard(row, session) else GalleryTile(row, state, session)
                }
                if (session.generationEnabled) {
                    item("sample", span = { GridItemSpan(maxLineSpan) }) {
                        TextButton(onClick = onSample, enabled = !session.busy, modifier = Modifier.testTag("mesh.sample")) { Text("Open sample") }
                    }
                }
            }
        }
        if (session.generationEnabled) GalleryActions(session, onImport)
    }
}

@Composable
private fun GallerySearch(state: MeshGalleryState) {
    val focus = remember { FocusRequester() }
    OutlinedTextField(
        value = state.filter.query,
        onValueChange = { state.select(state.filter.copy(query = it.take(180))) },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).focusRequester(focus).testTag("mesh.search.field"),
        shape = RoundedCornerShape(16.dp),
        label = { Text("Search models and collections", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        singleLine = true,
        trailingIcon = { IconButton(onClick = state::toggleSearch) { Icon(Icons.Rounded.Close, "Close search") } }
    )
    LaunchedEffect(state) {
        if (state.focusSearch) {
            state.focusSearch = false
            focus.requestFocus()
        }
    }
}

@Composable
private fun GalleryTabs(state: MeshGalleryState, records: List<MeshRecord>, privateMode: Boolean) {
    val filter = state.filter
    val colors = MaterialTheme.colorScheme
    val jobs = filter.shelf == MeshShelf.JOBS
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                @Composable
                fun Tab(text: String, selected: Boolean, tag: String, value: GalleryFilter) {
                    Box(
                        Modifier.heightIn(min = 48.dp).testTag(tag)
                            .selectable(selected, role = Role.Tab) { state.select(value) },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(text, Modifier.padding(vertical = 10.dp), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = if (selected) colors.primary else colors.onSurfaceVariant)
                        if (selected) Box(Modifier.align(Alignment.BottomCenter).width(36.dp).height(3.dp).background(colors.primary, CircleShape))
                    }
                }
                Tab("Recent", !filter.favourites && !jobs, "mesh.shelf.ALL", filter.copy(shelf = MeshShelf.ALL, favourites = false))
                Tab("Favourites", filter.favourites, "mesh.favourites", filter.copy(shelf = if (jobs) MeshShelf.ALL else filter.shelf, favourites = !filter.favourites))
                if (!privateMode) {
                    Tab("Jobs", jobs && !filter.favourites, "mesh.shelf.JOBS", filter.copy(shelf = MeshShelf.JOBS, favourites = false))
                }
            }
            GalleryMenu(state, records, privateMode)
        }
        HorizontalDivider(color = colors.outlineVariant)
        if (filter.shelf != MeshShelf.ALL && (!jobs || filter.favourites)) {
            TextButton(onClick = { state.select(filter.copy(shelf = MeshShelf.ALL)) }) {
                Text(filter.shelf.label)
                Icon(Icons.Rounded.Close, "Clear type filter", Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun GalleryMenu(state: MeshGalleryState, records: List<MeshRecord>, privateMode: Boolean) {
    var menu by remember { mutableStateOf(false) }
    val filter = state.filter
    Box {
        IconButton(onClick = { menu = true }, modifier = Modifier.testTag("mesh.sort")) {
            Icon(Icons.Rounded.SwapVert, "Sort and filter library", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            @Composable
            fun Option(label: String, selected: Boolean, tag: String, value: GalleryFilter) {
                DropdownMenuItem(
                    text = { Text(label) },
                    trailingIcon = { if (selected) Icon(Icons.Rounded.Check, "Selected") },
                    onClick = {
                        menu = false
                        state.select(value)
                    },
                    modifier = Modifier.testTag(tag)
                )
            }
            for (order in GallerySort.entries) {
                Option(order.label, order == filter.sort, "mesh.sort.${order.name}", filter.copy(sort = order))
            }
            if (!privateMode) {
                HorizontalDivider()
                for (category in MeshShelf.entries) {
                    val tag = if (category == MeshShelf.ALL || category == MeshShelf.JOBS) "mesh.type." else "mesh.shelf."
                    Option("${category.label} · ${records.count(category::includes)}", category == filter.shelf, tag + category.name, filter.copy(shelf = category))
                }
            }
        }
    }
}

@Composable
private fun GalleryHero(row: MeshRecord, state: MeshGalleryState, session: MeshSession) {
    val colors = MaterialTheme.colorScheme
    val image = galleryThumbnail(session.store, row, state.thumbnails)
    val shape = RoundedCornerShape(22.dp)
    val last = row.id == state.lastOpened
    val open = { session.show(id = row.id) }
    Box(
        Modifier.fillMaxWidth().clip(shape)
            .background(Brush.horizontalGradient(listOf(colors.primaryContainer, colors.surfaceContainerHigh, colors.secondaryContainer)))
            .border(1.dp, colors.outlineVariant, shape)
    ) {
        Canvas(Modifier.matchParentSize()) {
            val point = Offset(size.width * .8f, size.height * .5f)
            repeat(7) { drawCircle(colors.secondary.copy(alpha = .09f), (it + 1) * size.width * .075f, point, style = Stroke(1.dp.toPx())) }
        }
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1.18f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Icon(Icons.Rounded.History, null, Modifier.size(15.dp), tint = colors.onPrimaryContainer)
                    Text(if (last) "LAST OPENED" else "LATEST MODEL", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, letterSpacing = 1.sp, color = colors.onPrimaryContainer)
                }
                Text(row.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis, color = colors.onPrimaryContainer)
                Text(row.galleryCaption(image), style = MaterialTheme.typography.bodyMedium, color = colors.onPrimaryContainer)
                Button(onClick = open, enabled = !session.busy, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp), modifier = Modifier.testTag("mesh.hero.open")) {
                    Text("Open model", fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(5.dp))
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(16.dp))
                }
            }
            Box(Modifier.weight(1f).heightIn(max = 180.dp).aspectRatio(1f).clickable(enabled = !session.busy, onClickLabel = "Open ${row.title}", onClick = open), contentAlignment = Alignment.Center) {
                GalleryImage(row, image)
            }
        }
        Box(Modifier.align(Alignment.TopEnd)) { GalleryFavourite(row, session) }
    }
}

private fun MeshRecord.galleryCaption(image: GalleryThumbnail?): String {
    val format = extension.uppercase()
    val count = image?.triangles ?: return "$format · $status"
    val faces = if (count % 1000 == 0) "${count / 1000}K" else count.toString()
    return "$format · $faces faces"
}

@Composable
private fun GalleryImage(row: MeshRecord, preview: GalleryThumbnail?) {
    if (preview != null) {
        Image(preview.image, null, Modifier.fillMaxSize())
    } else {
        val icon = when {
            row.extension == "glb" -> Icons.Rounded.ViewInAr
            MeshShelf.RENDERS.includes(row) -> Icons.Rounded.PhotoCamera
            else -> Icons.Rounded.Layers
        }
        Icon(icon, null, Modifier.size(44.dp))
    }
}

@Composable
private fun GalleryFavourite(row: MeshRecord, session: MeshSession) {
    IconToggleButton(
        checked = row.favourite,
        onCheckedChange = { session.update(row, favourite = it) },
        enabled = !session.busy,
        modifier = Modifier.testTag("mesh.favourite.${row.id}")
    ) {
        val colors = MaterialTheme.colorScheme
        Icon(
            if (row.favourite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            "Favourite ${row.title}",
            Modifier.background(colors.surface.copy(alpha = .9f), CircleShape).padding(5.dp).size(19.dp),
            tint = if (row.favourite) colors.primary else colors.onSurface
        )
    }
}

@Composable
private fun GalleryTile(row: MeshRecord, state: MeshGalleryState, session: MeshSession) {
    val image = galleryThumbnail(session.store, row, state.thumbnails)
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)
    Column(
        Modifier.testTag("mesh.asset").clickable(enabled = !session.busy) { session.show(id = row.id) },
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1.22f).clip(shape)
                .background(Brush.radialGradient(listOf(colors.secondaryContainer, colors.surfaceContainerHigh)))
                .border(1.dp, colors.outlineVariant, shape),
            contentAlignment = Alignment.Center
        ) {
            Box(Modifier.fillMaxSize().padding(7.dp), contentAlignment = Alignment.Center) { GalleryImage(row, image) }
            Box(Modifier.align(Alignment.TopEnd)) { GalleryFavourite(row, session) }
        }
        Text(row.title, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(listOf(row.galleryCaption(image), row.collection).filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun GalleryActions(session: MeshSession, onImport: () -> Unit) {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    // Keep both actions pinned, with room to scroll wrapped labels at extreme font scales.
    Row(
        Modifier.fillMaxWidth().heightIn(max = 112.dp).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val shape = RoundedCornerShape(16.dp)
        val padding = PaddingValues(horizontal = 10.dp, vertical = 12.dp)
        FilledTonalButton(onClick = onImport, enabled = !session.busy, modifier = Modifier.weight(1f).heightIn(min = 52.dp).testTag("mesh.import"), shape = shape, contentPadding = padding) {
            Icon(Icons.Rounded.Upload, null, Modifier.size(19.dp))
            Spacer(Modifier.width(6.dp))
            Text("Import GLB", fontWeight = FontWeight.Bold)
        }
        if (!session.privateMode) {
            Button(onClick = session::openCreation, enabled = !session.busy, modifier = Modifier.weight(1.1f).heightIn(min = 52.dp).testTag("mesh.create"), shape = shape, contentPadding = padding) {
                Icon(Icons.Rounded.Add, null, Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text("Create", fontWeight = FontWeight.Bold)
            }
        }
    }
}
