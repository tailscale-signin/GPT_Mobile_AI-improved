package dev.chungjungsoo.gptmobile.presentation.ui.home

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.ThemeMode
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailability
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailabilityStatus
import dev.chungjungsoo.gptmobile.data.readiness.ConfiguredInferenceRoute
import dev.chungjungsoo.gptmobile.presentation.theme.GPTMobileTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@OptIn(ExperimentalTestApi::class)
class GatewayProfileAvailabilityTest {
    private val durationScale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(0f)
    }

    @get:Rule val compose = createComposeRule(effectContext = durationScale)
    private val profile = PlatformV2(uid = "saved", name = "A long saved gateway profile name", compatibleType = ClientType.LLAMA, model = "selected-model", apiUrl = "http://127.0.0.1/v1")

    @Test fun gatewayTabFollowsConnectionAvailability() {
        var connected by mutableStateOf(false)
        var opened = 0
        compose.setContent {
            MaterialTheme {
                HomeNavigationTabs(HomeDestination.FAVORITES, connected, {}, { opened++ }, {})
            }
        }
        compose.onNodeWithTag("home_gateway").assertDoesNotExist()
        compose.runOnIdle { connected = true }
        compose.onNodeWithTag("home_gateway").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(1, opened)
            connected = false
        }
        compose.onNodeWithTag("home_gateway").assertDoesNotExist()
    }

    @Test fun profileDetailsKeepTheRouteShownWhenTheCardWasTapped() {
        val insight = ProfileInsight(profile, null, false, null, AppFeatureSettings(), 0L)
        var receipt by mutableStateOf<GatewayAvailability?>(GatewayAvailability(gatewayProfileUid = profile.uid, instanceId = "gateway-one"))
        var opened by mutableStateOf<ConfiguredInferenceRoute?>(null)
        compose.setContent {
            MaterialTheme {
                SelectPlatformProfileCard(profile, false, insight, {}, {}, { opened = it }, receipt)
                opened?.let { ProfileInsightDetailsDialog(insight, {}, {}, { opened = null }, it) }
            }
        }
        compose.onNodeWithTag("profile_insights_${profile.uid}").performClick()
        compose.runOnIdle { receipt = null }
        compose.onNodeWithText(ConfiguredInferenceRoute.GATEWAY.detail).assertExists()
        compose.runOnIdle { opened = null }
        compose.onNodeWithTag("profile_insights_${profile.uid}").performClick()
        compose.onNodeWithText(ConfiguredInferenceRoute.NETWORK.detail).assertExists()
    }

    // Legacy graphics reports one line regardless of width; wrapping needs native font metrics.
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test
    fun largeTextWrapsTheFullNameAndKeepsTheOnlineBadgeVisible() {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = 2f)) {
                MaterialTheme {
                    Box(Modifier.width(280.dp)) {
                        SelectPlatformProfileCard(profile, false, null, {}, {}, {}, GatewayAvailability(status = GatewayAvailabilityStatus.ONLINE))
                    }
                }
            }
        }
        compose.onNodeWithText(profile.name, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Online", useUnmergedTree = true).assertIsDisplayed()
        val dot = compose.onNodeWithTag("gateway_online_dot", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode()
        val online = compose.onNodeWithText("Online", useUnmergedTree = true).fetchSemanticsNode()
        assertTrue(dot.boundsInRoot.right <= online.boundsInRoot.left)
        assertTrue(dot.boundsInRoot.center.y in online.boundsInRoot.top..online.boundsInRoot.bottom)
        assertFalse(dot.config.contains(SemanticsProperties.ContentDescription))
        assertFalse(dot.config.contains(SemanticsProperties.Text))
        val layout = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(profile.name, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) }
        assertTrue(layout.single().lineCount > 1)
        assertFalse(layout.single().hasVisualOverflow)
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w320dp-h800dp-mdpi")
    @Test
    fun selectedConnectionNameRemainsVisibleAboveLongRecoveryAtLargeFont() {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = 2f)) {
                GPTMobileTheme(themeMode = ThemeMode.DARK) {
                    Surface(Modifier.width(320.dp).testTag("gateway_selected_connection_capture")) {
                        GatewaySelectedConnectionHeader(
                            profile.name,
                            GatewayAvailability(status = GatewayAvailabilityStatus.MODEL_UNAVAILABLE, recoveryAction = "select_available_model"),
                            Modifier.padding(16.dp)
                        )
                    }
                }
            }
        }
        val name = compose.onNodeWithTag("gateway_selected_connection_name").assertIsDisplayed()
        val status = compose.onNodeWithTag("gateway_selected_connection_status").assertIsDisplayed()
        val recovery = compose.onNodeWithTag("gateway_recovery_hint").assertIsDisplayed()
        compose.onNodeWithText(profile.name).assertIsDisplayed()
        val nameBounds = name.fetchSemanticsNode().boundsInRoot
        val statusBounds = status.fetchSemanticsNode().boundsInRoot
        assertTrue(nameBounds.width > 0f)
        assertTrue(nameBounds.bottom <= statusBounds.top)
        listOf(name, recovery).forEach { text ->
            val layout = mutableListOf<TextLayoutResult>()
            text.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) }
            assertTrue(layout.single().lineCount > 1)
            assertFalse(layout.single().hasVisualOverflow)
        }
        val file = File("build/reports/reliability-ui/gateway-selected-host-dark-large.png").apply { parentFile.mkdirs() }
        val bitmap = compose.onNodeWithTag("gateway_selected_connection_capture").captureToImage().asAndroidBitmap()
        assertEquals(320, bitmap.width)
        file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    @Test fun offlineObservationsNeverDisableOrSilentlyChangeTheSavedSelection() {
        var selected by mutableStateOf(false)
        val toggled = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                SelectPlatformProfileCard(profile, selected, null, {
                    toggled += it
                    selected = !selected
                }, {}, {}, GatewayAvailability(status = GatewayAvailabilityStatus.OFFLINE))
            }
        }
        compose.onNodeWithText("Offline", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("profile_select_saved").performClick().assertIsOn()
        compose.runOnIdle {
            assertTrue(selected)
            assertEquals(listOf(profile.uid), toggled)
        }
    }

    @Test fun theOnlineNameKeepsTheExactThemePrimaryEvenWhenItNeedsABacking() {
        val primary = Color(0xFF999999)
        compose.setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = primary, surfaceContainerLow = Color.White)) {
                SelectPlatformProfileCard(profile, false, null, {}, {}, {}, GatewayAvailability(status = GatewayAvailabilityStatus.ONLINE))
            }
        }
        val layout = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(profile.name, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) }
        assertEquals(primary, layout.single().layoutInput.style.color)
    }

    @Test fun onlyTheNameFadesAndHiddenUnfocusedOrReducedMotionRowsRemainStatic() {
        compose.mainClock.autoAdvance = false
        var active by mutableStateOf(true)
        var focused by mutableStateOf(true)
        compose.setContent {
            val window = LocalWindowInfo.current
            CompositionLocalProvider(
                LocalWindowInfo provides object : WindowInfo by window {
                    override val isWindowFocused: Boolean get() = focused
                }
            ) {
                MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFF43116B), surfaceContainerLow = Color.White)) {
                    SelectPlatformProfileCard(profile, false, null, {}, {}, {}, GatewayAvailability(status = GatewayAvailabilityStatus.ONLINE), animateGateway = active)
                }
            }
        }
        compose.mainClock.advanceTimeBy(32)
        assertEquals(1f, nameOpacity(), 0f)
        compose.mainClock.advanceTimeBy(6_000)
        assertEquals(1f, nameOpacity(), 0f)
        compose.runOnIdle { durationScale.scaleFactor = 1f }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(3_000)
        assertTrue(nameOpacity() in .85f..0.90f)
        val badge = compose.onNodeWithTag("gateway_availability_saved", useUnmergedTree = true).fetchSemanticsNode()
        assertFalse(badge.config.contains(GatewayNameOpacityKey))
        assertFalse(compose.onNodeWithTag("gateway_online_dot", useUnmergedTree = true).fetchSemanticsNode().config.contains(GatewayNameOpacityKey))
        compose.mainClock.advanceTimeBy(3_000)
        assertTrue(nameOpacity() >= .98f)
        compose.runOnIdle { focused = false }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(32)
        assertEquals(1f, nameOpacity(), 0f)
        compose.runOnIdle {
            focused = true
            active = false
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(6_000)
        assertEquals(1f, nameOpacity(), 0f)
        compose.runOnIdle {
            active = true
            durationScale.scaleFactor = 0f
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(6_000)
        assertEquals(1f, nameOpacity(), 0f)
    }

    @Test fun keyboardFocusReportsOwnershipUntilFocusLeavesTheProfileCard() {
        var focused = false
        compose.setContent {
            MaterialTheme {
                Column {
                    SelectPlatformProfileCard(profile, false, null, {}, {}, {}, onFocus = { focused = it })
                    Button(onClick = {}, modifier = Modifier.testTag("next")) { Text("Next") }
                }
            }
        }
        compose.onNodeWithTag("profile_select_saved").performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        compose.runOnIdle { assertTrue(focused) }
        compose.onNodeWithTag("next").performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        compose.runOnIdle { assertFalse(focused) }
    }

    private fun nameOpacity() = compose.onNodeWithTag("gateway_name_saved", useUnmergedTree = true).fetchSemanticsNode().config[GatewayNameOpacityKey]
}
