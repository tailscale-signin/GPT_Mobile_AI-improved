package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.conversation.ResponseHighlightStore
import dev.chungjungsoo.gptmobile.data.conversation.ResponseMark
import dev.chungjungsoo.gptmobile.data.conversation.editSelection
import dev.chungjungsoo.gptmobile.data.conversation.paintSelection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The lead source and final answer can have the same database ID. Keep their annotations independent. */
internal fun retainedHighlightIdentity(messageId: Int, synthesis: String, profile: String, attempt: String): String =
    "combined-source:$messageId:${dev.chungjungsoo.gptmobile.data.conversation.responsePageKey(synthesis, profile, attempt)}"

internal val LocalHighlightBlock = staticCompositionLocalOf { -1 }

internal data class HighlightSelection(
    val key: String,
    val legacyKey: String,
    val text: String,
    val start: Int,
    val end: Int,
    val block: Int = -1,
    val previousKey: String? = null
) {
    fun overlaps(mark: ResponseMark): Boolean =
        (mark.block == -1 || mark.block == block) &&
            (mark.page == key || mark.page == legacyKey || mark.page == previousKey) &&
            mark.start < end &&
            mark.end > start &&
            mark.matches(mark.page, text)

    fun coveringMark(marks: List<ResponseMark>): ResponseMark? =
        marks.singleOrNull(::overlaps)?.takeIf { it.start <= start && it.end >= end }

    fun replace(current: List<ResponseMark>, ink: ResponseMark?): List<ResponseMark> {
        // Reapplying unchanged ink to one word must not split a passage or migrate its key.
        if (ink != null) {
            val saved = coveringMark(current)
            if (saved != null && saved.color == ink.color && saved.label == ink.label && saved.opacity == ink.opacity && saved.invert == ink.invert) return current
        }
        val (otherBlocks, active) = current.partition { it.block >= 0 && it.block != block }
        val normalized = active.map { if (it.page == legacyKey || it.page == previousKey) it.copy(page = key, block = block) else it }
        return otherBlocks + if (ink == null) {
            normalized.editSelection(key, text, start, end, true)
        } else {
            normalized.paintSelection(key, text, start, end, ink.color, ink.label, ink.opacity, block, ink.invert)
        }
    }
}

/** Reopening a stroke should keep its pen only if every selected passage shares it. */
internal fun List<HighlightSelection>.sharedInk(marks: List<ResponseMark>): ResponseMark? {
    val first = firstOrNull()?.coveringMark(marks) ?: return null
    for (i in 1 until size) {
        val mark = this[i].coveringMark(marks) ?: return null
        if (mark.color != first.color || mark.label != first.label || mark.opacity != first.opacity || mark.invert != first.invert) return null
    }
    return first
}

/** Transform the complete gesture before a single save so undo also covers every paragraph. */
internal fun List<HighlightSelection>.replacePassage(current: List<ResponseMark>, ink: ResponseMark?): List<ResponseMark> =
    fold(current) { marks, range -> range.replace(marks, ink) }

internal data class HighlightRequest(
    val entries: List<HighlightEntry>,
    val before: List<ResponseMark>,
    val index: Int,
    val list: Boolean,
    val selection: List<HighlightSelection> = emptyList()
) {
    fun saved(result: List<ResponseMark>, erased: List<ResponseMark> = emptyList()): List<ResponseMark> {
        if (selection.isNotEmpty()) return selection.replacePassage(before, result.single())
        // Match removals against the original marks. A staged colour can now match
        // the erased group without belonging to it. Keep file order and unloaded pages.
        val removed = erased.toSet()
        val replacements = entries.map { it.mark }.zip(result).toMap()
        return before.mapNotNull { if (it in removed) null else replacements[it] ?: it }
    }
}

internal class ResponseHighlights(val readOnly: Boolean, private val overlay: HighlightIsolation? = null) {
    val owner = Any()
    var selectionOwner by mutableStateOf<Any?>(null)
    var requestedBlock by mutableStateOf<Int?>(null)
    var requestedMarks by mutableStateOf(emptyList<ResponseMark>())
        private set
    var otherPassage: (ResponseMark) -> String = { it.label }
    var previewTap: ((Int) -> Unit)? = null
    var marks by mutableStateOf(emptyList<ResponseMark>())
    val pages = mutableStateListOf<HighlightPage>()

