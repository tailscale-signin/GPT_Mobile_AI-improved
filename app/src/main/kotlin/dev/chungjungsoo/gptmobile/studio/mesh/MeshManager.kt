package dev.chungjungsoo.gptmobile.studio.mesh

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.database.dao.ChatRoomV2Dao
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterIdentity
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.studio.StudioDownloads
import dev.chungjungsoo.gptmobile.studio.StudioHttpFailure
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioProviders
import dev.chungjungsoo.gptmobile.studio.StudioQuality
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import dev.chungjungsoo.gptmobile.studio.StudioTransport
import dev.chungjungsoo.gptmobile.studio.privateStudio
import dev.chungjungsoo.gptmobile.studio.studioProfileMatches
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.readAvailable
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonObject

private fun route(cloud: Boolean) = if (cloud) StudioRoute.OPENROUTER else StudioRoute.GATEWAY

internal fun meshError(e: Exception): String = when (e) {
    is StudioHttpFailure -> when (e.code) {
        401, 403 -> "Access denied. Check pairing, key, policy and region."
        402 -> "Insufficient OpenRouter credits."
        404 -> "3D job or service unavailable. Check the selected connection and file expiry."
        405 -> "3D service unavailable. Check the selected engine version."
        409 -> "Check the Gateway setup, available VRAM and local GPU test, then refresh."
        410 -> "Download expired."
        413 -> "Use a smaller input."
        429 -> "Rate limit reached. Try later."
        else -> "3D request failed (HTTP ${e.code})."
    }
    is IOException -> "Connection or storage unavailable. Check free space and the selected engine."
    is SecurityException -> "Access denied. Check permissions or privacy settings."
    else -> e.message?.takeIf { it.startsWith("3D · ") && it.length < 200 }?.removePrefix("3D · ")
        ?: "Unsupported or incomplete 3D asset. Check the source, settings and model availability."
}

private suspend fun streamArtifact(response: HttpResponse, target: File, expected: JsonObject?) {
    val channel = response.bodyAsChannel()
    val max = if (target.name.endsWith(".glb")) GLB_LIMIT else 96 * 1024 * 1024
    val digest = MessageDigest.getInstance("SHA-256")
    try {
        val block = ByteArray(65536)
        var total = 0L
        target.outputStream().use { stream ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = channel.readAvailable(block, 0, block.size)
                if (n < 0) break
                if (n == 0) {
                    yield()
                    continue
                }
                total += n
                check(total <= max) { "3D · Output exceeds the phone limit. Reduce the triangle or texture target." }
                digest.update(block, 0, n)
                stream.write(block, 0, n)
            }
        }
        require(total > 0)
        if (expected != null) {
            require(total == expected.str("bytes").toLong())
            require(digest.digest().joinToString("") { "%02x".format(it) } == expected.str("sha256"))
        }
    } finally {
        channel.cancel(null)
    }
}

