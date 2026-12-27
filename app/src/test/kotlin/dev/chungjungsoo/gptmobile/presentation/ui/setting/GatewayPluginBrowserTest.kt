package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPlugin
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPluginCatalog
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPluginOutput
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPluginPack
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w400dp-h900dp-mdpi")
class GatewayPluginBrowserTest {
    @get:Rule val compose = createComposeRule()
    private val public = GatewayPlugin("paired.polyhaven", "Poly Haven", "Find textures", "Public connections", """{"action":"list"}""", "available")
    private val offline = GatewayPlugin("word-count", "Word counter", "Count words", "Writing", "Hello", "available")
    private val commands = mutableListOf<String>()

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
        compose.onNodeWithText("Run on PC").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(listOf("run"), commands) }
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
}
