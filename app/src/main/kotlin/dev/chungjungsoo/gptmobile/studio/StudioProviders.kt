package dev.chungjungsoo.gptmobile.studio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import dagger.hilt.android.EntryPointAccessors
import dev.chungjungsoo.gptmobile.RuntimePlugin
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.github.engineeringConfig
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterPolicy
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import io.ktor.http.HttpMethod
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import kotlin.math.sqrt
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/** All provider credentials are resolved afresh from enabled profiles. There is no route fallback. */
internal class StudioProviders(private val context: Context) {
    private val dependencies by lazy {
        EntryPointAccessors.fromApplication(context.applicationContext, StudioProviderDependencies::class.java)
    }
    private val discovery = Semaphore(2)
    private val imageCatalogCache = StudioImageCatalogCache(File(context.noBackupFilesDir, "studio-image-catalog"))

    private fun deviceModel(): StudioModel? {
        if (!RuntimePlugin.IMAGES.available && !RuntimePlugin.IMAGES.companionInstalled) return null
        val file = ImageStudioModels.model(context) ?: return null
        return StudioModel(
            StudioRoute.DEVICE, "device-sd", "Stable Diffusion · ${file.extension.uppercase()}",
            operations = studioActions(0, 1) - StudioOperation.REMOVE_BACKGROUND, maxReferences = 1,
            ratios = listOf("1:1"), resolutions = listOf("512"), supportsSeed = true, supportsNegative = true,
            supportsSteps = true, price = "Offline",
            authority = "${file.extension}-${file.length()}-${file.lastModified()}"
        )
    }

    internal suspend fun transport(
        profile: PlatformV2?,
        route: StudioRoute,
        beforePost: () -> Unit = {},
        authorize: suspend () -> Unit = {},
        directImageGateway: Boolean = false
    ): StudioTransport {
        PrivacyModeStore.requireUnprotectedTransport()
        if (directImageGateway) {
            require(route == StudioRoute.GATEWAY && profile != null)
            return StudioTransport(dependencies.imageNetwork()(), null, profile, route, null, authorize, beforePost, directStudio = true)
        }
        val control = if (route == StudioRoute.GATEWAY) dependencies.imageOwner() else null
        val identity = control?.identity(requireNotNull(profile).engineeringConfig())
        return StudioTransport(dependencies.imageNetwork()(), control, profile, route, identity, authorize, beforePost)
    }

    internal suspend fun policy(profile: PlatformV2): StudioRouterPolicy {
        val settings = profile.providerConnectionUid?.takeIf { it.isNotBlank() }?.let {
            dependencies.imageRouterSettings().loadSettings(it)
        }
        val routing = OpenRouterPolicy.resolve(settings?.routing, OpenRouterPolicy.decodeProfile(profile.openRouterRouting).second)
        return StudioRouterPolicy(routing, settings)
    }

