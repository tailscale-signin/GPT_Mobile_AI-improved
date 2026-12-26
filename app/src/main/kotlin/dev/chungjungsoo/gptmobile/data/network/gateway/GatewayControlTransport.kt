package dev.chungjungsoo.gptmobile.data.network.gateway

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.network.boundedMetadata
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.Url
import io.ktor.http.contentType
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Signature
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool

internal fun interface GatewayControlSigner {
    suspend fun sign(alias: String, bytes: ByteArray): String
}

/** The private key never leaves this Android installation or enters a backup. */
@Singleton
internal class GatewayControlDeviceKeys @Inject constructor() : GatewayControlSigner {
    private val lock = Any()

    suspend fun publicKey(alias: String): String = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (!store.containsAlias(alias)) {
                KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
                    initialize(
                        KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                            .setDigests(KeyProperties.DIGEST_SHA256)
                            .build()
                    )
                }.generateKeyPair()
            }
            Base64.getEncoder().encodeToString(store.getCertificate(alias).publicKey.encoded)
        }
    }

    override suspend fun sign(alias: String, bytes: ByteArray): String = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val key = store.getKey(alias, null) as? java.security.PrivateKey ?: error("Pair this Android installation again on the Gateway.")
            Base64.getEncoder().encodeToString(
                Signature.getInstance("SHA256withECDSA").run {
                    initSign(key)
                    update(bytes)
                    sign()
                }
            )
        }
    }
}

internal fun gatewayControlSigningText(installationId: String, method: String, path: String, time: Long, nonce: String, body: String): String {
    require(method in setOf("GET", "POST", "PATCH", "PUT", "DELETE"))
    require((path.startsWith("/gateway/") || method == "POST" && path == "/chat/completions") && !path.contains('#') && path.none(Char::isISOControl))
    require(installationId.matches(Regex("[A-Za-z0-9_.:-]{1,160}")) && nonce.matches(Regex("[a-f0-9]{32}")) && time > 0)
    return "gptmobile-control-v1\n$installationId\n$method\n$path\n$time\n$nonce\n${gatewayControlDigest(body)}"
}

internal fun gatewayControlCanonicalPath(endpoint: String, path: String): String {
    require((path.startsWith("/gateway/") || path == "/chat/completions") && !path.contains('#') && !path.contains('\\') && path.none(Char::isISOControl))
    val url = Url(gatewayControlEndpoint(endpoint) + path)
    return url.encodedPath + url.encodedQuery.takeIf(String::isNotEmpty)?.let { "?$it" }.orEmpty()
}

/** A self-signed local certificate is trusted only after the owner supplies its exact fingerprint. */
internal class GatewayCertificatePin(private val fingerprint: String) : X509TrustManager {
    init {
        require(fingerprint.matches(Regex("[a-f0-9]{64}")))
    }
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = throw CertificateException("Gateway client certificates are unsupported.")
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("Gateway certificate is missing.")
        leaf.checkValidity()
        val observed = MessageDigest.getInstance("SHA-256").digest(leaf.encoded)
        val expected = fingerprint.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        if (!MessageDigest.isEqual(observed, expected)) throw CertificateException("Gateway certificate changed. Pair with the selected PC again.")
    }
}

internal class GatewaySignedRequest(
    private val requestHttp: HttpClient?,
    val endpoint: String,
    val token: String,
    val headers: Map<String, String>,
    val connectionIdentity: String = gatewayControlDigest("$endpoint|$token"),
    private val connection: GatewayConnectionOwner.Lease<GatewayConnectionResources>? = null
) {
    private var dispatchGuard: (suspend (() -> Unit) -> Unit)? = null
    private var responseGuard: (suspend () -> Unit)? = null
    val http: HttpClient get() = connection?.resource?.http ?: requireNotNull(requestHttp)

    fun requestHeaders(existing: Map<String, String>): Map<String, String> = existing.filterKeys { name ->
        !name.equals("Authorization", true) && headers.keys.none { it.equals(name, true) }
    } + headers

    internal fun guardDispatch(guard: suspend (() -> Unit) -> Unit) {
        check(dispatchGuard == null)
        dispatchGuard = guard
    }

    internal fun guardResponse(guard: suspend () -> Unit) {
        check(responseGuard == null)
        responseGuard = guard
    }

    internal suspend fun acceptResponse() = responseGuard?.invoke()

    internal suspend fun begin() {
        val start = {
            connection?.begin()
            Unit
        }
        dispatchGuard?.invoke(start) ?: start()
    }

    internal suspend fun release() = withContext(NonCancellable + Dispatchers.IO) { connection?.release() }

    suspend fun evictIdleConnections() = withContext(Dispatchers.IO) { connection?.evictIdle() }
}

