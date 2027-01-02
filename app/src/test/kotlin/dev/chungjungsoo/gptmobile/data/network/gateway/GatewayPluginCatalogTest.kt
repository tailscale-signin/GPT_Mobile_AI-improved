package dev.chungjungsoo.gptmobile.data.network.gateway

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayPluginCatalogTest {
    private val words = GatewayPlugin("word-count", "Word counter", "Count words", "Writing", "Hi", "available")
    private val texture = GatewayPlugin("mip-chain", "Texture memory", "Estimate mip levels", "Game art", "512 512 4", "disabled")
    private val pack = GatewayPluginPack("starter", "Quick start", "Install these", listOf(words.id, texture.id))
    private val catalog = GatewayPluginCatalog(1, listOf(words, texture), listOf(pack))

    @Test fun directInstallIsBoundToTheListedPcAndRunRequiresAnExplicitCommand() = runBlocking {
        val tools = GatewayOfflinePlugins()
        val scope = "a".repeat(64)
        val install = GatewayPluginRequest("install", words.id)
        fun reply(result: String, peer: String = scope) = buildJsonObject {
            put("scope", peer)
            put("result", Json.parseToJsonElement(result))
        }
        var posts = 0
        assertTrue(
            runCatching {
                tools.exchange(install) {
                    posts++
                    error("unlisted")
                }
            }.isFailure
        )
        assertEquals(
            catalog,
            tools.exchange(null) {
                assertEquals(null, it)
                reply(Json.encodeToString(catalog))
            }
        )
        val installed = catalog.copy(plugins = listOf(words.copy(state = "enabled"), texture))
        assertEquals(
            installed,
            tools.exchange(install) {
                posts++
                assertEquals("""{"scope":"$scope","command":{"action":"install","id":"word-count"}}""", it.toString())
                reply(Json.encodeToString(installed))
            }
        )
        assertEquals(1, posts)
        val output = GatewayPluginOutput(1, words.id, "Words · 2")
        val run = GatewayPluginRequest("run", words.id, "two words")
        assertEquals(
            output,
            tools.exchange(run) {
                posts++
                reply(Json.encodeToString(output))
            }
        )
        val changed = runCatching { tools.exchange(null) { reply(Json.encodeToString(catalog), "b".repeat(64)) } }
        assertTrue((changed.exceptionOrNull() as GatewayPluginFailure).guidance.contains("Reopen"))
        assertTrue(
            runCatching {
                tools.exchange(GatewayPluginRequest("install", "paired.polyhaven")) {
                    posts++
                    error("public")
                }
            }.isFailure
        )
        assertEquals(2, posts)
        assertTrue(
            runCatching {
                tools.exchange(install) {
                    posts++
                    reply(Json.encodeToString(catalog))
                }
            }.isFailure
        )
        assertEquals(3, posts)
    }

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

    @Test fun instantPublicInstallRequiresAnEnabledLinkableReceiptAndCannotTargetOfflineTools() {
        val item = words.copy(id = "paired.meteostat", state = "enabled", canLink = true)
        assertEquals("install_enable", item.installAction(true))
        assertEquals("install", item.installAction(false))
        assertEquals("install", words.installAction(true))
        val request = GatewayPluginRequest("install_enable", item.id)
        assertEquals("""{"action":"install_enable","id":"paired.meteostat"}""", request.encode())
        assertTrue(runCatching { GatewayPluginRequest(request.action, words.id).encode() }.isFailure)
        fun receipt(value: GatewayPlugin, command: GatewayPluginRequest = request) =
            GatewayControlResponse(200, Json.encodeToString(GatewayPluginCatalog(1, listOf(value), emptyList()))).pluginResult(command, Json)
        assertTrue(runCatching { receipt(item) }.isSuccess)
        assertTrue(runCatching { receipt(item.copy(state = "disabled")) }.isFailure)
        assertTrue(runCatching { receipt(item.copy(canLink = false)) }.isFailure)
        assertTrue(runCatching { receipt(words.copy(state = "enabled", canLink = true)) }.isFailure)
        val owner = "a".repeat(64)
        val managed = GatewayPluginRequest("install_enable", item.id, managedBy = owner)
        assertTrue(runCatching { receipt(item, managed) }.isFailure)
        assertTrue(runCatching { receipt(item.copy(managedBy = owner), managed) }.isFailure)
        assertTrue(runCatching { receipt(item.copy(managedBy = owner, canLink = false), managed) }.isSuccess)
    }

    @Test fun guidedSearchNeedsAnEnabledProviderAndABoundedDescriptor() {
        val form = GatewayCatalogSearch("assets", "query", 100)
        val provider = words.copy(id = "paired.polyhaven", state = "enabled", quickSearch = form)
        fun read(entry: GatewayPlugin) = GatewayControlResponse(200, Json.encodeToString(GatewayPluginCatalog(1, listOf(entry), emptyList())))
            .pluginResult(null, Json) as GatewayPluginCatalog
        assertEquals(form, read(provider).plugins.single().quickSearch)
        assertTrue(read(provider.copy(quickSearch = null)).plugins.single().quickSearch == null)
        assertTrue(GatewayCatalogSearch("earthquakes", "coordinates", 0).valid())
        assertFalse(form.copy(limit = 251).valid())
        assertFalse(form.copy(mode = "coordinates").valid())
        assertFalse(form.copy(operation = "../action").valid())
        assertTrue(runCatching { read(provider.copy(state = "disabled")) }.isFailure)
        assertTrue(runCatching { read(provider.copy(id = "word-count")) }.isFailure)
    }

    @Test fun onlyRemovedPublicEntriesCanPauseAutomaticInstall() {
        val removed = words.copy(id = "paired.polyhaven", skipAutoInstall = true)
        val command = GatewayPluginRequest("remove", removed.id)
        fun read(item: GatewayPlugin) = GatewayControlResponse(200, Json.encodeToString(GatewayPluginCatalog(1, listOf(item), emptyList())))
            .pluginResult(command, Json)
        val catalog = read(removed) as GatewayPluginCatalog
        assertTrue(catalog.plugins.single().skipAutoInstall)
        assertFalse((read(removed.copy(skipAutoInstall = false)) as GatewayPluginCatalog).plugins.single().skipAutoInstall)
        assertTrue(runCatching { catalog.copy(plugins = listOf(words.copy(skipAutoInstall = true))).validate() }.isFailure)
        assertTrue(runCatching { catalog.copy(plugins = listOf(removed.copy(state = "enabled"))).validate() }.isFailure)
        assertTrue(runCatching { catalog.copy(plugins = listOf(removed.copy(reviewed = listOf("assets")))).validate() }.isFailure)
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
