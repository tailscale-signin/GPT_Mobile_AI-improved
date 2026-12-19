package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.delegation.UltraAgentPolicy
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings
import dev.chungjungsoo.gptmobile.data.model.ProfileBehaviorSettings
import dev.chungjungsoo.gptmobile.data.model.delegationFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class UltraProfileInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test fun profileAssignmentsReachTheSamePlanUsedByOrdinaryChat() {
        val writer = PlatformV2(uid = "writer", name = "Writer", model = "writer-model")
        val first = writer.copy(uid = "first", name = "Alpha profile", model = "alpha-model", apiUrl = "http://localhost:8080")
        val second = first.copy(uid = "second", name = "Beta profile", model = "beta-model")
        val profiles = listOf(writer, first, second)
        val defaults = ModelDelegationSettings(enabled = true)
        var behavior by mutableStateOf(ProfileBehaviorSettings(delegationEnabled = true))
        fun features() = AppFeatureSettings(delegation = defaults, profileBehavior = mapOf(writer.uid to behavior))
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    UltraProfilePanel(writer, profiles, features(), behavior) { transform -> behavior = transform(behavior).normalized() }
                }
            }
        }
        compose.onNodeWithTag("ultra_team").performScrollTo().performClick()
        compose.runOnIdle { assertTrue(behavior.ultra.useSelectedForUnassigned) }
        compose.onNodeWithTag("ultra_selected").performScrollTo().performClick()
        compose.onNodeWithTag("ultra_analyst").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText(first.name).performScrollTo().performClick()
        compose.onNodeWithTag("ultra_critic").performScrollTo().performClick()
        compose.onNodeWithText(second.name).performScrollTo().performClick()
        compose.onNodeWithText("256").performScrollTo().performClick()
        compose.runOnIdle {
            val result = UltraAgentPolicy.resolve(features().delegationFor(writer.uid), behavior.ultra, writer, profiles)
            assertTrue(result.policy.taskPlan.ultra)
            assertEquals(listOf(first.uid, second.uid), result.policy.taskPlan.ordered().map { it.workerUid })
            assertEquals(256, result.policy.maxOutputTokens)
        }
        compose.onNodeWithTag("ultra_team").performScrollTo().performClick()
        compose.runOnIdle {
            assertFalse(behavior.ultra.enabled)
            assertEquals(first.uid, behavior.ultra.analystUid)
            assertEquals(second.uid, behavior.ultra.criticUid)
        }
    }
}