/** Every signed request owns its client until the response consumer exits, including streams. */
internal suspend fun <T> GatewaySignedRequest?.withConnection(action: suspend () -> T): T = try {
    this?.begin()
    action().also { this?.acceptResponse() }
} finally {
    this?.release()
}

/** One logical GET may retry only its original authenticated route and selected idle pool. */
internal class GatewayReadConnectionAttempt(private val endpoint: String, private val ordinaryEviction: suspend () -> Unit) {
    private var selected = false
    private var identity: String? = null
    private var paired: GatewaySignedRequest? = null
    val selectedEndpoint: String get() = paired?.endpoint ?: endpoint

    fun select(request: GatewaySignedRequest?) {
        if (selected) check(identity == request?.connectionIdentity) { "The authenticated Gateway route changed during a read. Refresh the original connection before retrying." }
        selected = true
        identity = request?.connectionIdentity
        paired = request
    }

    suspend fun evictIdleConnections() {
        val request = paired
        if (request == null) ordinaryEviction() else request.evictIdleConnections()
    }
}

internal fun gatewayControlConnectionAuthority(binding: GatewayControlBinding): String = gatewayControlDigest(
    listOf(
        binding.originalEndpoint, binding.endpoint, binding.fingerprint, binding.installationId, binding.principalId,
        binding.deviceId, binding.keyAlias, gatewayControlDigest(binding.token), binding.connectedAccount.toString()
    ).joinToString("\n")
)

internal data class GatewayConnectionResources(val http: HttpClient, val pool: ConnectionPool)
internal data class GatewayControlResponse(val status: Int, val body: String)

