package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w480dp-h1200dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class ChatModeReplyPresentationTest {
    @get:Rule val compose = createComposeRule(
        effectContext = object : MotionDurationScale {
            override val scaleFactor = 1f
        }
    )

    @Test fun finishedRepliesReturnToPromptAndSweepAcrossAllModes() = ChatModeReplyScenarios(compose).finishedRepliesReturnToPromptAndSweepAcrossAllModes()

    @Config(sdk = [34, 36])
    @Test
    fun quietStarsFollowSavedRepliesAcrossAllModes() = ChatModeReplyScenarios(compose).quietStarsFollowSavedRepliesAcrossAllModes(cycleThemes = true)

    // Real taps briefly open the Android magnifier. Supply Robolectric's missing SDK 34
    // surface and bitmap lifecycle only for those taps. The sweep still reads native pixels.
    @Config(shadows = [ComposerSurfaceQueueShadow::class, ComposerBitmapShadow::class])
    @GraphicsMode(GraphicsMode.Mode.LEGACY)
    @Test
    fun singleReplyUsesItsRunAndTimeline() = ChatModeReplyScenarios(compose).singleReplyUsesItsRunAndTimeline()

    @Test fun standaloneGitHubUsesWorkspaceStepNotices() = ChatModeReplyScenarios(compose).standaloneGitHubUsesWorkspaceStepNotices()

    @Test fun embeddedGitHubRetainsWorkspaceStepNotices() = ChatModeReplyScenarios(compose).embeddedGitHubRetainsWorkspaceStepNotices()

    @Test fun privateReplyMasksCredentialsInLiveAndSavedSummaries() = ChatModeReplyScenarios(compose).privateReplyMasksCredentialsInLiveAndSavedSummaries()

    @Config(shadows = [ComposerSurfaceQueueShadow::class, ComposerBitmapShadow::class])
    @GraphicsMode(GraphicsMode.Mode.LEGACY)
    @Test
    fun researchKeepsToolOutputOutOfTheReplyAndPreview() = ChatModeReplyScenarios(compose).researchKeepsToolOutputOutOfTheReplyAndPreview()

    @Config(shadows = [ComposerSurfaceQueueShadow::class, ComposerBitmapShadow::class])
    @GraphicsMode(GraphicsMode.Mode.LEGACY)
    @Test
    fun savedGatewayWaitDoesNotPanAndResumesIntoTheSameReply() = ChatModeReplyScenarios(compose).savedGatewayWaitDoesNotPanAndResumesIntoTheSameReply()

    @Test fun voiceTranscriptSeparatesPlaybackFromTiming() = ChatModeReplyScenarios(compose).voiceTranscriptSeparatesPlaybackFromTiming()

    @Config(shadows = [ComposerSurfaceQueueShadow::class, ComposerBitmapShadow::class])
    @GraphicsMode(GraphicsMode.Mode.LEGACY)
    @Test
    fun multiChatUsesTheSelectedProfileRunAndTimeline() = ChatModeReplyScenarios(compose).multiChatUsesTheSelectedProfileRunAndTimeline()

    @Test fun combinedReplyUsesWorkersAndSynthesis() = ChatModeReplyScenarios(compose).combinedReplyUsesWorkersAndSynthesis()
}
