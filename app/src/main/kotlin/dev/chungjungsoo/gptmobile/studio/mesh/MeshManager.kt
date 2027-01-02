package dev.chungjungsoo.gptmobile.studio.mesh

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.Operation
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.database.dao.ChatRoomV2Dao
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterIdentity
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.studio.STUDIO_MIB
import dev.chungjungsoo.gptmobile.studio.StudioDownloads
import dev.chungjungsoo.gptmobile.studio.StudioHttpFailure
import dev.chungjungsoo.gptmobile.studio.StudioJob
import dev.chungjungsoo.gptmobile.studio.StudioLibrary
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioPreferences
import dev.chungjungsoo.gptmobile.studio.StudioProviders
import dev.chungjungsoo.gptmobile.studio.StudioQuality
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import dev.chungjungsoo.gptmobile.studio.StudioRouterPolicy
import dev.chungjungsoo.gptmobile.studio.StudioStage
import dev.chungjungsoo.gptmobile.studio.StudioTransport
import dev.chungjungsoo.gptmobile.studio.privateStudio
import dev.chungjungsoo.gptmobile.studio.requireStudioSpace
import dev.chungjungsoo.gptmobile.studio.studioProfileMatches
import dev.chungjungsoo.gptmobile.studio.withGatewayModelSwitch
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import java.io.DataInputStream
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
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonObject

private fun route(cloud: Boolean) = if (cloud) StudioRoute.OPENROUTER else StudioRoute.GATEWAY