    // Pinning lasts for this editing session only, including temporary replies.
    var keepOpen by mutableStateOf(false)
    private var selecting by mutableStateOf(false)
    var editing: Boolean
        get() = selecting
        set(value) {
            if (value) {
                if (readOnly || overlay?.color != null) return
                cancelJump()
                overlay?.focusEditor(this)
            } else {
                overlay?.releaseEditor(this)
                selectionOwner = null
                keepOpen = false
            }
            selecting = value
        }
    var saving by mutableStateOf(false)
    var error by mutableStateOf<Int?>(null)
    var store by mutableStateOf<ResponseHighlightStore?>(null)
    var sheet by mutableStateOf<HighlightRequest?>(null)

    // The palette keeps its selection, so a passage can be recoloured or inverted after the first tap.
    var apply: (List<ResponseMark>, Int) -> Unit = { _, _ -> }

    // Done in the options sheet also ends the selection.
    var commit: (List<ResponseMark>, Int) -> Unit = { _, _ -> }

    fun finishSelection() {
        if (keepOpen) selectionOwner = null else editing = false
    }

    fun open(mark: ResponseMark? = null, showList: Boolean = false) {
        if (saving || readOnly) return
        val rendered = pages.sortedBy { it.placement?.origin?.y ?: Float.MAX_VALUE }.flatMap { page ->
            page.marks.sortedBy { it.start }.map { HighlightEntry(it, page.text.substring(it.start, it.end)) }
        }.distinctBy { it.mark }
        val known = rendered.mapTo(mutableSetOf()) { it.mark }
        // Off-screen document sections are placeholders. They still participate in
        // scoped edits, navigation, counts and clear-all, without retaining excerpts.
        val deferred = marks.filterNot(known::contains).map { HighlightEntry(it, otherPassage(it)) }
        val entries = (rendered + deferred).sortedBy { it.mark.block }
        if (entries.isEmpty()) return
        cancelJump()
        overlay?.focusEditor(null)
        sheet = HighlightRequest(entries, marks, entries.indexOfFirst { it.mark == mark }.coerceAtLeast(0), showList)
    }

    fun dismiss(request: HighlightRequest): Boolean {
        if (sheet !== request) return false
        sheet = null
        return true
    }

    private var activeJump: Job? = null

    fun cancelJump() {
        activeJump?.cancel()
    }

    suspend fun jump(targets: List<ResponseMark>): Boolean = coroutineScope {
        if (targets.isEmpty()) return@coroutineScope false
        // Cancel just the previous navigation, never the reader's composition scope.
        val request = coroutineContext.job
        val previous = activeJump
        activeJump = request
        previous?.cancel()
        try {
            requestedMarks = targets
            revealTargets(targets)
        } finally {
            // The old coroutine may finish after its replacement has requested a block.
            if (activeJump === request) {
                activeJump = null
                requestedMarks = emptyList()
                requestedBlock = null
            }
        }
    }

    private suspend fun revealTargets(targets: List<ResponseMark>): Boolean {
        val wanted = targets.toSet()
        val sections = targets.map { it.block }.distinct().sorted()
        fun matchingPage(section: Int?) =
            pages.sortedBy { it.placement?.origin?.y ?: Float.MAX_VALUE }.firstNotNullOfOrNull { page ->
                if (page.placement == null) return@firstNotNullOfOrNull null
                page.fragments.firstOrNull { it.mark in wanted && (section == null || it.mark.block == section) }?.let { page to it }
            }
        // One bounded wait for the entire jump. An obsolete first mark must
        // not hide a later passage of the same colour in another section.
        return withTimeoutOrNull(5_000L) {
            // Share the deadline across stale hints, leaving time for the final
            // layout and bringIntoView. A single target can use the full timeout.
            val perSection = minOf(1_500L, 4_000L / sections.size)
            for ((index, section) in sections.withIndex()) {
                val block = section.takeIf { it >= 0 }
                requestedBlock = block
                val wait = if (index == sections.lastIndex) 5_000L else perSection
                val (page, fragment) = withTimeoutOrNull(wait) {
                    snapshotFlow { matchingPage(block) }.first { it != null }
                } ?: matchingPage(null) ?: continue
                page.reveal(fragment.mark)
                // A clipped, non-scrollable ancestor may ignore bringIntoView. Wait for placement
                // after a real scroll and require the same visible glyphs as the isolation mask.
                val visible = withTimeoutOrNull(minOf(wait, 500L)) {
                    snapshotFlow {
                        pages.any { candidate ->
                            candidate.fragments.any { it.mark in wanted && candidate.isVisible(it) }
                        }
                    }.first { it }
                }
                if (visible == true) return@withTimeoutOrNull true
            }
            false
        } ?: false
    }

