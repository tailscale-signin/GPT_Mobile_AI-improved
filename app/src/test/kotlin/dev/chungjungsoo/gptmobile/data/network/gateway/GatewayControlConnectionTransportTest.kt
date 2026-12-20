package dev.chungjungsoo.gptmobile.data.network.gateway

import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.github.GatewayArtifactReadCache
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.network.LocalEndpointConnectionPolicy
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.network.boundedMetadata
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import dev.chungjungsoo.gptmobile.llama.LlamaLaunchSettings
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.http.HttpHeaders
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Signature
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Real Ktor/OkHttp sockets and TLS; the host listener is an explicit signed-request protocol fixture. */
class GatewayControlConnectionTransportTest {
    private class Server(private val installationId: String = "pc", val device: KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()) : AutoCloseable {
        val observed = CopyOnWriteArrayList<Observation>()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        var rejectSettings = false
        var settings: GatewayControlSnapshot? = null
        var applySettings: ((GatewayControlCommand) -> GatewayControlReceipt)? = null
        var blockedPath = "/gateway/blocked"
        var conditionalReply: Pair<String, String>? = null
        private val executor = Executors.newCachedThreadPool()
        private val server = HttpsServer.create(InetSocketAddress("0.0.0.0", 0), 0)
        val endpoint: String get() = "https://127.0.0.1:${server.address.port}"
        val fingerprint: String
        val signer = GatewayControlSigner { _, bytes ->
            Base64.getEncoder().encodeToString(
                Signature.getInstance("SHA256withECDSA").run {
                    initSign(device.private)
                    update(bytes)
                    sign()
                }
            )
        }

