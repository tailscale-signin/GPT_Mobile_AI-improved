package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.ResearchContentScope
import dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileMode
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileSelection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ResearchRunOptionsInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    private val profile = PlatformV2(uid = "one", name = "One")
    private val original = ResearchIntelligenceSettings(
        wallDeadlineSeconds = 1800,
        fallbackProfile = RetrievalProfileSelection(RetrievalProfileMode.ACTIVE_CHAT)
    )
    private var selection by mutableStateOf(
        MultiSearchResearchSelection(scope = ResearchContentScope.WEB_ONLY, intelligence = original)
            .withEffortPreset(IntelligenceEffort.BALANCED)
    )

    private fun options(ultraEnabled: Boolean = false) {
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    CompositionLocalProvider(LocalUltraEnabled provides ultraEnabled) {
                        ResearchRunOptions(selection, defaults = null, profiles = listOf(profile), onChange = { selection = it })
                    }
                }
            }
        }
    }

    private fun click(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performClick()

    @Test fun sliderAndSourcePickerEditOneTotalWithoutChangingTimeOrRoute() {
        options()
        listOf(2, 5, 10, 30, 100).forEachIndexed { index, target ->
            compose.onNodeWithTag("research_depth").performScrollTo()
                .performSemanticsAction(SemanticsActions.SetProgress) { it(index.toFloat()) }
            compose.onNodeWithTag("research_sources").assertTextEquals("$target sources")
            compose.runOnIdle {
                assertEquals(IntelligenceEffort.entries[index], selection.effortPreset)
                assertEquals(target, selection.presetSourceTarget)
                assertTrue(selection.researchToggle && selection.depth > 0)
                assertEquals(original, selection.intelligence)
            }
        }
        click("research_sources")
        click("research_preset_FAST")
        compose.runOnIdle {
            assertEquals(IntelligenceEffort.FAST, selection.effortPreset)
            assertEquals(5, selection.presetSourceTarget)
        }
    }

    @Test fun researchKeepsUltraDistinctFromProAtTheSameSourceTotal() {
        options(ultraEnabled = true)
        click("research_effort_pro")
        compose.runOnIdle { assertEquals(IntelligenceEffort.PRO, selection.effortPreset) }
        compose.onNodeWithTag("research_depth").performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(5f) }
        compose.onNodeWithTag("research_sources").assertTextEquals("100 sources")
        compose.runOnIdle {
            assertEquals(IntelligenceEffort.ULTRA, selection.effortPreset)
            assertEquals(original, selection.intelligence)
        }
        click("research_effort_instant")
        compose.onNodeWithTag("research_sources").assertTextEquals("2 sources")
        compose.runOnIdle { assertEquals(IntelligenceEffort.INSTANT, selection.effortPreset) }
    }

    @Test fun scopeTimeAndProcessingRoutePreserveTheTargetAndOtherLimits() {
        options()
        click("research_scope")
        click("research_scope_PAPERS_ONLY")
        click("research_duration")
        val minutes = compose.onNodeWithTag("research_minutes")
        listOf("0", "121").forEach {
            minutes.performTextReplacement(it)
            compose.onNodeWithTag("research_apply_duration").assertIsNotEnabled()
        }
        minutes.performTextReplacement("20")
        click("research_apply_duration")
        compose.runOnIdle {
            assertEquals(original.copy(wallDeadlineSeconds = 1200).explicit(), selection.intelligence)
        }
        click("research_profile")
        click("research_route_3")
        compose.runOnIdle {
            assertEquals(RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, profile.uid), selection.intelligence?.defaultProfile)
            assertNull(selection.intelligence?.fallbackProfile)
        }
        click("research_profile")
        click("research_route_0")
        compose.runOnIdle {
            assertEquals(RetrievalProfileMode.GATEWAY, selection.intelligence?.defaultProfile?.mode)
            assertEquals(1200, selection.intelligence?.wallDeadlineSeconds)
            assertEquals(ResearchContentScope.PAPERS_ONLY, selection.scope)
            assertEquals(10, selection.presetSourceTarget)
        }
    }

    @Test fun papersAccessRequiresConfirmationForTheSelectedParticipant() {
        val grants = mutableListOf<Pair<String, Boolean>>()
        compose.setContent {
            MaterialTheme {
                ResearchPermissions(
                    selection.copy(scope = ResearchContentScope.WEB_AND_PAPERS),
                    AppFeatureSettings(),
                    listOf(profile.copy(uid = "another"), profile),
                    listOf(profile.uid),
                    enabled = true,
                    onGrant = { uid, papers -> grants.add(uid to papers) },
                    onProfileSettings = { error("Network restrictions are not set") }
                )
            }
        }
        compose.onNodeWithTag("research_permission").performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertTrue(grants.isEmpty()) }
        compose.onNodeWithTag("research_permission").performClick()
        compose.onNodeWithText("Allow").performClick()
        compose.runOnIdle { assertEquals(listOf("one" to true), grants) }
    }

    @Test fun processingFollowsWhoAnswersUntilTheUserChoosesAnOverride() {
        var name by mutableStateOf("One")
        selection = selection.copy(intelligence = null)
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ResearchRunOptions(
                        selection,
                        defaults = null,
                        profiles = listOf(profile, profile.copy(uid = "two", name = "Two")),
                        onChange = { selection = it },
                        participantLabel = name,
                        participants = { close ->
                            TextButton(onClick = {
                                name = "Two"
                                close()
                            }) { Text("Select Two") }
                        }
                    )
                }
            }
        }
        fun checkLabels(answerer: String, processor: String) {
            compose.onNodeWithTag("research_participants").performScrollTo().assertTextEquals("Who answers", answerer)
            compose.onNodeWithTag("research_profile").performScrollTo().assertTextEquals("Processing", processor)
        }
        checkLabels("One", "One")
        click("research_participants")
        compose.onNodeWithText("Select Two").performClick()
        checkLabels("Two", "Two")
        click("research_profile")
        click("research_route_0")
        checkLabels("Two", "Gateway")
        click("research_profile")
        click("research_route_1")
        checkLabels("Two", "Two")
        compose.runOnIdle { assertEquals(RetrievalProfileMode.ACTIVE_CHAT, selection.intelligence?.defaultProfile?.mode) }
    }
}
