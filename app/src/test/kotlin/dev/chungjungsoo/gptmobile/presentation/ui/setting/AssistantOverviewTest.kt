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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailability
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailabilityStatus
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayExclusiveConnectionKey
import dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot
import dev.chungjungsoo.gptmobile.data.rag.KnowledgeEntity
import dev.chungjungsoo.gptmobile.data.rag.KnowledgeFact
import dev.chungjungsoo.gptmobile.data.rag.KnowledgeRelation
import dev.chungjungsoo.gptmobile.data.rag.MemoryDepth
import dev.chungjungsoo.gptmobile.data.rag.VaultFact
import dev.chungjungsoo.gptmobile.data.workspace.AssistDestination
import dev.chungjungsoo.gptmobile.data.workspace.AssistPreferences
import dev.chungjungsoo.gptmobile.data.workspace.AssistProfileResolver
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AssistantOverviewTest {
    @get:Rule val compose = createComposeRule()
    private val phone = PlatformV2(uid = "phone", name = "Local", model = "local-model", compatibleType = ClientType.LITERT_LM)
    private val cloud = PlatformV2(uid = "cloud", name = "Remote", model = "remote-model")
    private val profiles = MutableStateFlow(listOf(phone, cloud))
    private val settings = MutableStateFlow(AppFeatureSettings(ultraIntelligenceEnabled = true))
    private val connections = MutableStateFlow(emptyMap<String, GatewayAvailability>())
    private val fact = VaultFact(
        "sample",
        KnowledgeFact(
            KnowledgeEntity("lesson", "Texturing", "PROJECT"),
            KnowledgeRelation("lesson", "USES", "granite"),
            KnowledgeEntity("granite", "Granite material", "ASSET")
        ),
        source = "manual",
        localOnly = true
    )
    private val vault = MutableStateFlow(FactVaultSnapshot(enabled = true, facts = listOf(fact)))
    private var preferences by mutableStateOf(AssistPreferences())
    private val model = mockk<VirtualAssistViewModel>().also { vm ->
        every { vm.savedProfiles } returns profiles
        every { vm.features } returns settings
        every { vm.connections } returns connections
        every { vm.vault } returns vault
        every { vm.preferences(any()) } answers {
            preferences = firstArg<(AssistPreferences) -> AssistPreferences>()(preferences)
        }
        every { vm.selectProfile(any()) } answers {
            preferences = AssistProfileResolver.select(preferences, firstArg())
        }
    }

    private fun show() {
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    AssistMemoryHeader(model, preferences)
                    AssistProfileDropdown(model, preferences)
                    AssistIntelligence(model, preferences)
                }
            }
        }
    }

    private fun preview() {
        compose.onNodeWithTag("assistant_try_it").performScrollTo().assertIsDisplayed().performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("Texturing materials")
    }

    private fun awaitText(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun dropdownAppliesGatewayStatusOnlyToTheObservedRouteAndModel() {
        val gateway = cloud.copy(uid = "pc", apiUrl = "http://192.168.1.10:8090/v1")
        val direct = cloud.copy(uid = "direct", apiUrl = "http://192.168.1.10:11434", compatibleType = ClientType.OLLAMA)
        profiles.value = listOf(phone, direct, gateway, cloud.copy(uid = "disabled", enabled = false))
        settings.value = settings.value.copy(gatewayExclusiveConnections = setOf(gatewayExclusiveConnectionKey(gateway.uid, gateway.apiUrl)))
        val key = requireNotNull(AssistProfileResolver.gatewayProbeKey(gateway, profiles.value, settings.value))
        connections.value = mapOf(
            key to GatewayAvailability(GatewayAvailabilityStatus.OFFLINE),
            direct.uid to GatewayAvailability(GatewayAvailabilityStatus.NOT_GATEWAY)
        )
        show()
        compose.onNodeWithTag("assistant_profile_dropdown").performScrollTo().performClick()
        compose.onNodeWithTag("assistant_profile_option_disabled").assertIsNotEnabled()
        compose.onNodeWithTag("assistant_profile_option_pc").assertIsNotEnabled()
        compose.onNodeWithTag("assistant_profile_option_direct").assertIsEnabled()
        compose.runOnIdle { profiles.value = listOf(phone, direct, gateway.copy(model = "replacement")) }
        compose.onNodeWithTag("assistant_profile_option_pc").assertIsEnabled()
        compose.onNodeWithTag("assistant_profile_option_direct").performClick()
        compose.runOnIdle { assertEquals(direct.uid, preferences.profile) }
    }

    @Test fun tappingEachLabelChangesThePreviewAndItsMemoryLimit() {
        show()
        assertEquals(6, IntelligenceEffort.entries.take(6).size)
        for (level in IntelligenceEffort.entries.take(6)) {
            val label = compose.onNodeWithTag("assistant_effort" + level.name.lowercase())
            label.performScrollTo().performClick()
            label.assertIsSelected()
            val limit = MemoryDepth.forEffort(level).constrain(vault.value.settings.normalized())
            compose.onNodeWithText("Up to ${limit.maxRecall} memories · ${limit.recallTokens} tokens.", substring = true).assertExists()
            preview()
            compose.onNodeWithText("Local · local-model · On this phone · ${level.title}").assertExists()
            awaitText("Granite material")
            compose.onNodeWithTag("assistant_preview_count").assertTextContains("1 of ${limit.maxRecall} memories", substring = true)
            compose.onNodeWithText("Phone only", substring = true).assertExists()
            compose.onNodeWithText("Done").performClick()
        }
    }

    @Test fun sliderAndLabelsStayInSyncAndUltraFallsBackWhenDisabled() {
        show()
        val slider = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
        for (level in IntelligenceEffort.entries.take(6)) {
            slider.performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(level.ordinal.toFloat()) }
            compose.onNodeWithTag("assistant_effort" + level.name.lowercase()).assertIsSelected()
            compose.runOnIdle { assertEquals(level, preferences.intelligence) }
        }
        compose.runOnIdle { settings.value = settings.value.copy(ultraIntelligenceEnabled = false) }
        compose.onNodeWithTag("assistant_effortultra").assertDoesNotExist()
        compose.onNodeWithTag("assistant_effortpro").assertIsSelected()
    }

    @Test fun remotePreviewExcludesPhoneOnlyFactsAndRechecksAccessWhileOpen() {
        every { model.setSharing(cloud, any(), AssistDestination.REMOTE, true) } answers {
            assertEquals(preferences, arg<AssistPreferences>(1))
            preferences = preferences.copy(cloudMemory = true)
        }
        show()
        compose.onNodeWithTag("assistant_profile_dropdown").performScrollTo().performClick()
        compose.onNodeWithTag("assistant_profile_option_cloud").performClick()
        compose.onNodeWithText("Sharing paused").assertExists()
        compose.onNodeWithTag("assistant_sharing").performScrollTo().performClick()
        compose.onNodeWithText("Allow sharing").performClick()
        compose.onNodeWithText("Connected").assertExists()
        preview()
        awaitText("No relevant memories")
        compose.onNodeWithText("Granite material").assertDoesNotExist()
        compose.runOnIdle { vault.value = vault.value.copy(facts = listOf(fact.copy(localOnly = false))) }
        awaitText("Granite material")
        compose.runOnIdle { vault.value = vault.value.copy(enabled = false) }
        compose.onNodeWithText("Granite material").assertDoesNotExist()
        compose.runOnIdle { vault.value = vault.value.copy(enabled = true) }
        awaitText("Granite material")
        compose.runOnIdle { profiles.value = listOf(cloud.copy(model = "changed")) }
        compose.onNodeWithText("Granite material").assertDoesNotExist()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Profile or model changed", substring = true).assertExists()
        compose.onNodeWithText("Revoke saved memory access").performScrollTo().performClick()
        compose.runOnIdle { assertFalse(preferences.cloudMemory) }
    }
}