    fun create(selection: List<HighlightSelection>) {
        if (saving || readOnly || selection.isEmpty()) return
        val first = selection.first()
        if (selection.any { !ResponseMark(it.key, it.start, it.end).matches(it.key, it.text) }) return
        val mark = selection.sharedInk(marks)?.copy(
            page = first.key,
            start = first.start,
            end = first.end,
            block = first.block
        ) ?: ResponseMark(first.key, first.start, first.end, block = first.block)
        val entry = HighlightEntry(mark, selection.joinToString("\n") { it.text.substring(it.start, it.end) })
        sheet = HighlightRequest(listOf(entry), marks, 0, list = false, selection = selection)
    }
}

@Composable
internal fun rememberResponseHighlights(
    identity: Any,
    chatId: Int?,
    enabled: Boolean,
    readOnly: Boolean,
    startHighlight: Boolean,
    initialColor: Int?,
    runId: String? = null,
    editIndex: Int? = null
): ResponseHighlights {
    val overlay = LocalHighlightIsolation.current
    val state = remember(identity, runId, editIndex, chatId, enabled, readOnly, overlay) { ResponseHighlights(readOnly, overlay) }
    // Replacing a revision in the same host ends its isolation. Scrolling a
    // lazy row off screen must leave matching passages in other rows visible.
    var owner by remember(overlay) { mutableStateOf(state.owner) }
    DisposableEffect(state) {
        if (owner !== state.owner) {
            overlay?.revoke(owner)
            owner = state.owner
        }
        onDispose { overlay?.releaseEditor(state) }
    }
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    // A pending undo belongs to the visible reply, even when a retry reuses this composition.
    val undoScope = key(state) { rememberCoroutineScope() }
    state.otherPassage = {
        if (it.block >= 0) context.getString(R.string.highlight_saved_section, it.block + 1) else context.getString(R.string.highlight_saved_passage, it.label)
    }
    LaunchedEffect(state) {
        if (!enabled) return@LaunchedEffect
        if (chatId == null) {
            state.editing = startHighlight && !readOnly
            return@LaunchedEffect
        }
        try {
            val store = withContext(Dispatchers.IO) {
                ResponseHighlightStore.forResponse(context.noBackupFilesDir, chatId, identity.toString(), runId, editIndex = editIndex)
            }
            store.changes.collect {
                // Both the chat and its favourite can be open. A stale editor must
                // reload the winning change even if the notification arrived mid-save.
                var loaded: List<ResponseMark>
                var version: Long
                do {
                    if (state.saving) snapshotFlow { state.saving }.first { !it }
                    version = store.changes.value
                    loaded = withContext(Dispatchers.IO) { store.load() }
                } while (state.saving || version != store.changes.value)
                if (state.store == null) state.editing = startHighlight && initialColor == null && !readOnly
                if (state.marks != loaded) {
                    state.cancelJump()
                    state.sheet = null
                    if (loaded.none { it.color == overlay?.color }) overlay?.revoke(state.owner)
                }
                state.store = store
                state.marks = loaded
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A deleted or newly private chat revokes every open store.
            undoScope.cancel()
            state.cancelJump()
            state.store = null
            state.sheet = null
            state.editing = false
            state.marks = emptyList()
            state.requestedBlock = null
            overlay?.revoke(state.owner)
            state.error = R.string.response_highlights_load_failed
        }
    }
    if (enabled && !readOnly && chatId != null && initialColor != null) {
        LaunchedEffect(state, initialColor) {
            snapshotFlow { state.store != null || state.error != null }.first { it }
            val opening = state.marks.filter { it.color == initialColor }
            if (opening.isEmpty() || state.editing || state.sheet != null || overlay?.color != null) return@LaunchedEffect
            // A saved response can lose its layout after an edit or a renderer
            // change. Never leave a reader dimmed with no matching passage.
            val found = state.jump(opening)
            if (state.store == null || state.marks.none { it in opening }) return@LaunchedEffect
            if (found) {
                overlay?.enter(initialColor, state.owner)
            } else {
                overlay?.feedback?.showSnackbar(context.getString(R.string.highlight_scroll_to_find))
            }
        }
    }
    fun save(next: List<ResponseMark>, removed: Int, offerUndo: Boolean, finish: Boolean) {
        if (state.saving || readOnly || !enabled || (chatId != null && state.store == null)) return
        if (next.size > ResponseHighlightStore.MAX_MARKS) {
            state.error = R.string.response_highlights_limit
            return
        }
        val before = state.marks
        val adding = state.editing
        // Undo changes ink only. A delayed write must also leave a newer selection alone.
        val owner = state.selectionOwner
        fun finishIfCurrent() {
            if (adding && finish && state.selectionOwner === owner) state.finishSelection()
        }
        if (before == next) {
            finishIfCurrent()
            return
        }
        state.cancelJump()
        state.saving = true
        scope.launch {
            try {
                if (chatId != null) {
                    val store = checkNotNull(state.store)
                    withContext(Dispatchers.IO) {
                        check(chatRenderCacheRetentionAllowed())
                        store.save(before, next)
                    }
                }
                state.marks = next
                state.error = null
                finishIfCurrent()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                state.error = R.string.response_highlights_save_failed
                return@launch
            } finally {
                state.saving = false
            }
            if (offerUndo && overlay != null && overlay.color == null) {
                undoScope.launch {
                    val message = when {
                        removed == 1 -> context.getString(R.string.highlight_erased)
                        removed > 1 -> context.getString(R.string.highlights_erased, removed)
                        adding && state.keepOpen -> context.getString(R.string.highlighter_continue)
                        adding -> context.getString(R.string.highlighter_applied)
                        else -> context.getString(R.string.highlighter_updated)
                    }
                    overlay.feedback.currentSnackbarData?.dismiss()
                    val answer = overlay.feedback.showSnackbar(message, actionLabel = context.getString(R.string.highlight_undo), duration = androidx.compose.material3.SnackbarDuration.Short)
                    if (answer == SnackbarResult.ActionPerformed && state.marks == next) save(before, 0, offerUndo = false, finish = false)
                }
            }
        }
    }
    state.apply = { next, removed -> save(next, removed, offerUndo = true, finish = false) }
    state.commit = { next, removed -> save(next, removed, offerUndo = true, finish = true) }
    return state
}

@Composable
internal fun HighlightSheetForReply(state: ResponseHighlights) {
    val scope = key(state) { rememberCoroutineScope() }
    val feedback = LocalHighlightIsolation.current?.feedback
    val context = LocalContext.current.applicationContext
    val request = state.sheet ?: return
    HighlightEditorSheet(
        retainPalette = state.store != null,
        entries = request.entries,
        initialIndex = request.index,
        isNew = request.selection.isNotEmpty(),
        showList = request.list,
        onDismiss = { state.dismiss(request) },
        onSave = { edits, erased ->
            if (state.dismiss(request) && state.marks == request.before) {
                state.commit(request.saved(edits, erased), erased.size)
            }
        },
        onJump = { mark ->
            if (state.dismiss(request) && state.marks == request.before) {
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    if (!state.jump(listOf(mark))) feedback?.showSnackbar(context.getString(R.string.highlight_scroll_to_find))
                }
            }
        }
    )
}
