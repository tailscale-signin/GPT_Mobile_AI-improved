package dev.chungjungsoo.gptmobile.data.conversation

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Base64
import java.util.WeakHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** UTF-16 offsets into exactly one rendered page. No excerpts or model output are persisted. */
internal data class ResponseMark(
    val page: String,
    val start: Int,
    val end: Int,
    val color: Int = 0xFFFFD600.toInt(),
    val label: String = "Yellow",
    // Keep opacity out of the colour key so two strengths of the same ink isolate together.
    val opacity: Int = 100,
    // Virtualized document block used for navigation. Older and non-paged marks have no hint.
    val block: Int = -1,
    val invert: Boolean = false
) {
    fun matches(key: String, text: String): Boolean =
        page == key && start < end && text.isBoundary(start) && text.isBoundary(end)

    private fun String.isBoundary(offset: Int): Boolean =
        offset in 0..length && (offset == 0 || offset == length || !this[offset].isLowSurrogate() || !this[offset - 1].isHighSurrogate())
}

internal fun responsePageKey(document: String, page: String, text: String): String =
    digest("${document.length}:$document${page.length}:$page$text")

private fun digest(value: String): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(value.toByteArray()))

/** Union or subtract a selection. Erasing inside a highlight preserves both unselected ends. */
internal fun List<ResponseMark>.editSelection(page: String, text: String, anchor: Int, focus: Int, erase: Boolean): List<ResponseMark> {
    val selected = ResponseMark(page, minOf(anchor, focus), maxOf(anchor, focus))
    if (!selected.matches(page, text)) return this
    val others = filter { it.page != page }
    val current = filter { it.matches(page, text) }
    val remaining = current.flatMap { mark ->
        buildList {
            if (mark.start < selected.start) add(mark.copy(end = minOf(mark.end, selected.start)))
            if (mark.end > selected.end) add(mark.copy(start = maxOf(mark.start, selected.end)))
        }
    }
    if (erase) return others + remaining
    return others + buildList<ResponseMark> {
        (remaining + selected).sortedBy { it.start }.forEach { mark ->
            val previous = lastOrNull()
            if (previous != null &&
                previous.end == mark.start &&
                previous.color == mark.color &&
                previous.label == mark.label &&
                previous.opacity == mark.opacity &&
                previous.invert == mark.invert &&
                previous.block == mark.block
            ) {
                this[lastIndex] = previous.copy(end = mark.end)
            } else {
                add(mark)
            }
        }
    }
}

