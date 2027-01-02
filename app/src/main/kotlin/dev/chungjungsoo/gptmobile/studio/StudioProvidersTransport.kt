package dev.chungjungsoo.gptmobile.studio

import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.chungjungsoo.gptmobile.data.agent.tool.SpecialUseAddress
import dev.chungjungsoo.gptmobile.data.context.ConfiguredDispatchAuthority
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy
import dev.chungjungsoo.gptmobile.data.github.engineeringConfig
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.FreeAiProvider
import dev.chungjungsoo.gptmobile.data.network.ApiCredentialRotator
import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import dev.chungjungsoo.gptmobile.data.network.PrivateExternalServiceGate
import dev.chungjungsoo.gptmobile.data.network.boundedResponseText
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlRepository
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPairedRequestSource
import dev.chungjungsoo.gptmobile.data.network.gateway.withConnection
import dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterIdentity
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.repository.OpenRouterSettingsRepository
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.utils.io.readAvailable
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Proxy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface StudioProviderDependencies {
    fun imageNetwork(): NetworkClient
    fun imageOwner(): GatewayControlRepository
    fun imageRouterSettings(): OpenRouterSettingsRepository
}

internal class StudioHttpFailure(val code: Int, val meshGateway: Boolean = false) :
    IllegalStateException(
        when (code) {
            401, 403 -> "Image access denied. Check Gateway Open Network mode and Image Rendering."
            402 -> "Image generation requires more credit."
            404, 405 -> "Image service or saved job unavailable. Check the selected connection."
            429 -> "Image provider is busy or rate limited. Try later."
            400, 422 -> "Image provider declined the request. Check the prompt and selected options."
            413 -> "The image provider needs smaller reference photos."
            else -> "Image provider failed (HTTP $code)."
        }
    )

internal fun studioProfileMatches(profile: PlatformV2, route: StudioRoute): Boolean {
    if (!profile.enabled || profile.uid.isBlank()) return false
    val url = profile.apiUrl.trim().trimEnd('/')
    return when (route) {
        StudioRoute.GATEWAY -> GatewayChatProfilePolicy.supportsConnection(profile)
        StudioRoute.OPENROUTER ->
            profile.compatibleType == ClientType.OPENROUTER &&
                (url.isEmpty() || url in OpenRouterIdentity.endpoints) &&
                !profile.token.isNullOrBlank()
        StudioRoute.GEMINI ->
            profile.compatibleType == ClientType.GOOGLE &&
                (url.isEmpty() || url == GEMINI_BASE || url == GEMINI_BASE.removeSuffix("/v1beta")) &&
                !profile.token.isNullOrBlank()
        else -> false
    }
}

private const val GEMINI_BASE = "https://generativelanguage.googleapis.com/v1beta"
internal const val STUDIO_JSON_LIMIT = 20 * 1024 * 1024

internal fun studioDocument(value: String): JsonObject = try {
    Json.parseToJsonElement(value) as JsonObject
} catch (_: Exception) {
    error("The image provider returned an invalid response.")
}

internal class StudioImageDownloadLimit : IllegalStateException("Image exceeds the download limit.")

