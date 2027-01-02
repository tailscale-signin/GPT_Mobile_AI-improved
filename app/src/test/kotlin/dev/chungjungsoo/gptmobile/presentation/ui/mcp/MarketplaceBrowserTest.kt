package dev.chungjungsoo.gptmobile.presentation.ui.mcp

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import dev.chungjungsoo.gptmobile.data.catalog.GitHubMarketplaceCatalog
import dev.chungjungsoo.gptmobile.data.catalog.McpPresetCatalog
import dev.chungjungsoo.gptmobile.data.marketplace.NativePluginInstallation
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.network.gateway.PairedMarketplaceStatus
import dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot
import dev.chungjungsoo.gptmobile.presentation.ui.setting.FactVaultViewModel
import dev.chungjungsoo.gptmobile.presentation.ui.setting.ToolConnectionsViewModel
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w360dp-h800dp")
class MarketplaceBrowserTest {
    @get:Rule val compose = createComposeRule()

    @Test fun gatewayIsASeparateMarketplaceDestination() {
        val selected = mutableStateOf(MarketplaceTab.PLUGINS)
        compose.setContent { MaterialTheme { MarketplaceTabs(selected.value) { selected.value = it } } }
        compose.onNodeWithText("Gateway").assertIsDisplayed().performClick().assertIsSelected()
        compose.runOnIdle { assertEquals(MarketplaceTab.GATEWAY, selected.value) }
        compose.onNodeWithText("Plugins").performClick().assertIsSelected()
    }
    private val features = MutableStateFlow(AppFeatureSettings())
    private val marketplace = mockk<MarketplaceViewModel>(relaxed = true)
    private val connections = mockk<ToolConnectionsViewModel>(relaxed = true)
    private var amazonSettings = 0

    private val installations = MutableStateFlow<Map<String, NativePluginInstallation>>(emptyMap())
    private val packageState = MutableStateFlow(MarketplaceUiState())
    private var savedConnection: List<Any>? = null

    private fun openMarketplace() {
        val vault = mockk<FactVaultViewModel>()
        every { vault.vault } returns MutableStateFlow(FactVaultSnapshot())
        every { marketplace.uiState } returns packageState
        every { marketplace.installations } returns installations
        every { connections.uiState } returns MutableStateFlow(ToolConnectionsViewModel.ToolConnectionsUiState())
        every { connections.features } returns features
        every { connections.setAmazonEnabled(any()) } answers { features.value = features.value.withAmazonEnabled(firstArg()) }
        every { connections.setPluginEnabled(any(), any()) } answers {
            features.value = features.value.withToolPluginEnabled(firstArg(), secondArg())
        }
        compose.setContent {
            MaterialTheme {
                McpMarketplaceScreen(
                    onNavigationClick = {},
                    onInstallPresetWithConfig = { preset, name, alias, endpoint, auth, key, cleartext ->
                        savedConnection = listOf(preset.id, name, alias, endpoint, auth, key, cleartext)
                    },
                    onOpenWebSearch = {},
                    onOpenAmazon = { amazonSettings++ },
                    marketplaceViewModel = marketplace,
                    connectionsViewModel = connections,
                    memory = vault
                )
            }
        }
    }

    @Test
    fun gatewayRetryIsVisibleWithoutChangingLocalAccess() {
        packageState.value = MarketplaceUiState(gatewaySync = PairedMarketplaceStatus("Gateway offline", canRetry = true))
        openMarketplace()
        compose.onNodeWithText("Gateway offline").assertIsDisplayed()
        compose.onNodeWithText("Retry sync").performClick()
        verify(exactly = 1) { marketplace.retryGatewaySync() }
        verify(exactly = 0) { marketplace.download(any()) }
        verify(exactly = 0) { marketplace.setEnabled(any(), any()) }
        packageState.value = MarketplaceUiState(gatewaySync = PairedMarketplaceStatus("Gateway synced"))
        compose.onNodeWithText("Gateway synced").assertIsDisplayed()
        compose.onNodeWithText("Retry sync").assertDoesNotExist()
    }

    @Test
    fun defaultCardsOnlyChangeAccessOnExplicitAction() {
        openMarketplace()
        val health = compose.onNodeWithContentDescription("Use Smartwatch Health Connect")
        val amazon = compose.onNodeWithContentDescription("Use Amazon")
        health.assertIsDisplayed().assertIsOff()
        amazon.assertIsDisplayed().assertIsOff()
        amazon.performClick().assertIsOn()
        health.assertIsOff().performClick().assertIsOn()
        assertFalse(features.value.isToolPluginEnabled(ToolPluginId.AMAZON_SEARCH))
        assertFalse(features.value.isToolPluginEnabledForProfile("profile", ToolPluginId.HEALTH_CONNECT))
        amazon.performClick().assertIsOff()
        compose.onNodeWithContentDescription("Search marketplace").performTextInput("amazon")
        compose.onNodeWithText("Settings").performClick()
        assertEquals(1, amazonSettings)
        assertEquals(null, savedConnection)
        verify(exactly = 0) { marketplace.download(any()) }
    }