        init {
            val password = "gateway-host-fixture".toCharArray()
            val store = KeyStore.getInstance("PKCS12").apply {
                Files.newInputStream(Path.of(requireNotNull(System.getProperty("gateway.connection.keystore")))).use { load(it, password) }
            }
            fingerprint = MessageDigest.getInstance("SHA-256").digest(store.getCertificate("gateway").encoded).joinToString("") { "%02x".format(it) }
            val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, password) }
            val tls = SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }
            server.httpsConfigurator = HttpsConfigurator(tls)
            server.executor = executor
            server.createContext("/gateway/") { exchange ->
                try {
                    val body = exchange.requestBody.use { it.readBytes() }.toString(Charsets.UTF_8)
                    val nonce = exchange.requestHeaders.getFirst("X-Gateway-Device-Nonce").orEmpty()
                    val token = exchange.requestHeaders.getFirst("Authorization").orEmpty()
                    val time = exchange.requestHeaders.getFirst("X-Gateway-Device-Time")?.toLongOrNull() ?: 0
                    val path = exchange.requestURI.toASCIIString()
                    val canonical = listOf(
                        "gptmobile-control-v1",
                        installationId,
                        exchange.requestMethod,
                        path,
                        time.toString(),
                        nonce,
                        MessageDigest.getInstance("SHA-256").digest(body.toByteArray()).joinToString("") { "%02x".format(it) }
                    ).joinToString("\n")
                    val signature = runCatching { Base64.getDecoder().decode(exchange.requestHeaders.getFirst("X-Gateway-Device-Signature")) }.getOrNull()
                    val valid = signature != null &&
                        token in setOf("Bearer owner-a", "Bearer owner-b") &&
                        exchange.requestHeaders.getFirst("X-Gateway-Installation-ID") == installationId &&
                        nonce.matches(Regex("[a-f0-9]{32}")) &&
                        kotlin.math.abs(System.currentTimeMillis() / 1000 - time) < 60 &&
                        Signature.getInstance("SHA256withECDSA").run {
                            initVerify(device.public)
                            update(canonical.toByteArray())
                            verify(signature)
                        }
                    if (!valid) {
                        exchange.sendResponseHeaders(401, -1)
                    } else {
                        val validator = exchange.requestHeaders.getFirst("If-None-Match")
                        observed += Observation(exchange.remoteAddress.port, path, exchange.requestMethod, nonce, token, validator)
                        if (rejectSettings && path == "/gateway/settings") {
                            exchange.sendResponseHeaders(401, -1)
                            return@createContext
                        }
                        if (path == "/gateway/drop-first" && observed.count { it.path == path } == 1) return@createContext
                        if (path == blockedPath) {
                            entered.countDown()
                            check(release.await(10, TimeUnit.SECONDS))
                        }
                        conditionalReply?.let { (tag, _) ->
                            exchange.responseHeaders.add("ETag", tag)
                            if (validator == tag) {
                                exchange.sendResponseHeaders(304, -1)
                                return@createContext
                            }
                        }
                        val patch = applySettings
                        val reply = when {
                            path == "/gateway/settings" && exchange.requestMethod == "PATCH" && patch != null -> Json.encodeToString(patch(Json.decodeFromString<GatewayControlCommand>(body)))
                            conditionalReply != null -> requireNotNull(conditionalReply).second
                            path == "/gateway/settings" && settings != null -> Json.encodeToString(requireNotNull(settings))
                            else -> exchange.remoteAddress.port.toString()
                        }.toByteArray()
                        exchange.sendResponseHeaders(200, reply.size.toLong())
                        exchange.responseBody.use { it.write(reply) }
                    }
                } finally {
                    exchange.close()
                }
            }
            server.start()
        }

        fun binding(token: String = "owner-a") = GatewayControlBinding(
            "profile", "http://127.0.0.1:8090/v1", endpoint,
            fingerprint, installationId, "paired:phone", "phone", "owner", token, "device", engineeringBindingConfirmed = true
        )

        suspend fun request(transport: GatewayControlTransport, path: String = "/gateway/status", token: String = "owner-a", method: String = "GET") =
            transport.exchange(endpoint, fingerprint, installationId, token, "device", method, path, if (method == "GET") "" else "{\"command_id\":\"original\"}")

        suspend fun signed(transport: GatewayControlTransport, path: String = "/gateway/status", token: String = "owner-a") =
            transport.signed(endpoint, fingerprint, installationId, token, "device", "GET", path)

        override fun close() {
            release.countDown()
            server.stop(0)
            executor.shutdownNow()
        }
    }

    private data class Observation(val port: Int, val path: String, val method: String, val nonce: String, val token: String, val validator: String?)

    private class Vault : SecretVault {
        private val rows = ConcurrentHashMap<String, ByteArray>()
        var afterPut: (suspend (ByteArray) -> Unit)? = null
        override suspend fun put(secretRef: String, secret: ByteArray) {
            rows[secretRef] = secret.copyOf()
            afterPut?.invoke(secret.copyOf())
        }
        override suspend fun read(secretRef: String): ByteArray? = rows[secretRef]?.copyOf()
        override suspend fun delete(secretRef: String) {
            rows.remove(secretRef)
        }
    }

    private suspend fun seed(vault: Vault, binding: GatewayControlBinding) =
        vault.put("gateway_scope_control_${gatewayControlDigest(binding.profileUid)}", Json.encodeToString(binding).toByteArray())

    private fun GatewayControlBinding.config() = ProviderRequestConfig(originalEndpoint, null, profileUid = profileUid, gatewayOwnerControl = true)
    private fun GatewayControlBinding.profile() = PlatformV2(uid = profileUid, name = "Gateway", compatibleType = ClientType.LLAMA, apiUrl = originalEndpoint)

    private fun GatewayControlBinding.readScope() = GatewayReadRouteScope(
        profileUid, originalEndpoint, installationId, principalId, "original-request", "eng_" + "a".repeat(32),
        "bind_" + "b".repeat(32), "c".repeat(64), "d".repeat(64), "owner/repo", "feature", "repository",
        sourceBranch = "main", sourceSha = "e".repeat(40), conversationId = "conversation-original"
    )

    private suspend fun withReadRoutes(block: suspend (Server, Server, GatewayControlTransport, Vault, GatewayControlRepository, GatewayControlBinding) -> Unit) {
        Server().use { primary ->
            Server(device = primary.device).use { alternate ->
                val transport = GatewayControlTransport(primary.signer)
                val vault = Vault()
                val binding = primary.binding()
                alternate.settings = GatewayControlSnapshot(
                    GATEWAY_CONTROL_SCHEMA, binding.installationId, binding.principalId, 1, 1.0,
                    JsonObject(emptyMap()), JsonObject(emptyMap()), role = binding.role, capabilities = JsonObject(mapOf("controlSettings.v1" to JsonPrimitive(true)))
                )
                primary.settings = alternate.settings
                seed(vault, binding)
                try {
                    block(primary, alternate, transport, vault, GatewayControlRepository(vault, GatewayControlDeviceKeys(), transport), binding)
                } finally {
                    transport.retireAll()
                }
            }
        }
    }

    private suspend fun readSelection(repository: GatewayControlRepository, binding: GatewayControlBinding, alternate: Server): GatewayReadRouteSelection {
        repository.qualifyReadRoute(binding.profile(), alternate.endpoint)
        val route = repository.qualifiedReadRoutes(binding.config()).filterNot { it.originalRoute }.single()
        return repository.prepareReadHandoff(binding.config(), binding.readScope(), route.id, 9, 7).selection
    }

    private suspend fun GatewaySignedRequest.read(): String = http.prepareGet(endpoint) {
        bearerAuth(token)
        this@read.headers.forEach { (key, value) -> header(key, value) }
    }.execute { response ->
        check(response.status.value == 200)
        response.boundedMetadata()
    }

    @Test fun launchResourcesRequireAnAdvertisedOwnerGrantAndAValidTypedObject() {
        val field = GatewayControlField.LLAMA_STARTUP
        val reset = JsonObject(mapOf(field.wire to JsonObject(emptyMap())))
        val owner = GatewayControlSnapshot(
            GATEWAY_CONTROL_SCHEMA, "pc", "phone", 1, 1.0, reset, reset, role = "owner",
            capabilities = JsonObject(mapOf("controlSettings.v1" to JsonPrimitive(true), "llamaStartup.v1" to JsonPrimitive(true))),
            writableFields = listOf(field.wire)
        ).validate("pc", "phone")
        owner.validateChanges(reset)
        for (other in listOf(
            owner.copy(role = "viewer"),
            owner.copy(writableFields = emptyList()),
            owner.copy(desired = JsonObject(emptyMap())),
            owner.copy(capabilities = JsonObject(owner.capabilities + ("llamaStartup.v1" to JsonPrimitive(false))))
        )) {
            assertFalse(other.offersLlamaStartup())
            assertThrows(IllegalArgumentException::class.java) { other.validateChanges(reset) }
        }
        val malformed = listOf(JsonPrimitive("{}"), JsonObject(mapOf("executable" to JsonPrimitive("other"))))
        for (bad in malformed) {
            val request = JsonObject(mapOf(field.wire to bad))
            assertThrows(IllegalArgumentException::class.java) { owner.validateChanges(request) }
            assertThrows(IllegalArgumentException::class.java) { owner.copy(desired = request).validate("pc", "phone") }
        }
    }

    @Test fun launchSettingsTravelOnlyThroughRevisionCheckedOwnerPatchesAndClearToPcDefaults() = runBlocking {
        withReadRoutes { server, _, _, _, repository, binding ->
            val field = GatewayControlField.LLAMA_STARTUP.wire
            val reset = JsonObject(mapOf(field to JsonObject(emptyMap())))
            val changes = JsonObject(mapOf(field to LlamaLaunchSettings("auto", "1024,512", "2", "16384", true).gatewayValue()))
            server.settings = requireNotNull(server.settings).copy(desired = reset, effective = reset, writableFields = listOf(field))
            val commands = CopyOnWriteArrayList<GatewayControlCommand>()
            server.applySettings = { command ->
                commands += command
                val current = requireNotNull(server.settings)
                current.validateChanges(command.changes)
                val next = current.copy(revision = current.revision + 1, desired = command.changes, effective = command.changes)
                server.settings = next
                GatewayControlReceipt("gptmobile.gateway.command.v1", command.commandId, next.installationId, next.principalId, next.revision, "applied", next)
            }
            repository.apply(binding.profile(), 1, changes)
            assertEquals(changes, repository.states.value[binding.profileUid]?.snapshot?.desired)
            repository.apply(binding.profile(), 1, reset)
            assertEquals(GatewayControlPhase.CONFLICT, repository.states.value[binding.profileUid]?.phase)
            assertEquals(1, commands.size)
            repository.apply(binding.profile(), 2, reset)
            assertEquals(reset, repository.states.value[binding.profileUid]?.snapshot?.desired)
            assertEquals(listOf(changes, reset), commands.map { it.changes })
            assertEquals(listOf(1L, 2L), commands.map { it.expectedRevision })
            assertEquals(listOf("GET", "PATCH", "GET", "GET", "PATCH"), server.observed.map { it.method })
            assertTrue(server.observed.all { it.path == "/gateway/settings" })
        }
    }

    @Test fun pairedReadIdentityIncludesSameDeviceGrantAndEligibilityChanges() = runBlocking {
        Server().use { server ->
            val transport = GatewayControlTransport(server.signer)
            val vault = Vault()
            val binding = server.binding()
            seed(vault, binding)
            val repository = GatewayControlRepository(vault, GatewayControlDeviceKeys(), transport)
            try {
                val original = requireNotNull(repository.identity(binding.config()))
                for (replacement in listOf(binding.copy(token = "owner-b"), binding.copy(keyAlias = "replacement-key"), binding.copy(role = "viewer"), binding.copy(connectedAccount = true))) {
                    seed(vault, replacement)
                    assertNotEquals(original, repository.identity(binding.config()))
                }
                for (ineligible in listOf(binding.copy(engineeringBindingConfirmed = false), binding.copy(revoked = true), binding.copy(revocationPending = true))) {
                    seed(vault, ineligible)
                    assertTrue(runCatching { repository.identity(binding.config()) }.isFailure)
                }
                seed(vault, binding.copy(lastConfirmedAtMillis = 1234))
                assertEquals(original, repository.identity(binding.config()))
                assertTrue(server.observed.isEmpty())
            } finally {
                transport.retireAll()
            }
        }
    }

    private suspend fun rejectsGrantReplacementDuringConditionalArtifactRead(replacement: (GatewayControlBinding) -> GatewayControlBinding) = coroutineScope {
        Server().use { server ->
            val transport = GatewayControlTransport(server.signer)
            val vault = Vault()
            val binding = server.binding()
            seed(vault, binding)
            val repository = GatewayControlRepository(vault, GatewayControlDeviceKeys(), transport)
            val cache = GatewayArtifactReadCache()
            val path = "/gateway/engineering/jobs/eng_${"a".repeat(32)}/artifacts/art_${"b".repeat(32)}?offset=0&length=65536&expected_sha256=${"c".repeat(64)}"
            val tag = "\"gateway-artifact-v1-${"d".repeat(64)}\""
            val body = "{\"page\":\"original private bytes\"}"
            val statuses = CopyOnWriteArrayList<Int>()
            server.conditionalReply = tag to body
            suspend fun readArtifact() = cache.read(currentAuthority = { requireNotNull(repository.identity(binding.config())) }, resource = path) { validator ->
                val prepared = requireNotNull(repository.prepare(binding.config(), "GET", path))
                prepared.withConnection {
                    prepared.http.prepareGet(prepared.endpoint) {
                        bearerAuth(prepared.token)
                        prepared.headers.forEach { (key, value) -> header(key, value) }
                        validator?.let { header(HttpHeaders.IfNoneMatch, it) }
                    }.execute { response ->
                        statuses += response.status.value
                        GatewayArtifactReadCache.Response(response.status.value, response.headers[HttpHeaders.ETag], if (response.status.value == 304) "" else response.boundedMetadata())
                    }
                }
            }
            try {
                assertEquals(body, readArtifact())
                server.blockedPath = path
                val conditional = async(Dispatchers.IO) { runCatching { readArtifact() } }
                try {
                    assertTrue(withContext(Dispatchers.IO) { server.entered.await(5, TimeUnit.SECONDS) })
                    seed(vault, replacement(binding))
                    // Started reads can finish after pool retirement. Their
                    // cached body still requires the current saved authority.
                    transport.retire(binding)
                    server.release.countDown()
                    assertTrue(conditional.await().exceptionOrNull() is IllegalStateException)
                    assertEquals(listOf(200, 304), statuses.toList())
                    seed(vault, binding)
                    assertEquals(body, readArtifact())
                    assertEquals(listOf(null, tag, null), server.observed.map { it.validator })
                } finally {
                    server.release.countDown()
                    conditional.cancelAndJoin()
                }
            } finally {
                transport.retireAll()
            }
        }
    }

    @Test fun sameDeviceTokenRotationRejectsInFlightConditionalArtifact() = runBlocking {
        rejectsGrantReplacementDuringConditionalArtifactRead { it.copy(token = "owner-b") }
    }

    @Test fun sameDeviceSigningKeyRotationRejectsInFlightConditionalArtifact() = runBlocking {
        rejectsGrantReplacementDuringConditionalArtifactRead { it.copy(keyAlias = "replacement-key") }
    }

    @Test fun sameDeviceRoleChangeRejectsInFlightConditionalArtifact() = runBlocking {
        rejectsGrantReplacementDuringConditionalArtifactRead { it.copy(role = "viewer") }
    }

    @Test fun withdrawnEngineeringConfirmationRejectsInFlightConditionalArtifact() = runBlocking {
        rejectsGrantReplacementDuringConditionalArtifactRead { it.copy(engineeringBindingConfirmed = false) }
    }

    @Test fun realTlsHealthyRequestsReuseTheAuthenticatedSocketWithFreshSignatures() = runBlocking {
        Server().use { server ->
            val transport = GatewayControlTransport(server.signer)
            try {
                assertEquals(server.request(transport).body, server.request(transport).body)
                assertEquals(2, server.observed.size)
                assertNotEquals(server.observed[0].nonce, server.observed[1].nonce)
            } finally {
                transport.retireAll()
            }
        }
    }

    @Test fun differentGrantsKeepSeparatePoolsAndRetirementDoesNotEvictTheOtherGrant() = runBlocking {
        Server().use { server ->
            val transport = GatewayControlTransport(server.signer)
            try {
                val a = server.request(transport).body
                val b = server.request(transport, token = "owner-b").body
                assertNotEquals(a, b)
                transport.retire(server.binding())
                assertEquals(b, server.request(transport, token = "owner-b").body)
                assertNotEquals(a, server.request(transport).body)
            } finally {
                transport.retireAll()
            }
        }
    }

    @Test fun registeredGatewaysKeepSeparateIdentityCredentialsAndRetirementAfterRecreation() = runBlocking {
        Server("pc-one").use { first ->
            Server("pc-two").use { second ->
                val signer = GatewayControlSigner { alias, bytes ->
                    when (alias) {
                        "device-one" -> first.signer.sign(alias, bytes)
                        "device-two" -> second.signer.sign(alias, bytes)
                        else -> error("Unknown original device key")
                    }
                }
                val transport = GatewayControlTransport(signer)
                val vault = Vault()
                val one = first.binding().copy(profileUid = "profile-one", keyAlias = "device-one", originalEndpoint = "http://127.0.0.1:8091/v1")
                val two = second.binding("owner-b").copy(profileUid = "profile-two", keyAlias = "device-two", originalEndpoint = "http://127.0.0.1:8092/v1")
                seed(vault, one)
                seed(vault, two)
                try {
                    val repository = GatewayControlRepository(vault, GatewayControlDeviceKeys(), transport)
                    assertNotEquals(repository.identity(one.config()), repository.identity(two.config()))
                    val a = requireNotNull(repository.prepare(one.config(), "GET", "/gateway/status"))
                    val b = requireNotNull(repository.prepare(two.config(), "GET", "/gateway/status"))
                    assertTrue(a.endpoint.startsWith(first.endpoint + "/"))
                    assertTrue(b.endpoint.startsWith(second.endpoint + "/"))
                    a.withConnection { a.read() }
                    val originalSecondSocket = b.withConnection { b.read() }
                    repository.revoke(one.profile())
                    val restored = GatewayControlRepository(vault, GatewayControlDeviceKeys(), transport)
                    assertThrows(IllegalStateException::class.java) { runBlocking { restored.prepare(one.config(), "GET", "/gateway/status") } }
                    val healthy = requireNotNull(restored.prepare(two.config(), "GET", "/gateway/status"))
                    assertEquals(originalSecondSocket, healthy.withConnection { healthy.read() })
                    assertEquals(listOf("GET", "DELETE"), first.observed.map { it.method })
                    assertEquals(listOf("Bearer owner-b", "Bearer owner-b"), second.observed.map { it.token })
                } finally {
                    transport.retireAll()
                }
            }
        }
    }

    @Test fun aClosedPairedReadEvictsItsActualPoolAndRetriesOnlyItsOriginalIdentity() = runBlocking {
        Server().use { server ->
            val transport = GatewayControlTransport(server.signer)
            var ordinaryEvictions = 0
            val attempt = GatewayReadConnectionAttempt("http://profile.invalid:8090/v1", { ordinaryEvictions++ })
            try {
                val other = server.request(transport, token = "owner-b").body
                LocalEndpointConnectionPolicy.probeResolved({ attempt.selectedEndpoint }, attempt::evictIdleConnections) {
                    val signed = server.signed(transport, "/gateway/drop-first")
                    signed.withConnection {
                        attempt.select(signed)
                        signed.read()
                    }
                }
                val reads = server.observed.filter { it.path == "/gateway/drop-first" }
                assertEquals(2, reads.size)
                assertNotEquals(reads[0].nonce, reads[1].nonce)
                assertNotEquals(reads[0].port, reads[1].port)
                assertEquals(0, ordinaryEvictions)
                assertTrue(LocalEndpointConnectionPolicy.freshConnection(server.endpoint))
                assertFalse(LocalEndpointConnectionPolicy.freshConnection("http://profile.invalid:8090/v1"))
                assertEquals(other, server.request(transport, token = "owner-b").body)
            } finally {
                transport.retireAll()
            }
        }
    }

    @Test fun aRetryCannotAdoptANewGrantOrFallBackToTheUnpairedRoute() = runBlocking {
        Server().use { server ->
            val transport = GatewayControlTransport(server.signer, capacity = 1)
            val attempt = GatewayReadConnectionAttempt("http://original", {})
            try {
                val original = server.signed(transport)
                original.withConnection {
                    attempt.select(original)
                    original.read()
                }
                val replacement = server.signed(transport, token = "owner-b")
                assertThrows(IllegalStateException::class.java) {
                    runBlocking {
                        replacement.withConnection {
                            attempt.select(replacement)
                            replacement.read()
                        }
                    }
                }
                assertThrows(IllegalStateException::class.java) { attempt.select(null) }
                assertEquals(1, server.observed.size)
                // The rejected prepared retry released its pin, so another grant can proceed.
                assertEquals(200, server.request(transport).status)
            } finally {
                transport.retireAll()
            }
        }
    }

    @Test fun networkEpochChangeRetiresIdleSocketsAndPreparedRequestsBeforeDispatch() = runBlocking {
        Server().use { server ->
            val epoch = AtomicLong()
            val transport = GatewayControlTransport(server.signer, networkEpoch = epoch::get, capacity = 1)
            try {
                val before = server.request(transport).body
                val prepared = server.signed(transport)
                epoch.incrementAndGet()
                assertThrows(IllegalStateException::class.java) {
                    runBlocking { prepared.withConnection { prepared.read() } }
                }
                assertNotEquals(before, server.request(transport).body)
                assertEquals(2, server.observed.size)
            } finally {
                transport.retireAll()
            }
        }
    }

    @Test fun retireDuringAnAcceptedPostRetainsItsOriginalResponseWithoutReplay() = runBlocking {
        Server().use { server ->
            val transport = GatewayControlTransport(server.signer, capacity = 1)
            val pending = async(Dispatchers.IO) { server.request(transport, "/gateway/blocked", method = "POST") }
            try {
                assertTrue(withContext(Dispatchers.IO) { server.entered.await(5, TimeUnit.SECONDS) })
                transport.retire(server.binding())
                server.release.countDown()
                assertEquals(200, pending.await().status)
                assertEquals(1, server.observed.count { it.method == "POST" })
                assertEquals(200, server.request(transport, token = "owner-b").status)
            } finally {
                server.release.countDown()
                pending.cancelAndJoin()
                transport.retireAll()
            }
        }
    }

    @Test fun aLostPostResponseRemainsAFailureAndIsNeverAutomaticallyReplayed() = runBlocking {
        Server().use { server ->
            val transport = GatewayControlTransport(server.signer)
            try {
                val result = runCatching { server.request(transport, "/gateway/drop-first", method = "POST") }
                assertTrue(result.isFailure)
                assertEquals(listOf("POST"), server.observed.map { it.method })
                transport.retireAll()
                assertEquals(1, server.observed.size)
            } finally {
                transport.retireAll()
            }
        }
    }

    @Test fun cancellationAndConsumerFailureReleaseTheirPinsWithoutReplayingARequest() = runBlocking {
        Server().use { server ->
            val transport = GatewayControlTransport(server.signer, capacity = 1)
            val pending = async(Dispatchers.IO) { server.request(transport, "/gateway/blocked") }
            try {
                assertTrue(withContext(Dispatchers.IO) { server.entered.await(5, TimeUnit.SECONDS) })
                transport.retire(server.binding())
                pending.cancelAndJoin()
                server.release.countDown()
                val signed = server.signed(transport, token = "owner-b")
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking {
                        signed.withConnection {
                            signed.read()
                            errorForConsumer()
                        }
                    }
                }
                assertEquals(200, server.request(transport).status)
                assertEquals(1, server.observed.count { it.path == "/gateway/blocked" })
            } finally {
                server.release.countDown()
                pending.cancelAndJoin()
                transport.retireAll()
            }
        }
    }

    private fun errorForConsumer(): Nothing = throw IllegalArgumentException("Original consumer failed")

    @Test fun wrongCertificateOrHostnameNeverReachesTheSignedRequestListener() = runBlocking {
        Server().use { server ->
            val transport = GatewayControlTransport(server.signer)
            try {
                val wrongPin = runCatching { transport.exchange(server.endpoint, "0".repeat(64), "pc", "owner-a", "device", "GET", "/gateway/status") }
                val wrongName = runCatching { transport.exchange(server.endpoint.replace("127.0.0.1", "127.0.0.2"), server.fingerprint, "pc", "owner-a", "device", "GET", "/gateway/status") }
                for (result in listOf(wrongPin, wrongName)) {
                    assertTrue(
                        result.toString(),
                        generateSequence(result.exceptionOrNull()) { it.cause }.take(12).any {
                            it is javax.net.ssl.SSLException || it is java.security.cert.CertificateException
                        }
                    )
                }
                assertEquals(0, server.observed.size)
            } finally {
                transport.retireAll()
            }
        }
    }

    @Test fun durableRevokeRetiresAPreparedRequestAndPreventsAnyLaterOwnerDispatch() = runBlocking {
        Server().use { server ->
            val transport = GatewayControlTransport(server.signer)
            val vault = Vault()
            val binding = server.binding()
            seed(vault, binding)
            val repository = GatewayControlRepository(vault, GatewayControlDeviceKeys(), transport)
            try {
                val prepared = requireNotNull(repository.prepare(binding.config(), "GET", "/gateway/status"))
                repository.revoke(binding.profile())
                assertThrows(IllegalStateException::class.java) { runBlocking { prepared.withConnection { prepared.read() } } }
                assertThrows(IllegalStateException::class.java) { runBlocking { repository.prepare(binding.config(), "GET", "/gateway/status") } }
                val reopened = GatewayControlRepository(vault, GatewayControlDeviceKeys(), transport)
                assertThrows(IllegalStateException::class.java) { runBlocking { reopened.prepare(binding.config(), "GET", "/gateway/status") } }
                assertEquals(listOf("DELETE"), server.observed.map { it.method })
                assertEquals(GatewayControlPhase.REVOKED, repository.states.value[binding.profileUid]?.phase)
            } finally {
                transport.retireAll()
            }
        }
    }

    @Test fun revokeDuringSuspendedSigningRejectsTheOldGrantBeforeItsFirstRequest() = runBlocking {
        Server().use { server ->
            val signing = CompletableDeferred<Unit>()
            val finishSigning = CompletableDeferred<Unit>()
            val signer = GatewayControlSigner { alias, bytes ->
                if (bytes.toString(Charsets.UTF_8).contains("\nGET\n")) {
                    signing.complete(Unit)
                    finishSigning.await()
                }
                server.signer.sign(alias, bytes)
            }
            val transport = GatewayControlTransport(signer)
            val vault = Vault()
            val binding = server.binding()
            seed(vault, binding)
            val repository = GatewayControlRepository(vault, GatewayControlDeviceKeys(), transport)
            val preparing = async(Dispatchers.IO) { runCatching { repository.prepare(binding.config(), "GET", "/gateway/status") } }
            try {
                signing.await()
                repository.revoke(binding.profile())
                finishSigning.complete(Unit)
                assertTrue(preparing.await().isFailure)
                assertEquals(listOf("DELETE"), server.observed.map { it.method })
            } finally {
                finishSigning.complete(Unit)
                preparing.cancelAndJoin()
                transport.retireAll()
            }
        }
    }

    @Test fun observedRevocationRetiresTheClientAndKeepsTheRetainedTaskReadOnly() = runBlocking {
        Server().use { server ->
            val transport = GatewayControlTransport(server.signer)
            val vault = Vault()
            val binding = server.binding()
            seed(vault, binding)
            val repository = GatewayControlRepository(vault, GatewayControlDeviceKeys(), transport)
            try {
                val prepared = requireNotNull(repository.prepare(binding.config(), "GET", "/gateway/status"))
                server.rejectSettings = true
                repository.refresh(binding.profile())
                assertEquals(GatewayControlPhase.REVOKED, repository.states.value[binding.profileUid]?.phase)
                assertThrows(IllegalStateException::class.java) { runBlocking { prepared.withConnection { prepared.read() } } }
                assertEquals(listOf("/gateway/settings"), server.observed.map { it.path })
            } finally {
                transport.retireAll()
            }
        }
    }

    @Test fun qualifiedAliasSurvivesVaultReopenAndOnlySavedTaskReadsMove() = runBlocking {
        withReadRoutes { primary, alternate, transport, vault, repository, binding ->
            val selection = readSelection(repository, binding, alternate)
            val reopened = GatewayControlRepository(vault, GatewayControlDeviceKeys(), transport)
            assertEquals(alternate.endpoint, reopened.qualifiedReadRoutes(binding.config()).filterNot { it.originalRoute }.single().endpoint)
            val selected = binding.config().copy(gatewayReadRoute = selection)
            val path = "/gateway/engineering/jobs/${selection.scope.jobId}?after_revision=7"
            val read = requireNotNull(reopened.prepare(selected, "GET", path))
            assertEquals(alternate.endpoint + path, read.endpoint)
            assertEquals(200, transport.exchangePrepared(read, "GET").status)
            val postPath = "/gateway/engineering/jobs/${selection.scope.jobId}/pause"
            val write = requireNotNull(reopened.prepare(selected, "POST", postPath, "{}"))
            assertEquals(primary.endpoint + postPath, write.endpoint)
            assertEquals(200, transport.exchangePrepared(write, "POST", "{}").status)
            assertEquals(listOf("GET", "GET", "GET"), alternate.observed.map { it.method })
            assertEquals(listOf("POST"), primary.observed.map { it.method })
            assertTrue(alternate.observed.all { it.token == "Bearer owner-a" })
            assertNotEquals(reopened.identity(binding.config()), reopened.identity(selected))
        }
    }

    @Test fun unqualifiedForeignTaskAndCursorRollbackNeverDispatchToAnAlias() = runBlocking {
        withReadRoutes { primary, alternate, transport, _, repository, binding ->
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking {
                    repository.prepareReadHandoff(binding.config(), binding.readScope(), "f".repeat(32), 9, 7)
                }
            }
            val selection = readSelection(repository, binding, alternate)
            val config = binding.config().copy(gatewayReadRoute = selection)
            val observed = alternate.observed.size
            for (path in listOf("/gateway/engineering/jobs/eng_${"f".repeat(32)}?after_revision=7", "/gateway/engineering/jobs/${selection.scope.jobId}?after_revision=6", "/gateway/engineering/jobs", "/gateway/settings", "/gateway/conversations/foreign/events")) {
                assertThrows(IllegalStateException::class.java) { runBlocking { repository.prepare(config, "GET", path) } }
            }
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking {
                    repository.prepareReadHandoff(binding.config(), binding.readScope().copy(principalId = "paired:foreign"), selection.routeId, 9, 7)
                }
            }
            assertEquals(observed, alternate.observed.size)
            assertTrue(primary.observed.isEmpty())
            transport.retireAll()
        }
    }

    @Test fun anAlternateSnapshotCannotChangeInstallationPrincipalOrRole() = runBlocking {
        withReadRoutes { _, alternate, _, _, repository, binding ->
            val original = requireNotNull(alternate.settings)
            for (different in listOf(original.copy(installationId = "foreign"), original.copy(principalId = "paired:foreign"), original.copy(role = "viewer"))) {
                alternate.settings = different
                assertTrue(runCatching { repository.qualifyReadRoute(binding.profile(), alternate.endpoint) }.isFailure)
                assertTrue(repository.qualifiedReadRoutes(binding.config()).none { !it.originalRoute })
            }
        }
    }

    @Test fun alternateRegistrationRequiresOriginalPinAndOriginalDeviceProof() = runBlocking {
        withReadRoutes { _, alternate, _, vault, repository, binding ->
            seed(vault, binding.copy(fingerprint = "0".repeat(64)))
            assertTrue(runCatching { repository.qualifyReadRoute(binding.profile(), alternate.endpoint) }.isFailure)
            assertTrue(alternate.observed.isEmpty())
            seed(vault, binding)
            Server().use { otherDevice ->
                assertTrue(runCatching { repository.qualifyReadRoute(binding.profile(), otherDevice.endpoint) }.isFailure)
                assertTrue(otherDevice.observed.isEmpty())
            }
        }
    }

    @Test fun aliasRemovalAndRequalificationFencePreparedReadsWithoutPrimaryFallback() = runBlocking {
        withReadRoutes { primary, alternate, transport, _, repository, binding ->
            val selection = readSelection(repository, binding, alternate)
            val config = binding.config().copy(gatewayReadRoute = selection)
            val path = "/gateway/engineering/jobs/${selection.scope.jobId}?after_revision=7"
            val prepared = requireNotNull(repository.prepare(config, "GET", path))
            repository.qualifyReadRoute(binding.profile(), alternate.endpoint)
            assertEquals(selection.routeId, repository.qualifiedReadRoutes(binding.config()).filterNot { it.originalRoute }.single().id)
            assertNotEquals(selection.qualificationId, repository.qualifiedReadRoutes(binding.config()).filterNot { it.originalRoute }.single().qualificationId)
            assertTrue(runCatching { transport.exchangePrepared(prepared, "GET") }.isFailure)
            assertTrue(runCatching { repository.prepare(config, "GET", path) }.isFailure)
            val newSelection = repository.prepareReadHandoff(binding.config(), binding.readScope(), selection.routeId, 9, 7).selection
            val next = requireNotNull(repository.prepare(binding.config().copy(gatewayReadRoute = newSelection), "GET", path))
            repository.removeReadRoute(binding.profile(), selection.routeId)
            assertTrue(runCatching { transport.exchangePrepared(next, "GET") }.isFailure)
            assertTrue(repository.qualifiedReadRoutes(binding.config()).none { !it.originalRoute })
            assertTrue(primary.observed.isEmpty())
            assertTrue(alternate.observed.none { it.path == path })
        }
    }

    @Test fun removedAliasResponseCannotBecomeAnAcceptedObservation() = runBlocking {
        withReadRoutes { primary, alternate, transport, _, repository, binding ->
            val selection = readSelection(repository, binding, alternate)
            val path = "/gateway/engineering/jobs/${selection.scope.jobId}?after_revision=7"
            alternate.blockedPath = path
            val prepared = requireNotNull(repository.prepare(binding.config().copy(gatewayReadRoute = selection), "GET", path))
            val read = async(Dispatchers.IO) { runCatching { transport.exchangePrepared(prepared, "GET") } }
            try {
                assertTrue(withContext(Dispatchers.IO) { alternate.entered.await(5, TimeUnit.SECONDS) })
                repository.removeReadRoute(binding.profile(), selection.routeId)
                alternate.release.countDown()
                assertTrue(read.await().isFailure)
                assertTrue(primary.observed.isEmpty())
            } finally {
                alternate.release.countDown()
                read.cancelAndJoin()
            }
        }
    }

    @Test fun expiredAliasAndChangedTokenCannotBorrowSavedQualification() = runBlocking {
        withReadRoutes { primary, alternate, _, vault, repository, binding ->
            val selection = readSelection(repository, binding, alternate)
            val route = repository.qualifiedReadRoutes(binding.config()).filterNot { it.originalRoute }.single()
            val expired = route.copy(qualifiedAtMillis = 1, expiresAtMillis = 1 + 24 * 60 * 60 * 1000L)
            seed(vault, binding.copy(qualifiedReadRoutes = listOf(expired)))
            val config = binding.config().copy(gatewayReadRoute = selection)
            assertTrue(repository.qualifiedReadRoutes(binding.config()).none { !it.originalRoute })
            assertTrue(runCatching { repository.requireReadHandoff(config) }.isFailure)
            seed(vault, binding.copy(token = "owner-b", qualifiedReadRoutes = listOf(route)))
            assertTrue(repository.qualifiedReadRoutes(binding.config()).none { !it.originalRoute })
            assertTrue(runCatching { repository.prepare(config, "GET", "/gateway/engineering/jobs/${selection.scope.jobId}?after_revision=7") }.isFailure)
            assertTrue(primary.observed.isEmpty())
            assertEquals(2, alternate.observed.size)
        }
    }

    @Test fun primaryRevocationRetiresEveryAliasAndItsPreparedRead() = runBlocking {
        withReadRoutes { primary, alternate, transport, vault, repository, binding ->
            val selection = readSelection(repository, binding, alternate)
            val config = binding.config().copy(gatewayReadRoute = selection)
            val prepared = requireNotNull(repository.prepare(config, "GET", "/gateway/engineering/jobs/${selection.scope.jobId}?after_revision=7"))
            repository.revoke(binding.profile())
            assertTrue(runCatching { transport.exchangePrepared(prepared, "GET") }.isFailure)
            val reopened = GatewayControlRepository(vault, GatewayControlDeviceKeys(), transport)
            assertTrue(runCatching { reopened.requireReadHandoff(config) }.isFailure)
            assertEquals(listOf("DELETE"), primary.observed.map { it.method })
            assertEquals(2, alternate.observed.size)
        }
    }

    @Test fun connectedAccountAndUnconfirmedDeviceCannotRegisterReadAliases() = runBlocking {
        withReadRoutes { _, alternate, _, vault, repository, binding ->
            for (ineligible in listOf(binding.copy(connectedAccount = true), binding.copy(engineeringBindingConfirmed = false), binding.copy(revocationPending = true))) {
                seed(vault, ineligible)
                assertTrue(runCatching { repository.qualifyReadRoute(binding.profile(), alternate.endpoint) }.isFailure)
            }
            assertTrue(alternate.observed.isEmpty())
        }
    }

    @Test fun explicitReturnToOriginalAddressRequiresFreshProofAndRetainsTaskScope() = runBlocking {
        withReadRoutes { primary, alternate, transport, _, repository, binding ->
            val selection = readSelection(repository, binding, alternate)
            repository.removeReadRoute(binding.profile(), selection.routeId)
            val originalRoute = repository.qualifiedReadRoutes(binding.config()).single { it.originalRoute }
            val returned = repository.prepareReadHandoff(binding.config().copy(gatewayReadRoute = selection), selection.scope, originalRoute.id, 10, 9)
            assertTrue(returned.selection.originalRoute)
            assertEquals(selection.scope, returned.selection.scope)
            assertEquals(selection.endpoint, returned.selection.fromEndpoint)
            val path = "/gateway/engineering/jobs/${selection.scope.jobId}?after_revision=9"
            val read = requireNotNull(repository.prepare(binding.config().copy(gatewayReadRoute = returned.selection), "GET", path))
            assertEquals(200, transport.exchangePrepared(read, "GET").status)
            assertEquals(listOf("/gateway/settings", path), primary.observed.map { it.path })
            assertEquals(2, alternate.observed.size)
            primary.rejectSettings = true
            assertTrue(runCatching { repository.prepareReadHandoff(binding.config(), selection.scope, originalRoute.id, 10, 9) }.isFailure)
        }
    }

    @Test fun missingPrivateGrantNeverFallsBackToAnUnpairedClientForSavedHandoff() = runBlocking {
        withReadRoutes { primary, alternate, _, vault, repository, binding ->
            val selection = readSelection(repository, binding, alternate)
            vault.delete("gateway_scope_control_${gatewayControlDigest(binding.profileUid)}")
            val config = binding.config().copy(gatewayReadRoute = selection)
            assertTrue(runCatching { repository.prepare(config, "GET", "/gateway/engineering/jobs/${selection.scope.jobId}?after_revision=7") }.isFailure)
            assertTrue(runCatching { repository.identity(config) }.isFailure)
            assertTrue(primary.observed.isEmpty())
            assertEquals(2, alternate.observed.size)
        }
    }

    @Test fun selectedReadConfigCannotLendAnotherPairedGrantToAPrimaryWrite() = runBlocking {
        withReadRoutes { primary, alternate, transport, vault, repository, binding ->
            val selection = readSelection(repository, binding, alternate)
            val config = binding.config().copy(gatewayReadRoute = selection)
            val path = "/gateway/engineering/jobs/${selection.scope.jobId}/pause"
            for (replacement in listOf(binding.copy(token = "owner-b"), binding.copy(principalId = "paired:other", deviceId = "other"))) {
                seed(vault, replacement)
                assertTrue(runCatching { repository.prepare(config, "POST", path, "{}") }.isFailure)
            }
            seed(vault, binding)
            // Removed alias membership does not move or disable an unchanged primary write.
            val write = requireNotNull(repository.prepare(config, "POST", path, "{}"))
            assertEquals(primary.endpoint + path, write.endpoint)
            assertEquals(200, transport.exchangePrepared(write, "POST", "{}").status)
            assertEquals(listOf("Bearer owner-a"), primary.observed.map { it.token })
            assertEquals(2, alternate.observed.size)
        }
    }

    @Test fun dispatchCannotSlipBetweenDurableRevocationAndClientRetirement() = runBlocking {
        Server().use { server ->
            val transport = GatewayControlTransport(server.signer)
            val vault = Vault()
            val binding = server.binding()
            seed(vault, binding)
            val repository = GatewayControlRepository(vault, GatewayControlDeviceKeys(), transport)
            val prepared = requireNotNull(repository.prepare(binding.config(), "GET", "/gateway/status"))
            val persisted = CompletableDeferred<Unit>()
            val finishSave = CompletableDeferred<Unit>()
            vault.afterPut = { bytes ->
                if (Json.decodeFromString<GatewayControlBinding>(bytes.toString(Charsets.UTF_8)).revocationPending) {
                    persisted.complete(Unit)
                    finishSave.await()
                }
            }
            val revoke = async(Dispatchers.IO) { repository.revoke(binding.profile()) }
            try {
                persisted.await()
                val dispatch = async(start = CoroutineStart.UNDISPATCHED) { runCatching { prepared.withConnection { prepared.read() } } }
                assertFalse(dispatch.isCompleted)
                assertTrue(server.observed.isEmpty())
                finishSave.complete(Unit)
                revoke.await()
                assertTrue(dispatch.await().isFailure)
                assertEquals(listOf("DELETE"), server.observed.map { it.method })
            } finally {
                finishSave.complete(Unit)
                revoke.cancelAndJoin()
                prepared.release()
                transport.retireAll()
            }
        }
    }
}
