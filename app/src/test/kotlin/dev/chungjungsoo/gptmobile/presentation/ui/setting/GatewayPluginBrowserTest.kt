package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPlugin
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPluginCatalog
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPluginOutput
import java.io.IOException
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
}