/** No redirects, implicit retries, shared inference credentials, diagnostic logging or public trust fallback. */
@Singleton
internal class GatewayControlTransport internal constructor(
    private val keys: GatewayControlSigner,
    networkEpoch: () -> Long = { LocalServiceHealth.networkEpoch },
    capacity: Int = 8
) {
    @Inject internal constructor(keys: GatewayControlDeviceKeys) : this(keys as GatewayControlSigner)

    private data class Identity(val endpoint: String, val fingerprint: String?, val installationId: String, val authority: String)

    private val connections = GatewayConnectionOwner<Identity, GatewayConnectionResources>(
        capacity,
        networkEpoch,
        ::client,
        evictIdle = { it.pool.evictAll() },
        close = {
            it.pool.evictAll()
            it.http.close()
        }
    )

    private fun accountIdentity(binding: GatewayControlBinding) = Identity(
        binding.originalEndpoint,
        null,
        binding.installationId,
        gatewayControlDigest("${binding.principalId}|${binding.deviceId}|${binding.keyAlias}")
    )

    private fun pairedIdentity(endpoint: String, fingerprint: String, installationId: String, token: String, keyAlias: String) =
        Identity(gatewayControlEndpoint(endpoint), fingerprint, installationId, gatewayControlDigest("$keyAlias|$token"))

    private fun client(identity: Identity): GatewayConnectionResources {
        val pool = ConnectionPool(4, 5, TimeUnit.MINUTES)
        val trust = identity.fingerprint?.let(::GatewayCertificatePin)
        val tls = trust?.let { SSLContext.getInstance("TLS").apply { init(null, arrayOf(it), null) } }
        val http = HttpClient(OkHttp) {
            expectSuccess = false
            followRedirects = false
            install(HttpTimeout) {
                connectTimeoutMillis = if (trust == null) 5_000 else 10_000
                requestTimeoutMillis = 30_000
                socketTimeoutMillis = 30_000
            }
            engine {
                config {
                    connectionPool(pool)
                    proxy(java.net.Proxy.NO_PROXY)
                    if (trust != null && tls != null) sslSocketFactory(tls.socketFactory, trust)
                    // OkHttp's normal hostname verifier additionally checks the SAN.
                    followRedirects(false)
                    followSslRedirects(false)
                    retryOnConnectionFailure(false)
                }
            }
        }
        return GatewayConnectionResources(http, pool)
    }

    suspend fun accountExchange(binding: GatewayControlBinding, method: String, path: String, body: String): GatewayControlResponse {
        require(binding.connectedAccount && (path == "/gateway/settings" || path == "/gateway/settings/connection" || path == "/gateway/updates" || path == "/gateway/marketplace" || path == PLUGIN_PATH || path.matches(Regex("/gateway/settings/commands/[A-Za-z0-9_-]{8,100}"))))
        val endpoint = binding.originalEndpoint.removeSuffix("/v1").trimEnd('/') + "/gateway/engineering/connected" + path.removePrefix("/gateway")
        val connection = acquire(accountIdentity(binding))
        try {
            connection.begin()
            return connection.resource.http.prepareRequest(endpoint) {
                this.method = HttpMethod.parse(method)
                header("X-Gateway-Installation-ID", binding.installationId)
                header("X-Gateway-Principal-ID", binding.principalId)
                if (body.isNotEmpty()) {
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }
            }.execute { GatewayControlResponse(it.status.value, it.boundedMetadata(256 * 1024)) }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { connection.release() }
        }
    }

    private suspend fun acquire(identity: Identity): GatewayConnectionOwner.Lease<GatewayConnectionResources> {
        var acquired: GatewayConnectionOwner.Lease<GatewayConnectionResources>? = null
        try {
            withContext(Dispatchers.IO) { acquired = connections.acquire(identity) }
            return requireNotNull(acquired)
        } catch (failure: Throwable) {
            // Dispatcher-return cancellation must not leak a just-created pin.
            withContext(NonCancellable + Dispatchers.IO) { acquired?.release() }
            throw failure
        }
    }

    suspend fun retire(binding: GatewayControlBinding) = withContext(NonCancellable + Dispatchers.IO) {
        connections.retire(
            if (binding.connectedAccount) {
                accountIdentity(binding)
            } else {
                pairedIdentity(binding.endpoint, binding.fingerprint, binding.installationId, binding.token, binding.keyAlias)
            }
        )
    }

    internal suspend fun retireAll() = withContext(NonCancellable + Dispatchers.IO) {
        connections.retireAll()
    }

    private suspend fun prepared(identity: Identity, endpoint: String, token: String, headers: Map<String, String>): GatewaySignedRequest {
        val connection = acquire(identity)
        try {
            return GatewaySignedRequest(null, endpoint, token, headers, gatewayControlDigest(identity.toString()), connection)
        } catch (failure: Throwable) {
            withContext(NonCancellable + Dispatchers.IO) { connection.release() }
            throw failure
        }
    }
    suspend fun signed(endpoint: String, fingerprint: String, installationId: String, token: String, keyAlias: String, method: String, path: String, body: String = ""): GatewaySignedRequest {
        require(token.length in 1..2048 && token.none(Char::isISOControl))
        val origin = gatewayControlEndpoint(endpoint)
        val canonicalPath = gatewayControlCanonicalPath(origin, path)
        val time = System.currentTimeMillis() / 1000
        val nonce = UUID.randomUUID().toString().replace("-", "")
        val message = gatewayControlSigningText(installationId, method, canonicalPath, time, nonce, body)
        val signature = keys.sign(keyAlias, message.toByteArray(Charsets.UTF_8))
        return prepared(
            pairedIdentity(origin, fingerprint, installationId, token, keyAlias),
            origin + canonicalPath,
            token,
            mapOf(
                "X-Gateway-Installation-ID" to installationId,
                "X-Gateway-Device-Time" to time.toString(),
                "X-Gateway-Device-Nonce" to nonce,
                "X-Gateway-Device-Signature" to signature
            )
        )
    }

    suspend fun exchange(endpoint: String, fingerprint: String, installationId: String, token: String, keyAlias: String, method: String, path: String, body: String = ""): GatewayControlResponse {
        val signed = signed(endpoint, fingerprint, installationId, token, keyAlias, method, path, body)
        return exchangePrepared(signed, method, body)
    }

    suspend fun exchangePrepared(signed: GatewaySignedRequest, method: String, body: String = ""): GatewayControlResponse = signed.withConnection {
        signed.http.prepareRequest(signed.endpoint) {
            this.method = HttpMethod.parse(method)
            bearerAuth(signed.token)
            signed.headers.forEach { (key, value) -> header(key, value) }
            if (body.isNotEmpty()) {
                contentType(ContentType.Application.Json)
                setBody(body)
            }
        }.execute { response -> GatewayControlResponse(response.status.value, response.boundedMetadata(256 * 1024)) }
    }
}

internal interface GatewayPairedRequestSource {
    /**
     * An explicitly retained different principal always keeps its original route.
     * Consume every non-null result inside withConnection, through response completion.
     */
    suspend fun prepare(config: ProviderRequestConfig, method: String, path: String, body: String = ""): GatewaySignedRequest?

    /** Distinguishes paired authority from the unchanged inference profile for read caches. */
    suspend fun identity(config: ProviderRequestConfig): String? = null
}

internal val ProviderRequestConfig.requiresPairedGateway: Boolean
    get() = extraHeaders.entries.any { it.key.equals("X-Gateway-Principal-ID", true) && it.value.startsWith("paired:") }

/** A pinned owner must never fall through to the unsigned inference route after revocation. */
internal suspend fun GatewayPairedRequestSource?.ownerRequest(
    config: ProviderRequestConfig,
    method: String,
    path: String,
    body: String = ""
): GatewaySignedRequest? {
    if (!config.gatewayOwnerControl && !config.requiresPairedGateway) return null
    val signed = this?.prepare(config, method, path, body)
    check(signed != null || !config.requiresPairedGateway) { "Restore the original owner connection in Gateway settings." }
    return signed
}
