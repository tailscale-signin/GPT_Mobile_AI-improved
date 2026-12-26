package dev.chungjungsoo.gptmobile.presentation.ui.mcp

import android.app.Application
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.test.performTextInput
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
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
    private val features = MutableStateFlow(AppFeatureSettings())
    private val marketplace = mockk<MarketplaceViewModel>(relaxed = true)
    private val connections = mockk<ToolConnectionsViewModel>(relaxed = true)
    private var amazonSettings = 0

    private fun open() {
        val vault = mockk<FactVaultViewModel>()
        every { vault.vault } returns MutableStateFlow(FactVaultSnapshot())
        every { marketplace.uiState } returns MutableStateFlow(MarketplaceUiState())
        every { marketplace.installations } returns MutableStateFlow(emptyMap())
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
                    onInstallPresetWithConfig = { _, _, _, _, _, _, _ -> error("Unexpected connection save") },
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
    fun defaultCardsOnlyChangeAccessOnExplicitAction() {
        open()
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
        verify(exactly = 0) { marketplace.download(any()) }
    }

    @Test
    fun filtersKeepFreeSearchSeparateFromPaidAndSelfHostedOptions() {
        open()
        compose.onNode(hasText("Free · no key") and hasClickAction()).performClick()
        compose.onNodeWithText("MCP tools").performClick().assertIsSelected()
        compose.onNodeWithContentDescription("Search marketplace").performTextInput("SerpApi")
        compose.onNodeWithText("No matching tools").assertIsDisplayed()
        compose.onNodeWithText("Clear filters").performClick()
        compose.onNodeWithContentDescription("Search marketplace").performTextInput("climate normals")
        compose.onNodeWithText("Meteostat").assertIsDisplayed()
        compose.onNodeWithText("Connect").performClick()
        compose.onNodeWithText("Set up Meteostat").assertIsDisplayed()
        verify(exactly = 0) { marketplace.testConnection(any()) }
    }
}
