package dev.chungjungsoo.gptmobile.studio.mesh

import android.content.Context
import android.graphics.BitmapFactory
import android.util.AtomicFile
import dev.chungjungsoo.gptmobile.data.database.dao.ChatRoomV2Dao
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.studio.StudioHttpFailure
import dev.chungjungsoo.gptmobile.studio.StudioPreferences
import dev.chungjungsoo.gptmobile.studio.StudioProviders
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import dev.chungjungsoo.gptmobile.studio.StudioTransport
import dev.chungjungsoo.gptmobile.studio.studioBytes
import io.ktor.http.HttpHeaders
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val MAX_FRAME = 8 * 1024 * 1024
private const val BINDING_CHANGED = "3D · The paired Gateway changed. Restore the original connection or review a new plan."
private const val ASSET_CHANGED = "3D · This model changed. Reopen it and create a new plan."
private val emptyBody = JsonObject(emptyMap())

internal fun linkFailure(error: Exception): String = when (error) {
    is StudioHttpFailure -> when (error.code) {
        404, 405 -> "Transfer or plugin unavailable. Check the Gateway version and the 24-hour transfer window."
        409 -> "The editor or upload changed. Check the PC and refresh before continuing."
        503 -> "Editor offline. Open the project, enable Nexus Link and start Unreal MCP."
        413 -> "Check the file size and update Gateway to support Nexus Link uploads."
        else -> meshError(error)
    }
    else -> meshError(error)
}

private suspend fun File.linkDigest(): String {
    require(length() in 32L..GLB_LIMIT.toLong())
    val sha = MessageDigest.getInstance("SHA-256")
    inputStream().buffered().use { input ->
        val buffer = ByteArray(65536)
        var total = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            require(total <= GLB_LIMIT)
            sha.update(buffer, 0, n)
        }
        require(total == length())
    }
    return sha.digest().joinToString("") { "%02x".format(it) }
}

/**
 * Resume is an artist action. GET always goes first. Only a missing create with no
 * prior acknowledgement can reserve the same UUID again. A submit is never replayed here.
 */
internal suspend fun recoverLink(
    transfer: LinkTransfer,
    verify: suspend () -> Unit,
    request: suspend (String, JsonObject?) -> JsonObject
): LinkTransfer {
    val found = try {
        request(transfer.path, null)
    } catch (failure: StudioHttpFailure) {
        if (failure.code != 404 || transfer.receipt != null) throw failure
        verify()
        currentCoroutineContext().ensureActive()
        return transfer.receive(request("$LINK_ROUTE/jobs", transfer.wire()))
    }
    val current = transfer.receive(found)
    if (current.receipt?.state == "uploading") verify()
    return current
}

// Retain progress on long uploads without forcing a disk sync for every 256 KiB chunk.
internal fun LinkTransfer.shouldCheckpoint(lastOffset: Int): Boolean {
    val status = receipt ?: return true
    return status.state != "uploading" || status.offset == bytes || status.offset - lastOffset >= 4 * 1024 * 1024
}

/** Resume only a positive uploading acknowledgement for this UUID. Never reissue a lost submit. */
internal suspend fun uploadLink(
    file: File,
    initial: LinkTransfer,
    request: suspend (String, JsonObject?) -> JsonObject,
    changed: suspend (LinkTransfer) -> Unit
): LinkTransfer {
    var current = initial
    if (current.receipt?.state != "uploading") return current
    check(file.length() == current.bytes.toLong() && file.linkDigest() == current.sha256) { ASSET_CHANGED }
    RandomAccessFile(file, "r").use { input ->
        var offset = checkNotNull(current.receipt).offset
        input.seek(offset.toLong())
        while (offset < current.bytes) {
            currentCoroutineContext().ensureActive()
            val chunk = ByteArray(minOf(LINK_CHUNK, current.bytes - offset))
            input.readFully(chunk)
            val body = buildJsonObject {
                put("offset", offset)
                put("data", Base64.getEncoder().encodeToString(chunk))
            }
            current = current.receive(request("${current.path}/chunk", body))
            offset += chunk.size
            val receipt = requireNotNull(current.receipt)
            if (receipt.state != "uploading") return current.also { changed(it) }
            check(receipt.offset == offset) { "3D · The PC reported an unexpected upload position. Refresh the transfer." }
            changed(current)
        }
    }
    currentCoroutineContext().ensureActive()
    return current.receive(request("${current.path}/submit", emptyBody)).also { changed(it) }
}

