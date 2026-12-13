package dev.chungjungsoo.gptmobile.data.agent.tool

import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ReadUrlOriginTest {
    @Test
    fun denialFromAnAliasSchemeOrOtherPortDoesNotSuppressAnIndependentOrigin() {
        val denied = readUrlCacheOrigin(URI("https://www.example.org/private"))
        for (alternative in listOf("https://example.org/public", "http://www.example.org/public", "https://www.example.org:8443/public")) {
            assertNotEquals(alternative, denied, readUrlCacheOrigin(URI(alternative)))
        }
    }

    @Test
    fun defaultPortsAndHostCasingCannotEvadeASameOriginDenial() {
        for ((implicit, explicit) in listOf("https://EXAMPLE.org/private" to "https://example.org:443/public", "http://EXAMPLE.org/private" to "http://example.org:80/public")) {
            assertEquals(readUrlCacheOrigin(URI(implicit)), readUrlCacheOrigin(URI(explicit)))
        }
        assertEquals(readUrlCacheOrigin(URI("https://[2001:db8::1]/a")), readUrlCacheOrigin(URI("https://[2001:db8::1]:443/b")))
    }
}
