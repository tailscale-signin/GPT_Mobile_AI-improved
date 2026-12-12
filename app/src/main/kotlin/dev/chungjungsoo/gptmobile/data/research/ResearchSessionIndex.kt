package dev.chungjungsoo.gptmobile.data.research

import android.util.AtomicFile
import android.util.JsonReader
import android.util.JsonToken
import java.io.File
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.PriorityQueue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** Bounded saved-session metadata; no source body or report content is loaded. */
data class ResearchArtifactMetadata(
    val runId: String,
    val chatId: Int,
    val taskMessageId: Int?,
    val rootWorkId: String,
    val authority: String,
    val title: String,
    val updatedAt: Long,
    val sourceVersion: String
)

data class ResearchArtifactCursor(val updatedAt: Long, val runId: String)
data class ResearchArtifactPage(val entries: List<ResearchArtifactMetadata> = emptyList(), val next: ResearchArtifactCursor? = null)

/** Small metadata sidecars select an authorized session before its evidence bodies are decoded. */
internal class ResearchSessionIndex(private val directory: File) {
    data class Entry(val file: File, val runId: String, val chatId: Int, val turnId: String, val authority: String, val complete: Boolean, val updatedAt: Long, val taskMessageId: Int? = null, val rootWorkId: String = "", val title: String = "", val sourceVersion: String = "", val taskChatId: Int = 0) {
        fun artifact() = ResearchArtifactMetadata(runId, chatId, taskMessageId, rootWorkId, authority, title, updatedAt, sourceVersion)
    }

    /** Seek by update time and stable run identity, retaining at most limit + 1 rows. */
    fun artifactPage(chatId: Int, before: ResearchArtifactCursor?, limit: Int): ResearchArtifactPage {
        require(chatId > 0 && limit in 1..24)
        require(before == null || before.runId.isNotBlank())
        if (!directory.isDirectory) return ResearchArtifactPage()
        val order = compareByDescending<Entry> { it.updatedAt }.thenBy { it.runId }
        val retained = PriorityQueue(limit + 1, order.reversed())
        java.nio.file.Files.newDirectoryStream(directory.toPath(), "*.json").use { files ->
            files.forEach { path ->
                val entry = metadata(path.toFile()) ?: return@forEach
                if (entry.chatId != chatId || before != null && (entry.updatedAt > before.updatedAt || entry.updatedAt == before.updatedAt && entry.runId <= before.runId)) return@forEach
                if (retained.size < limit + 1) {
                    retained.add(entry)
                } else if (order.compare(entry, retained.peek()) < 0) {
                    retained.poll()
                    retained.add(entry)
                }
            }
        }
        val selected = retained.sortedWith(order)
        val rows = selected.take(limit)
        return ResearchArtifactPage(rows.map { it.artifact() }, rows.lastOrNull()?.takeIf { selected.size > limit }?.let { ResearchArtifactCursor(it.updatedAt, it.runId) })
    }

    fun entries(chatId: Int? = null, turnIds: Set<String>? = null, authorities: Set<String>? = null): List<Entry> =
        directory.listFiles().orEmpty().asSequence().filter { it.extension == "json" }
            .mapNotNull(::metadata)
            .filter { (chatId == null || it.chatId == chatId) && (turnIds == null || it.turnId in turnIds) && (authorities == null || it.authority in authorities) }
            .sortedByDescending { it.updatedAt }.toList()

    fun metadata(file: File, verifyContent: Boolean = false): Entry? = ResearchAtomicFiles.locked(file) {
        runCatching {
            require(file.extension == "json" && file.length() in 1..512 * 1024)
            val sidecar = sidecar(file)
            val cached = if (sidecar.isFile && sidecar.length() in 1..8192) {
                runCatching {
                    val value = Json.parseToJsonElement(AtomicFile(sidecar).openRead().bufferedReader().use { it.readText() }).jsonObject
                    if (value.number("schema") != 2 || value["taskChatId"] == null || value.text("modified").toLongOrNull() != file.lastModified() || value.text("bytes").toLongOrNull() != file.length() || verifyContent && value.text("sourceVersion") != digest(file)) {
                        null
                    } else {
                        require(value.text("sourceVersion").matches(Regex("[a-f0-9]{64}")))
                        require(value.number("taskChatId") in setOf(0, value.number("chatId")))
                        Entry(file, value.text("runId"), value.number("chatId"), value.text("turnId"), value.text("authority"), value.text("complete") == "true", value.text("updatedAt").toLong(), value.number("taskMessageId").takeIf { it > 0 }, value.text("rootWorkId"), value.text("title").take(200), value.text("sourceVersion"), value.number("taskChatId"))
                    }
                }.getOrNull()
            } else {
                null
            }
            cached ?: scan(file).also(::write)
        }.getOrNull()
    }

