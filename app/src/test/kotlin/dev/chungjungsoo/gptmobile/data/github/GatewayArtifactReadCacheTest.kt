package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayArtifactReadCacheTest {
    private val tag = "\"gateway-artifact-v1-" + "a".repeat(64) + "\""
    private val authority: suspend () -> String = { "original-connection-profile-owner-generation" }
    private fun body(value: String = "original") = GatewayArtifactReadCache.Response(200, tag, value)

    @Test fun unchangedPageStillRequiresAuthorizedNetworkRevalidation() = runBlocking {
        val cache = GatewayArtifactReadCache()
        var calls = 0
        val exchange: suspend (String?) -> GatewayArtifactReadCache.Response = { validator ->
            calls++
            if (calls == 1) {
                assertNull(validator)
                body()
            } else {
                assertEquals(tag, validator)
                GatewayArtifactReadCache.Response(304, tag, "")
            }
        }
        assertEquals("original", cache.read(authority, "job/artifact/digest/offset/length", exchange))
        assertEquals("original", cache.read(authority, "job/artifact/digest/offset/length", exchange))
        assertEquals(2, calls)
    }

    @Test fun missingBodyRetriesUnconditionallyOnceAndRepeated304Fails() = runBlocking {
        val cache = GatewayArtifactReadCache()
        var calls = 0
        assertEquals(
            "original",
            cache.read(authority, "page") {
                assertNull(it)
                if (++calls == 1) GatewayArtifactReadCache.Response(304, tag, "") else body()
            }
        )
        assertEquals(2, calls)
        cache.clear()
        calls = 0
        assertTrue(
            runCatching {
                cache.read(authority, "page") {
                    calls++
                    GatewayArtifactReadCache.Response(304, tag, "")
                }
            }.isFailure
        )
        assertEquals(2, calls)
    }

    @Test fun evictionDuringConditionalRequestCannotReturnDiscardedBody() = runBlocking {
        val cache = GatewayArtifactReadCache(maximumEntries = 1)
        cache.read(authority, "first") { body() }
        var calls = 0
        assertEquals(
            "refetched",
            cache.read(authority, "first") { validator ->
                if (++calls == 1) {
                    assertEquals(tag, validator)
                    cache.read(authority, "second") { body("second") }
                    GatewayArtifactReadCache.Response(304, tag, "")
                } else {
                    assertNull(validator)
                    body("refetched")
                }
            }
        )
        assertEquals(2, calls)
    }

    @Test fun authorityChangeWhileResponseArrivesRejectsOldBody() = runBlocking {
        val cache = GatewayArtifactReadCache()
        var owner = "original"
        assertTrue(
            runCatching {
                cache.read({ owner }, "page") {
                    owner = "replacement"
                    body()
                }
            }.isFailure
        )
        assertEquals(
            "replacement",
            cache.read({ owner }, "page") {
                assertNull(it)
                body("replacement")
            }
        )
    }

    @Test fun authorityChangeAfter304RejectsPreviouslyEligibleBody() = runBlocking {
        val cache = GatewayArtifactReadCache()
        var owner = "original"
        cache.read({ owner }, "page") { body() }
        assertTrue(
            runCatching {
                cache.read({ owner }, "page") {
                    assertEquals(tag, it)
                    owner = "revoked-generation"
                    GatewayArtifactReadCache.Response(304, tag, "")
                }
            }.isFailure
        )
        cache.read({ owner }, "page") {
            assertNull(it)
            body("new-owner")
        }
        Unit
    }

    @Test fun revokedAuthorityAndHttpFailureClearReusablePrivatePages() = runBlocking {
        val cache = GatewayArtifactReadCache()
        cache.read(authority, "page") { body() }
        assertTrue(runCatching { cache.read({ throw SecurityException("revoked") }, "page") { body() } }.isFailure)
        cache.read(authority, "page") {
            assertNull(it)
            body()
        }
        assertTrue(runCatching { cache.read(authority, "page") { throw SecurityException("forbidden") } }.isFailure)
        cache.read(authority, "page") {
            assertNull(it)
            body()
        }
        Unit
    }

    @Test fun digestRangeExpiryAndByteBoundsKeepValidatorsScoped() = runBlocking {
        var time = 0L
        val cache = GatewayArtifactReadCache(now = { time }, maximumBytes = 8, lifetimeMillis = 10)
        cache.read(authority, "job/artifact/digest/0/64") { body("small") }
        cache.read(authority, "job/artifact/other-digest/0/64") {
            assertNull(it)
            body("large-value")
        }
        cache.read(authority, "job/artifact/other-digest/0/64") {
            assertNull(it)
            body("large-value")
        }
        cache.read(authority, "job/artifact/digest/64/64") {
            assertNull(it)
            body("small")
        }
        time = 10
        cache.read(authority, "job/artifact/digest/64/64") {
            assertNull(it)
            body("small")
        }
        Unit
    }

    @Test fun foreignValidatorCannotValidateAnEarlierBody() = runBlocking {
        val cache = GatewayArtifactReadCache()
        cache.read(authority, "page") { body() }
        var calls = 0
        assertEquals(
            "fresh",
            cache.read(authority, "page") {
                if (++calls == 1) {
                    GatewayArtifactReadCache.Response(304, tag.replace('a', 'b'), "")
                } else {
                    assertNull(it)
                    body("fresh")
                }
            }
        )
        assertEquals(2, calls)
    }

    @Test fun cancellationNeverFallsBackToCachedSuccess() = runBlocking {
        val cache = GatewayArtifactReadCache()
        cache.read(authority, "page") { body() }
        val failure = runCatching { cache.read(authority, "page") { throw CancellationException("stopped") } }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        cache.read(authority, "page") {
            assertNull(it)
            body()
        }
        Unit
    }
}
