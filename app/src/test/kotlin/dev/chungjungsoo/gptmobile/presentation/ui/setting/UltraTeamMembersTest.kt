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
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextReplacement
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.delegation.DelegationAdmissionResolver
import dev.chungjungsoo.gptmobile.data.delegation.DelegationFallback
import dev.chungjungsoo.gptmobile.data.delegation.DelegationPlanStep
import dev.chungjungsoo.gptmobile.data.delegation.DelegationPolicyResolver
import dev.chungjungsoo.gptmobile.data.delegation.DelegationReviewMode
import dev.chungjungsoo.gptmobile.data.delegation.WorkerSelectionMode
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.FeatureSettingsJson
import dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayExclusiveConnectionKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w360dp-h740dp-mdpi")
class UltraTeamMembersTest {
    @get:Rule val compose = createComposeRule()

    private val helper = PlatformV2(uid = "helper", name = "Amber", apiUrl = "https://api.openai.com/v1", model = "gpt-4.1")
    private val reviewer = helper.copy(uid = "reviewer", name = "Violet", model = "gpt-4o")
    private val writer = helper.copy(uid = "writer", name = "Writer", model = "gpt-5")
    private val local = helper.copy(uid = "local", name = "Private", model = "local-alias", apiUrl = "http://localhost:8080/v1")
    private val gateway = local.copy(uid = "gateway", name = "Desktop", model = "private-gateway")
    private val profilesForTest = listOf(helper, reviewer, local, gateway)
    private var config by mutableStateOf(ModelDelegationSettings(enabled = true).withRemoteWorkersAllowed(true).normalized())
    private var busy by mutableStateOf(false)