    @Test
    fun nativeIntegrationRequiresApprovalThenStartsOffAndCanBeToggledBothWays() {
        val entry = requireNotNull(GitHubMarketplaceCatalog.find("optional-polyhaven"))
        every { marketplace.download(entry) } answers {
            installations.value = mapOf(entry.id to NativePluginInstallation())
            packageState.value = MarketplaceUiState(downloadedIds = setOf(entry.id))
        }
        every { marketplace.setEnabled(entry, any()) } answers {
            installations.value = mapOf(entry.id to installations.value.getValue(entry.id).copy(enabled = secondArg()))
        }
        openMarketplace()
        compose.onNodeWithContentDescription("Search marketplace").performTextInput("polyhaven")
        compose.onNodeWithText("Poly Haven").assertIsDisplayed()
        compose.onNodeWithText("Add").performClick()
        compose.onNodeWithText("Add Poly Haven?").assertIsDisplayed()
        verify(exactly = 0) { marketplace.download(any()) }
        compose.onNodeWithText("Install & enable").assertIsDisplayed()
        compose.onNodeWithText("Install only").performClick()
        verify(exactly = 0) { marketplace.installAndEnable(any()) }
        val toggle = compose.onNodeWithContentDescription("Use Poly Haven")
        toggle.assertIsDisplayed().assertIsOff()
        verify(exactly = 1) { marketplace.download(entry) }
        verify(exactly = 0) { marketplace.setEnabled(any(), any()) }
        toggle.performClick().assertIsOn()
        toggle.performClick().assertIsOff()
        verify(exactly = 1) { marketplace.setEnabled(entry, true) }
        verify(exactly = 1) { marketplace.setEnabled(entry, false) }
        assertEquals(null, savedConnection)
    }

    @Test
    fun oneStepInstallationEnablesOnlyTheSelectedPublicAdapter() {
        val entry = requireNotNull(GitHubMarketplaceCatalog.find("optional-polyhaven"))
        every { marketplace.installAndEnable(entry) } answers {
            installations.value = mapOf(entry.id to NativePluginInstallation(enabled = true))
            packageState.value = MarketplaceUiState(downloadedIds = setOf(entry.id))
        }
        openMarketplace()
        compose.onNodeWithContentDescription("Search marketplace").performTextInput("polyhaven")
        compose.onNodeWithText("Add").performClick()
        verify(exactly = 0) { marketplace.installAndEnable(any()) }
        compose.onNodeWithText("Install & enable").performClick()
        compose.onNodeWithContentDescription("Use Poly Haven").assertIsOn()
        verify(exactly = 1) { marketplace.installAndEnable(entry) }
        verify(exactly = 0) { marketplace.download(any()) }
        assertFalse(features.value.isToolPluginEnabled(ToolPluginId.AMAZON_ACCESS))
        assertFalse(features.value.isToolPluginEnabled(ToolPluginId.HEALTH_CONNECT))
    }

    @Test
    fun filtersKeepFreeSearchSeparateFromPaidAndSelfHostedOptions() {
        openMarketplace()
        compose.onNode(hasText("Free · no key") and hasClickAction()).performClick()
        compose.onNodeWithText("MCP tools").performClick().assertIsSelected()
        compose.onNodeWithContentDescription("Search marketplace").performTextInput("SerpApi")
        compose.onNodeWithText("No matching tools").assertIsDisplayed()
        compose.onNodeWithText("Clear filters").performClick()
        compose.onNodeWithContentDescription("Search marketplace").performTextInput("climate normals")
        compose.onNodeWithText("Meteostat").assertIsDisplayed()
        compose.onNodeWithText("Connect").performClick()
        compose.onNodeWithText("Set up Meteostat").assertIsDisplayed()
        assertEquals(null, savedConnection)
        compose.onNodeWithText("Add to connections").performScrollTo().performClick()
        val preset = requireNotNull(McpPresetCatalog.findById("meteostat"))
        assertEquals(listOf(preset.id, preset.name, preset.alias, preset.defaultEndpoint, "NONE", "", false), savedConnection)
        verify(exactly = 0) { marketplace.testConnection(any()) }
    }
}
