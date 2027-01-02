package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.content.Intent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayCatalogSearch
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPlugin
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPluginCatalog
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPluginFailure
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPluginOutput
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPluginPack
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import dev.chungjungsoo.gptmobile.data.sharing.ShareInbox
import dev.chungjungsoo.gptmobile.presentation.ui.main.ShareIncomingActivity
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w400dp-h900dp-mdpi")
class GatewayPluginBrowserTest {
    @get:Rule val compose = createComposeRule()
    private val public = GatewayPlugin("paired.polyhaven", "Poly Haven", "Find textures", "Public connections", """{"action":"list"}""", "available")
    private val offline = GatewayPlugin("word-count", "Word counter", "Count words", "Writing", "Hello", "available")
    private val commands = mutableListOf<String>()

    @Test fun embeddedMarketplaceInstallsOnPcOnceThenOpensTheRemoteTool() {
        var plugin = offline
        compose.setContent {
            MaterialTheme {
                GatewayPluginBrowser("Studio", false, true, {}, embedded = true) { request ->
                    if (request != null) {
                        commands += request.action
                        assertEquals(offline.id, request.id)
                    }
                    when (request?.action) {
                        "install" -> plugin = plugin.copy(state = "enabled")
                        "run" -> return@GatewayPluginBrowser GatewayPluginOutput(1, plugin.id, "Words · 1")
                    }
                    GatewayPluginCatalog(1, listOf(plugin), emptyList())
                }
            }
        }
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithTag("gateway_install_word-count").performScrollTo().performClick()
        compose.onNodeWithTag("gateway_open_word-count").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("install"), commands) }
        compose.onNodeWithText("Run on PC").performScrollTo().performClick()
        compose.onNodeWithText("Words · 1").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf("install", "run"), commands) }
    }

    @Test
    @Config(qualifiers = "w740dp-h360dp-land-mdpi")
    fun landscapeShowsTheEntireFirstInstallButtonAndLetsYouOpenRunAndReturn() {
        var plugin = offline
        compose.setContent {
            MaterialTheme {
                GatewayPluginBrowser("Studio", true, true, {}) { request ->
                    if (request != null) {
                        commands += request.action
                        assertEquals(offline.id, request.id)
                    }
                    when (request?.action) {
                        "install" -> plugin = plugin.copy(state = "enabled")
                        "run" -> return@GatewayPluginBrowser GatewayPluginOutput(1, plugin.id, "Words · 1")
                    }
                    GatewayPluginCatalog(1, listOf(plugin), emptyList())
                }
            }
        }
        val dialog = compose.onNode(isDialog()).fetchSemanticsNode().boundsInRoot
        assertTrue("Expected a landscape dialog, got $dialog", dialog.width > dialog.height && dialog.height <= 360f)
        val install = compose.onNodeWithTag("gateway_install_${offline.id}")
        val button = install.assertIsDisplayed().fetchSemanticsNode()
        val bounds = button.boundsInRoot
        assertEquals(button.size.width.toFloat(), bounds.width, 1f)
        assertEquals(button.size.height.toFloat(), bounds.height, 1f)
        assertEquals(bounds, dialog.intersect(bounds))
        install.performTouchInput { click() }
        val open = compose.onNodeWithTag("gateway_open_${offline.id}")
        open.performScrollTo().assertIsDisplayed().performTouchInput { click() }
        compose.runOnIdle { assertEquals(listOf("install"), commands) }
        compose.onNodeWithText("Run on PC").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("Words · 1").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Back to plugins").assertIsDisplayed().performClick()
        open.performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf("install", "run"), commands) }
    }

    @Test fun oneTapInstallEnablesThePublicPluginButNeverRunsItImplicitly() {
        var plugin = public
        compose.setContent {
            MaterialTheme {
                GatewayPluginBrowser("Studio", true, true, {}) { request ->
                    if (request != null) {
                        commands += request.action
                        assertEquals(plugin.id, request.id)
                    }
                    when (request?.action) {
                        "install_enable" -> plugin = plugin.copy(state = "enabled", canLink = true)
                        "run" -> return@GatewayPluginBrowser GatewayPluginOutput(1, plugin.id, "Operations on PC")
                    }
                    GatewayPluginCatalog(1, listOf(plugin), emptyList())
                }
            }
        }
        compose.onNodeWithTag("gateway_install_${public.id}").performScrollTo().performClick()
        compose.onNodeWithText("Ready on PC").assertIsDisplayed()
        compose.onNodeWithTag("gateway_open_${public.id}").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("install_enable"), commands) }
        compose.onNodeWithText("List operations").performScrollTo().performClick()
        compose.onNodeWithText("Operations on PC").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf("install_enable", "run"), commands) }
    }

    @Test fun interruptedInstallRequiresReadbackAndReconnectReflectsDesktopChanges() {
        val live = mutableStateOf(true)
        var plugin = offline
        compose.setContent {
            MaterialTheme {
                GatewayPluginBrowser("Studio", true, live.value, {}) { request ->
                    if (request != null) {
                        commands += request.action
                        plugin = plugin.copy(state = "enabled")
                        throw IOException("Lost reply")
                    }
                    GatewayPluginCatalog(1, listOf(plugin), emptyList())
                }
            }
        }
        val install = compose.onNodeWithTag("gateway_install_${offline.id}")
        install.performScrollTo().performClick()
        install.assertIsNotEnabled()
        compose.onNodeWithContentDescription("Refresh plugins").performClick()
        compose.onNodeWithText("Ready on PC").assertIsDisplayed()
        compose.runOnIdle { live.value = false }
        compose.onNodeWithText("Reconnect your Gateway to use these tools.").assertIsDisplayed()
        compose.runOnIdle {
            plugin = plugin.copy(state = "disabled")
            live.value = true
        }
        compose.onNodeWithText("Installed · Off").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf("install"), commands) }
    }

    @Test fun serverErrorsAfterWritesCheckThePcOnceButProviderErrorsNeverRepeatARun() {
        var reads = 0
        var item = offline
        compose.setContent {
            MaterialTheme {
                GatewayPluginBrowser("Studio", true, true, {}) { request ->
                    if (request != null) {
                        commands += request.action
                        when (request.action) {
                            "install" -> item = item.copy(state = "enabled")
                            "disable" -> item = item.copy(state = "disabled")
                        }
                        throw GatewayPluginFailure(if (request.action == "install") 503 else 502)
                    }
                    reads++
                    GatewayPluginCatalog(1, listOf(item), emptyList())
                }
            }
        }
        val install = compose.onNodeWithTag("gateway_install_${offline.id}")
        install.performScrollTo().performClick()
        install.assertIsNotEnabled()
        compose.mainClock.advanceTimeBy(2_000L)
        compose.onNodeWithText("Word counter is ready on this PC.").assertIsDisplayed()
        compose.onNodeWithText("Open").performClick()
        compose.onNodeWithText("Run on PC").performScrollTo().performClick()
        compose.mainClock.advanceTimeBy(2_000L)
        compose.onNodeWithText("The provider could not be reached from the PC.").assertIsDisplayed()
        compose.runOnIdle { assertEquals(2, reads) }
        val disable = compose.onNodeWithText("Disable")
        disable.performScrollTo().performClick()
        disable.assertIsNotEnabled()
        compose.mainClock.advanceTimeBy(3_000L)
        compose.onNodeWithText("Word counter is installed and turned off on this PC.").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(3, reads)
            assertEquals(listOf("install", "run", "disable"), commands)
        }
    }

    @Test fun lostInstallReceiptChecksThePcOnceWithoutReplayingTheChangeOrSendingAQuery() {
        var reads = 0
        var offers = 0
        var plugin = public
        compose.setContent {
            MaterialTheme {
                GatewayPluginBrowser("Studio", true, true, {}, onNewOffer = { offers++ }) { request ->
                    if (request != null) {
                        commands += request.action
                        plugin = public.copy(state = "enabled", canLink = true)
                        throw IOException("Reply interrupted")
                    }
                    reads++
                    GatewayPluginCatalog(1, listOf(plugin), emptyList())
                }
            }
        }
        val install = compose.onNodeWithTag("gateway_install_${public.id}")
        install.performScrollTo().performClick()
        install.assertIsNotEnabled()
        compose.mainClock.advanceTimeBy(2_000L)
        compose.onNodeWithText("Poly Haven is ready on this PC.").assertIsDisplayed()
        compose.onNodeWithTag("gateway_open_${public.id}").performScrollTo().assertIsDisplayed()
        compose.mainClock.advanceTimeBy(4_000L)
        compose.runOnIdle {
            assertEquals(2, reads)
            assertEquals(1, offers)
            assertEquals(listOf("install_enable"), commands)
        }
    }

    @Test fun desktopOffersWakeSyncOnceWithoutClaimingManualConnections() {
        var offers = 0
        var plugin = public.copy(state = "enabled")
        compose.setContent {
            MaterialTheme {
                GatewayPluginBrowser("Studio", true, true, {}, onNewOffer = { offers++ }) { request ->
                    check(request == null)
                    GatewayPluginCatalog(1, listOf(plugin), emptyList())
                }
            }
        }
        compose.runOnIdle {
            assertEquals(0, offers)
            plugin = plugin.copy(canLink = true)
        }
        val refresh = compose.onNodeWithContentDescription("Refresh plugins")
        refresh.performClick()
        refresh.performClick()
        compose.runOnIdle {
            assertEquals(1, offers)
            plugin = plugin.copy(canLink = false, managedBy = "a".repeat(64))
        }
        refresh.performClick()
        compose.runOnIdle { assertEquals(1, offers) }
    }

    @Test fun desktopOfferArrivingInAnOfflineInstallReceiptIsObservedOnce() {
        var offers = 0
        var installed = false
        compose.setContent {
            MaterialTheme {
                GatewayPluginBrowser("Studio", true, true, {}, onNewOffer = { offers++ }) { request ->
                    if (request != null) {
                        check(request.id == offline.id && request.action == "install")
                        installed = true
                    }
                    val plugins = if (installed) {
                        listOf(offline.copy(state = "enabled"), public.copy(state = "enabled", canLink = true))
                    } else {
                        listOf(offline, public)
                    }
                    GatewayPluginCatalog(1, plugins, emptyList())
                }
            }
        }
        compose.onNodeWithTag("gateway_install_${offline.id}").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, offers) }
        compose.onNodeWithContentDescription("Refresh plugins").performClick()
        compose.runOnIdle { assertEquals(1, offers) }
    }

    @Test fun failedPackReadbackStopsUntilRefreshAndOnlyConfirmsCompleteMembership() {
        val second = offline.copy(id = "unique-lines", title = "Unique lines")
        val pack = GatewayPluginPack("starter", "Quick start", "Everyday tools", listOf(offline.id, second.id))
        var reads = 0
        compose.setContent {
            MaterialTheme {
                GatewayPluginBrowser("Studio", true, true, {}) { request ->
                    if (request != null) {
                        commands += request.action
                        throw IOException("Reply interrupted")
                    }
                    reads++
                    if (reads == 2) throw IOException("PC unavailable")
                    val first = if (reads == 1) offline else offline.copy(state = "enabled")
                    GatewayPluginCatalog(1, listOf(first, second), listOf(pack))
                }
            }
        }
        compose.onNodeWithText("Packs · 1").performClick()
        compose.onNodeWithText("Install 2").performScrollTo().performClick()
        compose.mainClock.advanceTimeBy(5_000L)
        compose.onNodeWithText("Install 2").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(2, reads) }
        compose.onNodeWithContentDescription("Refresh plugins").performClick()
        compose.onNodeWithText("The PC couldn’t confirm the complete pack. Review its tools before trying again.").assertIsDisplayed()
        compose.onNodeWithText("Install 1").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf("install_pack"), commands) }
    }

    @Test fun reconnectChecksOriginalPackMembersAndPreservesDisabledToolsWithoutReplayingInstall() {
        val live = mutableStateOf(true)
        val disabled = offline.copy(id = "unique-lines", title = "Unique lines", state = "disabled")
        val pack = GatewayPluginPack("starter", "Quick start", "Everyday tools", listOf(offline.id, disabled.id))
        val original = GatewayPluginCatalog(1, listOf(offline, disabled), listOf(pack))
        val complete = original.copy(plugins = listOf(offline.copy(state = "enabled"), disabled))
        var catalog = original
        compose.setContent {
            MaterialTheme {
                GatewayPluginBrowser("Studio", true, live.value, {}) { request ->
                    if (request != null) {
                        commands += request.action
                        throw IOException("Reply interrupted")
                    }
                    catalog
                }
            }
        }
        compose.onNodeWithText("Packs · 1").performClick()
        fun reconnectAfterInstall(reply: GatewayPluginCatalog) {
            compose.runOnIdle { catalog = original }
            compose.onNodeWithContentDescription("Refresh plugins").performClick()
            compose.onNodeWithText("Install 1").performScrollTo().performClick()
            compose.runOnIdle { live.value = false }
            compose.onNodeWithText("Reconnect your Gateway to use these tools.").assertIsDisplayed()
            compose.runOnIdle {
                catalog = reply
                live.value = true
            }
            compose.mainClock.advanceTimeBy(2_000L)
        }
        val mismatch = compose.onNodeWithText("The PC couldn’t confirm the complete pack. Review its tools before trying again.")
        reconnectAfterInstall(complete.copy(packs = listOf(pack.copy(plugins = listOf(disabled.id)))))
        mismatch.assertIsDisplayed()
        reconnectAfterInstall(complete.copy(plugins = complete.plugins.map { it.copy(state = "enabled") }))
        mismatch.assertIsDisplayed()
        reconnectAfterInstall(complete.copy(plugins = complete.plugins.map { it.copy(state = "disabled") }))
        mismatch.assertIsDisplayed()
        reconnectAfterInstall(complete.copy(packs = listOf(pack.copy(plugins = pack.plugins.reversed()))))
        compose.onNodeWithText("Pack installed. Choose a tool below. Disabled tools stay off.").assertIsDisplayed()
        compose.runOnIdle { assertEquals(List(4) { "install_pack" }, commands) }
    }

    @Test fun reconnectSupersedesPendingConfirmationAndHidesStaleReadyNotices() {
        val live = mutableStateOf(true)
        var plugin = offline
        var reads = 0
        compose.setContent {
            MaterialTheme {
                GatewayPluginBrowser("Studio", true, live.value, {}) { request ->
                    if (request != null) {
                        commands += request.action
                        throw IOException("Reply interrupted")
                    }
                    reads++
                    GatewayPluginCatalog(1, listOf(plugin), emptyList())
                }
            }
        }
        compose.onNodeWithTag("gateway_install_${offline.id}").performClick()
        compose.runOnIdle { live.value = false }
        compose.onNodeWithText("Reconnect your Gateway to use these tools.").assertIsDisplayed()
        compose.runOnIdle {
            plugin = offline.copy(state = "enabled")
            live.value = true
        }
        compose.mainClock.advanceTimeBy(3_000L)
        val ready = compose.onNodeWithText("Word counter is ready on this PC.")
        ready.assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(2, reads)
            assertEquals(listOf("install"), commands)
            live.value = false
        }
        ready.assertDoesNotExist()
    }

    @Test fun claimingAnOfferedConnectionClearsThePriorOwnersUnsubmittedQuery() {
        var plugin = public.copy(state = "enabled", canLink = true, quickSearch = GatewayCatalogSearch("assets", "query", 100))
        compose.setContent {
            MaterialTheme {
                GatewayPluginBrowser("Studio", true, true, {}) { request ->
                    if (request != null) commands += request.action
                    GatewayPluginCatalog(1, listOf(plugin), emptyList())
                }
            }
        }
        compose.onNodeWithText("Open").performClick()
        compose.onNodeWithTag("gateway_public_query").performScrollTo().performTextReplacement("unfinished query")
        compose.runOnIdle { plugin = plugin.copy(canLink = false, managedBy = "b".repeat(64), reviewed = listOf("assets")) }
        compose.onNodeWithContentDescription("Refresh plugins").performClick()
        compose.onNodeWithText("unfinished query").assertDoesNotExist()
        compose.onNodeWithText("Search provider").assertIsNotEnabled()
        compose.runOnIdle { assertTrue(commands.isEmpty()) }
    }

    @Test fun manualRemovalRemainsVisibleAndCanBeExplicitlyRestored() {
        var plugin = public.copy(state = "enabled", managedBy = "b".repeat(64))
        compose.setContent {
            MaterialTheme {
                GatewayPluginBrowser("Studio", true, true, {}) { request ->
                    if (request != null) commands += request.action
                    when (request?.action) {
                        "remove" -> plugin = public.copy(skipAutoInstall = true)
                        "install_enable" -> plugin = public.copy(state = "enabled", canLink = true)
                    }
                    GatewayPluginCatalog(1, listOf(plugin), emptyList())
                }
            }
        }
        compose.onNodeWithText("Open").performScrollTo().performClick()
        compose.onNodeWithText("Remove").performScrollTo().performClick()
        compose.onNodeWithText("Removed from this PC. Automatic sync won’t reinstall it.").assertIsDisplayed()
        compose.onNodeWithText("Back to plugins").performClick()
        compose.onNodeWithContentDescription("Refresh plugins").performClick()
        compose.onNodeWithText("Removed · Auto-install off").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf("remove"), commands) }
        compose.onNodeWithText("Install & enable").performScrollTo().performClick()
        compose.onNodeWithText("Ready on PC").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf("remove", "install_enable"), commands) }
    }

    @Test fun aLateInstallReplyAfterReconnectCannotOverwriteChangesOnThePc() {
        val live = mutableStateOf(true)
        val delayed = CompletableDeferred<Unit>()
        var plugin = offline
        compose.setContent {
            MaterialTheme {
                GatewayPluginBrowser("Studio", true, live.value, {}) { request ->
                    if (request != null) {
                        commands += request.action
                        delayed.await()
                        GatewayPluginCatalog(1, listOf(offline.copy(state = "enabled")), emptyList())
                    } else {
                        GatewayPluginCatalog(1, listOf(plugin), emptyList())
                    }
                }
            }
        }
        compose.onNodeWithTag("gateway_install_${offline.id}").performScrollTo().performClick()
        compose.runOnIdle { live.value = false }
        compose.onNodeWithText("Reconnect your Gateway to use these tools.").assertIsDisplayed()
        compose.runOnIdle {
            plugin = offline.copy(state = "disabled")
            live.value = true
        }
        compose.runOnIdle { delayed.complete(Unit) }
        compose.mainClock.advanceTimeBy(500L)
        compose.onNodeWithText("Installed · Off").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf("install"), commands) }
    }

    @Test fun aTransportCancellationBlocksResubmissionUntilReadback() {
        var plugin = offline
        compose.setContent {
            MaterialTheme {
                GatewayPluginBrowser("Studio", true, true, {}) { request ->
                    if (request != null) {
                        commands += request.action
                        plugin = offline.copy(state = "enabled")
                        throw CancellationException("Transport stopped")
                    }
                    GatewayPluginCatalog(1, listOf(plugin), emptyList())
                }
            }
        }
        val install = compose.onNodeWithTag("gateway_install_${offline.id}")
        install.performScrollTo().performClick()
        install.assertIsNotEnabled()
        compose.onNodeWithContentDescription("Refresh plugins").performClick()
        compose.onNodeWithText("Ready on PC").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf("install"), commands) }
    }

    @Test fun olderGatewayUsesLegacyInstallAndRequiresExplicitEnable() {
        var plugin = public
        compose.setContent {
            MaterialTheme {
                GatewayPluginBrowser("Studio", false, true, {}) { request ->
                    if (request != null) {
                        commands += request.action
                        plugin = plugin.copy(state = if (request.action == "enable") "enabled" else "disabled")
                    }
                    GatewayPluginCatalog(1, listOf(plugin), emptyList())
                }
            }
        }
        compose.onNodeWithText("Install").performScrollTo().performClick()
        compose.onNodeWithText("Installed · Off").assertIsDisplayed()
        compose.onNodeWithText("Manage").performScrollTo().performClick()
        compose.onNodeWithText("List operations").assertIsNotEnabled()
        compose.onNodeWithText("Enable").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("install", "enable"), commands) }
    }

    @Test fun installingFromPackSearchKeepsItsToolsAndDoesNotEraseTheExploreSearch() {
        val pack = GatewayPluginPack("starter", "Quick start", "Everyday tools", listOf(offline.id))
        val other = GatewayPluginPack("art", "Art tools", "Creative work", listOf("colour"))
        val extra = offline.copy(id = "colour", title = "Colour picker")
        var plugin = offline
        compose.setContent {
            MaterialTheme {
                GatewayPluginBrowser("Studio", true, true, {}) { request ->
                    if (request != null) {
                        commands += request.action
                        assertEquals("starter", request.id)
                        plugin = offline.copy(state = "enabled")
                    }
                    GatewayPluginCatalog(1, listOf(plugin, extra), listOf(pack, other))
                }
            }
        }
        val search = compose.onNodeWithTag("gateway_plugin_search")
        search.performTextInput("picker")
        compose.onNodeWithTag("gateway_install_colour").assertExists()
        compose.onNodeWithText("Packs · 2").performClick()
        search.performTextInput("quick count")
        compose.onNodeWithText("Art tools").assertDoesNotExist()
        compose.onNodeWithText("Install 1").performScrollTo().performClick()
        val tool = compose.onNodeWithTag("gateway_pack_starter_word-count")
        tool.performScrollTo().performClick()
        compose.onNodeWithText("Run on PC").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Back to plugins").performClick()
        tool.performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Explore · 2").performClick()
        compose.onNodeWithTag("gateway_open_word-count").assertDoesNotExist()
        compose.onNodeWithContentDescription("Clear search").performClick()
        compose.onNodeWithTag("gateway_open_word-count").assertExists()
        compose.runOnIdle { assertEquals(listOf("install_pack"), commands) }
    }

    @Test fun resultSurvivesReadbackAndReopeningButIsClearedByDesktopDisable() {
        var plugin = offline.copy(state = "enabled")
        compose.setContent {
            MaterialTheme {
                GatewayPluginBrowser("Studio", true, true, {}) { request ->
                    if (request != null) {
                        commands += request.action
                        GatewayPluginOutput(1, plugin.id, "Words · 1")
                    } else {
                        GatewayPluginCatalog(1, listOf(plugin), emptyList())
                    }
                }
            }
        }
        val open = compose.onNodeWithTag("gateway_open_word-count")
        val refresh = compose.onNodeWithContentDescription("Refresh plugins")
        open.performClick()
        compose.onNodeWithText("Run on PC").performScrollTo().performClick()
        val result = compose.onNodeWithText("Words · 1")
        result.performScrollTo().assertIsDisplayed()
        refresh.performClick()
        result.performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Back to plugins").performClick()
        open.performClick()
        result.performScrollTo().assertIsDisplayed()
        compose.runOnIdle { plugin = plugin.copy(state = "disabled") }
        refresh.performClick()
        result.assertDoesNotExist()
        compose.onNodeWithText("Review in chat").assertDoesNotExist()
        compose.onNodeWithText("Run on PC").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(listOf("run"), commands) }
    }

    @Test fun offlineDraftIncludesOnlyTheResultAndNeverTruncatesAnOversizeReply() {
        val plugin = offline.copy(state = "enabled")
        val prefix = "Gateway result · ${plugin.title}\n"
        val limit = "w".repeat(16_000 - prefix.length)
        compose.setContent {
            MaterialTheme {
                GatewayPluginBrowser("Studio", true, true, {}) { request ->
                    if (request == null) {
                        GatewayPluginCatalog(1, listOf(plugin), emptyList())
                    } else {
                        commands += request.action
                        GatewayPluginOutput(1, plugin.id, if (commands.size == 1) limit else limit + "x")
                    }
                }
            }
        }
        compose.onNodeWithText("Open").performClick()
        val run = compose.onNodeWithText("Run on PC")
        run.performScrollTo().performClick()
        val app = shadowOf(RuntimeEnvironment.getApplication())
        compose.runOnIdle { assertEquals(null, app.peekNextStartedActivity()) }
        val review = compose.onNodeWithText("Review in chat")
        review.performScrollTo().performClick()
        val intent = compose.runOnIdle { requireNotNull(app.nextStartedActivity) }
        assertEquals(ShareIncomingActivity::class.java.name, intent.component?.className)
        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals("text/plain", intent.type)
        assertEquals(prefix + limit, intent.getStringExtra(Intent.EXTRA_TEXT))
        assertEquals(listOf("run"), commands)
        runTest {
            val context = RuntimeEnvironment.getApplication()
            val root = File(context.filesDir, "share-inbox")
            val before = root.list().orEmpty().toSet()
            val entries = mutableMapOf<String, ByteArray>()
            val inbox = ShareInbox(
                context,
                object : SecretVault {
                    override suspend fun put(secretRef: String, secret: ByteArray) {
                        entries[secretRef] = secret.copyOf()
                    }

                    override suspend fun read(secretRef: String) = entries[secretRef]?.copyOf()

                    override suspend fun delete(secretRef: String) {
                        entries.remove(secretRef)
                    }
                }
            )
            val share = inbox.import(intent)
            assertEquals(prefix + limit, share.text)
            assertTrue(share.files.isEmpty())
            val token = inbox.stage(share)
            assertEquals(share, inbox.consume(token))
            inbox.acknowledge(token)
            assertEquals(null, inbox.consume(token))
            assertEquals(before, root.list().orEmpty().toSet())
        }
        run.performScrollTo().performClick()
        review.assertDoesNotExist()
        compose.onNodeWithText("too long for a chat draft", substring = true).assertExists()
    }

    @Test fun noMatchesCanBeClearedAndEmptyInstalledOpensPacks() {
        compose.setContent {
            MaterialTheme {
                GatewayPluginBrowser("Studio", true, true, {}) { request ->
                    if (request != null) commands += request.action
                    GatewayPluginCatalog(1, listOf(offline), listOf(GatewayPluginPack("starter", "Quick start", "Everyday tools", listOf(offline.id))))
                }
            }
        }
        compose.onNodeWithTag("gateway_plugin_search").performTextInput("unrelated")
        compose.onNodeWithText("No matches · Clear filters").performClick()
        compose.onNodeWithTag("gateway_install_word-count").assertExists()
        compose.onNodeWithText("Installed · 0").performClick()
        compose.onNodeWithText("Browse starter packs").performClick()
        compose.onNodeWithText("Quick start").assertIsDisplayed()
        compose.runOnIdle { assertEquals(emptyList<String>(), commands) }
    }

    @Test fun publicSearchRequiresAnExplicitTapEscapesInputAndRejectsProviderErrorsForReuse() {
        val plugin = public.copy(state = "enabled", quickSearch = GatewayCatalogSearch("assets", "query", 100))
        compose.setContent {
            MaterialTheme {
                GatewayPluginBrowser("Studio", true, true, {}) { request ->
                    if (request == null) {
                        GatewayPluginCatalog(1, listOf(plugin), emptyList())
                    } else {
                        commands += Json.parseToJsonElement(request.encode()).jsonObject.getValue("input").jsonPrimitive.content
                        GatewayPluginOutput(1, plugin.id, """{"isError":true,"content":[]}""")
                    }
                }
            }
        }
        compose.onNodeWithText("Open").performClick()
        val search = compose.onNodeWithText("Search provider")
        val query = compose.onNodeWithTag("gateway_public_query")
        search.assertIsNotEnabled()
        query.performScrollTo().performTextReplacement("x".repeat(101))
        search.assertIsNotEnabled()
        query.performTextReplacement("""copper "tile" """)
        compose.onNodeWithContentDescription("Refresh plugins").performClick()
        compose.runOnIdle { assertEquals(emptyList<String>(), commands) }
        search.performScrollTo().performClick()
        compose.onNodeWithText("Lookup failed").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Review in chat").assertDoesNotExist()
        compose.onNodeWithText("Use in another tool").assertDoesNotExist()
        compose.onNodeWithText("Advanced JSON").performScrollTo().performClick()
        compose.onNodeWithText("Run via Gateway").assertExists()
        compose.runOnIdle {
            assertEquals(Json.parseToJsonElement("""{"name":"assets","arguments":{"query":"copper \"tile\""}}"""), Json.parseToJsonElement(commands.single()))
        }
    }

    @Test fun coordinateSearchRequiresFiniteCoordinatesWithinBounds() {
        val plugin = public.copy(id = "paired.usgs", state = "enabled", quickSearch = GatewayCatalogSearch("earthquakes", "coordinates", 0))
        compose.setContent {
            MaterialTheme {
                GatewayPluginBrowser("Studio", true, true, {}) { request ->
                    if (request == null) {
                        GatewayPluginCatalog(1, listOf(plugin), emptyList())
                    } else {
                        commands += Json.parseToJsonElement(request.encode()).jsonObject.getValue("input").jsonPrimitive.content
                        GatewayPluginOutput(1, plugin.id, """{"isError":false,"content":[]}""")
                    }
                }
            }
        }
        compose.onNodeWithText("Open").performClick()
        val search = compose.onNodeWithText("Search provider")
        val latitude = compose.onNodeWithTag("gateway_public_latitude")
        val longitude = compose.onNodeWithTag("gateway_public_longitude")
        latitude.performScrollTo().performTextReplacement("NaN")
        longitude.performScrollTo().performTextReplacement("-79.38")
        search.assertIsNotEnabled()
        latitude.performTextReplacement("91")
        search.assertIsNotEnabled()
        latitude.performTextReplacement("43.65")
        longitude.performTextReplacement("-181")
        search.assertIsNotEnabled()
        longitude.performTextReplacement("-79.38")
        search.performScrollTo().performClick()
        compose.runOnIdle {
            val expected = """{"name":"earthquakes","arguments":{"latitude":43.65,"longitude":-79.38}}"""
            assertEquals(Json.parseToJsonElement(expected), Json.parseToJsonElement(commands.single()))
        }
    }

    @Test fun olderCatalogSampleLoadsOnlyFromALocalListingAndNeverDispatchesOnEdit() {
        val plugin = public.copy(state = "enabled")
        val listing = """{"operations":["assets"],"example":{"name":"assets","arguments":{"query":"Toronto"}}}"""
        compose.setContent {
            MaterialTheme {
                GatewayPluginBrowser("Studio", false, true, {}) { request ->
                    if (request == null) {
                        GatewayPluginCatalog(1, listOf(plugin), emptyList())
                    } else {
                        commands += request.action
                        GatewayPluginOutput(1, plugin.id, listing)
                    }
                }
            }
        }
        compose.onNodeWithText("Open").performClick()
        compose.onNodeWithText("List operations").performScrollTo().performClick()
        compose.onNodeWithText("Edit sample lookup").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("run"), commands) }
        compose.onNodeWithText("Run via Gateway").performScrollTo().performClick()
        compose.onNodeWithText("Edit sample lookup").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf("run", "run"), commands) }
    }

    @Test fun outputHandoffUsesOnlyAnotherEnabledOfflineToolAndAbortsOnSourceDisable() {
        val target = offline.copy(id = "unique-lines", title = "Unique lines", state = "enabled")
        val disabled = offline.copy(id = "off", title = "Disabled tool", state = "disabled")
        var source = offline.copy(state = "enabled")
        compose.setContent {
            MaterialTheme {
                GatewayPluginBrowser("Studio", true, true, {}) { request ->
                    if (request == null) {
                        GatewayPluginCatalog(1, listOf(source, public.copy(state = "enabled"), disabled, target), emptyList())
                    } else {
                        commands += Json.parseToJsonElement(request.encode()).jsonObject.getValue("input").jsonPrimitive.content
                        GatewayPluginOutput(1, request.id, "Private result")
                    }
                }
            }
        }
        compose.onNodeWithTag("gateway_open_word-count").performScrollTo().performClick()
        val run = compose.onNodeWithText("Run on PC")
        val carry = compose.onNodeWithText("Use in another tool")
        run.performScrollTo().performClick()
        carry.performScrollTo().performClick()
        compose.onNodeWithText(public.title).assertDoesNotExist()
        compose.onNodeWithText(disabled.title).assertDoesNotExist()
        val destination = compose.onNodeWithText(target.title)
        destination.assertIsDisplayed()
        compose.runOnIdle { source = source.copy(state = "disabled") }
        val refresh = compose.onNodeWithContentDescription("Refresh plugins")
        refresh.performClick()
        destination.assertDoesNotExist()
        compose.onNodeWithText("Private result").assertDoesNotExist()
        compose.runOnIdle { source = source.copy(state = "enabled") }
        refresh.performClick()
        run.performScrollTo().performClick()
        carry.performScrollTo().performClick()
        destination.performClick()
        compose.onNodeWithText("Private result").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf("Hello", "Hello"), commands) }
        run.performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("Hello", "Hello", "Private result"), commands) }
    }

    @Test fun legacySchemaOpensSearchFieldsAndShowsCatalogEvidenceWithoutDiscardingTheOriginal() {
        val plugin = public.copy(state = "enabled")
        val schema = """{"type":"object","properties":{"query":{"type":"string","maxLength":100}},"required":["query"],"additionalProperties":false}"""
        val listing = """{"operations":["assets"],"example":{"name":"assets","arguments":{"query":"Toronto"}},"tools":[{"name":"assets","inputSchema":$schema}]}"""
        val evidence = """{"provider":"Poly Haven","attribution":"CC0","data":{"results":[{"id":"stone","title":"Pebble","url":"https://polyhaven.com/a/stone"}]}}"""
        val response = """{"isError":false,"content":[{"type":"text","text":${JsonPrimitive(evidence)}}]}"""
        compose.setContent {
            MaterialTheme {
                GatewayPluginBrowser("Studio", false, true, {}) { request ->
                    if (request == null) {
                        GatewayPluginCatalog(1, listOf(plugin), emptyList())
                    } else {
                        commands += request.action
                        GatewayPluginOutput(1, plugin.id, if (commands.size == 1) listing else response)
                    }
                }
            }
        }
        compose.onNodeWithText("Open").performClick()
        compose.onNodeWithText("List operations").performScrollTo().performClick()
        compose.onNodeWithTag("gateway_public_query").performScrollTo().performTextReplacement("pebbles")
        compose.runOnIdle { assertEquals(listOf("run"), commands) }
        compose.onNodeWithText("Search provider").performScrollTo().performClick()
        val formatted = "Poly Haven\nCC0\n\nPebble\nid · stone\nhttps://polyhaven.com/a/stone"
        val summary = compose.onNodeWithText(formatted)
        summary.performScrollTo().assertIsDisplayed()
        val app = shadowOf(RuntimeEnvironment.getApplication())
        val review = compose.onNodeWithText("Review in chat")
        review.performScrollTo().performClick()
        compose.runOnIdle { assertEquals("Gateway result · Poly Haven\n$formatted", app.nextStartedActivity?.getStringExtra(Intent.EXTRA_TEXT)) }
        compose.onNodeWithText("View JSON").performScrollTo().performClick()
        compose.onNodeWithText(response).assertExists()
        review.performScrollTo().performClick()
        compose.runOnIdle { assertEquals("Gateway result · Poly Haven\n$response", app.nextStartedActivity?.getStringExtra(Intent.EXTRA_TEXT)) }
        compose.onNodeWithText("View summary").performScrollTo().performClick()
        summary.assertExists()
        compose.runOnIdle { assertEquals(listOf("run", "run"), commands) }
    }

    @Test fun offlineTransferUsesTheVisibleCatalogResultAndCancelKeepsTheChosenView() {
        val source = public.copy(state = "enabled", quickSearch = GatewayCatalogSearch("assets", "query", 100))
        val target = offline.copy(state = "enabled")
        val evidence = """{"provider":"Poly Haven","attribution":"CC0","data":{"results":[]}}"""
        val response = """{"content":[{"type":"text","text":${JsonPrimitive(evidence)}}]}"""
        compose.setContent {
            MaterialTheme {
                GatewayPluginBrowser("Studio", true, true, {}) { request ->
                    if (request == null) {
                        GatewayPluginCatalog(1, listOf(source, target), emptyList())
                    } else {
                        commands += request.action
                        GatewayPluginOutput(1, request.id, response)
                    }
                }
            }
        }
        compose.onNodeWithTag("gateway_open_${source.id}").performScrollTo().performClick()
        compose.onNodeWithTag("gateway_public_query").performScrollTo().performTextReplacement("pebbles")
        compose.onNodeWithText("Search provider").performScrollTo().performClick()
        compose.onNodeWithText("View JSON").performScrollTo().performClick()
        val transfer = compose.onNodeWithText("Use in another tool")
        transfer.performScrollTo().performClick()
        compose.onNodeWithText("Cancel transfer").performClick()
        compose.onNodeWithText(response).assertExists()
        compose.onNodeWithText("View summary").performScrollTo().performClick()
        transfer.performScrollTo().performClick()
        compose.onNodeWithText(target.title).performClick()
        compose.onNodeWithText("Poly Haven\nCC0\nNo matches. Try a different search.").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf("run"), commands) }
    }

    @Test fun namedOnlySampleRequiresAnAdvertisedOperationAndAnExplicitRun() {
        val plugin = public.copy(state = "enabled")
        compose.setContent {
            MaterialTheme {
                GatewayPluginBrowser("Studio", true, true, {}) { request ->
                    if (request == null) {
                        GatewayPluginCatalog(1, listOf(plugin), emptyList())
                    } else {
                        commands += Json.parseToJsonElement(request.encode()).jsonObject.getValue("input").jsonPrimitive.content
                        val name = if (commands.size == 1) "unknown" else "find"
                        GatewayPluginOutput(1, plugin.id, """{"operations":["find"],"example":{"name":"$name"}}""")
                    }
                }
            }
        }
        compose.onNodeWithText("Open").performClick()
        val list = compose.onNodeWithText("List operations")
        list.performScrollTo().performClick()
        compose.onNodeWithText("Inspect fields").assertDoesNotExist()
        list.performScrollTo().performClick()
        compose.onNodeWithText("Inspect fields").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(2, commands.size) }
        compose.onNodeWithText("Run via Gateway").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("""{"name":"find"}""", commands.last()) }
        compose.onNodeWithText("Inspect fields").assertDoesNotExist()
    }
}