    private fun show(profiles: List<PlatformV2> = profilesForTest): StateRestorationTester {
        val restore = StateRestorationTester(compose)
        val scores = mapOf(helper.uid to 82, reviewer.uid to 91, local.uid to 74, gateway.uid to 65)
        val exclusive = setOf(gatewayExclusiveConnectionKey(gateway.uid, gateway.apiUrl))
        restore.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    UltraTeamMembers(config, profiles, busy, scores, exclusive) { change ->
                        config = change(config).normalized()
                    }
                }
            }
        }
        return restore
    }

    private fun click(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performClick()
    private fun choose(label: String) = compose.onNodeWithText(label).performScrollTo().performClick()

    private fun candidate(profile: PlatformV2, score: Int) {
        compose.onNode(hasScrollToIndexAction()).performScrollToKey(profile.uid)
        compose.onNodeWithText("Recorded score $score/100").assertIsDisplayed()
    }

    @Test fun scoredSelectionsReachAdmissionAndReserveTheReviewer() {
        val restore = show()
        click("ultra_helpers")
        click("delegate_model_dropdown")
        candidate(helper, 82)
        compose.onNodeWithText("Recorded score 82/100").performClick()
        compose.onNodeWithTag("delegate_model_dropdown").assertTextContains("Score 82/100", substring = true)
        click("ultra_review")
        choose("Required")
        click("ultra_reviewer_model")
        candidate(helper, 82)
        compose.onNodeWithText("Recorded score 82/100").assertIsNotEnabled()
        candidate(reviewer, 91)
        compose.onNodeWithText("Recorded score 91/100").performClick()
        restore.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("ultra_reviewer_model").assertTextContains("Score 91/100", substring = true)
        compose.onNodeWithTag("ultra_approved_reviewer").assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(WorkerSelectionMode.FIXED, config.selectionMode)
            assertEquals(helper.uid, config.targetProfileUid)
            assertEquals(reviewer.uid, config.reviewerProfileUid)
            assertEquals(DelegationReviewMode.REQUIRED, config.reviewMode)
            val admission = DelegationAdmissionResolver.resolve(config, profilesForTest, writer)
            assertFalse(admission.blocked)
            assertEquals(helper, admission.worker)
            assertEquals(reviewer, admission.reviewer)
        }
    }

    @Test fun automaticHelperStillRejectsUnverifiableReviewersAndExclusiveGateways() {
        show()
        click("ultra_review")
        choose("Best effort")
        click("ultra_reviewer_model")
        candidate(local, 74)
        compose.onNodeWithText("Model identity unavailable for independent review.").assertIsNotEnabled()
        candidate(gateway, 65)
        compose.onNodeWithText("Reserved for its Gateway chat").assertIsNotEnabled()
        candidate(reviewer, 91)
        compose.onNodeWithText("Recorded score 91/100").performClick()
        compose.runOnIdle {
            assertTrue(config.targetProfileUid.isEmpty())
            assertEquals(reviewer.uid, config.reviewerProfileUid)
            assertEquals(DelegationReviewMode.BEST_EFFORT, config.reviewMode)
        }
    }

    @Test fun requiredReviewBlocksUnknownHelpersInEitherSelectionOrderAndBestEffortAllowsThem() {
        val blank = local.copy(uid = "blank", name = "Empty", model = "")
        show(profilesForTest + blank)
        click("ultra_review")
        choose("Required")
        click("ultra_helpers")
        val unknown = compose.onNodeWithTag("ultra_approved_local")
        val missing = compose.onNodeWithTag("ultra_approved_blank")
        unknown.assertIsNotEnabled().assertTextContains("Model identity unavailable for independent review.")
        missing.assertIsNotEnabled().assertTextContains("Choose a model for this profile.")
        click("ultra_reviewer_model")
        candidate(reviewer, 91)
        compose.onNodeWithText("Recorded score 91/100").performClick()
        click("delegate_model_dropdown")
        candidate(local, 74)
        compose.onNodeWithText("Recorded score 74/100").assertIsNotEnabled()
        candidate(helper, 82)
        compose.onNodeWithText("Recorded score 82/100").performClick()
        choose("Best effort")
        unknown.assertIsEnabled()
        missing.assertIsNotEnabled()
        click("delegate_model_dropdown")
        candidate(local, 74)
        compose.onNodeWithText("Recorded score 74/100").performClick()
        compose.runOnIdle {
            val admission = DelegationAdmissionResolver.resolve(config, profilesForTest, writer)
            assertEquals(local, admission.worker)
            assertFalse(admission.blocked)
            assertTrue(admission.warning != null)
        }
        choose("No switch")
        choose("Required")
        compose.onNodeWithTag("ultra_helpers").assertTextContains("Private · Unavailable")
        compose.runOnIdle {
            assertEquals(local.uid, config.targetProfileUid)
            assertTrue(DelegationAdmissionResolver.resolve(config, profilesForTest, writer).blocked)
        }
    }

    @Test fun customAndEmptyApprovalsRequireAnExplicitReturnToAllEligibleHelpers() {
        val original = config
        val restore = show()
        click("ultra_helpers")
        val reset = compose.onNodeWithText("Use all eligible helpers")
        reset.assertDoesNotExist()
        click("ultra_approved_helper")
        compose.runOnIdle { assertEquals(listOf(helper.uid), config.approvedWorkerUids) }
        reset.performScrollTo().performClick()
        compose.runOnIdle { assertEquals(original, config) }
        click("ultra_approved_helper")
        click("ultra_approved_helper")
        restore.emulateSavedInstanceStateRestore()
        val empty = original.copy(approvedWorkerUids = emptyList())
        compose.runOnIdle {
            assertEquals(empty, config)
            assertTrue(DelegationPolicyResolver.ranked(profilesForTest, config, writer).isEmpty())
            busy = true
        }
        reset.assertIsNotEnabled()
        compose.runOnIdle { busy = false }
        reset.performScrollTo().performClick()
        reset.assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(original, config)
            val start = AppFeatureSettings(delegation = original)
            val restricted = start.copy(delegation = empty)
            val stored = FeatureSettingsJson.merge(null, start, restricted)
            val updated = FeatureSettingsJson.merge(stored, restricted, start.copy(delegation = config))
            assertEquals(original, FeatureSettingsJson.decode(updated).delegation)
        }
    }

    @Test fun privacyAndAvailabilityUpdateLiveWithoutErasingSavedAssignments() {
        val disabled = local.copy(uid = "disabled", name = "Paused", enabled = false)
        val free = local.copy(uid = "free", name = "Free", model = "openrouter/free")
        val blank = local.copy(uid = "blank", name = "Empty", model = "")
        config = config.copy(targetProfileUid = helper.uid, approvedWorkerUids = listOf(gateway.uid, "missing")).withRemoteWorkersAllowed(false)
        show(profilesForTest + listOf(disabled, free, blank))
        click("ultra_helpers")
        listOf("helper", "reviewer", "disabled", "free", "blank").forEach {
            compose.onNodeWithTag("ultra_approved_$it").assertIsNotEnabled()
        }
        compose.onNodeWithTag("ultra_approved_local").assertIsEnabled()
        compose.onNodeWithTag("ultra_approved_gateway").assertIsOn()
        click("ultra_approved_gateway")
        compose.onNodeWithTag("ultra_approved_gateway").assertIsNotEnabled()
        click("ultra_approved_missing")
        compose.runOnIdle {
            assertEquals(emptyList<String>(), config.approvedWorkerUids)
            assertEquals(helper.uid, config.targetProfileUid)
            config = config.withRemoteWorkersAllowed(true)
        }
        compose.onNodeWithTag("ultra_approved_helper").assertIsEnabled()
        compose.onNodeWithTag("ultra_approved_free").assertIsNotEnabled()
        compose.runOnIdle { busy = true }
        compose.onNodeWithTag("delegate_model_dropdown").assertIsNotEnabled()
        compose.onNodeWithTag("ultra_approved_helper").assertIsNotEnabled()
        compose.onNodeWithText("Ask first").assertIsNotEnabled()
    }

    @Test fun emptyFixedSelectionRequiresExplicitRepair() {
        config = config.copy(selectionMode = WorkerSelectionMode.FIXED, targetProfileUid = "")
        show()
        compose.onNodeWithTag("ultra_helpers").assertTextContains("Missing profile")
        click("ultra_helpers")
        compose.onNodeWithText("Select Automatic or choose a preferred helper.").assertIsDisplayed()
        compose.runOnIdle { assertEquals(WorkerSelectionMode.FIXED, config.selectionMode) }
        click("delegate_model_dropdown")
        compose.onNode(hasText("Automatic") and hasAnyAncestor(hasScrollToIndexAction())).performClick()
        compose.runOnIdle { assertEquals(WorkerSelectionMode.AUTOMATIC, config.selectionMode) }
        compose.onNodeWithText("Select Automatic or choose a preferred helper.").assertDoesNotExist()
    }

    @Test fun inheritedFallbackExplainsChatPromptsUntilAnExplicitChoiceIsSaved() {
        config = config.copy(targetProfileUid = helper.uid, fallbackPolicy = null, fallbackToAnotherProfile = false)
        val restore = show()
        click("ultra_helpers")
        val hint = compose.onNodeWithText("Chat may ask first", substring = true)
        hint.performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("No switch").assertIsSelected()
        compose.runOnIdle { config = config.copy(fallbackToAnotherProfile = true) }
        compose.onNodeWithText("Use list order").assertIsSelected()
        hint.assertExists()
        choose("Use list order")
        restore.emulateSavedInstanceStateRestore()
        hint.assertDoesNotExist()
        compose.runOnIdle { assertEquals(DelegationFallback.APPROVED_ORDER, config.fallbackPolicy) }
        choose("Ask first")
        hint.assertDoesNotExist()
        compose.onNodeWithText("Choose a replacement in chat", substring = true).assertExists()
        choose("No switch")
        hint.assertDoesNotExist()
        compose.runOnIdle { assertEquals(DelegationFallback.NONE, config.fallbackPolicy) }
    }

    @Test fun fallbackChoicesAndApprovalOrderMatchDispatchPolicy() {
        config = config.copy(targetProfileUid = "missing", selectionMode = WorkerSelectionMode.FIXED)
        show()
        click("ultra_helpers")
        choose("No switch")
        compose.runOnIdle {
            assertEquals(DelegationFallback.NONE, config.fallbackPolicy)
            assertFalse(DelegationPolicyResolver.allowsAutomaticFallback(config))
        }
        choose("Ask first")
        compose.runOnIdle {
            assertEquals(DelegationFallback.ASK, config.fallbackPolicy)
            assertFalse(DelegationPolicyResolver.allowsAutomaticFallback(config))
        }
        click("ultra_approved_helper")
        click("ultra_approved_reviewer")
        click("ultra_move_up_reviewer")
        choose("Use list order")
        compose.runOnIdle {
            assertEquals(DelegationFallback.APPROVED_ORDER, config.fallbackPolicy)
            assertTrue(DelegationPolicyResolver.allowsAutomaticFallback(config))
            assertEquals(listOf(reviewer, helper), DelegationPolicyResolver.ranked(profilesForTest, config, writer))
        }
    }

    @Test fun planReadinessAndSavedStepsFollowLiveGatewayReservations() {
        val step = DelegationPlanStep("facts", workerUid = gateway.uid)
        config = config.copy(taskPlan = config.taskPlan.copy(steps = listOf(step)))
        val reservation = setOf(gatewayExclusiveConnectionKey(gateway.uid, gateway.apiUrl))
        var connections by mutableStateOf(reservation)
        var profiles by mutableStateOf(listOf(gateway, helper))
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ModelDelegationSettingsContent(
                        config,
                        profiles,
                        false,
                        null,
                        { change -> config = change(config).normalized() },
                        {},
                        settings = AppFeatureSettings(delegation = config, gatewayExclusiveConnections = connections)
                    )
                }
            }
        }
        val blocked = "Reserved for its Gateway chat"
        click("ultra_plan")
        click("readiness_profile_dropdown")
        compose.onNodeWithText(gateway.name).performClick()
        val readiness = compose.onNodeWithTag("readiness_issue")
        readiness.assertTextContains(blocked)
        compose.runOnIdle { profiles = listOf(gateway.copy(apiUrl = "http://localhost:8081/v1"), helper) }
        readiness.assertDoesNotExist()
        compose.runOnIdle { profiles = listOf(helper) }
        readiness.assertTextContains("The selected profile is unavailable")
        compose.onNodeWithText("Close").performClick()
        compose.runOnIdle { profiles = listOf(gateway, helper) }

        choose("Edit steps and dependencies")
        val apply = compose.onNodeWithText("Apply plan")
        val issue = compose.onNodeWithTag("plan_worker_issue_facts")
        issue.assertTextContains(blocked)
        apply.assertIsNotEnabled()
        compose.runOnIdle { connections = emptySet() }
        issue.assertDoesNotExist()
        apply.assertIsEnabled()
        click("plan_worker_facts")
        compose.runOnIdle { connections = reservation }
        compose.onNode(hasText(gateway.name) and hasText(blocked)).assertIsNotEnabled()
        compose.onNodeWithText("Approved automatic selection").performClick()
        issue.assertDoesNotExist()
        compose.runOnIdle { assertEquals(step, config.taskPlan.steps.single()) }
        apply.assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(step.copy(workerUid = ""), config.taskPlan.steps.single()) }
    }

    @Test fun disablingReviewReleasesTheReviewerAndKeepsItsSavedAssignment() {
        config = config.copy(reviewerProfileUid = reviewer.uid, reviewMode = DelegationReviewMode.REQUIRED).normalized()
        val restore = show()
        click("ultra_review")
        choose("Off")
        restore.emulateSavedInstanceStateRestore()
        click("ultra_helpers")
        compose.onNodeWithTag("ultra_approved_reviewer").assertIsEnabled()
        compose.runOnIdle {
            assertFalse(config.reviewerEnabled)
            assertEquals(reviewer.uid, config.reviewerProfileUid)
            assertTrue(DelegationAdmissionResolver.resolve(config, profilesForTest, writer).reviewer == null)
        }
        choose("Required")
        compose.onNodeWithTag("ultra_approved_reviewer").assertIsNotEnabled()
        compose.onNodeWithTag("ultra_reviewer_model").assertTextContains("Score 91/100", substring = true)
        compose.runOnIdle { assertEquals(reviewer, DelegationAdmissionResolver.resolve(config, profilesForTest, writer).reviewer) }
    }

    @Test fun reviewLimitsRespectBoundsAndHelperLedLock() {
        config = config.withDelegationAmount(100).normalized()
        show()
        click("ultra_review")
        compose.onNodeWithText("Off").assertIsNotEnabled()
        choose("Required")
        fun edit(label: String, outside: Int, inside: Int) {
            choose(label)
            val input = compose.onNodeWithTag("ultra_number_input")
            val apply = compose.onNodeWithTag("ultra_number_set")
            input.performTextReplacement(outside.toString())
            apply.assertIsNotEnabled()
            input.performTextReplacement(inside.toString())
            apply.performClick()
        }
        edit("Review time (seconds)", 121, 41)
        edit("Review output (tokens)", 127, 257)
        edit("Minimum score", 101, 88)
        edit("Review retries", 6, 0)
        choose("Apply corrections")
        compose.runOnIdle {
            assertEquals(41, config.reviewTimeoutSeconds)
            assertEquals(257, config.reviewerOutputTokens)
            assertEquals(88, config.reviewerMinimumScore)
            assertEquals(0, config.reviewerRetryLimit)
            assertFalse(config.reviewerAutoCorrect)
            config = config.withDelegationAmount(50).normalized()
        }
        choose("Off")
        compose.onNodeWithTag("ultra_reviewer_model").assertDoesNotExist()
        compose.runOnIdle {
            assertFalse(config.reviewerEnabled)
            assertEquals(DelegationReviewMode.OFF, config.reviewMode)
        }
    }
}
