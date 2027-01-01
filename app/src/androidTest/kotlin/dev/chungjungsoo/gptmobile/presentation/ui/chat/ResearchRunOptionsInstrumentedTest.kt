package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.StateRestorationTester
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
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.NewChatType
import dev.chungjungsoo.gptmobile.data.model.ResearchContentScope
import dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileMode
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileSelection
import dev.chungjungsoo.gptmobile.data.research.feature.ResearchIntelligenceResolver
import dev.chungjungsoo.gptmobile.data.retrieval.RetrievalProfileResolver
import dev.chungjungsoo.gptmobile.presentation.ui.research.ResearchTheme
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
        listOf(2, 5, 8, 10, 30, 100).forEachIndexed { index, target ->
            compose.onNodeWithTag("research_depth").performScrollTo()
                .performSemanticsAction(SemanticsActions.SetProgress) { it(index.toFloat()) }
            compose.onNodeWithTag("research_sources").assertTextEquals("$target sources")
            compose.runOnIdle {
                assertEquals(IntelligenceEffort.fromSlider(index), selection.effortPreset)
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
            .performSemanticsAction(SemanticsActions.SetProgress) { it(IntelligenceEffort.ULTRA.sliderIndex.toFloat()) }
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

    @Test fun disabledGlobalIntelligencePreventsMisleadingPermissionPromptOnEveryPreset() {
        val features = AppFeatureSettings()
        var enabled by mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                ResearchPermissions(
                    selection.copy(scope = ResearchContentScope.WEB_AND_PAPERS),
                    features.copy(researchFeature = features.researchFeature.copy(intelligence = original.copy(enabled = enabled))),
                    listOf(profile),
                    listOf(profile.uid),
                    enabled = true,
                    onGrant = { _, _ -> error("No permissions should be granted") },
                    onProfileSettings = { error("No navigation expected") }
                )
            }
        }
        for (level in IntelligenceEffort.entries) {
            compose.runOnIdle { selection = selection.withEffortPreset(level) }
            compose.onNodeWithTag("research_permission").assertIsDisplayed()
            compose.runOnIdle { enabled = false }
            compose.onNodeWithTag("research_permission").assertDoesNotExist()
            compose.runOnIdle { enabled = true }
            compose.onNodeWithTag("research_permission").assertIsDisplayed()
        }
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

    @Test fun missingWriterCanReturnToNewChatWithoutChangingProcessingOrLimits() {
        val active = profile.copy(model = "first-model")
        val writer = PlatformV2(uid = "two", name = "Two", model = "writer-model")
        var profiles by mutableStateOf(listOf(active, writer))
        val saved = original.copy(writerProfile = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, writer.uid)).explicit()
        selection = selection.copy(intelligence = saved)
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ResearchRunOptions(
                        selection,
                        defaults = null,
                        profiles = profiles,
                        onChange = { selection = it },
                        participantLabel = active.name,
                        participants = { Text("Select a participant") }
                    )
                }
            }
        }
        compose.onNodeWithTag("research_participants").performScrollTo().assertTextEquals("Participants", "One")
        compose.onNodeWithTag("research_writer").performScrollTo().assertTextEquals("Who answers", "Two · writer-model")
        compose.runOnIdle { profiles = listOf(active) }
        compose.onNodeWithText("Who answers · The saved profile is missing.", substring = true).performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(saved, selection.intelligence) }
        click("research_writer")
        click("research_writer_route_1")
        compose.onNodeWithTag("research_participants").performScrollTo().assertTextEquals("Who answers", "One")
        compose.onNodeWithTag("research_profile").performScrollTo().assertTextEquals("Processing", "Gateway")
        compose.runOnIdle {
            assertEquals(saved.copy(writerProfile = RetrievalProfileSelection(RetrievalProfileMode.ACTIVE_CHAT)), selection.intelligence)
            assertNull(selection.intelligence?.researchRouteIssue(profiles))
            assertEquals(10, selection.presetSourceTarget)
        }
    }

    @Test fun allSevenDepthsKeepNewChatRoutesAcrossThemeChangeAndRecreation() {
        val first = profile.copy(model = "first-model")
        val second = PlatformV2(uid = "two", name = "Two", model = "second-model")
        val profiles = listOf(first, second)
        val single = StartupChatSelectionPolicy.restore(profiles.map { it.uid }, listOf(second.uid), null, null)
        var startup by mutableStateOf(StartupChatSelectionPolicy.chooseMode(single, NewChatType.RESEARCH))
        // A restored versioned default used to select Gateway even with another New Chat profile.
        selection = selection.copy(intelligence = ResearchIntelligenceSettings())
        var dark by mutableStateOf(false)
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                ResearchTheme {
                    CompositionLocalProvider(LocalUltraEnabled provides true) {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            ResearchRunOptions(
                                selection,
                                defaults = null,
                                profiles = profiles,
                                onChange = { selection = it },
                                participantLabel = startup.profileUids.joinToString { uid -> profiles.single { it.uid == uid }.name },
                                participants = { close ->
                                    ResearchParticipants(
                                        profiles,
                                        startup.profileUids,
                                        enabled = true,
                                        onSelect = { startup = StartupChatSelectionPolicy.chooseProfile(startup, it) },
                                        removeUnavailable = { error("Both profiles are enabled") },
                                        onManage = { error("Already configured") },
                                        close = close
                                    )
                                }
                            )
                        }
                    }
                }
            }
        }
        val targets = listOf(2, 5, 8, 10, 30, 100, 100)
        assertEquals(targets.size, IntelligenceEffort.entries.size)
        IntelligenceEffort.availableLevels(true).forEachIndexed { index, effort ->
            if (effort == IntelligenceEffort.DEEP) {
                click("research_participants")
                click("chat_startup_profile_one")
                click("chat_startup_profile_two")
                click("research_picker_close")
            }
            val expected = if (effort.sliderIndex < IntelligenceEffort.DEEP.sliderIndex) second else first
            click("research_sources")
            click("research_preset_${effort.name}")
            compose.onNodeWithTag("research_sources").assertTextEquals("${targets[index]} sources")
            compose.onNodeWithTag("research_participants").performScrollTo().assertIsDisplayed().assertTextEquals("Who answers", expected.name)
            compose.onNodeWithTag("research_profile").performScrollTo().assertIsDisplayed().assertTextEquals("Processing", expected.name)
            if (effort == IntelligenceEffort.PRO) {
                click("research_profile")
                compose.runOnIdle { dark = true }
                restoration.emulateSavedInstanceStateRestore()
                compose.onNodeWithTag("research_route_1").performScrollTo().assertIsDisplayed().assertIsSelected()
                click("research_picker_close")
            }
            compose.runOnIdle {
                assertEquals(effort, selection.effortPreset)
                val policy = requireNotNull(ResearchIntelligenceResolver.resolve(AppFeatureSettings(), 0, ChatMcpToolConfig(research = selection)).settings)
                val active = startup.profileUids.single()
                assertEquals(expected.uid, active)
                listOf(policy.defaultProfile, requireNotNull(policy.writerProfile)).forEach { route ->
                    assertEquals(RetrievalProfileMode.ACTIVE_CHAT, route.mode)
                    assertEquals(expected.uid, RetrievalProfileResolver.resolve(route, active, profiles, emptySet()).profile?.uid)
                }
            }
        }
    }
}
