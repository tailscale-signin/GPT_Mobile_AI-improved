package dev.chungjungsoo.gptmobile.data.research

import android.util.AtomicFile
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Disposable navigation only. Execution state and current authority are always read separately. */
internal class ResearchTaskIndex(private val directory: File) {
    @Serializable data class Entry(val version: Int = 1, val rootWorkId: String, val taskId: String, val chatId: Int)
    private val folder = File(directory, "task-index")
    private val marker = File(folder, "complete")
    private val json = Json { ignoreUnknownKeys = true }

    fun ready(): Boolean = ResearchAtomicFiles.locked(marker) {
        readyUnlocked()
    }

    private fun readyUnlocked(): Boolean = runCatching {
        (marker.isFile || File(marker.path + ".bak").isFile) &&
            maxOf(marker.length(), File(marker.path + ".bak").length()) <= 80 &&
            AtomicFile(marker).openRead().bufferedReader().use { it.readText() } == inventoryIdentity()
    }.getOrDefault(false)

    /** Check pointer presence without decoding unrelated chats or trusting it as execution authority. */
    private fun inventoryIdentity(): String {
        val names = folder.listFiles().orEmpty().filter { it.isDirectory && it.name.toIntOrNull() != null }.flatMap { chat ->
            chat.listFiles().orEmpty().filter { it.name.endsWith(".json") || it.name.endsWith(".json.bak") }
                .map { "${chat.name}/${it.name.removeSuffix(".bak")}" }
        }.distinct().sorted()
        return "2:" + researchHash(names.joinToString("\n"))
    }

    fun record(task: AcceptedResearchTask): File {
        val entry = Entry(rootWorkId = task.rootWorkId, taskId = task.taskId, chatId = task.chatId)
        validate(entry)
        val file = File(File(folder, task.chatId.toString()), researchHash(task.rootWorkId) + ".json")
        val body = json.encodeToString(entry)
        require(body.toByteArray().size <= 16 * 1024)
        fun recordBody() = ResearchAtomicFiles.locked(file) {
            if (!file.isFile || file.length() > 16 * 1024 || runCatching { AtomicFile(file).openRead().bufferedReader().use { it.readText() } != body }.getOrDefault(true)) write(file, body)
        }
        if (file.isFile || File(file.path + ".bak").isFile) {
            recordBody()
        } else {
            ResearchAtomicFiles.locked(marker) {
                val complete = readyUnlocked()
                recordBody()
                // Never bless an earlier missing pointer while adding another task.
                // A crash before this marker write leaves a detectable mismatch.
                if (complete) write(marker, inventoryIdentity())
            }
        }
        return file
    }

    fun complete() = ResearchAtomicFiles.locked(marker) { write(marker, inventoryIdentity()) }

    fun entries(chatIds: Set<Int>?, invalid: (File, Exception) -> Unit): List<Entry> {
        val chats = chatIds?.map { File(folder, it.toString()) } ?: folder.listFiles().orEmpty().filter { it.isDirectory && it.name.toIntOrNull() != null }
        return chats.flatMap { chat ->
            chat.listFiles().orEmpty().filter { it.name.endsWith(".json") || it.name.endsWith(".json.bak") }
                .map { File(chat, it.name.removeSuffix(".bak")) }.distinctBy { it.name }
                .mapNotNull { file ->
                    try {
                        ResearchAtomicFiles.locked(file) {
                            require(maxOf(file.length(), File(file.path + ".bak").length()) in 1..16 * 1024)
                            val entry = json.decodeFromString<Entry>(AtomicFile(file).openRead().bufferedReader().use { it.readText() })
                            validate(entry)
                            require(entry.chatId.toString() == chat.name && file.name == researchHash(entry.rootWorkId) + ".json")
                            entry
                        }
                    } catch (failure: Exception) {
                        if (failure is kotlinx.coroutines.CancellationException) throw failure
                        invalid(file, failure)
                        null
                    }
                }
        }.distinctBy { it.rootWorkId }
    }

    fun removeChat(chatId: Int) = ResearchAtomicFiles.locked(marker) {
        val complete = readyUnlocked()
        File(folder, chatId.toString()).listFiles().orEmpty().forEach { file -> ResearchAtomicFiles.locked(file) { AtomicFile(file).delete() } }
        File(folder, chatId.toString()).delete()
        if (complete) write(marker, inventoryIdentity())
    }

    private fun validate(entry: Entry) {
        require(entry.version == 1 && entry.rootWorkId.isNotBlank() && entry.rootWorkId.length <= 4096 && entry.taskId == researchHash("task:${entry.rootWorkId}")) { "Research task index identity is invalid." }
    }

    private fun write(file: File, body: String) {
        check(file.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
        val atomic = AtomicFile(file)
        val stream = atomic.startWrite()
        try {
            stream.write(body.toByteArray())
            atomic.finishWrite(stream)
        } catch (failure: Throwable) {
            atomic.failWrite(stream)
            throw failure
        }
    }
}

@Serializable
data class ResearchStorageProblem(val recordId: String, val kind: String, val code: String = "RESEARCH_STORAGE_RECONCILIATION_REQUIRED", val chatId: Int? = null, val taskId: String? = null, val bytes: Long = 0, val observedSchemaVersion: Int? = null, val supportedSchemaVersion: Int? = null)
