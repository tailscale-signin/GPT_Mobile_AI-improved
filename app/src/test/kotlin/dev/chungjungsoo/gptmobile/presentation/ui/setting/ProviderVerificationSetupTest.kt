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
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyCategory
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeState
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyProfileEligibility
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyProviderVerifier
import dev.chungjungsoo.gptmobile.data.privacy.PrivacySettingsSaveState
import dev.chungjungsoo.gptmobile.data.privacy.ProviderApprovalSource
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class ProviderVerificationSetupTest {
    @get:Rule val compose = createComposeRule()

    private val profile = PlatformV2(
        uid = "saved-profile",
        name = "Saved OpenRouter",
        compatibleType = ClientType.OPENROUTER,
        apiUrl = "https://openrouter.ai/api/v1",
        token = "test-inference-key",
        model = "vendor/first"
    )
    private val source = mockk<ProviderApprovalSource>()
    private val verifier = mockk<PrivacyProviderVerifier>()

    @Test
    fun failedRouteCheckKeepsMaskingAvailableAndRetryNeedsOnlyTheProfile() {
        coEvery { verifier.verify(profile) } throws IOException("Network exception containing a sensitive value")
        show()
        compose.onNodeWithTag("privacy_automatic_check").assertExists()
        compose.onNodeWithTag("privacy_setup_management_key").assertDoesNotExist()
        coVerify(exactly = 0) { verifier.verify(any()) }
        click("privacy_setup_check")
        waitFor("privacy_setup_status")
        compose.onNodeWithText("Unverified").assertExists()
        compose.onNodeWithText("sensitive value", substring = true).assertDoesNotExist()
        coEvery { verifier.verify(profile) } returns verified("Selected model is listed")
        click("privacy_setup_recheck")
        waitFor("privacy_setup_status")
        compose.onNodeWithText("Private route available").assertExists()
        click("privacy_setup_explanation")
        compose.onNodeWithText("Selected model is listed").assertExists()
        compose.onNodeWithText("test-inference-key", substring = true).assertDoesNotExist()
        coVerify(exactly = 2) { verifier.verify(profile) }
        coVerify(exactly = 0) { source.managementKey() }
        coVerify(exactly = 0) { source.setManagementKey(any()) }
        verify(exactly = 0) { source.allowGuardrailUpdates() }
    }

    @Test
    fun changingModelsUnderTheSameUidDiscardsThePreviousCheck() {
        val previous = CompletableDeferred<PrivacyProviderVerifier.Result>()
        val replacement = profile.copy(model = "vendor/second")
        coEvery { verifier.verify(profile) } coAnswers { previous.await() }
        coEvery { verifier.verify(replacement) } returns verified("Current route")
        var profiles by mutableStateOf(listOf(profile))
        show { profiles }
        click("privacy_setup_check")
        waitFor("privacy_setup_loading")
        compose.runOnIdle { profiles = listOf(replacement) }
        waitFor("privacy_setup_status")
        previous.complete(verified("Old route"))
        compose.waitForIdle()
        click("privacy_setup_explanation")
        compose.onNodeWithText("Current route").assertExists()
        compose.onNodeWithText("Old route").assertDoesNotExist()
        coVerify(exactly = 1) { verifier.verify(replacement) }
    }

    @Test
    fun removingLegacyAccessDoesNotReadKeysOrRequireAnActiveProfile() {
        coEvery { source.setManagementKey("") } returns Unit
        show { emptyList() }
        click("privacy_setup_advanced")
        compose.onNodeWithTag("privacy_setup_management_key").assertDoesNotExist()
        click("privacy_remove_legacy_access")
        waitFor("privacy_advanced_status")
        compose.onNodeWithText("Old OpenRouter access removed from this device.").assertExists()
        coVerify(exactly = 1) { source.setManagementKey("") }
        coVerify(exactly = 0) { source.managementKey() }
        coVerify(exactly = 0) { verifier.verify(any()) }
        verify(exactly = 0) { source.forget() }
    }

    @Test
    fun everydaySwitchesWorkWithoutOpeningOrCheckingAnyProfile() {
        val viewModel = optionsModel()
        val state = MutableStateFlow(PrivacyModeState())
        every { viewModel.state } returns state
        every { viewModel.setEnabled(any()) } answers { state.value = state.value.copy(enabled = firstArg()) }
        every { viewModel.setCategory(PrivacyCategory.CONTACTS, false) } answers {
            state.value = state.value.copy(categories = state.value.categories - PrivacyCategory.CONTACTS)
        }
        showOptions(viewModel)
        compose.onNodeWithTag("settings_privacy_mode").assertIsOff()
        compose.onNodeWithTag("privacy_category_CONTACTS").assertIsOn()
        compose.onNodeWithTag("privacy_category_SECRETS").assertDoesNotExist()
        compose.onNodeWithTag("privacy_words_editor").assertDoesNotExist()
        compose.onNodeWithTag("privacy_setup_check").assertDoesNotExist()
        compose.onNodeWithText("Unverified").assertDoesNotExist()
        click("settings_privacy_mode")
        click("privacy_category_CONTACTS")
        compose.onNodeWithTag("settings_privacy_mode").assertIsOn()
        compose.onNodeWithTag("privacy_category_CONTACTS").assertIsOff()
        click("privacy_customize")
        compose.onNodeWithTag("privacy_category_SECRETS").assertIsOn()
        coVerify(exactly = 0) { verifier.verify(any()) }
        coVerify(exactly = 0) { viewModel.privateTerms() }
    }

    @Test
    fun unverifiedResultStaysInsideProviderOptions() {
        coEvery { verifier.verify(profile) } throws IOException()
        showOptions(optionsModel())
        click("settings_verified_retention")
        click("privacy_setup_check")
        waitFor("privacy_setup_status")
        compose.onNodeWithText("Unverified").assertExists()
        click("settings_verified_retention")
        compose.onNodeWithText("Unverified").assertDoesNotExist()
        compose.onNodeWithTag("settings_privacy_mode").assertIsOff()
        verify(exactly = 0) { source.forget() }
    }

    @Test
    fun failedWordLoadCannotOverwriteExistingWords() {
        val viewModel = optionsModel()
        coEvery { viewModel.privateTerms() } throws IOException()
        showOptions(viewModel)
        click("privacy_words")
        waitFor("privacy_words_retry")
        compose.onNodeWithTag("privacy_words_editor").assertDoesNotExist()
        compose.onNodeWithTag("privacy_words_save").assertDoesNotExist()
        coEvery { viewModel.privateTerms() } returns "Example name"
        click("privacy_words_retry")
        waitFor("privacy_words_editor")
        compose.onNodeWithText("Example name").assertExists()
        coVerify(exactly = 0) { viewModel.saveTerms(any()) }
    }

    private fun optionsModel(): PrivacyModeViewModel {
        val viewModel = mockk<PrivacyModeViewModel>()
        every { viewModel.state } returns MutableStateFlow(PrivacyModeState())
        every { viewModel.updates } returns MutableStateFlow(PrivacySettingsSaveState())
        every { viewModel.openRouterProfiles } returns MutableStateFlow(listOf(profile))
        every { viewModel.authority } returns source
        every { viewModel.verifier } returns verifier
        return viewModel
    }

    private fun showOptions(viewModel: PrivacyModeViewModel) {
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PrivacyModePanel(viewModel)
                }
            }
        }
    }

    private fun verified(label: String) = PrivacyProviderVerifier.Result(PrivacyProfileEligibility.Decision(true, label))

    private fun show(profiles: () -> List<PlatformV2> = { listOf(profile) }) {
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ProviderVerificationSetup(source, verifier, profiles())
                }
            }
        }
    }

    private fun click(tag: String) {
        compose.onNodeWithTag(tag).performScrollTo().performClick()
    }

    private fun waitFor(tag: String) = compose.waitUntil(5_000) {
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }
}
