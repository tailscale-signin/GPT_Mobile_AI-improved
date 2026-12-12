package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.security.SecretVault
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** A materialization of one original output, never a new authority for its contents or destination. */
data class GatewayOutputDownload(
    val chatId: Int,
    val requestId: String,
    val profileUid: String,
    val endpoint: String,
    val gatewayId: String,
    val principalId: String,
    val jobId: String,
    val output: JsonObject
) {
    val parts: List<JsonObject>
    val total: Int
    val key: String

    init {
        require(chatId > 0 && listOf(requestId, profileUid, gatewayId, principalId, jobId).all { it.isNotBlank() && it.length <= 512 })
        require(endpoint.isNotBlank() && endpoint.length <= 4096 && output.toString().length <= 32768)
        require(output["state"] == JsonPrimitive("RETAINED") && output.text("sha256").matches(SHA256))
        total = output.text("bytes").toInt()
        require(total in 1..MAX_OUTPUT_BYTES)
        parts = (output["parts"] as JsonArray).map { it as JsonObject }
        require(parts.size in 1..12 && parts.map { it.text("result_ref") }.distinct().size == parts.size)
        require(
            parts.all {
                it.text("job_id") == jobId &&
                    it.text("result_ref").matches(Regex("artifact_[a-f0-9]{40}")) &&
                    it.text("sha256").matches(SHA256) &&
                    it.text("byte_length").toInt() in 1..16 * 1024 * 1024
            }
        )
        require(parts.sumOf { it.text("byte_length").toInt() } == total)
        val identity = buildJsonObject {
            put("chat", chatId)
            put("request", requestId)
            put("profile", profileUid)
            put("endpoint", endpoint)
            put("gateway", gatewayId)
            put("principal", principalId)
            put("job", jobId)
            put("output", canonical(output))
        }
        key = "gateway-download-$chatId-${sha256(identity.toString().encodeToByteArray())}"
    }

    internal val pageCount get() = parts.sumOf { (it.text("byte_length").toInt() + PAGE_BYTES - 1) / PAGE_BYTES }

    companion object {
        internal const val PAGE_BYTES = 64 * 1024
        internal const val MAX_OUTPUT_BYTES = 192 * 1024 * 1024
        internal val SHA256 = Regex("[a-f0-9]{64}")

        internal fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        internal fun JsonObject.text(name: String): String = getValue(name).jsonPrimitive.content

        private fun canonical(value: JsonElement): JsonElement = when (value) {
            is JsonObject -> JsonObject(value.toSortedMap().mapValues { canonical(it.value) })
            is JsonArray -> JsonArray(value.map(::canonical))
            else -> value
        }
    }
}

data class GatewayOutputDownloadStatus(val key: String, val bytes: Int, val total: Int, val verified: Boolean, val damaged: Boolean = false)

/** Encrypted bounded pages survive interruption; only a verified complete output reaches a document provider. */
@Singleton
class GatewayOutputDownloadStore @Inject constructor(private val vault: SecretVault) {
    private val gate = Mutex()
    private val active = mutableMapOf<String, Lease>()
    private var reconciledAfterChat = 0

    private class Lease(val chatId: Int, var revoked: Boolean = false)
    private data class StagedReference(val name: String, val key: String, val chatId: Int, val page: Int?)

    @Serializable
    private data class Checkpoint(val key: String, val total: Int, val pages: Int = 0, val bytes: Int = 0, val prefix: String, val verified: Boolean = false, val version: Int = 1)