internal fun meshError(e: Exception): String = when (e) {
    is MeshCloudBlocked -> e.message.orEmpty()
    is StudioHttpFailure -> when (e.code) {
        401, 403 -> if (e.meshGateway) {
            "Gateway denied 3D access. Check Open Network mode and the private connection, then refresh."
        } else {
            "Access denied. Check the provider account and region."
        }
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

/** 3D Alpha accepts provider data_collection independently of ZDR, but stores its asynchronous result. */
internal fun meshCloudRouting(endpoint: String, policy: StudioRouterPolicy): JsonObject {
    val restrictions = buildSet {
        if (policy.routing.zdr == true) add(MeshCloudRestriction.ZERO_RETENTION)
        if (policy.noRemoteResponseStorage) add(MeshCloudRestriction.REMOTE_STORAGE)
        if (endpoint.trim().trimEnd('/').ifEmpty { OpenRouterIdentity.endpoints.first() } != OpenRouterIdentity.endpoints.first()) {
            add(MeshCloudRestriction.REGION)
        }
        if (policy.routing.requireParameters == true) add(MeshCloudRestriction.ROUTING)
    }
    if (restrictions.isNotEmpty()) throw MeshCloudBlocked(restrictions)
    // The image policy synthesizes zdr for deny. Keep the provider restriction without the image-only flag.
    // Discovery precedes model selection. Only account rules apply to the entire 3D catalog.
    val params = policy.parameters(StudioModel(StudioRoute.OPENROUTER, "", ""), StudioQuality.BALANCED, null)
    return JsonObject(params.filterKeys { it in setOf("only", "ignore", "order", "allow_fallbacks", "data_collection") })
}

/** A Global URL can still have a region-restricted key. A 403 is not evidence of a retention rule. */
internal suspend fun meshModels(cloud: Boolean, fetch: suspend (String) -> JsonObject): JsonObject = try {
    fetch((if (cloud) ROUTER_3D else MESH_PATH) + "/models")
} catch (e: StudioHttpFailure) {
    if (cloud && e.code == 403) throw MeshCloudBlocked(setOf(MeshCloudRestriction.ACCESS))
    throw e
}

/** Re-resolve account and profile rules rather than dispatching bytes prepared with a stale policy. */
internal fun confirmMeshRouting(reviewed: JsonObject, current: JsonObject) {
    if (current != reviewed) throw MeshCloudBlocked(setOf(MeshCloudRestriction.CHANGED))
}

internal suspend fun <T> meshCandidates(profiles: List<T>, probe: suspend (T) -> MeshEngine): List<MeshEngine> =
    meshOffers(profiles) { listOf(probe(it)) }

internal suspend fun <T> meshOffers(profiles: List<T>, probe: suspend (T) -> List<MeshEngine>): List<MeshEngine> {
    val found = mutableListOf<MeshEngine>()
    val blocked = mutableSetOf<MeshCloudRestriction>()
    var failure: Exception? = null
    for (profile in profiles) {
        try {
            found += probe(profile)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: MeshCloudBlocked) {
            blocked += e.reasons
        } catch (e: Exception) {
            failure = e
        }
    }
    if (found.isEmpty()) {
        if (blocked.isNotEmpty()) throw MeshCloudBlocked(blocked, failure != null)
        failure?.let { throw it }
    }
    return found
}

private const val SOURCE_CHANGED = "3D · This Image Studio view is no longer available for upload. Choose a current view from a regular chat."

private class StudioSourceChanged : IllegalStateException(SOURCE_CHANGED)

/** Keep the original serialized field name so existing Tripo jobs survive upgrades. */
internal fun MeshRecord.trackStudioSources(inputs: List<MeshInput>, root: File, privateRoot: File, jobs: List<StudioJob>): MeshRecord {
    require(operation == "generate" && phase == "queued" && remote.isEmpty() && inputs.size == refs)
    val library = root.canonicalPath + File.separator
    val privatePath = privateRoot.canonicalPath + File.separator
    val sources = inputs.mapNotNull { input ->
        val uri = input.uri
        val path = when {
            uri == null -> input.path
            uri.scheme == "file" -> checkNotNull(uri.path) { SOURCE_CHANGED }
            else -> return@mapNotNull null
        }
        val file = File(path).canonicalFile
        check(!file.path.startsWith(privatePath)) { SOURCE_CHANGED }
        if (!file.path.startsWith(library)) return@mapNotNull null
        val job = checkNotNull(jobs.singleOrNull { it.id == file.parentFile?.name && it.stage == StudioStage.COMPLETE }) { SOURCE_CHANGED }
        val image = job.images.singleOrNull {
            it.jobId == job.id && it.roomId == job.roomId && it.id.isNotBlank() && File(it.path).canonicalFile == file
        }
        checkNotNull(image) { SOURCE_CHANGED }
        TripoSource(job.id, image.id, job.roomId, job.roomCreated)
    }
    if (imageShortcut) check(sources.size == 1 && sources == tripoSources) { SOURCE_CHANGED }
    return copy(tripoSources = sources)
}

private fun MeshRecord.requireCurrentImages(jobs: List<StudioJob>) {
    for (source in tripoSources) {
        val job = jobs.singleOrNull { it.id == source.jobId && it.stage == StudioStage.COMPLETE }
        if (job == null ||
            job.roomId != source.roomId ||
            job.roomCreated != source.roomCreated ||
            job.images.none { it.id == source.imageId && it.jobId == job.id && it.roomId == job.roomId }
        ) {
            throw StudioSourceChanged()
        }
    }
}

/** Check the current journal after the room lookups, which can suspend while the user deletes a view. */
internal suspend fun MeshRecord.checkStudioSources(jobs: () -> List<StudioJob>, lookup: suspend (Int) -> ChatRoomV2?) {
    if (remote.isNotEmpty() || tripoSources.isEmpty()) return
    check(operation == "generate" && tripoSources.size <= refs)
    for (source in tripoSources.distinctBy { it.roomId to it.roomCreated }) {
        if (source.roomId == 0 && source.roomCreated == 0L) continue
        val room = if (source.roomId > 0) lookup(source.roomId) else null
        if (room == null || room.id != source.roomId || room.createdAt != source.roomCreated || room.privateStudio) {
            throw StudioSourceChanged()
        }
    }
    requireCurrentImages(jobs())
}

/** Called after Gateway signing, before the first POST. A reserved UUID is not an accepted job. */
internal fun MeshRecord.confirmPhotoUpload(live: MeshRecord?, jobs: List<StudioJob>) {
    if (live == null ||
        live.id != id ||
        live.phase != "sending" ||
        live.engine != engine ||
        live.roomId != roomId ||
        live.roomCreated != roomCreated ||
        live.tripoSources != tripoSources ||
        live.remote != (if (engine?.cloud == true) "" else id)
    ) {
        throw StudioSourceChanged()
    }
    requireCurrentImages(jobs)
}

/** Verify the destination and, before upload, the GLB's original chat (which may differ). */
internal suspend fun MeshRecord.checkMeshAccess(
    privateMode: Boolean,
    records: List<MeshRecord>,
    lookup: suspend (Int) -> ChatRoomV2?
): MeshRecord? {
    check(!privateMode) { "3D · Private mode only allows local viewing." }
    suspend fun verify(row: MeshRecord) {
        if (row.roomId == 0 && row.roomCreated == 0L) return
        val room = if (row.roomId > 0) lookup(row.roomId) else null
        check(room != null && room.id == row.roomId && room.createdAt == row.roomCreated && !room.privateStudio) {
            "3D · This chat is no longer available for external processing."
        }
    }
    verify(this)
    // A resumed worker only polls the remote job. Its original file may have been removed.
    if (phase != "queued" || operation == "generate" || operation == "smoke") return null
    check(engine?.cloud == false && refs == 1 && parent != id)
    val source = checkNotNull(records.singleOrNull { it.id == parent && it.phase == "done" && it.extension == "glb" }) {
        "3D · Source model unavailable. Select the original again."
    }
    verify(source)
    return source
}

/** Validate staged PNGs again after a worker restart, before allocating any upload buffers. */
internal fun MeshEngine.checkReferences(files: List<File>) {
    if (!cloud || tripo || files.isEmpty()) return
    check(files.sumOf { it.length() } <= maxTotalImageBytes.toLong()) {
        "3D · These views exceed the model’s combined image limit. Use fewer or smaller images."
    }
    val sides = minImageSide..maxImageSide
    for (file in files) {
        check(file.length() in 24L..maxImageBytes.toLong()) { "3D · A reference is missing or too large for this model." }
        DataInputStream(file.inputStream().buffered()).use { input ->
            check(input.readLong() == 0x89504E470D0A1A0AuL.toLong() && input.readInt() == 13 && input.readInt() == 0x49484452) {
                "3D · Invalid reference. Choose the image again."
            }
            check(input.readInt() in sides && input.readInt() in sides) {
                "3D · The selected model requires each image side to be between $minImageSide and $maxImageSide pixels."
            }
        }
    }
}

/** Called for a new submission only. Discovery and POST must share the same authorized transport. */
internal suspend fun MeshRecord.uploadBody(dir: File, policy: JsonObject, models: suspend (String) -> JsonObject): JsonObject {
    check(phase == "queued" && remote.isEmpty())
    val reviewed = requireNotNull(engine)
    val capabilities = meshModels(reviewed.cloud, models)
    val current = discoverMesh(capabilities, reviewed.uid, reviewed.authority, reviewed.name, reviewed.cloud, reviewed.modelId)
    confirmCurrentOffer(current)
    val inputs = List(refs) { File(dir, "ref-$it") }
    current.checkReferences(inputs)
    val limit = if (current.cloud) current.maxImageBytes else minOf(reviewed.limit, current.limit, INPUT_LIMIT)
    check(inputs.all { it.length() in 1L..limit.toLong() }) { "3D · Input file missing or too large. Select a smaller input." }
    val body = payload(inputs.map { Base64.getEncoder().encodeToString(it.readBytes()) }, policy)
    return if (!current.cloud && (operation == "generate" || operation == "smoke")) {
        body.withGatewayModelSwitch(capabilities)
    } else {
        body
    }
}

internal suspend fun streamMeshArtifact(channel: ByteReadChannel, target: File, expected: JsonObject?) {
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

/** Resolve the queue write before acknowledging a newly submitted or resumed job. */
internal suspend fun MeshLibrary.confirmQueue(row: MeshRecord, schedule: suspend () -> Unit) {
    withContext(NonCancellable) {
        try {
            withTimeout(15_000L) { schedule() }
        } catch (_: Exception) {
            // A worker can start before WorkManager acknowledges the enqueue. Never rewind it.
            val reason = if (row.remote.isEmpty()) "Could not queue this 3D job." else "Could not resume tracking. Try again."
            val failed = row.copy(phase = if (row.remote.isEmpty()) "failed" else "paused", status = reason)
            val current = change(row.id) { if (it == row) failed else it }
            if (current == failed) {
                purgeInputs(current)
                error("3D · $reason")
            }
        }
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
    internal val nexus by lazy { NexusLinkClient(context, library, privacy, rooms, providers) { profiles(false) } }

    internal suspend fun open() = withContext(Dispatchers.IO) {
        library.load()
        library.records.value.filter { it.active }.forEach { enqueue(it.id) }
    }

    private fun enqueue(id: String, policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP, photoWindow: Int = 0): Operation {
        val cloud = library.records.value.singleOrNull { it.id == id }?.engine?.cloud == true
        val work = OneTimeWorkRequestBuilder<MeshWorker>()
            .apply {
                // Local-only Wi-Fi can reach a paired PC without a validated Internet connection.
                if (cloud) setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            }
            .setInputData(workDataOf("mesh" to id, "photoWindow" to photoWindow))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .build()
        return WorkManager.getInstance(context).enqueueUniqueWork(WORK_KEY + id, policy, work)
    }

    private fun requireEnabled() {
        check(StudioPreferences.read(context).meshEnabled) { "3D · Enable 3D Studio in Plugins & Tools." }
    }

    private val tripo by lazy { TripoProfile(context) }

    internal fun observeTripoEnabled() = settings.observeFeatureSettings().map { it.isToolPluginEnabled(ToolPluginId.TRIPO) }

    private suspend fun allowTripo() {
        check(settings.getFeatureSettings().isToolPluginEnabled(ToolPluginId.TRIPO)) { "3D · Enable Tripo 3D in Plugins & Tools to continue." }
        check(!privacy.state.value.enabled) { "3D · Private mode only allows local viewing." }
        PrivacyModeStore.requireUnprotectedTransport()
    }

    internal suspend fun tripoOffer(): MeshEngine? {
        allowTripo()
        return tripo.revision()?.let(::tripoEngine)
    }

    internal suspend fun editTripo(key: String?): MeshEngine? {
        allowTripo()
        if (key == null) tripo.clear() else tripo.save(key)
        return tripoOffer()
    }

    private suspend fun checkTripoAccess(row: MeshRecord): String {
        allowTripo()
        owner(row)
        val key = checkNotNull(tripo.key(row)) { TRIPO_CHANGED }
        if (row.remote.isEmpty() && row.tripoSources.isNotEmpty()) {
            row.requireCurrentImages(StudioLibrary.get(context).jobs.value)
        }
        return key
    }

    private suspend fun authorizeTripo(row: MeshRecord): String {
        val live = library.records.value.singleOrNull { it.id == row.id }
        check(live != null && live.active && live.engine == row.engine && live.remote == row.remote && live.roomId == row.roomId && live.roomCreated == row.roomCreated) {
            "3D · Tracking changed. Open the job again."
        }
        val key = checkTripoAccess(live)
        check(library.records.value.any { it.id == row.id && it.active && it.remote == row.remote && it.engine == row.engine && it.tripoSources == row.tripoSources }) {
            "3D · Tracking changed. Open the job again."
        }
        if (live.remote.isBlank()) requireEnabled()
        return key
    }

    private suspend fun profiles(cloud: Boolean): List<PlatformV2> {
        check(!privacy.state.value.enabled) { "3D · Private mode only allows local viewing." }
        val all = settings.observePlatformV2s().first()
        return all.filter { p ->
            studioProfileMatches(p, route(cloud)) &&
                all.count { it.uid == p.uid } == 1 &&
                !settings.providerActivationRequired(p)
        }
    }

    private suspend fun routing(profile: PlatformV2): JsonObject = try {
        meshCloudRouting(profile.apiUrl, providers.policy(profile))
    } catch (_: IllegalArgumentException) {
        // Invalid overrides and unsupported provider constraints cannot be dropped to make a job fit.
        throw MeshCloudBlocked(setOf(MeshCloudRestriction.ROUTING))
    }

    internal suspend fun downloads(engine: MeshEngine, row: MeshDownload?): List<MeshDownload> = withContext(Dispatchers.IO) {
        requireEnabled()
        require(!engine.cloud && !engine.tripo)
        val profile = selectedProfile(engine)
        val client = providers.transport(profile, route(false), directImageGateway = true)
        engine.checkAuthority(client.authority)
        val doc = if (row == null) client.json("$MESH_PATH/bundles") else client.json(row.path(), JsonObject(emptyMap()))
        meshDownloads(doc)
    }

    internal suspend fun discover(cloud: Boolean): List<MeshEngine> = discover(cloud, false, null)

    internal suspend fun discoverForImage(uid: String?): List<MeshEngine> = discover(false, true, uid)

    private suspend fun discover(cloud: Boolean, forImage: Boolean, uid: String?): List<MeshEngine> = withContext(Dispatchers.IO) {
        requireEnabled()
        val available = profiles(cloud)
        // Do not wait for unrelated PCs or infer consent from whichever PC happens to respond first.
        val candidates = if (forImage) {
            val selected = available.singleOrNull { uid == null || it.uid == uid }
                ?: error("3D · Select Gateway and choose a computer for this image.")
            listOf(selected)
        } else {
            available
        }
        val found = meshOffers(candidates) { profile ->
            val reviewedRouting = if (cloud) routing(profile) else null
            val client = providers.transport(profile, route(cloud), directImageGateway = !cloud)
            val doc = meshModels(cloud) { client.json(it) }
            val name = profile.name.take(64)
            if (cloud) {
                discoverRouterMeshes(doc, profile.uid, client.authority, name).map { it.copy(reviewedRouting = reviewedRouting) }
            } else {
                discoverLocalMeshes(doc, profile.uid, client.authority, name)
            }
        }
        if (found.isEmpty()) {
            error(if (cloud) "3D · Enable an OpenRouter Global profile first." else "3D · Enable a Gateway profile and check the private connection.")
        }
        found
    }

    private suspend fun owner(row: MeshRecord): MeshRecord? {
        val parent = row.checkMeshAccess(privacy.state.value.enabled, library.records.value, rooms::getChatRoom)
        if (row.remote.isEmpty() && row.tripoSources.isNotEmpty()) {
            val studio = StudioLibrary.get(context)
            studio.load()
            row.checkStudioSources({ studio.jobs.value }, rooms::getChatRoom)
        }
        return parent
    }

    private suspend fun selectedProfile(engine: MeshEngine): PlatformV2 =
        profiles(engine.cloud).singleOrNull { it.uid == engine.uid }
            ?: if (engine.cloud) {
                throw MeshCloudBlocked(setOf(MeshCloudRestriction.CHANGED))
            } else {
                error("3D · Gateway profile unavailable. Select the engine again.")
            }

    private suspend fun authorize(row: MeshRecord, policy: JsonObject) {
        val engine = requireNotNull(row.engine)
        val fresh = selectedProfile(engine)
        if (engine.cloud) confirmMeshRouting(policy, routing(fresh))
        engine.checkAuthority(providers.transport(fresh, route(engine.cloud), directImageGateway = !engine.cloud).authority)
        val live = library.records.value.singleOrNull { it.id == row.id }
        check(live != null && live.active == row.active) { "3D · Tracking changed. Open the job again." }
        // The same client may poll after submission. Use the current phase during discovery.
        if (live.phase == "queued") {
            if (live.imageShortcut) {
                val settings = StudioPreferences.read(context)
                if (!live.allowSubmission(settings.meshEnabled, settings.imageEnabled)) throw MeshUploadDisabled()
            } else {
                requireEnabled()
            }
        }
        owner(if (row.phase == "queued" && live.phase == "sending") row else live)
    }

    private fun MeshEngine.checkAuthority(current: String) {
        if (current == authority) return
        if (cloud) throw MeshCloudBlocked(setOf(MeshCloudRestriction.CHANGED))
        error("3D · Gateway connection changed. Select the engine again.")
    }

    private suspend fun bind(row: MeshRecord): Pair<StudioTransport, JsonObject> {
        val engine = requireNotNull(row.engine)
        owner(row)
        require(!engine.tripo)
        val profile = selectedProfile(engine)
        val policy = if (engine.cloud) routing(profile) else JsonObject(emptyMap())
        row.confirmReviewedRouting(policy)
        val client = providers.transport(
            profile,
            route(engine.cloud),
            beforePost = {
                if (row.phase == "queued") {
                    val settings = StudioPreferences.read(context)
                    if (!row.allowSubmission(settings.meshEnabled, settings.imageEnabled)) throw MeshUploadDisabled()
                    if (row.tripoSources.isNotEmpty()) {
                        row.confirmPhotoUpload(library.records.value.singleOrNull { it.id == row.id }, StudioLibrary.get(context).jobs.value)
                    }
                }
            },
            authorize = { authorize(row, policy) },
            directImageGateway = !engine.cloud
        )
        engine.checkAuthority(client.authority)
        return client to policy
    }

    internal suspend fun start(row: MeshRecord, inputs: List<MeshInput>) = withContext(Dispatchers.IO) {
        requireEnabled()
        val engine = requireNotNull(row.engine)
        library.load()
        check(inputs.size == row.refs && row.refs <= 4)
        require(row.options.validFor(engine, row.operation)) { "3D · Review the input and selected engine settings before sending." }
        if (row.operation == "smoke") require(!engine.cloud && inputs.isEmpty() && "smoke" in engine.operations)
        val staged = if (row.operation == "generate" && inputs.isNotEmpty()) {
            val studio = StudioLibrary.get(context)
            studio.load()
            row.trackStudioSources(inputs, studio.root, File(context.cacheDir, "studio-private"), studio.jobs.value)
        } else {
            row
        }
        // Binding is local. Reject changed permissions while the form and references are still available.
        val reviewed = if (engine.tripo) {
            require(row.phase == "queued" && row.remote.isEmpty())
            checkTripoAccess(staged)
            null
        } else if (engine.cloud) {
            require(row.operation == "generate")
            bind(staged).second
        } else {
            null
        }
        val parent = if (engine.cloud) null else owner(staged)
        val dir = library.directory(row.id)
        requireStudioSpace(dir, 96 * STUDIO_MIB, mesh = true)
        check(dir.mkdirs())
        try {
            inputs.forEachIndexed { index, input ->
                val file = File(dir, "ref-$index")
                if (row.operation == "generate") {
                    stagePhoto(context, input, file, engine)
                } else {
                    val source = library.artifact(requireNotNull(parent))
                    require(source.length() <= engine.limit) { "3D · Model exceeds the Gateway upload limit." }
                    source.inputStream().use { copyBounded(it, file, engine.limit.toLong()) }
                }
            }
            engine.checkReferences(List(row.refs) { File(dir, "ref-$it") })
            if (engine.tripo) {
                checkTripoAccess(staged)
            } else if (reviewed != null && inputs.isNotEmpty()) {
                confirmMeshRouting(reviewed, bind(staged).second)
            } else {
                owner(staged)
            }
            currentCoroutineContext().ensureActive()
            requireEnabled()
            library.insert(staged)
        } catch (error: Exception) {
            dir.deleteRecursively()
            throw error
        }
        library.confirmQueue(staged) { enqueue(staged.id).await() }
    }

    /** Wake the existing read loop. Never repost, rediscover a renderer or cancel a running job. */
    internal suspend fun checkPhoto(id: String) = withContext(Dispatchers.IO) {
        var legacy = false
        var changed = false
        val row = library.change(id) {
            changed = it.canCheckPhoto
            legacy = changed && it.photoFailures == 0
            it.checkPhotoNow()
        }
        if (changed) {
            // Older builds left a delayed WorkManager retry instead of a live watch to wake.
            // The nonzero window makes even a replacement strictly read-only.
            val policy = if (legacy) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
            library.confirmQueue(row) { enqueue(id, policy, photoWindow = 1).await() }
        }
    }

    internal suspend fun resume(id: String) = withContext(Dispatchers.IO) {
        library.records.value.singleOrNull { it.id == id }?.let {
            if (it.remote.isEmpty()) requireEnabled()
            if (it.engine?.tripo == true) {
                checkTripoAccess(it)
            } else if (it.remote.isEmpty() && it.tripoSources.isNotEmpty()) {
                owner(it)
            }
        }
        val row = library.change(id) {
            require(it.canResume)
            if (it.remote.isEmpty()) requireEnabled()
            if (it.phase == "unsent") {
                it.copy(phase = "queued", status = "Waiting to send")
            } else {
                it.copy(phase = "running", status = "Resuming", percent = null, checkingPhoto = false, photoFailures = 0)
            }
        }
        // The previous worker may still be winding down when the user resumes.
        library.confirmQueue(row) { enqueue(id, ExistingWorkPolicy.REPLACE).await() }
    }

    internal suspend fun stop(id: String) = withContext(Dispatchers.IO) {
        var downloading = false
        val row = library.change(id) {
            downloading = it.imageShortcut && it.phase == "downloading"
            it.stopTracking()
        }
        if (row.phase !in setOf("stopped", "paused")) return@withContext
        library.purgeInputs(row)
        WorkManager.getInstance(context).cancelUniqueWork(WORK_KEY + id)
        if (!downloading && row.engine?.cloud == false && row.remote.isNotBlank()) {
            val doc = bind(row).first.json("$MESH_PATH/jobs/${safeRemote(row.remote, false)}/cancel", JsonObject(emptyMap()))
            library.change(id) { if (it.phase == "paused" && doc.str("status") == "cancelled") it.copy(phase = "stopped", status = "Cancelled") else it }
        }
    }

    private suspend fun active(id: String, action: (MeshRecord) -> MeshRecord): MeshRecord = library.change(id) {
        if (!it.active) throw CancellationException("Tracking stopped")
        action(it)
    }

    private suspend fun receive(
        row: MeshRecord,
        verify: suspend () -> Unit,
        download: suspend (File, String) -> String
    ) {
        val id = row.id
        val dir = library.directory(id)
        val ext = meshExtensions.getValue(row.operation)
        requireStudioSpace(dir, if (ext == "glb") GLB_LIMIT.toLong() else 96 * STUDIO_MIB, mesh = true)
        val tmp = File.createTempFile("receiving.", ".$ext", dir)
        try {
            val receipt = download(tmp, ext)
            if (row.operation == "turntable") MeshFrames(tmp, row.options.frames, minOf(1024, row.options.texture)).validate()
            val facts = if (ext == "glb") {
                val mesh = inspectGlb(tmp)
                val warning = if (mesh.degenerateTriangles > 0) " · ${mesh.degenerateTriangles} collapsed" else ""
                " · ${mesh.triangles} triangles · ${mesh.materials} materials$warning"
            } else {
                ""
            }
            verify()
            active(id) {
                val file = "model.$ext"
                check(tmp.renameTo(File(dir, file)))
                it.copy(phase = "done", file = file, status = "Ready", receipt = receipt + facts)
            }
        } finally {
            tmp.delete()
        }
    }

    private suspend fun runTripo(initial: MeshRecord): Boolean {
        val id = initial.id
        var row = initial
        val client = TripoClient { authorizeTripo(row) }
        if (row.phase == "queued") {
            val remote = client.submit(row, library.directory(id)) {
                val binding = row.bindTripoKey(authorizeTripo(row))
                row = active(id) {
                    check(it.phase == "queued")
                    it.copy(phase = "sending", status = "Submitting once to Tripo", tripoKeyBinding = binding)
                }
            }
            row = withContext(NonCancellable) {
                library.change(id) { it.acceptTripoTask(remote) }
            }
        }
        library.purgeInputs(row)
        if (!row.active) return true
        // Never replay a paid creation after a timeout, cancellation or process death.
        if (row.remote.isBlank()) {
            active(id) { it.copy(phase = "failed", status = "Submission uncertain. Check Tripo activity before repeating.") }
            return true
        }
        repeat(24) {
            val data = client.task(row.remote)
            row = active(id) { it.tripoProgress(data) }
            if (!row.active) return true
            if (row.phase == "downloading") {
                receive(row, { checkTripoAccess(row) }) { tmp, _ ->
                    authorizeTripo(row)
                    StudioDownloads.mesh(data.obj("output").str("model_url")) {
                        streamMeshArtifact(it.bodyAsChannel(), tmp, null)
                    }
                    row.receipt
                }
                return true
            }
            delay(3000)
        }
        return false
    }

    // A late discovery failure must never erase an accepted job or reopen a submission.
    private suspend fun holdQueuedPhoto(id: String): Boolean = !active(id) {
        if (it.imageShortcut && it.phase == "queued" && it.remote.isEmpty()) it.holdPhoto() else it
    }.active

    /** Bound only the small job-status GET. A GLB download and the original POST have their own limits. */
    private suspend fun readPhotoStatus(row: MeshRecord, read: suspend () -> JsonObject): JsonObject? {
        check(row.canFollowPhoto && row.phase == "running")
        return try {
            withTimeoutOrNull(10_000L) { read() }
        } catch (failure: StudioHttpFailure) {
            if (failure.code != 408 && failure.code !in 500..599) throw failure
            null
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            null
        }
    }

    private suspend fun runRemote(id: String, pollOnly: Boolean): Boolean {
        var row = library.records.value.singleOrNull { it.id == id && it.active } ?: return true
        if (pollOnly && !row.canFollowPhoto) return true
        val engine = requireNotNull(row.engine)
        if (row.phase == "queued") {
            val settings = StudioPreferences.read(context)
            if (!row.allowSubmission(settings.meshEnabled, settings.imageEnabled)) {
                if (row.imageShortcut) {
                    return holdQueuedPhoto(id)
                }
                active(id) { it.copy(status = "Paused · Enable 3D Studio to continue.") }
                return false
            }
        }
        if (row.phase == "queued") requireStudioSpace(library.directory(id), 96 * STUDIO_MIB, mesh = true)
        if (engine.tripo) return runTripo(row)
        val (client, provider) = bind(row)
        val base = if (engine.cloud) ROUTER_3D else "$MESH_PATH/jobs"
        val dir = library.directory(id)
        if (row.phase == "queued") {
            val body = row.uploadBody(dir, provider) { client.json(it) }
            owner(row)
            row = active(id) {
                check(it.phase == "queued")
                it.copy(phase = "sending", status = "Submitting once", remote = if (engine.cloud) "" else id)
            }
            val response = try {
                client.json(base, body)
            } catch (_: MeshUploadDisabled) {
                active(id) { it.disabledBeforeUpload() }
                return true
            } catch (blocked: MeshCloudBlocked) {
                // The transport's authorization callback runs before the POST. Never label this an uncertain charge.
                active(id) { it.copy(phase = "failed", status = meshError(blocked)) }
                return true
            }
            val remote = safeRemote(response.str("id"), engine.cloud)
            check(engine.cloud || remote == id)
            row = if (engine.cloud) {
                withContext(NonCancellable) { library.change(id) { it.acceptRouterTask(remote) } }
            } else {
                active(id) { it.copy(phase = "running", remote = remote, status = "Submitted") }
            }
            if (!row.active) return true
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
        var misses = 0
        repeat(if (engine.cloud) 12 else 24) {
            val doc = if (row.canFollowPhoto && row.phase == "running") {
                readPhotoStatus(row) { client.json(path) }
            } else {
                client.json(path)
            }
            if (doc == null) {
                row = active(id) { it.missedPhotoStatus() }
                if (!row.active) return true
                // A tap changes this job's journal entry. Delay is cancellable and a tap just
                // before collection is observed too. Another photo cannot wake this worker.
                withTimeoutOrNull(row.photoRetryMillis) {
                    library.records.first { records -> records.none { it.id == id && it.canCheckPhoto } }
                }
                row = active(id) { it.checkPhotoNow() }
                // Bound work per invocation, including slow connections. The continuation uses
                // the same WorkManager chain and the persisted count of consecutive failures.
                if (++misses >= 3) return false
                return@repeat
            }
            row = active(id) { it.reconcile(doc) }
            if (!row.active) return true
            if (row.phase == "downloading") {
                receive(row, { authorize(row, provider) }) { tmp, ext ->
                    if (engine.cloud) {
                        val signed = client.exchange("$path/content") { response ->
                            require(response.status.value == 302)
                            requireNotNull(response.headers[HttpHeaders.Location])
                        }
                        authorize(row, provider)
                        StudioDownloads.mesh(signed) { streamMeshArtifact(it.bodyAsChannel(), tmp, null) }
                        row.receipt
                    } else {
                        val artifact = doc.arr("artifacts").filterIsInstance<JsonObject>().first { a -> a.str("name").endsWith(".$ext", true) }
                        val name = artifact.str("name")
                        require(name.matches(Regex("[a-zA-Z0-9_-][a-zA-Z0-9_.-]{0,100}")))
                        client.exchange("$path/artifacts/$name") { streamMeshArtifact(it.bodyAsChannel(), tmp, artifact) }
                        meshReceipt(row.operation, doc.obj("metadata"))
                    }
                }
                return true
            }
            delay(if (engine.cloud) 7000 else 3000)
        }
        return false
    }

    internal suspend fun process(id: String, attempt: Int, photoWindow: Int = 0): Boolean {
        library.load()
        var finished = true
        try {
            finished = withTimeout(240000) { runRemote(id, pollOnly = photoWindow != 0) }
            if (!finished) {
                val row = library.records.value.singleOrNull { it.id == id && it.active } ?: return true
                val next = row.nextPhotoWindow(photoWindow)
                if (next != null) {
                    // Healthy progress is not a network failure. Append a read-only worker under
                    // the same cancellation key, and acknowledge it before finishing this one.
                    withTimeout(15_000L) { enqueue(id, ExistingWorkPolicy.APPEND, next).await() }
                    finished = true
                } else if (row.canFollowPhoto || attempt >= 22 && row.remote.isNotEmpty()) {
                    active(id) { it.copy(phase = "paused", status = "Still pending. Resume to check this job.") }
                    finished = true
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException && e !is TimeoutCancellationException) throw e
            currentCoroutineContext().ensureActive()
            if (library.records.value.none { it.id == id && it.active }) return true
            if (e is MeshUploadDisabled) return holdQueuedPhoto(id)
            if (e is StudioSourceChanged) {
                // The transport refused to send. A reserved Gateway ID cannot be polled or retried.
                active(id) { it.copy(phase = "failed", remote = "", status = meshError(e)) }
                return true
            }
            val code = (e as? StudioHttpFailure)?.code ?: (e as? TripoRejected)?.httpCode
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
        val photoWindow = inputData.getInt("photoWindow", 0)
        if (manager.process(id, runAttemptCount, photoWindow)) Result.success() else Result.retry()
    }
}
