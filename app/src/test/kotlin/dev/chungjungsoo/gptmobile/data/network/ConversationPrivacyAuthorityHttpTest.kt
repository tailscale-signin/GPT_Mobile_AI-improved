package dev.chungjungsoo.gptmobile.data.network

import com.sun.net.httpserver.HttpServer
import dev.chungjungsoo.gptmobile.data.context.CapturedProviderAuthority
import dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard
import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyAuthority
import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyBridge
import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext
import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacySlot
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.request.get
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationPrivacyAuthorityHttpTest {
    private fun client() = HttpClient(OkHttp) {
        install(PrivateMetadataGate)
        install(OkHttpConversationPrivacy)
        engine {
            config {
                addInterceptor(ConversationPrivacyHttp.bridge)
                addNetworkInterceptor { chain ->
                    ConversationPrivacyHttp.policy(chain.request()).recheckAuthorization()
                    chain.proceed(chain.request())
                }
            }
        }
    }

    @Test fun lostKnownConversationAuthorityAndExplicitUnknownNeverDispatchHttp() = runBlocking {
        Server().use { server ->
            client().use { client ->
                val authority = CapturedProviderAuthority("profile", "model", "registration", "policy", "permission", "route", chatId = 41)
                val lost = RequestAuthorizationGuard("known-chat", authority) {}
                val captured = CapturedRequestPrivacy.capture(lost)
                assertEquals(ConversationPrivacyAuthority.UNKNOWN, captured.conversation?.authority)
                assertNotNull(runCatching { captured.recheckAuthorization() }.exceptionOrNull())
                for (context in listOf(lost, ConversationPrivacyContext.unknown(41, "run-41"))) {
                    val error = withContext(context) { runCatching { client.get(server.url) }.exceptionOrNull() }
                    assertNotNull(error)
                }
                assertEquals(0, server.requests.get())
            }
        }
    }

    @Test fun verifiedOrdinaryAndExplicitSystemScopesReachThePhysicalBoundary() = runBlocking {
        Server().use { server ->
            client().use { client ->
                withContext(ConversationPrivacyContext(41, false, policyRevision = 3, taskBinding = "run-41")) { assertEquals(200, client.get(server.url).status.value) }
                withContext(ConversationPrivacyContext.system()) { assertEquals(200, client.get(server.url).status.value) }
                assertEquals(2, server.requests.get())
            }
        }
    }

    @Test fun failedPublicationRejectsItsConversationWhileExplicitSystemTransportRemainsIdentifiable() = runBlocking {
        Server().use { server ->
            client().use { client ->
                val bridge = ConversationPrivacyBridge(object : ThreadLocal<ConversationPrivacySlot>() {
                    override fun get(): ConversationPrivacySlot = error("injected handled hook fault")
                })
                val ordinary = ConversationPrivacyContext(41, false, bridge = bridge)
                ordinary.updateThreadContext(EmptyCoroutineContext)
                assertTrue(bridge.failed)
                assertNotNull(withContext(ordinary) { runCatching { client.get(server.url) }.exceptionOrNull() })
                val system = ConversationPrivacyContext(null, false, bridge = bridge)
                withContext(system) { assertEquals(200, client.get(server.url).status.value) }
                assertEquals(1, server.requests.get())
            }
        }
    }

    @Test fun queuedAuthorityIsRevalidatedWithoutAdoptingTheCallbackConversation() = runBlocking {
        Server().use { server ->
            client().use { client ->
                val capturedOwner = ConversationPrivacyContext(41, true, policyRevision = 2, taskBinding = "run-41")
                val arrived = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                var currentRevision = 2L
                val guard = RequestAuthorizationGuard("revision-2") {
                    assertSame(capturedOwner, ConversationPrivacyContext.capture())
                    arrived.complete(Unit)
                    release.await()
                    check(currentRevision == capturedOwner.policyRevision) { "authority retired while queued" }
                }
                val request = async(capturedOwner + guard) { runCatching { client.get(server.url) }.exceptionOrNull() }
                arrived.await()
                withContext(ConversationPrivacyContext(42, false)) {
                    currentRevision = 3
                    release.complete(Unit)
                    assertTrue(request.await() is IOException)
                    assertEquals(42, ConversationPrivacyContext.capture()?.chatId)
                }
                assertEquals(0, server.requests.get())
            }
        }
    }

    @Test fun cioRevalidatesCachedAuthorityBetweenRequestCaptureAndSending() = runBlocking {
        Server().use { server ->
            val fail = java.util.concurrent.atomic.AtomicBoolean(false)
            val bridge = ConversationPrivacyBridge(object : ThreadLocal<ConversationPrivacySlot>() {
                override fun initialValue() = ConversationPrivacySlot()
                override fun get(): ConversationPrivacySlot {
                    check(!fail.get()) { "injected publication failure after request capture" }
                    return super.get()
                }
            })
            val ordinary = ConversationPrivacyContext(41, false, bridge = bridge)
            var retired = false
            val retireAfterCapture = createClientPlugin("RetireCachedConversationAuthority") {
                on(Send) { request ->
                    assertSame(ordinary, ConversationPrivacyHttp.capture(request).conversation)
                    fail.set(true)
                    bridge.capture()
                    assertTrue(bridge.failed)
                    retired = true
                    proceed(request)
                }
            }
            HttpClient(CIO) {
                install(PrivateMetadataGate)
                install(retireAfterCapture)
            }.use { client ->
                val failure = withContext(ordinary) { runCatching { client.get(server.url) }.exceptionOrNull() }
                assertTrue(retired)
                assertNotNull(failure)
                assertEquals(0, server.requests.get())
            }
            // A distinct explicit system request does not inherit the failed conversation token.
            HttpClient(CIO) { install(PrivateMetadataGate) }.use { client ->
                withContext(ConversationPrivacyContext.system()) { assertEquals(200, client.get(server.url).status.value) }
                assertEquals(1, server.requests.get())
            }
        }
    }

    private class Server : AutoCloseable {
        val requests = AtomicInteger()
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                requests.incrementAndGet()
                exchange.sendResponseHeaders(200, 2)
                exchange.responseBody.use { it.write("{}".toByteArray()) }
            }
            start()
        }
        val url: String get() = "http://127.0.0.1:${server.address.port}/v1/models"
        override fun close() = server.stop(0)
    }
}