    suspend fun status(download: GatewayOutputDownload): GatewayOutputDownloadStatus? = gate.withLock {
        try {
            read(download)?.let { GatewayOutputDownloadStatus(download.key, it.bytes, it.total, it.verified) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            GatewayOutputDownloadStatus(download.key, 0, download.total, verified = false, damaged = true)
        }
    }

    suspend fun discard(download: GatewayOutputDownload) = gate.withLock {
        active[download.key]?.revoked = true
        remove(download.key)
    }

    /** Called after the original conversation is deleted or becomes temporary, fencing responses already in flight. */
    suspend fun deleteChat(chatId: Int) = gate.withLock {
        retireChat(chatId, stagedReferences())
    }

    /** Recover interrupted local cleanup from the original conversation owner, without fetching any remote content. */
    suspend fun reconcileOwners(permitsRetention: suspend (Int) -> Boolean) = gate.withLock {
        val references = stagedReferences()
        val chats = references.map { it.chatId }.distinct().sorted()
        val page = (chats.filter { it > reconciledAfterChat } + chats.filter { it <= reconciledAfterChat }).take(MAX_DOWNLOADS)
        for (chatId in page) {
            // Cancellation or an unavailable owner read is not evidence that consent was denied.
            if (!permitsRetention(chatId)) retireChat(chatId, references)
            reconciledAfterChat = chatId
        }
    }

    private suspend fun retireChat(chatId: Int, references: List<StagedReference>) {
        active.values.filter { it.chatId == chatId }.forEach { it.revoked = true }
        references.filter { it.chatId == chatId && it.page != null }.forEach { vault.delete(it.name) }
        references.filter { it.chatId == chatId && it.page == null }.forEach { vault.delete(it.name) }
    }

    suspend fun export(
        download: GatewayOutputDownload,
        authorize: suspend () -> Unit,
        fetch: suspend (part: JsonObject, offset: Int) -> JsonObject,
        openDestination: suspend () -> OutputStream,
        progress: suspend (GatewayOutputDownloadStatus?) -> Unit = {}
    ) {
        val lease = Lease(download.chatId)
        var checkpoint = gate.withLock {
            check(download.key !in active) { "This output is already being downloaded or saved." }
            authorize()
            val saved = read(download)
            if (saved == null) reserve(download)
            val retained = saved ?: Checkpoint(download.key, download.total, prefix = initialPrefix(download)).also { write(it) }
            // A page written just before a process death may not have a committed progress receipt.
            stagedReferences().filter { it.key == download.key && it.page != null && it.page >= retained.pages }.forEach { vault.delete(it.name) }
            active[download.key] = lease
            retained
        }
        try {
            val retainedPages = checkpoint.pages
            var prefix = initialPrefix(download)
            var pageIndex = 0
            var written = 0
            val full = MessageDigest.getInstance("SHA-256")
            if (retainedPages == 0) check(checkpoint.prefix == prefix && checkpoint.bytes == 0) { CORRUPT }
            for (part in download.parts) {
                val length = part.text("byte_length").toInt()
                val digest = MessageDigest.getInstance("SHA-256")
                var offset = 0
                while (offset < length) {
                    currentCoroutineContext().ensureActive()
                    val expected = minOf(GatewayOutputDownload.PAGE_BYTES, length - offset)
                    val retained = pageIndex < retainedPages
                    val bytes = if (retained) {
                        checked(download, lease, authorize) { requireNotNull(vault.read(pageReference(download.key, pageIndex))) { CORRUPT } }
                    } else {
                        checked(download, lease, authorize) {}
                        decode(part, offset, expected, fetch(part, offset))
                    }
                    try {
                        check(bytes.size == expected) { CORRUPT }
                        prefix = extendPrefix(prefix, pageIndex, bytes)
                        digest.update(bytes)
                        full.update(bytes)
                        written += bytes.size
                        if (retained) {
                            if (pageIndex + 1 == retainedPages) check(prefix == checkpoint.prefix && written == checkpoint.bytes) { CORRUPT }
                        } else {
                            val next = Checkpoint(download.key, download.total, pageIndex + 1, written, prefix)
                            checked(download, lease, authorize) {
                                vault.put(pageReference(download.key, pageIndex), bytes)
                                // SecretVault atomically commits each encrypted record; progress follows the page.
                                write(next)
                            }
                            checkpoint = next
                            progress(GatewayOutputDownloadStatus(download.key, written, download.total, verified = false))
                        }
                        offset += bytes.size
                        pageIndex++
                    } finally {
                        bytes.fill(0)
                    }
                }
                check(hex(digest.digest()) == part.text("sha256")) { CORRUPT }
            }
            check(written == download.total && hex(full.digest()) == download.output.text("sha256")) { CORRUPT }
            checkpoint = checkpoint.copy(verified = true)
            checked(download, lease, authorize) { write(checkpoint) }
            progress(GatewayOutputDownloadStatus(download.key, written, download.total, verified = true))
            checked(download, lease, authorize) {}
            // Destination acquisition and close can fail independently of a successful download.
            // Keep all verified pages until the provider has accepted and closed the entire copy.
            openDestination().use { destination ->
                for (index in 0 until pageIndex) {
                    currentCoroutineContext().ensureActive()
                    checked(download, lease, authorize) {
                        val bytes = requireNotNull(vault.read(pageReference(download.key, index))) { CORRUPT }
                        try {
                            // A privacy/deletion commit can occur while the encrypted read suspends.
                            // Recheck immediately before handing bytes to the external provider.
                            authorize()
                            destination.write(bytes)
                        } finally {
                            bytes.fill(0)
                        }
                    }
                }
                checked(download, lease, authorize) { destination.flush() }
            }
            checked(download, lease, authorize) { remove(download.key) }
            progress(null)
        } finally {
            withContext(NonCancellable) {
                gate.withLock { if (active[download.key] === lease) active.remove(download.key) }
            }
        }
    }

    private suspend fun <T> checked(download: GatewayOutputDownload, lease: Lease, authorize: suspend () -> Unit, block: suspend () -> T): T = gate.withLock {
        check(active[download.key] === lease && !lease.revoked) { "This retained download was discarded. Choose the output again to retry." }
        authorize()
        block()
    }

    private suspend fun read(download: GatewayOutputDownload): Checkpoint? = read(download.key)?.also {
        check(it.version == 1 && it.key == download.key && it.total == download.total && it.pages in 0..download.pageCount && it.bytes in 0..download.total && (!it.verified || it.bytes == download.total && it.pages == download.pageCount) && it.prefix.matches(GatewayOutputDownload.SHA256)) { CORRUPT }
    }

    private suspend fun read(key: String): Checkpoint? {
        val bytes = vault.read("$key-receipt") ?: return null
        return try {
            check(bytes.size <= 4096) { CORRUPT }
            Json.decodeFromString<Checkpoint>(bytes.decodeToString())
        } finally {
            bytes.fill(0)
        }
    }

    private suspend fun write(checkpoint: Checkpoint) {
        val bytes = Json.encodeToString(checkpoint).encodeToByteArray()
        try {
            check(bytes.size <= 4096)
            vault.put("${checkpoint.key}-receipt", bytes)
        } finally {
            bytes.fill(0)
        }
    }

    private suspend fun reserve(download: GatewayOutputDownload) {
        val receipts = stagedReferences().filter { it.page == null }
        var reserved = 0L
        for (reference in receipts) {
            val total = try {
                read(reference.key)?.takeIf { it.version == 1 && it.key == reference.key }?.total?.takeIf { it in 1..GatewayOutputDownload.MAX_OUTPUT_BYTES }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            reserved += total ?: GatewayOutputDownload.MAX_OUTPUT_BYTES
        }
        check(receipts.size < MAX_DOWNLOADS && reserved + download.total <= 2L * GatewayOutputDownload.MAX_OUTPUT_BYTES) { "Retained downloads reached their storage limit. Save or discard an earlier download before retrying." }
    }

    private suspend fun remove(key: String) {
        // Remove the receipt last so an interrupted cleanup still has a bounded, visible owner.
        stagedReferences().filter { it.key == key && it.page != null }.forEach { vault.delete(it.name) }
        vault.delete("$key-receipt")
    }

    private suspend fun stagedReferences(): List<StagedReference> = vault.references().mapNotNull { reference ->
        val match = STAGED_REFERENCE.matchEntire(reference) ?: return@mapNotNull null
        val chatId = match.groupValues[1].toIntOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
        val page = match.groupValues[4].takeIf { it.isNotEmpty() }?.toInt()
        if (page != null && page >= 3072) return@mapNotNull null
        StagedReference(reference, "gateway-download-$chatId-${match.groupValues[2]}", chatId, page)
    }

    private fun decode(part: JsonObject, offset: Int, expected: Int, page: JsonObject): ByteArray {
        check(page["reference"] == part && page.text("offset").toInt() == offset && page.text("next_offset").toInt() == offset + expected) { "The Gateway returned a different artifact range." }
        val encoded = page.text("content_base64")
        check(encoded.length <= (GatewayOutputDownload.PAGE_BYTES + 2) / 3 * 4) { "The Gateway artifact page exceeds its bound." }
        val bytes = Base64.getDecoder().decode(encoded)
        if (bytes.size != expected || GatewayOutputDownload.sha256(bytes) != page.text("page_sha256")) {
            bytes.fill(0)
            error("The Gateway artifact page failed its integrity check.")
        }
        return bytes
    }

    private fun initialPrefix(download: GatewayOutputDownload) = GatewayOutputDownload.sha256(download.key.encodeToByteArray())
    private fun extendPrefix(prefix: String, index: Int, bytes: ByteArray) = GatewayOutputDownload.sha256("$prefix:$index:${GatewayOutputDownload.sha256(bytes)}".encodeToByteArray())
    private fun pageReference(key: String, index: Int) = "$key-page-$index"
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content

    companion object {
        private const val MAX_DOWNLOADS = 8
        private val STAGED_REFERENCE = Regex("gateway-download-([1-9][0-9]{0,9})-([a-f0-9]{64})-(receipt|page-(0|[1-9][0-9]{0,3}))")
        private const val CORRUPT = "The retained download failed its integrity check. Discard it and retry from the original output."
    }
}