    suspend fun models(profiles: List<PlatformV2>, route: StudioRoute): List<StudioModel> = withContext(Dispatchers.IO) {
        if (route == StudioRoute.DEVICE) {
            return@withContext listOfNotNull(
                deviceModel(),
                StudioDeviceVision.model.takeIf { StudioDeviceVision.installed(context) }
            )
        }
        PrivacyModeStore.requireUnprotectedTransport()
        if (route == StudioRoute.FREE) {
            val connected = FreeProfiles.models(context, StudioPreferences.read(context))
            val (bridged, direct) = connected.partition { freeSource(it.provider).onPc }
            if (bridged.isEmpty()) return@withContext direct
            val gateways = profiles.filter { studioProfileMatches(it, StudioRoute.GATEWAY) && profiles.count { p -> p.uid == it.uid } == 1 }
            return@withContext direct + coroutineScope {
                gateways.map { profile ->
                    async {
                        discovery.withPermit {
                            try {
                                val client = transport(profile, StudioRoute.GATEWAY, directImageGateway = true)
                                val response = client.json("$STUDIO_GATEWAY/models")
                                bridgeModels(bridged, response, client.authority, profile.uid, profile.name)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                emptyList()
                            }
                        }
                    }
                }.awaitAll().flatten()
            }
        }
        if (route == StudioRoute.HORDE) {
            val anonymous = listOf(
                StudioModel(
                    StudioRoute.HORDE,
                    "horde-image",
                    "AI Horde · Community workers",
                    ratios = listOf("1:1"),
                    resolutions = listOf("512"),
                    price = "Free",
                    supportsSeed = true
                )
            )
            return@withContext anonymous + registeredHordeModels(context)
        }
        val eligible = profiles.filter { studioProfileMatches(it, route) && profiles.count { p -> p.uid == it.uid } == 1 }
        val results = coroutineScope {
            eligible.map { profile ->
                async {
                    discovery.withPermit {
                        try {
                            val client = transport(profile, route, directImageGateway = route == StudioRoute.GATEWAY)
                            val options = when (route) {
                                StudioRoute.DEVICE, StudioRoute.FREE, StudioRoute.HORDE -> error("Select a profile route.")
                                StudioRoute.GATEWAY -> {
                                    gatewayImageModels(client.json("$STUDIO_GATEWAY/models"), profile.uid)
                                }
                                StudioRoute.GEMINI -> client.json("/models?pageSize=1000").listAt("models")
                                    .mapNotNull { geminiImageModel(it.textAt("name").orEmpty(), profile.uid) }
                                    .distinctBy { it.id }
                                    .sortedBy {
                                        if (it.id == profile.model.removePrefix("models/")) {
                                            0
                                        } else if (it.id == "gemini-nano-banana-3") {
                                            1
                                        } else {
                                            2
                                        }
                                    }
                                StudioRoute.OPENROUTER -> {
                                    val routePolicy = policy(profile)
                                    try {
                                        var dedicatedFailed = false
                                        var generalFailed = false
                                        val discovered = client.routerModels(profile.uid, profile.model, routePolicy) { dedicated, general ->
                                            dedicatedFailed = dedicated
                                            generalFailed = general
                                        }
                                        currentCoroutineContext().ensureActive()
                                        PrivacyModeStore.requireUnprotectedTransport()
                                        if (!dedicatedFailed && !generalFailed) {
                                            imageCatalogCache.save(client.authority, discovered)
                                            discovered
                                        } else {
                                            // Keep the complete snapshot's original age. Failed catalog entries
                                            // remain visible for browsing, but cannot authorize a render.
                                            val stale = imageCatalogCache.stale(client.authority).filter {
                                                (if (it.chatImage) generalFailed else dedicatedFailed) &&
                                                    discovered.none { fresh -> fresh.id == it.id }
                                            }
                                            (discovered + stale).distinctBy { it.key }
                                        }
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (failure: Exception) {
                                        currentCoroutineContext().ensureActive()
                                        PrivacyModeStore.requireUnprotectedTransport()
                                        imageCatalogCache.stale(client.authority).ifEmpty { throw failure }
                                    }
                                }
                            }
                            Result.success(
                                options.map {
                                    it.copy(
                                        authority = client.authority,
                                        label = if (eligible.size > 1) "${it.label} · ${profile.name.take(64)}" else it.label
                                    )
                                }
                            )
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            Result.failure(error)
                        }
                    }
                }
            }.awaitAll()
        }
        if (results.isNotEmpty() && results.all { it.isFailure }) throw checkNotNull(results.first().exceptionOrNull())
        results.flatMap { it.getOrNull().orEmpty() }.distinctBy { it.key }
    }

    suspend fun lookupImageModel(profiles: List<PlatformV2>, id: String): List<StudioModel> = withContext(Dispatchers.IO) {
        require(routerModelId.matches(id))
        PrivacyModeStore.requireUnprotectedTransport()
        val eligible = profiles.filter { studioProfileMatches(it, StudioRoute.OPENROUTER) && profiles.count { p -> p.uid == it.uid } == 1 }
        val results = coroutineScope {
            eligible.map { profile ->
                async {
                    discovery.withPermit {
                        try {
                            val client = transport(profile, StudioRoute.OPENROUTER)
                            val models = client.lookupRouterImageModel(id, profile.uid, policy(profile))
                            Result.success(
                                models.map {
                                    it.copy(
                                        authority = client.authority,
                                        label = if (eligible.size > 1) "${it.label} · ${profile.name.take(64)}" else it.label
                                    )
                                }
                            )
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            Result.failure(failure)
                        }
                    }
                }
            }.awaitAll()
        }
        if (results.isNotEmpty() && results.all { it.isFailure }) throw checkNotNull(results.first().exceptionOrNull())
        results.flatMap { it.getOrNull().orEmpty() }.distinctBy { it.key }
    }

    private suspend fun bound(
        model: StudioModel,
        profile: PlatformV2?,
        authorize: suspend () -> Unit = {},
        beforePost: () -> Unit = {}
    ): StudioTransport {
        require(model.profileUid == profile?.uid.orEmpty())
        if (model.route == StudioRoute.HORDE && model.provider == "horde") {
            val revision = model.authority
            val credentials = FreeProfiles.credential(context, "horde", revision)
            return StudioTransport(dependencies.imageNetwork()(), null, null, StudioRoute.HORDE, hordeKey = credentials.key, beforePost = beforePost, authorize = {
                authorize()
                check(StudioPreferences.read(context).freeProviders && FreeProfiles.revision(context, "horde") == revision) {
                    "AI Horde account changed. Refresh models."
                }
            })
        }
        val client = transport(profile, model.route, beforePost = beforePost, authorize = authorize, directImageGateway = model.route == StudioRoute.GATEWAY)
        check(client.authority == model.authority) { "Image connection changed. Select the model again." }
        return client
    }

    suspend fun cancel(model: StudioModel, profile: PlatformV2?, remoteId: String) {
        require(studioJobId.matches(remoteId))
        when (model.route) {
            StudioRoute.GATEWAY -> bound(model, profile).exchange("$STUDIO_GATEWAY/jobs/$remoteId/cancel", JsonObject(emptyMap())) { Unit }
            StudioRoute.HORDE -> bound(model, profile).exchange("$STUDIO_HORDE/status/$remoteId", verb = HttpMethod.Delete) { Unit }
            else -> Unit
        }
    }

    suspend fun render(
        request: StudioRequest,
        profile: PlatformV2?,
        jobId: String,
        remoteId: String?,
        beforePost: () -> Unit,
        authorize: suspend () -> Unit = {},
        progress: suspend (StudioProgress) -> Unit
    ): List<StudioOutput> = withContext(Dispatchers.IO) {
        request.validateStudioOptions()
        require(studioJobId.matches(jobId))
        if (remoteId != null) require(studioJobId.matches(remoteId))
        checkInputs(request, jobId)
        if (request.model == StudioDeviceVision.model && remoteId == null) {
            progress(StudioProgress("Selecting subject on this phone"))
            return@withContext listOf(StudioDeviceVision.render(context, request))
        }
        if (request.model.route == StudioRoute.DEVICE) {
            check(remoteId == null && deviceModel() == request.model) { "Install the on-device image engine and select the imported model again." }
            progress(StudioProgress("Rendering on this phone"))
            require(request.prompt.length <= 2000) { "Shorten the prompt to 2,000 characters for on-device rendering." }
            val repair = request.quality >= StudioQuality.PRO &&
                request.operation == StudioOperation.CREATE &&
                request.seed == null &&
                request.references.isEmpty() &&
                request.mask == null
            var seed = request.seed ?: Random.nextLong(0, Int.MAX_VALUE.toLong())
            for (attempt in 0..1) {
                currentCoroutineContext().ensureActive()
                if (attempt == 1) {
                    beforePost()
                    check(deviceModel() == request.model) { "Select the imported model again." }
                    progress(StudioProgress("Empty image · retrying once on this phone"))
                    seed = (seed + 1) % Int.MAX_VALUE
                }
                val bitmap = ImageStudioClient.generate(
                    context,
                    request.prompt,
                    request.negative,
                    request.steps ?: 20,
                    seed,
                    request.editStrength(),
                    request.references.firstOrNull()?.let { Uri.fromFile(File(it)) }
                )
                val bytes = try {
                    if (repair && bitmap.hasAlpha() && bitmap.config != Bitmap.Config.HARDWARE) {
                        val empty = fullyTransparent(bitmap.width, bitmap.height) { y, row ->
                            bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
                        }
                        if (empty && attempt == 0) continue
                        check(!empty) { "The local model returned two empty images. Try another prompt or model." }
                    }
                    bitmap.toPngBytes()
                } finally {
                    bitmap.recycle()
                }
                return@withContext listOf(StudioOutput(bytes, StudioReceipt(request.model.label, "Android · Stable Diffusion", "CPU", costUsd = 0.0, seed = seed)))
            }
            error("No local image was returned.")
        }
        val inputs = if (remoteId == null) encodeInputs(request) else StudioInputs()
        if (request.model.route == StudioRoute.FREE) {
            if (freeSource(request.model.provider).onPc) {
                require(remoteId == null && profile != null && request.model.profileUid == profile.uid)
                val bridge = transport(profile, StudioRoute.GATEWAY, beforePost, authorize, directImageGateway = true)
                return@withContext listOf(bridge.renderCloudBridge(context, request, inputs, jobId, progress))
            }
            return@withContext renderFree(context, request, inputs, remoteId, authorize, beforePost, progress)
        }
        val client = bound(request.model, profile, authorize, beforePost)
        currentCoroutineContext().ensureActive()
        when (request.model.route) {
            StudioRoute.GATEWAY -> client.renderGateway(request, jobId, remoteId, inputs, progress)
            StudioRoute.HORDE -> {
                if (request.model.provider == "horde") {
                    require(request.model.id == "horde-account" || validHordeName(request.model.id))
                    if (remoteId == null) FreeProfiles.usage(context, freeSource("horde"), request.count)
                } else {
                    require(request.model.id == "horde-image")
                }
                client.renderHorde(request, remoteId, progress)
            }
            StudioRoute.OPENROUTER -> client.renderRouter(request, policy(requireNotNull(profile)), remoteId, inputs, progress)
            StudioRoute.GEMINI -> {
                require(remoteId == null && geminiImageModel(request.model.id, request.model.profileUid) != null)
                progress(StudioProgress("Rendering with Gemini"))
                val response = client.json("/interactions", geminiImagePayload(request, inputs), limit = STUDIO_JSON_LIMIT)
                listOf(geminiImageOutput(response, request.model.id))
            }
            StudioRoute.DEVICE, StudioRoute.FREE -> error("No profile transport")
        }
    }

    private fun checkInputs(request: StudioRequest, jobId: String) {
        val root = File(context.noBackupFilesDir, "image-studio/library/$jobId").canonicalFile
        val privateRoot = File(context.cacheDir, "studio-private").canonicalFile
        (request.references + listOfNotNull(request.mask)).forEach { path ->
            val file = File(path).canonicalFile
            val dir = checkNotNull(file.parentFile)
            require(dir == root || (request.model.route == StudioRoute.DEVICE && dir.name == jobId && dir.parentFile?.parentFile == privateRoot))
            require(file.name.matches(Regex("(?:reference-[0-7]|selection|canvas|border)[.]png")) && file.length() in 1..40L * 1024 * 1024)
        }
    }
}

private fun Bitmap.toPngBytes(): ByteArray = ByteArrayOutputStream().use {
    check(compress(Bitmap.CompressFormat.PNG, 100, it))
    it.toByteArray()
}

/** Keep the request below the Gateway's 12 MiB JSON cap and match native mask dimensions to input 0. */
private suspend fun encodeInputs(request: StudioRequest): StudioInputs {
    if (request.references.isEmpty()) return StudioInputs()
    val mask = request.mask?.takeIf { request.model.supportsMask }
    val files = (request.references + listOfNotNull(mask)).map(::File)
    val cloudflare = request.model.route == StudioRoute.FREE && request.model.provider == "cloudflare"
    val reduce = cloudflare || files.sumOf { it.length() } > STUDIO_INPUT_LIMIT
    val pixelBudget = 1_700_000.0 / files.size
    var firstWidth = 0
    var firstHeight = 0
    var remaining = STUDIO_INPUT_LIMIT
    val encoded = files.mapIndexed { index, file ->
        currentCoroutineContext().ensureActive()
        val matte = index == request.references.size
        val bytes = if (!reduce && mask == null) {
            file.readBytes()
        } else {
            val bitmap = requireNotNull(BitmapFactory.decodeFile(file.path))
            val scale = if (cloudflare) {
                minOf(1.0, 496.0 / maxOf(bitmap.width, bitmap.height))
            } else if (reduce) {
                minOf(1.0, sqrt(pixelBudget / (bitmap.width * bitmap.height)))
            } else {
                1.0
            }
            val width = if (matte) firstWidth else (bitmap.width * scale).toInt().coerceAtLeast(1)
            val height = if (matte) firstHeight else (bitmap.height * scale).toInt().coerceAtLeast(1)
            if (index == 0) {
                firstWidth = width
                firstHeight = height
            }
            val resized = Bitmap.createScaledBitmap(bitmap, width, height, true)
            try {
                if (matte && request.model.route == StudioRoute.OPENROUTER && !request.model.id.startsWith("black-forest-labs/")) {
                    // OpenRouter markup is a transparent coloured overlay, unlike the Gateway luminance mask.
                    val overlay = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    try {
                        val row = IntArray(width)
                        for (y in 0 until height) {
                            resized.getPixels(row, 0, width, 0, y, width, 1)
                            for (i in row.indices) row[i] = ((row[i] and 255) shl 24) or 0xff0000
                            overlay.setPixels(row, 0, width, 0, y, width, 1)
                        }
                        overlay.toPngBytes()
                    } finally {
                        overlay.recycle()
                    }
                } else {
                    resized.toPngBytes()
                }
            } finally {
                if (resized !== bitmap) resized.recycle()
                bitmap.recycle()
            }
        }
        remaining -= bytes.size
        require(remaining >= 0) { "Choose smaller reference photos." }
        Base64.getEncoder().encodeToString(bytes)
    }
    return StudioInputs(encoded.take(request.references.size), if (mask == null) null else encoded.last())
}