/** Call on IO. Serialize replacement, stale-editor rejection and revocation for each open chat. */
internal class ResponseHighlightStore private constructor(
    private val root: File,
    private val chatId: Int,
    identity: String,
    legacyIdentity: String?,
    revisionOwner: String?,
    private val edits: File? = null,
    editIndex: Int = 0
) {
    constructor(root: File, chatId: Int, identity: String) : this(root, chatId, identity, null, null)

    private fun path(owner: String) = File(directory(root, chatId), digest(owner))

    private val edited = editIndex > 0
    private val file = if (edited) File(requireNotNull(edits), digest(editIndex.toString())) else path(identity)
    private val revision = revisionOwner?.let(::path)
    private val legacy = legacyIdentity?.takeUnless { it == identity || it == revisionOwner }?.let(::path)
    private val sharedOwner = !edited && (revision != null || identity.startsWith("message:") && identity.contains(":revision:"))
    private val signal = chatSignal(root, chatId)
    val changes: StateFlow<Long> get() = signal
    private var revoked = false

    init {
        require(chatId > 0 && identity.isNotBlank())
        synchronized(editors) { editors[this] = true }
    }

    // A cleared shared revision takes precedence over all old per-source files.
    private fun source() = file.takeIf { it.exists() } ?: revision?.takeIf { it.exists() } ?: legacy?.takeIf { it.exists() }

    /** Metadata only. Favourites must verify the full owner and privacy policy before load() may migrate anything. */
    fun hasSavedFile(): Boolean = synchronized(editors) {
        check(!revoked)
        // A snippet has no history, so a run with edits needs the full reply to resolve the selected version.
        if (!edited && edits?.isDirectory == true) return true
        (source()?.length() ?: 0L) > 2 * Int.SIZE_BYTES // Ignore an empty styled header.
    }

    fun load(): List<ResponseMark> = synchronized(editors) {
        check(!revoked)
        val source = source() ?: return emptyList()
        val marks = read(source)
        if (source == file || marks.isEmpty()) return marks
        // Only the first run can claim an older slot. Leave an empty header so a retry
        // reusing that slot cannot pick up a second, stale per-source copy.
        Files.move(source.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
        if (revision != null) replace(emptyList(), revision)
        signal.value++
        marks
    }

    fun save(previous: List<ResponseMark>, next: List<ResponseMark>) {
        synchronized(editors) {
            require(next.size <= MAX_MARKS)
            next.forEach(::validate)
            check(load() == previous)
            if (previous == next) return
            if (next.isEmpty() && !sharedOwner) {
                Files.deleteIfExists(file.toPath())
                if (edited) edits?.delete() // Only succeeds once the last edited version has been cleared.
            } else {
                // An explicitly cleared shared owner needs an empty header even if it
                // never migrated an old file. Other source identities may still have one.
                if (next.isEmpty() && revision != null && !revision.exists()) replace(emptyList(), revision)
                replace(next)
            }
            signal.value++
        }
    }

    private fun replace(next: List<ResponseMark>, target: File = file) {
        val parent = requireNotNull(target.parentFile)
        check(parent.isDirectory || parent.mkdirs())
        val pending = File.createTempFile("mark", ".tmp", parent)
        try {
            FileOutputStream(pending).use { stream ->
                val output = DataOutputStream(stream.buffered())
                val inverted = next.any { it.invert }
                output.writeInt(if (inverted) INK_HEADER else STYLED_HEADER)
                output.writeInt(next.size)
                next.forEach {
                    output.writeUTF(it.page)
                    output.writeInt(it.start)
                    output.writeInt(it.end)
                    output.writeInt(it.color)
                    output.writeUTF(it.label)
                    output.writeByte(it.opacity)
                    output.writeInt(it.block)
                    if (inverted) output.writeBoolean(it.invert)
                }
                output.flush()
                stream.fd.sync()
            }
            Files.move(pending.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            pending.delete()
        }
    }

    companion object {
        private fun read(source: File): List<ResponseMark> =
            DataInputStream(source.inputStream().buffered()).use { input ->
                // Original files use a positive count for yellow and a negative count for labelled ink.
                val header = input.readInt()
                val styled = header == STYLED_HEADER || header == INK_HEADER
                val colored = styled || header < 0
                val count = when {
                    styled -> input.readInt()
                    colored -> -header
                    else -> header
                }
                require(count in (if (styled) 0 else 1)..MAX_MARKS)
                List(count) {
                    ResponseMark(
                        input.readUTF(),
                        input.readInt(),
                        input.readInt(),
                        if (colored) input.readInt() or 0xFF000000.toInt() else 0xFFFFD600.toInt(),
                        if (colored) input.readUTF() else "Yellow",
                        if (styled) input.readUnsignedByte() else 48,
                        if (styled) input.readInt() else -1,
                        header == INK_HEADER && input.readBoolean()
                    ).also { validate(it) }
                }.also { require(input.read() == -1) }
            }

        private fun validate(mark: ResponseMark) {
            require(mark.page.length == 43 && mark.start >= 0 && mark.end > mark.start)
            require(mark.block >= -1)
            require(mark.opacity in 15..100 && mark.color ushr 24 == 255)
        }

        fun validateFile(file: File) {
            read(file)
        }

        fun notifyRestored(root: File, chatId: Int) = synchronized(editors) {
            chatSignal(root, chatId).value++
        }

        const val MAX_MARKS = 256
        private const val INK_HEADER = 0x52484C33
        private const val STYLED_HEADER = 0x52484C32 // RHL2, outside both previous count ranges
        private val editors = WeakHashMap<ResponseHighlightStore, Boolean>()

        // A collector can outlive a store. Weak keys keep only observed chats live.
        // Registration takes no file lock and is safe from a Compose caller.
        private val signals = WeakHashMap<MutableStateFlow<Long>, File>()

        private fun directory(root: File, chatId: Int) = File(root, "response-highlights-v1/$chatId")

        private fun chatSignal(root: File, chatId: Int): MutableStateFlow<Long> = synchronized(signals) {
            val key = directory(root, chatId)
            signals.entries.firstOrNull { it.value == key }?.key ?: MutableStateFlow(0L).also { signals[it] = key }
        }

        fun changes(root: File, chatId: Int): StateFlow<Long> = chatSignal(root, chatId)

        fun forResponse(root: File, chatId: Int, identity: String, runId: String? = null, editIndex: Int? = null): ResponseHighlightStore {
            require(editIndex == null || editIndex >= 0)
            val revision = highlightOwner(identity)
            if (editIndex == null && runId.isNullOrBlank()) return ResponseHighlightStore(root, chatId, revision, identity, null)
            // A retry prepends the previous answer to history. Its run ID moves with it,
            // while -1 is reused and every historical revision index can change.
            val message = if (revision != identity) revision.substringBefore(":revision:") else "response:${identity.length}:$identity"
            val owner = if (runId.isNullOrBlank()) "$message:offline" else "$message:run:$runId"
            val edits = File(directory(root, chatId), digest("edits:$owner"))
            // An edit must never claim the original reply's run file or its old revision slot.
            if (editIndex != null && editIndex > 0) return ResponseHighlightStore(root, chatId, owner, null, null, edits, editIndex)
            return ResponseHighlightStore(root, chatId, owner, identity, revision, edits)
        }

        fun deleteChat(root: File, chatId: Int): Boolean = synchronized(editors) {
            editors.keys.filter { it.chatId == chatId && it.root == root }.forEach { it.revoked = true }
            val dir = directory(root, chatId)
            val deleted = !dir.exists() || dir.deleteRecursively()
            chatSignal(root, chatId).value++
            deleted
        }
    }
}

/** Message IDs are stable across chat and favourites. Platform and run IDs can contain colons. */
internal fun highlightOwner(identity: String): String {
    val parts = identity.split(':')
    if (parts.size < 4 || parts.first().toIntOrNull() == null) return identity
    val revision = if (parts.size == 4) parts.last() else parts[parts.lastIndex - 1]
    return if (revision.toIntOrNull() != null) "message:${parts.first()}:revision:$revision" else identity
}

internal fun List<ResponseMark>.paintSelection(
    page: String,
    text: String,
    start: Int,
    end: Int,
    color: Int,
    label: String,
    opacity: Int = 100,
    block: Int = -1,
    invert: Boolean = false
): List<ResponseMark> {
    require(block >= -1)
    val mark = ResponseMark(page, minOf(start, end), maxOf(start, end), color or 0xFF000000.toInt(), label.take(80), opacity.coerceIn(15, 100), block, invert)
    if (!mark.matches(page, text)) return this
    return editSelection(page, text, start, end, true) + mark
}