internal suspend fun HttpResponse.studioBytes(limit: Int): ByteArray {
    val channel = bodyAsChannel()
    val buffer = ByteArray(16384)
    val output = ByteArrayOutputStream()
    try {
        while (true) {
            val read = channel.readAvailable(buffer, 0, buffer.size)
            if (read == -1) break
            if (read == 0) {
                yield()
                continue
            }
            if (output.size() + read > limit) throw StudioImageDownloadLimit()
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    } finally {
        channel.cancel(null)
    }
}

internal class StudioTransport(
    private val http: HttpClient,
    private val owner: GatewayPairedRequestSource?,
    private val profile: PlatformV2?,
    private val route: StudioRoute,
    private val ownerIdentity: String? = null,
    private val authorize: suspend () -> Unit = {},
    private val beforePost: () -> Unit = {},
    private val hordeKey: String = "0000000000",
    private val directStudio: Boolean = false
) {
    private val base = when (route) {
        StudioRoute.OPENROUTER -> OpenRouterIdentity.endpoint(requireNotNull(profile).apiUrl.ifBlank { OpenRouterIdentity.endpoints.first() })
        StudioRoute.GEMINI -> GEMINI_BASE
        StudioRoute.GATEWAY -> requireNotNull(profile).apiUrl.trim().trimEnd('/')
        StudioRoute.HORDE -> FreeAiProvider.AI_HORDE.apiUrl
        StudioRoute.DEVICE, StudioRoute.FREE -> error("Device renders do not use a network connection.")
    }
    val pairedGateway get() = route == StudioRoute.GATEWAY && !ownerIdentity.isNullOrBlank()
    val authority: String = profile?.let {
        OpenRouterIdentity.digest(ConfiguredDispatchAuthority.profileRevision(it) + "/" + ownerIdentity.orEmpty())
    }.orEmpty()

    init {
        require(!directStudio || route == StudioRoute.GATEWAY && owner == null && ownerIdentity == null)
        require(if (route == StudioRoute.HORDE) profile == null else profile != null && studioProfileMatches(profile, route))
    }

    suspend fun download(value: String): ByteArray {
        authorize()
        return StudioDownloads.download(value)
    }

    suspend fun json(path: String, body: JsonObject? = null, limit: Int = 2_000_000): JsonObject =
        exchange(path, body) { studioDocument(it.boundedResponseText(limit)) }

    suspend fun <T> exchange(
        path: String,
        body: JsonObject? = null,
        verb: HttpMethod = if (body == null) HttpMethod.Get else HttpMethod.Post,
        read: suspend (HttpResponse) -> T
    ): T {
        PrivacyModeStore.requireUnprotectedTransport()
        require(path.startsWith("/") && !path.startsWith("//") && '\\' !in path && '#' !in path)
        require(path.split('/').none { it == "." || it == ".." })
        val meshAlpha = route == StudioRoute.OPENROUTER && (path == "/alpha/3d" || path.startsWith("/alpha/3d/"))
        val origin = if (meshAlpha) {
            require(base == "https://openrouter.ai/api/v1")
            base.removeSuffix("/v1")
        } else {
            base
        }
        val encoded = body?.toString().orEmpty()
        val config = if (route == StudioRoute.GATEWAY && owner != null) checkNotNull(profile).engineeringConfig() else null
        authorize()
        val signed = if (config != null) {
            check(owner?.identity(config) == ownerIdentity) { "Gateway pairing changed. Select your PC again." }
            owner?.prepare(config, verb.value, path, encoded)
        } else {
            null
        }
        return signed.withConnection {
            check((signed == null) == (ownerIdentity == null)) { "Restore the original paired Gateway." }
            if (config != null) check(owner?.identity(config) == ownerIdentity) { "Gateway owner changed." }
            PrivacyModeStore.requireUnprotectedTransport()
            // The Gateway reserves its ID before upload. Check the live switch after
            // signing, even with an ID. Polls and downloads never request a new render.
            if (verb == HttpMethod.Post) beforePost()
            val key = if (directStudio) null else ApiCredentialRotator.parseKeys(profile?.token).firstOrNull()
            val longRequest = verb == HttpMethod.Post && (route in setOf(StudioRoute.GEMINI, StudioRoute.OPENROUTER) || route == StudioRoute.GATEWAY && path == STUDIO_CLOUD_BRIDGE)
            val gatewayUpload = route == StudioRoute.GATEWAY && verb == HttpMethod.Post && encoded.length > 1_048_576
            try {
                (signed?.http ?: http).prepareRequest(signed?.endpoint ?: origin + path) {
                    method = verb
                    when (route) {
                        StudioRoute.GEMINI -> {
                            header("x-goog-api-key", requireNotNull(key))
                            if (path == "/interactions") header("Api-Revision", "2026-05-20")
                        }
                        StudioRoute.OPENROUTER -> {
                            bearerAuth(requireNotNull(key))
                            header("X-OpenRouter-Cache", "false")
                        }
                        StudioRoute.GATEWAY -> {
                            if (!directStudio) {
                                (signed?.token ?: key)?.let { bearerAuth(it) }
                            }
                            signed?.headers?.forEach { (name, value) -> header(name, value) }
                        }
                        StudioRoute.HORDE -> {
                            header("Client-Agent", "Nexus-AI:2:https://github.com/tailscale-signin/GPT_Mobile_AI-improved")
                            if (verb != HttpMethod.Get) header("apikey", hordeKey)
                        }
                        StudioRoute.DEVICE, StudioRoute.FREE -> error("Offline only")
                    }
                    timeout {
                        connectTimeoutMillis = 5_000L
                        requestTimeoutMillis = when {
                            longRequest -> STUDIO_PAID_TIMEOUT_MS
                            gatewayUpload -> 210_000L
                            path.endsWith("/models") || path.endsWith("/endpoints") -> 9_000L
                            else -> 45_000L
                        }
                        socketTimeoutMillis = if (longRequest) STUDIO_PAID_TIMEOUT_MS else 45_000L
                    }
                    if (body != null) {
                        contentType(ContentType.Application.Json)
                        setBody(encoded)
                    }
                }.execute { response ->
                    val artifactRedirect = meshAlpha && verb == HttpMethod.Get && path.endsWith("/content") && response.status.value == 302
                    if (!response.status.isSuccess() && !artifactRedirect) throw StudioHttpFailure(response.status.value, route == StudioRoute.GATEWAY && path.startsWith("/gateway/3d/"))
                    read(response)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                currentCoroutineContext().ensureActive()
                throw IOException("Image connection interrupted. Check the selected provider.")
            }
        }
    }
}

/** Signed downloads are never authenticated with the generation credential or sent through a redirect. */
internal object StudioDownloads {
    internal val client by lazy {
        HttpClient(OkHttp) {
            install(PrivateExternalServiceGate)
            followRedirects = false
            install(HttpTimeout) {
                requestTimeoutMillis = 90_000L
                connectTimeoutMillis = 8_000L
            }
            engine {
                dns = Dns { host ->
                    Dns.SYSTEM.lookup(host).also { ips ->
                        if (ips.isEmpty() || ips.any(SpecialUseAddress::isSpecialUse)) throw IOException("Invalid image host.")
                    }
                }
                config {
                    proxy(Proxy.NO_PROXY)
                    followRedirects(false)
                    followSslRedirects(false)
                    retryOnConnectionFailure(false)
                    addNetworkInterceptor { chain ->
                        val peer = chain.connection()?.route()?.socketAddress?.address
                        if (peer == null || SpecialUseAddress.isSpecialUse(peer)) throw IOException("Invalid image peer.")
                        chain.proceed(chain.request())
                    }
                }
            }
        }
    }

    suspend fun mesh(value: String, read: suspend (HttpResponse) -> Unit) {
        PrivacyModeStore.requireUnprotectedTransport()
        require(allowed(value))
        client.prepareGet(value).execute { response ->
            check(response.status.value == 200)
            read(response)
        }
    }

    internal fun allowed(value: String): Boolean {
        if (value.length !in 10..16_384) return false
        val url = value.toHttpUrlOrNull() ?: return false
        return url.isHttps &&
            url.port == 443 &&
            url.username.isEmpty() &&
            url.password.isEmpty() &&
            url.fragment == null &&
            url.host.contains('.') &&
            url.host.any(Char::isLetter) &&
            !url.host.endsWith(".local") &&
            !url.host.endsWith(".localhost") &&
            ':' !in url.host
    }

    suspend fun download(value: String): ByteArray {
        PrivacyModeStore.requireUnprotectedTransport()
        require(allowed(value)) { "The image download address is invalid." }
        return try {
            client.prepareGet(value).execute { response ->
                check(response.status.isSuccess())
                val mime = response.headers[HttpHeaders.ContentType]?.substringBefore(';')
                check(mime in setOf("image/png", "image/jpeg", "image/webp", "application/octet-stream", null))
                response.studioBytes(STUDIO_OUTPUT_LIMIT)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            throw IOException("Image download failed. Reconnect before the provider link expires.")
        }
    }
}
