package dev.chungjungsoo.gptmobile.data.network.gateway

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayPluginCatalogTest {
    private val words = GatewayPlugin("word-count", "Word counter", "Count words", "Writing", "Hi", "available")
    private val texture = GatewayPlugin("mip-chain", "Texture memory", "Estimate mip levels", "Game art", "512 512 4", "disabled")
    private val pack = GatewayPluginPack("starter", "Quick start", "Install these", listOf(words.id, texture.id))
    private val catalog = GatewayPluginCatalog(1, listOf(words, texture), listOf(pack))

    @Test fun searchAndInstalledIncludeDisabledButExcludeUninstalled() {
        assertEquals(listOf(texture), catalog.filter("ART tex", null, true))
        assertEquals(listOf(texture), catalog.filter("", null, true))
        assertEquals(emptyList<GatewayPlugin>(), catalog.filter("mip", "Writing", false))
        assertEquals(listOf(words), catalog.filter("counT", "Writing", false))
    }

    @Test fun onlyBoundedFixedCommandsAndMatchingResponsesAreAccepted() {
        val run = GatewayPluginRequest("run", words.id, "Hello")
        assertEquals("""{"action":"run","id":"word-count","input":"Hello"}""", run.encode())
        assertFalse(run.toString().contains("Hello"))
        assertTrue(runCatching { GatewayPluginRequest("install", "word-count", "Unexpected").encode() }.isFailure)
        assertTrue(runCatching { GatewayPluginRequest("run", words.id, "🍁".repeat(4097)).encode() }.isFailure)
        assertTrue(runCatching { GatewayPluginRequest("run", "../tools", "example").encode() }.isFailure)
        assertTrue(runCatching { GatewayPluginRequest("run", words.id, " ").encode() }.isFailure)
        val result = GatewayControlResponse(200, """{"version":1,"id":"word-count","output":"1"}""")
        assertEquals("1", (result.pluginResult(run, Json) as GatewayPluginOutput).output)
        assertTrue(runCatching { result.pluginResult(GatewayPluginRequest("run", texture.id, "sample"), Json) }.isFailure)
        val failure = runCatching { GatewayControlResponse(422, "private remote text").pluginResult(run, Json) }.exceptionOrNull() as GatewayPluginFailure
        assertFalse(failure.guidance.contains("private remote text"))
    }

    @Test fun packsPreserveDisabledToolsAndMustConfirmEveryMember() {
        val request = GatewayPluginRequest("install_pack", pack.id)
        fun reply(value: GatewayPluginCatalog) = GatewayControlResponse(200, Json.encodeToString(value)).pluginResult(request, Json)
        assertTrue(runCatching { reply(catalog) }.isFailure)
        val ready = catalog.copy(plugins = listOf(words.copy(state = "enabled"), texture))
        assertEquals(ready, reply(ready))
        assertTrue(runCatching { reply(ready.copy(version = 2)) }.isFailure)
        assertTrue(runCatching { reply(ready.copy(plugins = listOf(texture, texture))) }.isFailure)
        assertTrue(runCatching { reply(ready.copy(plugins = listOf(texture))) }.isFailure)
        assertTrue(runCatching { reply(ready.copy(plugins = listOf(texture, words.copy(state = "running")))) }.isFailure)
    }
}
