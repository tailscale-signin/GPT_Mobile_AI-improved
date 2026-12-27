package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.NewChatType
import dev.chungjungsoo.gptmobile.presentation.ui.research.ResearchAction
import dev.chungjungsoo.gptmobile.presentation.ui.research.ResearchTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ResearchWindowsInstrumentedTest {
    @get:Rule val compose = createComposeRule()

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