@Singleton
class MeshManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingRepository,
    private val rooms: ChatRoomV2Dao,
    private val privacy: PrivacyModeStore
) {
    internal val library by lazy { MeshLibrary.open(context) }
    private val providers by lazy { StudioProviders(context) }

    internal suspend fun open() = withContext(Dispatchers.IO) {
        library.load()
        library.records.value.filter { it.active }.forEach { enqueue(it.id) }
    }

    private fun enqueue(id: String, policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP) {
        val work = OneTimeWorkRequestBuilder<MeshWorker>()
            .setInputData(workDataOf("mesh" to id))
            .setBackoffCriteria(BackoffPolicy.LINEAR, 12, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_KEY + id, policy, work)
    }

    private suspend fun profiles(cloud: Boolean): List<PlatformV2> {
        check(!privacy.state.value.enabled) { "3D · Private mode only allows local viewing." }
        val all = settings.observePlatformV2s().first()
        return all.filter { p ->
            studioProfileMatches(p, route(cloud)) &&
                all.count { it.uid == p.uid } == 1 &&
                (!cloud || p.apiUrl.trim().trimEnd('/').ifEmpty { OpenRouterIdentity.endpoints.first() } == OpenRouterIdentity.endpoints.first()) &&
                !settings.providerActivationRequired(p)
        }
    }

    private suspend fun routing(profile: PlatformV2): JsonObject {
        val policy = providers.policy(profile)
        check(!policy.noStorage) { "3D · OpenRouter 3D does not support zero retention. Choose another profile." }
        val params = policy.parameters(StudioModel(StudioRoute.OPENROUTER, HY_MODEL, HY_MODEL), StudioQuality.BALANCED, null)
        return JsonObject(params.filterKeys { it in setOf("only", "ignore", "order", "allow_fallbacks", "data_collection") })
    }

    internal suspend fun discover(cloud: Boolean): List<MeshEngine> = withContext(Dispatchers.IO) {
        val found = mutableListOf<MeshEngine>()
        var failure: Exception? = null
        for (profile in profiles(cloud)) {
            try {
                if (cloud) routing(profile)
                val client = providers.transport(profile, route(cloud))
                val doc = client.json((if (cloud) ROUTER_3D else MESH_PATH) + "/models")
                found += discoverMesh(doc, profile.uid, client.authority, profile.name.take(64), cloud)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                failure = e
            }
        }
        if (found.isEmpty()) {
            failure?.let { throw it }
            error(if (cloud) "3D · Enable an OpenRouter Global profile first." else "3D · Connect an owner Gateway profile first.")
        }
        found
    }

    private suspend fun owner(row: MeshRecord) {
        check(!privacy.state.value.enabled) { "3D · Private mode only allows local viewing." }
        if (row.roomId > 0) {
            val room = rooms.getChatRoom(row.roomId)
            check(room != null && room.createdAt == row.roomCreated && !room.privateStudio) { "3D · This chat is no longer available for external processing." }
        }
    }

    private suspend fun bind(row: MeshRecord): Pair<StudioTransport, JsonObject> {
        val engine = requireNotNull(row.engine)
        owner(row)
        val profile = profiles(engine.cloud).single { it.uid == engine.uid }
        val policy = if (engine.cloud) routing(profile) else JsonObject(emptyMap())
        val client = providers.transport(profile, route(engine.cloud)) {
            owner(row)
            val fresh = profiles(engine.cloud).single { it.uid == engine.uid }
            check(providers.transport(fresh, route(engine.cloud)).authority == engine.authority)
            if (engine.cloud) check(routing(fresh) == policy)
        }
        check(client.authority == engine.authority) { "3D · Profile or pairing changed. Select the engine again." }
        return client to policy
    }

    internal suspend fun start(row: MeshRecord, inputs: List<MeshInput>) = withContext(Dispatchers.IO) {
        val engine = requireNotNull(row.engine)
        library.load()
        check(inputs.size == row.refs && row.refs <= 4)
        if (row.operation == "smoke") require(!engine.cloud && inputs.isEmpty() && "smoke" in engine.operations)
        owner(row)
        val dir = library.directory(row.id)
        check(dir.mkdirs())
        try {
            inputs.forEachIndexed { index, input ->
                val file = File(dir, "ref-$index")
                if (row.operation == "generate") {
                    stagePhoto(context, input, file)
                } else {
                    val parent = library.records.value.single { it.id == row.parent && it.extension == "glb" }
                    val source = library.artifact(parent)
                    require(source.length() <= engine.limit) { "3D · Model exceeds the Gateway upload limit." }
                    source.inputStream().use { copyBounded(it, file, engine.limit.toLong()) }
                }
            }
            owner(row)
            library.insert(row)
        } catch (error: Exception) {
            dir.deleteRecursively()
            throw error
        }
        enqueue(row.id)
    }

    internal suspend fun resume(id: String) = withContext(Dispatchers.IO) {
        library.change(id) {
            require(it.canResume)
            it.copy(phase = "running", status = "Resuming")
        }
        // The previous worker may still be winding down when the user resumes.
        enqueue(id, ExistingWorkPolicy.REPLACE)
    }

    internal suspend fun stop(id: String) = withContext(Dispatchers.IO) {
        val row = library.change(id) {
            if (!it.active) it else it.copy(phase = if (it.remote.isBlank()) "stopped" else "paused", status = "Tracking stopped. Remote work may continue.")
        }
        if (row.phase !in setOf("stopped", "paused")) return@withContext
        library.purgeInputs(row)
        WorkManager.getInstance(context).cancelUniqueWork(WORK_KEY + id)
        if (row.engine?.cloud == false && row.remote.isNotBlank()) {
            val doc = bind(row).first.json("$MESH_PATH/jobs/${safeRemote(row.remote, false)}/cancel", JsonObject(emptyMap()))
            library.change(id) { if (it.phase == "paused" && doc.str("status") == "cancelled") it.copy(phase = "stopped", status = "Cancelled") else it }
        }
    }

    private suspend fun active(id: String, action: (MeshRecord) -> MeshRecord): MeshRecord = library.change(id) {
        if (!it.active) throw CancellationException("Tracking stopped")
        action(it)
    }

    private suspend fun runRemote(id: String): Boolean {
        var row = library.records.value.singleOrNull { it.id == id && it.active } ?: return true
        val engine = requireNotNull(row.engine)
        val (client, provider) = bind(row)
        val base = if (engine.cloud) ROUTER_3D else "$MESH_PATH/jobs"
        val dir = library.directory(id)
        if (row.phase == "queued") {
            val current = if (row.operation == "generate") {
                val capabilities = client.json((if (engine.cloud) ROUTER_3D else MESH_PATH) + "/models")
                discoverMesh(capabilities, engine.uid, client.authority, engine.name, engine.cloud).also(row::confirmCurrentOffer)
            } else {
                engine
            }
            val inputs = List(row.refs) { File(dir, "ref-$it") }
            val limit = if (current.cloud) 4 * 1024 * 1024 else minOf(engine.limit, current.limit, INPUT_LIMIT)
            check(inputs.all { it.length() in 1L..limit.toLong() }) { "3D · Input file missing or too large. Select a smaller input." }
            val body = row.payload(inputs.map { Base64.getEncoder().encodeToString(it.readBytes()) }, provider)
            row = active(id) {
                check(it.phase == "queued")
                it.copy(phase = "sending", status = "Submitting once", remote = if (engine.cloud) "" else id)
            }
            val response = client.json(base, body)
            val remote = safeRemote(response.str("id"), engine.cloud)
            check(engine.cloud || remote == id)
            row = active(id) { it.copy(phase = "running", remote = remote, status = "Submitted") }
        }
        library.purgeInputs(row)
        if (row.remote.isBlank()) {
            active(id) { it.copy(phase = "failed", status = "Submission uncertain. Check provider activity before repeating.") }
            return true
        }
        if (row.phase == "sending") {
            // A previous Gateway submission was interrupted. Look up its UUID without re-uploading.
            row = active(id) { it.copy(phase = "running", status = "Checking previous submission") }
        }
        val path = "$base/${safeRemote(row.remote, engine.cloud)}"
        repeat(if (engine.cloud) 12 else 24) {
            val doc = client.json(path)
            row = active(id) { it.reconcile(doc) }
            if (!row.active) return true
            if (row.phase == "downloading") {
                val ext = meshExtensions.getValue(row.operation)
                val tmp = File(dir, "receiving.$ext")
                try {
                    val receipt = if (engine.cloud) {
                        val signed = client.exchange("$path/content") { response ->
                            require(response.status.value == 302)
                            requireNotNull(response.headers[HttpHeaders.Location])
                        }
                        owner(row)
                        StudioDownloads.mesh(signed) { streamArtifact(it, tmp, null) }
                        val cost = doc.obj("usage").str("cost").toDoubleOrNull()
                        "OpenRouter · HY 3D 3.6" + (cost?.let { " · USD $it" } ?: "")
                    } else {
                        val artifact = doc.arr("artifacts").filterIsInstance<JsonObject>().first { a -> a.str("name").endsWith(".$ext", true) }
                        val name = artifact.str("name")
                        require(name.matches(Regex("[a-zA-Z0-9_-][a-zA-Z0-9_.-]{0,100}")))
                        client.exchange("$path/artifacts/$name") { streamArtifact(it, tmp, artifact) }
                        meshReceipt(row.operation, doc.obj("metadata"))
                    }
                    if (row.operation == "turntable") MeshFrames(tmp, row.options.frames, minOf(1024, row.options.texture)).validate()
                    val facts = if (ext == "glb") inspectGlb(tmp).let { " · ${it.triangles} triangles · ${it.materials} materials" } else ""
                    owner(row)
                    active(id) {
                        val file = "model.$ext"
                        check(tmp.renameTo(File(dir, file)))
                        it.copy(phase = "done", file = file, status = "Ready", receipt = receipt + facts)
                    }
                } finally {
                    tmp.delete()
                }
                return true
            }
            delay(if (engine.cloud) 7000 else 3000)
        }
        return false
    }

    internal suspend fun process(id: String, attempt: Int): Boolean {
        library.load()
        var finished = true
        try {
            finished = withTimeout(240000) { runRemote(id) }
            if (!finished && attempt >= 22) {
                active(id) { it.copy(phase = "paused", status = "Still pending. Resume to check this job.") }
                finished = true
            }
        } catch (e: Exception) {
            if (e is CancellationException && e !is TimeoutCancellationException) throw e
            currentCoroutineContext().ensureActive()
            if (library.records.value.none { it.id == id && it.active }) return true
            val code = (e as? StudioHttpFailure)?.code
            val interrupted = e is IOException || e is TimeoutCancellationException
            finished = !active(id) { it.afterFailure(code, interrupted, attempt, meshError(e)) }.active
        } finally {
            withContext(NonCancellable) {
                val row = library.records.value.firstOrNull { it.id == id }
                if (row != null) library.purgeInputs(row)
            }
        }
        return finished
    }
}

@HiltWorker
class MeshWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val manager: MeshManager
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        dev.chungjungsoo.gptmobile.data.readiness.StartupRecoveryGate.await()
        val id = inputData.getString("mesh") ?: return@withContext Result.failure()
        if (manager.process(id, runAttemptCount)) Result.success() else Result.retry()
    }
}
