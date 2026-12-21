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

/** UTF-16 offsets into exactly one rendered page. No excerpts or model output are persisted. */
internal data class ResponseMark(val page: String, val start: Int, val end: Int, val color: Int = 0xFFFFD600.toInt(), val label: String = "Yellow") {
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
    if (erase) {
        return others + current.flatMap { mark ->
            buildList {
                if (mark.start < selected.start) add(mark.copy(end = minOf(mark.end, selected.start)))
                if (mark.end > selected.end) add(mark.copy(start = maxOf(mark.start, selected.end)))
            }
        }
    }
    return others + buildList<ResponseMark> {
        (current + selected).sortedBy { it.start }.forEach { mark ->
            val previous = lastOrNull()
            if (previous != null && previous.end >= mark.start) {
                this[lastIndex] = previous.copy(end = maxOf(previous.end, mark.end))
            } else {
                add(mark)
            }
        }
    }
}

/** Call on IO. Serialize replacement, stale-editor rejection and revocation for each open chat. */
internal class ResponseHighlightStore(private val root: File, private val chatId: Int, identity: String) {
    private val file = File(directory(root, chatId), digest(identity))
    private var revoked = false

    init {
        require(chatId > 0 && identity.isNotBlank())
        synchronized(editors) { editors[this] = true }
    }

    fun load(): List<ResponseMark> = synchronized(editors) {
        check(!revoked)
        if (!file.exists()) return emptyList()
        DataInputStream(file.inputStream().buffered()).use { input ->
            val header = input.readInt()
            val colored = header < 0
            val count = if (colored) -header else header
            require(count in 1..MAX_MARKS)
            List(count) {
                val mark = ResponseMark(
                    input.readUTF(),
                    input.readInt(),
                    input.readInt(),
                    if (colored) input.readInt() else 0xFFFFD600.toInt(),
                    if (colored) input.readUTF() else "Yellow"
                )
                require(mark.page.length == 43 && mark.start >= 0 && mark.end > mark.start)
                mark
            }.also { require(input.read() == -1) }
        }
    }

    fun save(previous: List<ResponseMark>, next: List<ResponseMark>) {
        synchronized(editors) {
            require(next.size <= MAX_MARKS)
            check(load() == previous)
            if (next.isEmpty()) {
                Files.deleteIfExists(file.toPath())
                return
            }
            val parent = requireNotNull(file.parentFile)
            check(parent.isDirectory || parent.mkdirs())
            val pending = File.createTempFile("mark", ".tmp", parent)
            try {
                FileOutputStream(pending).use { stream ->
                    val output = DataOutputStream(stream.buffered())
                    output.writeInt(-next.size)
                    next.forEach {
                        output.writeUTF(it.page)
                        output.writeInt(it.start)
                        output.writeInt(it.end)
                        output.writeInt(it.color)
                        output.writeUTF(it.label)
                    }
                    output.flush()
                    stream.fd.sync()
                }
                Files.move(pending.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                pending.delete()
            }
        }
    }

    companion object {
        const val MAX_MARKS = 256
        private val editors = WeakHashMap<ResponseHighlightStore, Boolean>()

        private fun directory(root: File, chatId: Int) = File(root, "response-highlights-v1/$chatId")

        fun deleteChat(root: File, chatId: Int): Boolean = synchronized(editors) {
            editors.keys.filter { it.chatId == chatId && it.root == root }.forEach { it.revoked = true }
            val dir = directory(root, chatId)
            !dir.exists() || dir.deleteRecursively()
        }
    }
}

/** Message IDs are stable across chat and favourites. Keep revisions separate. */
internal fun highlightOwner(identity: String): String {
    val parts = identity.split(':')
    return if (parts.size >= 4 && parts[0].toIntOrNull() != null) "message:" + parts[0] + ":revision:" + parts[3] else identity
}

internal fun List<ResponseMark>.paintSelection(page: String, text: String, start: Int, end: Int, color: Int, label: String): List<ResponseMark> {
    val mark = ResponseMark(page, minOf(start, end), maxOf(start, end), color, label.take(80))
    if (!mark.matches(page, text)) return this
    return editSelection(page, text, start, end, true) + mark
}
