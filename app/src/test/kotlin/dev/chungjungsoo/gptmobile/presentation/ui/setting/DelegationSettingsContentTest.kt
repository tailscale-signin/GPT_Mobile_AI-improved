package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.delegation.DelegationReviewMode
import dev.chungjungsoo.gptmobile.data.delegation.DelegationTemplate
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings
import dev.chungjungsoo.gptmobile.data.model.ProfileBehaviorSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.delegationFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w360dp-h640dp")
class DelegationSettingsContentTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun detailedControlsStayHiddenUntilAdvancedIsExpanded() {
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ModelDelegationSettingsContent(ModelDelegationSettings(), emptyList(), false, null, {}, {})
                }
            }
        }
        compose.onNodeWithText("Workers").assertDoesNotExist()
        compose.onNodeWithText("Search queries").assertDoesNotExist()
        compose.onNodeWithTag("ultra_helpers").performScrollTo().performClick()
        compose.onNodeWithTag("delegate_model_dropdown").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("ultra_helpers").performScrollTo().performClick()
        compose.onNodeWithTag("delegation_advanced").performScrollTo().performClick()
        compose.onNodeWithText("Search and pages").performScrollTo().performClick()
        compose.onNodeWithText("Search queries").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("9").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Pages to read").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("11").performScrollTo().assertIsDisplayed()
    }

    @Test fun approvalOrderReviewAndFallbackSurvivePausingTheTeam() {
        val a = PlatformV2(uid = "a", name = "Amber", model = "model-a", apiUrl = "http://localhost:8080", enabled = true)
        val b = a.copy(uid = "b", name = "Blue", model = "model-b")
        var state by mutableStateOf(ModelDelegationSettings(enabled = true, approvedWorkerUids = listOf("deleted")).normalized())
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ModelDelegationSettingsContent(state, listOf(a, b), false, null, { change -> state = change(state).normalized() }, {})
                }
            }
        }
        fun click(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performClick()
        click("ultra_helpers")
        click("ultra_approved_deleted")
        click("ultra_approved_a")
        click("ultra_approved_b")
        click("ultra_move_up_b")
        compose.onNodeWithText("Ask first").performScrollTo().performClick()
        click("ultra_review")
        compose.onNodeWithText("Required").performScrollTo().performClick()
        compose.onNodeWithTag("ultra_reviewer_model").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Specialist team").performScrollTo().performClick()
        compose.runOnIdle {
            assertFalse(state.enabled)
            assertEquals(listOf("b", "a"), state.approvedWorkerUids)
            assertFalse(state.fallbackToAnotherProfile)
            assertTrue(state.reviewerEnabled)
            assertEquals(DelegationReviewMode.REQUIRED, state.reviewMode)
        }
    }

    @Test fun resetOnlyTouchesNumericLimitsAndRequiresConfirmation() {
        val before = ModelDelegationSettings(
            enabled = true,
            reviewerEnabled = true,
            reviewMode = DelegationReviewMode.REQUIRED,
            reviewerProfileUid = "reviewer",
            reviewerMinimumScore = 90,
            targetProfileUid = "helper",
            approvedWorkerUids = listOf("helper", "alternate"),
            orchestrationEnabled = true,
            automaticResearch = false,
            processingOwnership = 65
        ).withRemoteWorkersAllowed(true).normalized()
        var state by mutableStateOf(before.copy(maxPages = 3, preparationTimeoutSeconds = 81, maxConcurrentDelegates = 4))
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ModelDelegationSettingsContent(state, emptyList(), false, null, {}, { state = state.resetUltraLimits() })
                }
            }
        }
        compose.onNodeWithText("Reset limits").performScrollTo().performClick()
        compose.onNodeWithText("Reset 3 limits?").assertIsDisplayed()
        compose.onNodeWithText("4 → 1").assertTextContains("Parallel specialists")
        compose.onNodeWithText("1 min 21 s → 3 min").assertTextContains("Preparation time")
        compose.onNodeWithText("3 → 11").performScrollTo().assertIsDisplayed().assertTextContains("Pages to read")
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(81, state.preparationTimeoutSeconds) }
        compose.onNodeWithText("Reset limits").performScrollTo().performClick()
        compose.onNodeWithTag("ultra_confirm_action").performClick()
        compose.runOnIdle { assertEquals(before, state) }
        compose.onNodeWithText("Reset limits").assertIsNotEnabled()
    }

    @Test fun allAdjustedLimitsStayReachableInTheResetPreviewOnCompactScreens() {
        val defaults = ModelDelegationSettings(approvedWorkerUids = listOf("helper"), reviewerMinimumScore = 91).normalized()
        var state by mutableStateOf(
            UltraLimits.all.fold(defaults) { current, limit ->
                val value = if (limit.defaultValue == limit.range.first) limit.range.last else limit.range.first
                limit.write(current, value)
            }.normalized()
        )
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ModelDelegationSettingsContent(state, emptyList(), false, null, {}, { state = state.resetUltraLimits().normalized() })
                }
            }
        }
        compose.onNodeWithText("Reset limits").performScrollTo().performClick()
        compose.onNodeWithText("Reset 24 limits?").assertIsDisplayed()
        compose.onNodeWithText("0% → 15%").performScrollTo().assertIsDisplayed().assertTextContains("Low battery threshold")
        compose.onNodeWithTag("ultra_confirm_action").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(defaults, state) }
    }

    @Test fun planEditsWaitForThePendingSaveWithoutLosingTheDraft() {
        var busy by mutableStateOf(true)
        var state by mutableStateOf(ModelDelegationSettings())
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ModelDelegationSettingsContent(state, emptyList(), busy, null, { change -> state = change(state) }, {})
                }
            }
        }
        compose.onNodeWithTag("ultra_plan").performScrollTo().performClick()
        val edit = compose.onNodeWithText("Edit steps and dependencies")
        edit.performScrollTo().assertIsNotEnabled()
        compose.runOnIdle { busy = false }
        edit.performClick()
        compose.onNodeWithText("Add step").performClick()
        compose.runOnIdle { busy = true }
        val apply = compose.onNodeWithText("Apply plan")
        apply.assertIsNotEnabled()
        compose.runOnIdle {
            assertTrue(state.taskPlan.steps.isEmpty())
            busy = false
        }
        apply.performClick()
        compose.runOnIdle { assertEquals(1, state.taskPlan.steps.size) }
    }

    @Test fun templatePreviewMatchesSavedLimitsAndClearingOnlyRemovesTheRole() {
        val original = ModelDelegationSettings(
            enabled = true,
            targetProfileUid = "helper",
            approvedWorkerUids = listOf("alternative"),
            maxOutputTokens = 64,
            reviewerProfileUid = "reviewer",
            reviewMode = DelegationReviewMode.REQUIRED
        ).withRemoteWorkersAllowed(false).normalized()
        var state by mutableStateOf(original)
        var busy by mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    DelegationTemplatePanel(state, { change -> state = change(state).normalized() }, enabled = !busy)
                }
            }
        }
        val export = compose.onNodeWithText("Export / import template JSON")
        export.performScrollTo().performClick()
        val json = compose.onNodeWithTag("ultra_template_json")
        json.assertTextContains(""""outputTokens":64""", substring = true)
        val template = DelegationTemplate(role = DelegationTemplate.Role.STRUCTURED_COMPARISON, inputTokens = 1500, outputTokens = 127, reviewRequested = false)
        json.performTextReplacement(DelegationTemplate.encode(template))
        compose.onNodeWithText("Validate and preview").performClick()
        compose.onNodeWithTag("ultra_template_changes")
            .assertTextContains("Chunk size 5000 → 1500", substring = true)
            .assertTextContains("Retry size 2500 → 1500", substring = true)
            .assertTextContains("Review · Required", substring = true)
        compose.runOnIdle {
            assertEquals(original, state)
            busy = true
        }
        val apply = compose.onNodeWithText("Apply")
        apply.assertIsNotEnabled()
        compose.runOnIdle { busy = false }
        apply.performClick()
        val expected = template.applyTo(original)
        compose.runOnIdle { assertEquals(expected, state) }
        compose.onNodeWithText("Active template · Structured comparison").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Clear template and keep limits").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(expected.copy(templateRole = null), state) }
    }

    @Test fun sharedSpecialistSwitchPreservesIndependentParticipationAndCloudPermissions() {
        val id = ToolPluginId.MODEL_DELEGATION
        val writer = PlatformV2(uid = "writer", name = "Writer", enabled = true, model = "writer-model")
        var features by mutableStateOf(
            AppFeatureSettings(
                delegation = ModelDelegationSettings(enabled = true),
                profileBehavior = mapOf(
                    writer.uid to ProfileBehaviorSettings(delegationEnabled = true),
                    "other" to ProfileBehaviorSettings(delegationEnabled = false)
                )
            ).withToolPluginEnabled(id, false)
        )
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ModelDelegationSettingsContent(
                        features.delegation,
                        listOf(writer),
                        false,
                        null,
                        {},
                        {},
                        specialistAccess = features.isToolPluginEnabled(id),
                        onAccessChange = { features = features.withToolPluginEnabled(id, it) }
                    )
                    UltraProfilePanel(writer, listOf(writer), features, features.profileBehavior.getValue(writer.uid)) { transform ->
                        features = features.copy(profileBehavior = features.profileBehavior + (writer.uid to transform(features.profileBehavior.getValue(writer.uid)).normalized()))
                    }
                }
            }
        }
        compose.onNodeWithTag("ultra_permissions").performScrollTo().performClick()
        val global = compose.onNodeWithContentDescription("Allow specialist requests")
        compose.onNodeWithContentDescription("Allow specialist requests for this profile").assertDoesNotExist()
        compose.runOnIdle { assertFalse(features.delegationFor(writer.uid).enabled) }
        global.performScrollTo().assertIsOff().performClick()
        compose.runOnIdle {
            assertTrue(features.isToolPluginEnabledForProfile(writer.uid, id))
            assertTrue(features.isToolPluginEnabledForProfile("other", id))
            assertTrue(features.delegationFor(writer.uid).enabled)
            assertFalse(features.delegationFor("other").enabled)
        }
        global.performScrollTo().performClick()
        compose.runOnIdle {
            assertFalse(features.isToolPluginEnabledForProfile(writer.uid, id))
            assertFalse(features.isToolPluginEnabledForProfile("other", id))
            assertFalse(features.delegationFor(writer.uid).enabled)
            assertTrue(features.profileBehavior.getValue(writer.uid).delegationEnabled)
        }
    }

    @Test fun cloudPermissionsAreIndependentAndStoppingRunsRequiresConfirmation() {
        var state by mutableStateOf(
            ModelDelegationSettings(
                enabled = true,
                targetProfileUid = "helper",
                reviewerEnabled = true,
                reviewerProfileUid = "reviewer",
                approvedWorkerUids = listOf("helper")
            ).normalized()
        )
        var recall by mutableStateOf(false)
        var busy by mutableStateOf(false)
        var writes = 0
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ModelDelegationSettingsContent(
                        state,
                        emptyList(),
                        busy,
                        null,
                        { change ->
                            state = change(state).normalized()
                            writes++
                        },
                        { state = state.resetUltraLimits() },
                        specialistAccess = true,
                        memoryControl = { UltraRecallSwitch(recall, busy) { recall = it } }
                    )
                }
            }
        }
        val cloud = compose.onNodeWithContentDescription("Allow cloud helpers")
        val memory = compose.onNodeWithContentDescription("Cloud memory recall")
        val run = compose.onNodeWithContentDescription("Run specialists")
        memory.assertDoesNotExist()
        compose.onNodeWithTag("ultra_permissions").performScrollTo().performClick()
        cloud.performScrollTo().assertIsOff().performClick()
        compose.runOnIdle {
            assertTrue(state.remoteWorkersAllowed())
            assertFalse(state.localPlatformsOnly)
            assertFalse(recall)
        }
        memory.performScrollTo().assertIsOff().performClick()
        cloud.performScrollTo().performClick()
        compose.runOnIdle {
            assertTrue(recall)
            assertFalse(state.remoteWorkersAllowed())
            assertTrue(state.localPlatformsOnly)
            assertEquals(2, writes)
            busy = true
        }
        memory.assertIsNotEnabled()
        run.assertIsNotEnabled()
        cloud.assertIsNotEnabled()
        compose.runOnIdle { busy = false }
        run.performScrollTo().performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle {
            assertTrue(state.enabled && state.orchestrationEnabled && state.reviewerEnabled)
            assertEquals(2, writes)
        }
        run.performScrollTo().performClick()
        compose.onNodeWithTag("ultra_confirm_action").performClick()
        compose.onNodeWithText("Specialist team").assertIsNotEnabled().assertIsOff()
        compose.runOnIdle {
            assertFalse(state.orchestrationEnabled)
            assertFalse(state.researchEnabled || state.automaticResearch || state.reviewerEnabled)
            assertEquals("helper", state.targetProfileUid)
            assertEquals("reviewer", state.reviewerProfileUid)
            assertEquals(listOf("helper"), state.approvedWorkerUids)
            assertTrue(recall)
        }
        run.performScrollTo().performClick()
        compose.runOnIdle {
            assertTrue(state.orchestrationEnabled)
            assertFalse(state.enabled || state.remoteWorkersAllowed())
            assertEquals(4, writes)
        }
    }
}