internal fun frameId(transfer: LinkTransfer, frame: String): String =
    UUID.nameUUIDFromBytes("nexus-link/${transfer.sourceId}/${transfer.id}/$frame".encodeToByteArray()).toString()

internal fun validateLinkPng(bytes: ByteArray) {
    require(bytes.size in 32..MAX_FRAME)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    require(bounds.outMimeType == "image/png" && bounds.outWidth in 1..8192 && bounds.outHeight in 1..8192)
    require(bounds.outWidth.toLong() * bounds.outHeight <= 16_777_216L)
    val options = BitmapFactory.Options().apply {
        while (maxOf(bounds.outWidth, bounds.outHeight) / inSampleSize.coerceAtLeast(1) > 1536) {
            inSampleSize = inSampleSize.coerceAtLeast(1) * 2
        }
    }
    requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)).recycle()
}

/** Uses the Studio transport so Link follows pairing rotation, TLS, owner signatures and privacy. */
internal class NexusLinkClient(
    private val context: Context,
    private val library: MeshLibrary,
    private val privacy: PrivacyModeStore,
    private val rooms: ChatRoomV2Dao,
    private val providers: StudioProviders,
    private val profiles: suspend () -> List<PlatformV2>
) {
    val protection get() = privacy.state
    private val running = ConcurrentHashMap.newKeySet<String>()

    private fun gate() {
        val prefs = StudioPreferences.read(context)
        check(prefs.isLoaded && prefs.meshEnabled && prefs.linkEnabled) { "3D · Enable Nexus Link and 3D Studio in Plugins & Tools." }
        PrivacyModeStore.requireUnprotectedTransport()
    }

    private suspend fun authorize(row: MeshRecord) {
        currentCoroutineContext().ensureActive()
        gate()
        check(!library.ephemeral && row.phase == "done" && row.file == "model.glb" && row in library.records.value) { ASSET_CHANGED }
        row.checkMeshAccess(privacy.state.value.enabled, library.records.value, rooms::getChatRoom)
    }

    suspend fun source(row: MeshRecord): LinkSource = withContext(Dispatchers.IO) {
        authorize(row)
        val file = library.artifact(row)
        val info = inspectGlb(file)
        LinkSource(file.linkDigest(), file.length().toInt(), info)
    }

    suspend fun choices(row: MeshRecord): List<LinkGateway> = withContext(Dispatchers.IO) {
        authorize(row)
        profiles().mapNotNull { profile ->
            val transport = providers.transport(profile, StudioRoute.GATEWAY)
            if (transport.pairedGateway) LinkGateway(profile.uid, profile.name.take(64), transport.authority) else null
        }
    }

    private suspend fun bind(row: MeshRecord, pc: LinkGateway): StudioTransport {
        suspend fun profile() = checkNotNull(profiles().singleOrNull { it.uid == pc.uid }) { BINDING_CHANGED }
        authorize(row)
        val client = providers.transport(
            profile(),
            StudioRoute.GATEWAY,
            beforePost = ::gate,
            authorize = {
                authorize(row)
                val active = providers.transport(profile(), StudioRoute.GATEWAY)
                check(active.pairedGateway && active.authority == pc.authority) { BINDING_CHANGED }
            }
        )
        check(client.pairedGateway && client.authority == pc.authority) { BINDING_CHANGED }
        return client
    }

    suspend fun status(row: MeshRecord, pc: LinkGateway): LinkEditor = withContext(Dispatchers.IO) {
        val doc = bind(row, pc).json("$LINK_ROUTE/status", limit = 8192)
        linkJson.decodeFromJsonElement(LinkEditor.serializer(), doc).checked()
    }

    private fun journal(row: MeshRecord) = AtomicFile(File(library.directory(row.id), "nexus-link.json"))

    suspend fun read(row: MeshRecord): LinkTransfer? = withContext(Dispatchers.IO) {
        authorize(row)
        library.withLinkSource(row) {
            try {
                journal(row).openRead().use { input ->
                    require(input.channel.size() in 1L..65536L)
                    val saved = linkJson.decodeFromString(LinkTransfer.serializer(), input.readBytes().decodeToString())
                    saved.checkedCheckpoint(row)
                }
            } catch (_: FileNotFoundException) {
                null
            }
        }
    }

    private suspend fun record(row: MeshRecord, transfer: LinkTransfer) {
        val bytes = linkJson.encodeToString(LinkTransfer.serializer(), transfer).encodeToByteArray()
        require(bytes.size in 1..65536)
        library.withLinkSource(row) {
            val file = journal(row)
            val stream = file.startWrite()
            try {
                stream.write(bytes)
                file.finishWrite(stream)
            } catch (failure: Exception) {
                file.failWrite(stream)
                throw failure
            }
        }
    }

    private suspend fun <T> exclusive(row: MeshRecord, previous: String?, block: suspend () -> T) = withContext(Dispatchers.IO) {
        check(running.add(row.id)) { "3D · A transfer is in progress for this asset." }
        try {
            check(read(row)?.id == previous) { "3D · A newer transfer exists. Reopen Nexus Link." }
            block()
        } finally {
            running.remove(row.id)
        }
    }

    suspend fun send(row: MeshRecord, plan: LinkTransfer, previous: String?, changed: suspend (LinkTransfer) -> Unit) =
        exclusive(row, previous) {
            require(plan.receipt == null && plan.sourceId == row.id && plan.created == row.created)
            val body = plan.wire()
            val file = library.artifact(row)
            check(file.linkDigest() == plan.sha256 && file.length() == plan.bytes.toLong()) { ASSET_CHANGED }
            verifyEditor(row, plan)
            val client = bind(row, plan.gateway)
            // Persist identity before the first side effect. A lost response must lead to a GET.
            record(row, plan)
            changed(plan)
            val staged = plan.receive(client.json("$LINK_ROUTE/jobs", body, 32768))
            advance(row, staged, client, changed)
        }

    private suspend fun verifyEditor(row: MeshRecord, plan: LinkTransfer) {
        check(status(row, plan.gateway) == plan.editor) { "3D · Editor, level or selection changed. Reconnect and review a fresh plan." }
    }

    suspend fun resume(row: MeshRecord, transfer: LinkTransfer, changed: suspend (LinkTransfer) -> Unit) =
        exclusive(row, transfer.id) {
            val client = bind(row, transfer.gateway)
            val current = recoverLink(transfer, {
                verifyEditor(row, transfer)
                // A missing create will be retried with the original digest and exact reviewed settings.
                if (transfer.receipt == null) check(library.artifact(row).linkDigest() == transfer.sha256) { ASSET_CHANGED }
            }) { path, body -> client.json(path, body, 32768) }
            advance(row, current, client, changed)
        }

    private suspend fun advance(row: MeshRecord, staged: LinkTransfer, client: StudioTransport, changed: suspend (LinkTransfer) -> Unit) {
        record(row, staged)
        changed(staged)
        var persisted = staged.receipt?.offset ?: 0
        uploadLink(
            library.artifact(row),
            staged,
            { path, body -> client.json(path, body, 32768) }
        ) {
            if (it.shouldCheckpoint(persisted)) {
                record(row, it)
                persisted = it.receipt?.offset ?: persisted
            }
            changed(it)
        }
    }

    suspend fun refresh(row: MeshRecord, job: LinkTransfer, cancel: Boolean = false): LinkTransfer = exclusive(row, job.id) {
        val client = bind(row, job.gateway)
        val doc = if (cancel) {
            require(job.receipt?.canCancel == true)
            client.json("${job.path}/cancel", emptyBody, 32768)
        } else {
            client.json(job.path, limit = 32768)
        }
        val next = job.receive(doc)
        authorize(row)
        if (next != job) record(row, next)
        next
    }

    suspend fun frame(row: MeshRecord, job: LinkTransfer, frame: String, attach: Boolean): ByteArray = exclusive(row, job.id) {
        val receipt = requireNotNull(job.receipt)
        require(job.plan.capture && receipt.complete)
        require(frame == "before" && receipt.before || frame == "after" && receipt.after)
        val data = bind(row, job.gateway).exchange("${job.path}/frames/$frame") { response ->
            require(response.headers[HttpHeaders.ContentType]?.substringBefore(';') == "image/png")
            response.studioBytes(MAX_FRAME)
        }
        validateLinkPng(data)
        // Permissions or room ownership can change during the download.
        authorize(row)
        if (attach) {
            check(library.artifact(row).linkDigest() == job.sha256) { ASSET_CHANGED }
            authorize(row)
            val child = MeshRecord(
                id = frameId(job, frame),
                roomId = row.roomId,
                roomCreated = row.roomCreated,
                afterTurn = row.afterTurn,
                title = "${job.plan.name} · Unreal · $frame",
                operation = "render",
                parent = row.id,
                phase = "done",
                status = "Unreal viewport · ${job.editor.project} / ${job.editor.level}",
                receipt = "Nexus Link · ${job.id}",
                file = "model.png"
            )
            library.attachLinkFrame(row, child, data)
        }
        data
    }
}