    fun record(session: ResearchSession, file: File) = ResearchAtomicFiles.locked(file) {
        require(session.snapshot.taskChatId in setOf(0, session.chatId))
        write(Entry(file, session.runId, session.chatId, session.turnId, session.authority, session.snapshot.complete, session.snapshot.updatedAt, session.snapshot.originatingUserMessageId.takeIf { it > 0 }, session.snapshot.rootWorkId, session.snapshot.task.take(200), digest(file), session.snapshot.taskChatId))
    }
    fun remove(file: File) = ResearchAtomicFiles.locked(file) { AtomicFile(sidecar(file)).delete() }

    private fun scan(file: File): Entry {
        var runId = ""
        var chatId: Int? = null
        var turnId = ""
        var authority = "legacy"
        var complete = false
        var updatedAt = file.lastModified()
        var taskMessageId: Int? = null
        var taskChatId = 0
        var rootWorkId = ""
        var title = ""
        val digest = MessageDigest.getInstance("SHA-256")
        JsonReader(DigestInputStream(AtomicFile(file).openRead(), digest).bufferedReader()).use { reader ->
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "runId" -> runId = reader.nextString().also { require(it.length <= 512) }
                    "chatId" -> chatId = reader.nextInt()
                    "turnId" -> turnId = reader.nextString().also { require(it.length <= 512) }
                    "authority" -> authority = reader.nextString().also { require(it.length <= 4096) }
                    "snapshot" -> {
                        reader.beginObject()
                        while (reader.hasNext()) {
                            when (reader.nextName()) {
                                "complete" -> complete = reader.nextBoolean()
                                "updatedAt" -> updatedAt = reader.nextLong()
                                "originatingUserMessageId" -> taskMessageId = reader.nextInt().takeIf { it > 0 }
                                "taskChatId" -> taskChatId = reader.nextInt()
                                "rootWorkId" -> rootWorkId = reader.nextString().also { require(it.length <= 512) }
                                "task" -> title = reader.nextString().take(200)
                                else -> reader.skipValue()
                            }
                        }
                        reader.endObject()
                    }
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            require(reader.peek() == JsonToken.END_DOCUMENT)
        }
        require(runId.isNotBlank())
        require(taskChatId in setOf(0, chatId))
        return Entry(file, runId, requireNotNull(chatId), turnId.ifBlank { runId }, authority.ifBlank { "legacy" }, complete, updatedAt, taskMessageId, rootWorkId, title, digest.digest().joinToString("") { "%02x".format(it) }, taskChatId)
    }

    private fun digest(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        DigestInputStream(AtomicFile(file).openRead(), digest).use { input ->
            val buffer = ByteArray(8192)
            while (input.read(buffer) != -1) Unit
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sidecar(file: File) = File(directory, file.nameWithoutExtension + ".sessionmeta")
    private fun write(entry: Entry) {
        val bytes = buildJsonObject {
            put("schema", 2)
            put("runId", entry.runId)
            put("chatId", entry.chatId)
            put("turnId", entry.turnId)
            put("authority", entry.authority)
            put("complete", entry.complete)
            put("updatedAt", entry.updatedAt)
            put("taskMessageId", entry.taskMessageId ?: 0)
            put("taskChatId", entry.taskChatId)
            put("rootWorkId", entry.rootWorkId)
            put("title", entry.title)
            put("sourceVersion", entry.sourceVersion)
            put("modified", entry.file.lastModified())
            put("bytes", entry.file.length())
        }.toString().toByteArray()
        require(bytes.size <= 8192)
        val atomic = AtomicFile(sidecar(entry.file))
        val stream = atomic.startWrite()
        try {
            stream.write(bytes)
            atomic.finishWrite(stream)
        } catch (failure: Exception) {
            atomic.failWrite(stream)
            throw failure
        }
    }
}
