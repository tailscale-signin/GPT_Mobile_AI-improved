package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.platform.app.InstrumentationRegistry
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.memory.v2.AesGcmMemoryCipher
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.NewChatType
import dev.chungjungsoo.gptmobile.data.research.ResearchReportLibrary
import dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot
import dev.chungjungsoo.gptmobile.data.research.SavedResearchReport
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryReceipt
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchReportValidity
import dev.chungjungsoo.gptmobile.data.research.reading
import dev.chungjungsoo.gptmobile.data.research.researchHash
import dev.chungjungsoo.gptmobile.presentation.common.SettingsGlassBackdropHost
import dev.chungjungsoo.gptmobile.presentation.ui.research.ReadingAction
import dev.chungjungsoo.gptmobile.presentation.ui.research.ReportBody
import dev.chungjungsoo.gptmobile.presentation.ui.research.ResearchAction
import dev.chungjungsoo.gptmobile.presentation.ui.research.ResearchReportDialog
import dev.chungjungsoo.gptmobile.presentation.ui.research.ResearchTheme
import dev.chungjungsoo.gptmobile.presentation.ui.research.ResearchVersionHistory
import java.nio.file.Files
import javax.crypto.KeyGenerator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ResearchWindowsInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    private fun report(revision: Long): SavedResearchReport {
        val text = "Saved answer $revision."
        return SavedResearchReport(
            "Compare methods", "root", 1, "run-$revision", revision, ResearchSnapshot("Compare methods"), text,
            ResearchDeliveryReceipt(ResearchReportValidity.INCOMPLETE, false, "packet", researchHash(text)), revision
        )
    }

    @Test fun readerPaintsItsOwnThemeOverTheTransparentNavigationBackground() {
        val light = lightColorScheme(background = Color(0xFFDCF5E8))
        val dark = darkColorScheme(background = Color(0xFF1C2437))
        var scheme by mutableStateOf(light)
        val saved = report(1)
        compose.setContent {
            MaterialTheme(colorScheme = scheme) {
                SettingsGlassBackdropHost(settings = false) {
                    Box(Modifier.fillMaxSize().background(Color.Magenta)) {
                        ResearchReportDialog(saved, onDismiss = {}, allowDownloads = false)
                    }
                }
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Sources").fetchSemanticsNodes().isNotEmpty() }
        listOf(light, dark).forEach { palette ->
            compose.runOnIdle { scheme = palette }
            val pixels = compose.onNodeWithTag("research_report").assertIsDisplayed().captureToImage().toPixelMap()
            // Blank side gutter, above the app's bottom gradient and outside the content.
            val sample = pixels[2, pixels.height / 2]
            assertEquals(1f, sample.alpha, 0.01f)
            assertEquals(palette.background.red, sample.red, 0.03f)
            assertEquals(palette.background.green, sample.green, 0.03f)
            assertEquals(palette.background.blue, sample.blue, 0.03f)
        }
    }

    @Test fun readerKeepsContentAndActionsReachableInAShortWindow() {
        val saved = report(1)
        val reading = saved.reading()
        var continued = false
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                MaterialTheme {
                    // Space remaining below the toolbar in a narrow split-screen window.
                    Box(Modifier.size(320.dp, 160.dp)) {
                        ReportBody(reading, saved, allowFiles = false) {
                            ReadingAction("Continue research") { continued = true }
                        }
                    }
                }
            }
        }
        val list = compose.onNode(hasScrollToIndexAction())
        list.assertHeightIsAtLeast(40.dp)
        list.performScrollToNode(hasText(saved.text))
        compose.onNodeWithText(saved.text).assertIsDisplayed()
        list.performScrollToNode(hasText("Continue research"))
        compose.onNodeWithText("Continue research").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(continued) }
        compose.onNodeWithText("Sources").assertIsDisplayed().performClick()
        compose.onNodeWithText("Source record").assertIsDisplayed()
    }

    @Test fun comparingAnOlderVersionRevealsTheResultAboveTheScrolledList() {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val directory = Files.createTempDirectory(cache.toPath(), "research-history").toFile()
        try {
            val library = ResearchReportLibrary(directory, AesGcmMemoryCipher(KeyGenerator.getInstance("AES").generateKey()))
            runBlocking {
                for (index in 1L..24L) assertTrue(library.retain(report(index), null) { true })
            }
            var opened: SavedResearchReport? = null
            val current = report(24)
            compose.setContent {
                MaterialTheme { ResearchVersionHistory(current, library, onClose = {}, onOpen = { opened = it }) }
            }
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Current · v24 ·", substring = true).fetchSemanticsNodes().isNotEmpty() }
            val versions = compose.onNodeWithTag("research_versions")
            val old = "Compare · v1 ·"
            versions.performScrollToNode(hasText(old, substring = true))
            compose.onNodeWithText(old, substring = true).performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Current · v24").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Current · v24").assertIsDisplayed()
            versions.performScrollToNode(hasText("Selected · v1"))
            compose.onNodeWithText("Selected · v1").assertIsDisplayed()
            versions.performScrollToNode(hasText("Read version 1"))
            compose.onNodeWithText("Read version 1").performClick()
            compose.runOnIdle { assertEquals(report(1).id, opened?.id) }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun toolbarShowsOnlyAvailableModesAndReopensAfterDismissal() {
        val selected = mutableListOf<NewChatType>()
        val startup = ChatStartupExperience(
            destination = true,
            visible = true,
            interactive = true,
            canSubmit = true,
            privacyLocked = false,
            transition = mutableStateOf(0f),
            selection = StartupChatSelection(mode = NewChatType.RESEARCH, ready = true),
            profiles = emptyList(),
            modes = listOf(NewChatType.SINGLE, NewChatType.RESEARCH, NewChatType.COMBINED),
            github = null,
            profileLabel = "One",
            animate = false,
            geometry = StartupProfileGeometry(),
            onOpenBatch = { error("Batch is disabled") },
            batchAllowed = false
        )
        compose.setContent {
            MaterialTheme {
                ResearchTheme { ResearchLaunchBar(startup, { selected.add(it) }, {}, {}) }
            }
        }
        compose.onNodeWithTag("research_mode_menu").assertIsDisplayed().performClick()
        compose.onNodeWithText("Switch chat mode").assertIsDisplayed()
        compose.onNodeWithTag("research_mode_SINGLE").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("research_mode_BATCH").performScrollTo().assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithTag("research_mode_GITHUB").assertDoesNotExist()
        compose.onNodeWithTag("research_mode_RESEARCH").assertDoesNotExist()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("Switch chat mode").assertDoesNotExist()
        compose.onNodeWithTag("research_mode_menu").performClick()
        compose.onNodeWithTag("research_mode_COMBINED").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("Switch chat mode").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(NewChatType.COMBINED), selected) }
    }

    @Test fun answeringProfilesAreVisibleInOneSheetAndStaySelectedAcrossRecreation() {
        var selected by mutableStateOf(listOf("one"))
        var profiles by mutableStateOf(listOf(PlatformV2(uid = "one", name = "One"), PlatformV2(uid = "two", name = "Two")))
        var managed = false
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ResearchRunOptions(
                        MultiSearchResearchSelection(),
                        defaults = null,
                        profiles = profiles,
                        onChange = { error("The profile selector should not change the research policy") },
                        participantLabel = selected.joinToString(),
                        participants = { close ->
                            ResearchParticipants(
                                profiles,
                                selected,
                                enabled = true,
                                onSelect = { selected = selected + it },
                                removeUnavailable = { selected = emptyList() },
                                onManage = { managed = true },
                                close = close
                            )
                        }
                    )
                }
            }
        }
        compose.onNodeWithTag("research_participants").performScrollTo().performClick()
        compose.onNodeWithTag("chat_startup_profile_one").performScrollTo().assertIsDisplayed().assertIsSelected()
        compose.onNodeWithTag("chat_startup_profile_two").performScrollTo().assertIsDisplayed().performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("chat_startup_profile_two").performScrollTo().assertIsDisplayed().assertIsSelected()
        compose.onNodeWithTag("research_picker_close").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf("one", "two"), selected)
            profiles = emptyList()
        }
        compose.onNodeWithTag("research_participants").performScrollTo().performClick()
        compose.onNodeWithTag("chat_startup_remove_unavailable").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("chat_startup_manage_profiles").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("research_picker_close").assertDoesNotExist()
        compose.runOnIdle {
            assertTrue(selected.isEmpty())
            assertTrue(managed)
        }
    }

    @Test fun researchTracksLiveThemeColoursTypographyAndButtonContrast() {
        val light = lightColorScheme(primary = Color(0xFF065536), onPrimary = Color(0xFFF1FFF9))
        val dark = darkColorScheme(primary = Color(0xFFFCB254), onPrimary = Color(0xFF281000))
        val typography = Typography(headlineLarge = TextStyle(fontSize = 31.sp))
        var palette by mutableStateOf(light)
        var observed = emptyList<Color>()
        var title = TextStyle.Default
        compose.setContent {
            MaterialTheme(colorScheme = palette, typography = typography) {
                ResearchTheme {
                    val colors = MaterialTheme.colorScheme
                    val heading = MaterialTheme.typography.headlineLarge
                    ResearchAction({}, enabled = true) {
                        val ink = LocalContentColor.current
                        SideEffect {
                            observed = listOf(colors.primary, colors.background, ink)
                            title = heading
                        }
                        Text("Review plan")
                    }
                }
            }
        }
        listOf(light, dark).forEach { scheme ->
            compose.runOnIdle { palette = scheme }
            compose.onNodeWithText("Review plan").assertIsDisplayed()
            compose.runOnIdle {
                assertEquals(listOf(scheme.primary, scheme.background, scheme.onPrimary), observed)
                assertEquals(typography.headlineLarge, title)
            }
        }
    }
}
