package dev.chungjungsoo.gptmobile.data.network

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.engine.cio.CIO
import io.ktor.client.engine.cio.CIOEngineConfig
import io.ktor.client.engine.cio.endpoint
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.engine.okhttp.OkHttpConfig
import io.ktor.client.plugins.DefaultRequest
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.logging.DEFAULT
import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.Logger
import io.ktor.client.plugins.sse.SSE
import io.ktor.client.request.header
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.serialization.kotlinx.json.json
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.ConnectionPool
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink

@Singleton
class NetworkClient @Inject constructor(
    private val httpEngine: HttpClientEngineFactory<*>
) {
    // Keep the existing 32 idle-socket budget. Search fan-out cannot evict the
    // selected model's warm socket, and protected requests never inherit it.
    private val idleConnectionPool = ConnectionPool(20, 10, TimeUnit.MINUTES)
    private val searchConnectionPool = ConnectionPool(8, 2, TimeUnit.MINUTES)
    private val maskedConnectionPool = ConnectionPool(4, 2, TimeUnit.MINUTES)
    private val gatewayReadConnectionPool = ConnectionPool(8, 5, TimeUnit.MINUTES)

    /** Metadata recovery cannot evict the provider/streaming pool or close TLS sockets on Main. */
    internal suspend fun evictIdleConnections() = withContext(Dispatchers.IO) { gatewayReadConnectionPool.evictAll() }

    private val client by lazy { createClient(idleConnectionPool) }
    private val foregroundSearch by lazy {
        createClient(searchConnectionPool, foregroundSearch = true)
    }

    internal suspend fun searchClient(): HttpClient = foregroundSearch

    private val gatewayReads by lazy { createClient(gatewayReadConnectionPool) }

    /** Only bounded gateway GETs use this pool; mutations and event streams keep the ordinary client. */
    internal fun gatewayReadClient(): HttpClient = gatewayReads

    private val maskedInference by lazy { createClient(maskedConnectionPool, maskedProvider = true) }

    internal fun maskedInferenceClient(): HttpClient = maskedInference

    private fun createClient(pool: ConnectionPool, maskedProvider: Boolean = false, foregroundSearch: Boolean = false): HttpClient = HttpClient(httpEngine) {
        install(PrivateMetadataGate) { allowMaskedProvider = maskedProvider }
        install(dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolStatisticsHttpPlugin)
        if (httpEngine == OkHttp) {
            install(ReadinessHttpPlugin)
            install(OkHttpReadinessGrant)
            install(OkHttpConversationPrivacy)
        }
        expectSuccess = false
        followRedirects = false

        // Optimize CIO engine with TCP keep-alive and connection limits when CIO is used
        if (httpEngine == CIO) {
            engine {
                (this as? CIOEngineConfig)?.apply {
                    maxConnectionsCount = 1000
                    endpoint {
                        maxConnectionsPerRoute = 100
                        pipelineMaxSize = 20
                        keepAliveTime = 300_000L
                        connectTimeout = 60_000L
                        connectAttempts = 5
                    }
                }
            }
        } else if (httpEngine == OkHttp) {
            engine {
                (this as? OkHttpConfig)?.config {
                    addInterceptor(ReadinessHttpTrace.stripHeader)
                    addInterceptor(PrivateGatewayMetadata.stripHeader)
                    addInterceptor(ConversationPrivacyHttp.bridge)
                    addInterceptor { chain -> chain.proceed(chain.request().protectMeshSubmission()) }
                    addNetworkInterceptor { chain ->
                        val request = chain.request()
                        val privacy = ConversationPrivacyHttp.policy(request)
                        privacy.recheckAuthorization()
                        if (!request.url.isHttps) {
                            val route = chain.connection()?.route()
                            if (route == null ||
                                route.proxy.type() != java.net.Proxy.Type.DIRECT ||
                                !isPrivateHttpPeer(route.socketAddress.address)
                            ) {
                                throw java.net.ProtocolException("Public provider connections require HTTPS.")
                            }
                        }
                        if (privacy.conversation?.enabled == true && !(maskedProvider && privacy.maskedProvider)) {
                            if (!PrivateGatewayMetadata.allows(request)) throw PrivateMetadataDenied()
                        }
                        chain.proceed(request)
                    }
                    eventListenerFactory(ReadinessHttpTrace.listener)
                    retryOnConnectionFailure(false)
                    connectTimeout(60, TimeUnit.SECONDS)
                    readTimeout(5, TimeUnit.MINUTES)
                    writeTimeout(5, TimeUnit.MINUTES)
                    callTimeout(0, TimeUnit.MILLISECONDS)
                    pingInterval(30, TimeUnit.SECONDS)
                    if (foregroundSearch) dispatcher(okhttp3.Dispatcher())
                    connectionPool(pool)
                }
            }
        }

        install(ContentNegotiation) {
            json(json)
        }

        install(SSE)

        install(HttpTimeout) {
            // Non-streaming calls get a generous ceiling. Streaming requests override
            // this with an unlimited request deadline and a five-minute idle timeout.
            requestTimeoutMillis = 900_000L
            connectTimeoutMillis = 60_000L
            socketTimeoutMillis = 300_000L
        }

        install(NetworkExchangeDiagnostics) {
            captureIdentity = { DiagnosticCapture(dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.diagnosticCaptureEpoch(), diagnosticSettings.generation) }
            enabled = {
                !dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.privateSessionActive &&
                    (diagnosticSettings.enabled || dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.enabled.value)
            }
            record = { capture, message -> recordNetworkDiagnostic(capture, "Network", message) }
            detailedHeadersEnabled = { resolveNetworkLogLevel(diagnosticSettings.detailedHeaders) == LogLevel.HEADERS }
            sensitiveHeader = ::isSensitiveHeader
            recordHeaders = { capture, message -> recordNetworkDiagnostic(capture, "NetworkHeaders", message) }
        }

        install(DefaultRequest) {
            header(HttpHeaders.ContentType, ContentType.Application.Json)
        }
    }

    operator fun invoke(): HttpClient = client

    companion object {
        private data class DiagnosticSettings(val enabled: Boolean = false, val detailedHeaders: Boolean = false, val generation: Long = 0)

        @Volatile private var diagnosticSettings = DiagnosticSettings()

        @Synchronized
        internal fun configureDiagnostics(enabled: Boolean, detailedHeaders: Boolean) {
            val current = diagnosticSettings
            if (current.enabled != enabled || current.detailedHeaders != detailedHeaders) {
                diagnosticSettings = DiagnosticSettings(enabled, detailedHeaders, current.generation + 1)
            }
        }

        private data class DiagnosticCapture(val epoch: Long, val settingsGeneration: Long)

        @Synchronized
        private fun recordNetworkDiagnostic(identity: Any?, tag: String, message: String) {
            val capture = identity as? DiagnosticCapture ?: return
            val settings = diagnosticSettings
            if (capture.settingsGeneration != settings.generation) return
            if (tag == "NetworkHeaders" && !settings.detailedHeaders) return
            val correlated = LocalMetadataReadAttempt.correlateLog(message)
            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.recordCapturedOrMirror(
                capture.epoch,
                tag,
                correlated,
                mirror = if (settings.enabled) ({ sanitized -> Logger.DEFAULT.log(sanitized) }) else null
            )
        }

        // Default JSON config (used for most APIs)
        val json = Json {
            isLenient = true
            ignoreUnknownKeys = true
            allowSpecialFloatingPointValues = true
            useArrayPolymorphism = false
            encodeDefaults = true
            explicitNulls = false
        }

        // OpenAI-specific JSON config with "type" discriminator for MessageContent
        val openAIJson = Json {
            isLenient = true
            ignoreUnknownKeys = true
            allowSpecialFloatingPointValues = true
            useArrayPolymorphism = false
            classDiscriminator = "type"
            encodeDefaults = true
            explicitNulls = false
        }

        internal fun resolveNetworkLogLevel(detailedHeaders: Boolean = false): LogLevel = if (detailedHeaders) LogLevel.HEADERS else LogLevel.NONE

        internal fun isPrivateHttpPeer(address: java.net.InetAddress?): Boolean {
            if (address == null || address.isAnyLocalAddress || address.isMulticastAddress) return false
            val bytes = address.address
            return address.isLoopbackAddress ||
                address.isSiteLocalAddress ||
                address.isLinkLocalAddress ||
                (bytes.size == 4 && bytes[0].toInt() == 100 && (bytes[1].toInt() and 255) in 64..127) ||
                (bytes.size == 16 && (bytes[0].toInt() and 254) == 252)
        }

        // Profiles may supply arbitrary vendor-specific headers. Only retain header
        // values with a defined, non-personal meaning in HTTP diagnostics.
        internal fun isSensitiveHeader(header: String): Boolean =
            header.lowercase(java.util.Locale.ROOT) !in diagnosticHeaders

        private val diagnosticHeaders = setOf(
            "content-length",
            "transfer-encoding",
            "connection",
            "retry-after",
            "content-type"
        )
    }
}

/** A 503 with Retry-After 0 must not replay a chargeable 3D creation, even on a healthy connection. */
internal fun Request.protectMeshSubmission(): Request {
    if (method != "POST" || url.host != "openrouter.ai" || !url.isHttps || url.port != 443 || url.encodedPath != "/api/alpha/3d") return this
    val original = body ?: return this
    if (original.isOneShot()) return this
    val once = object : RequestBody() {
        override fun isOneShot() = true
        override fun contentType() = original.contentType()
        override fun contentLength() = original.contentLength()
        override fun writeTo(sink: BufferedSink) = original.writeTo(sink)
    }
    return newBuilder().method(method, once).build()
}

internal suspend fun NetworkClient.inferenceClient(): HttpClient =
    if (kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.privacy.MaskedProviderCall.Key] != null) maskedInferenceClient() else invoke()
