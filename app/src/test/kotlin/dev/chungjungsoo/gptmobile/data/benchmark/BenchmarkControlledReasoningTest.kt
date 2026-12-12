package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class BenchmarkControlledReasoningTest {
    private fun profile() = PlatformV2(uid = "same-profile", name = "Profile", compatibleType = ClientType.OPENROUTER, apiUrl = "https://openrouter.ai/api/v1", model = "route/model", reasoning = false, maxTokens = 2048)

    @Test fun acceptedTrialUsesTheAlreadySavedChoiceWithoutMutatingOff() {
        val original = profile()
        val userSavedEnabled = original.copy(reasoning = true)
        assertNull(benchmarkReasoningRepeatProfileIssue(original, userSavedEnabled, "device"))
        assertEquals(benchmarkReasoningComparisonKey(original, "device"), benchmarkReasoningComparisonKey(userSavedEnabled, "device"))
        assertFalse(original.reasoning)
        assertNotNull(benchmarkReasoningRepeatProfileIssue(original, original, "device"))
        assertNull(benchmarkReasoningRepeatProfileIssue(userSavedEnabled, original, "device"))
        assertFalse(original.reasoning)
    }

    @Test fun anotherSettingOrIdentityChangeCannotBecomeAReasoningOnlyTrial() {
        val original = profile()
        val enabled = original.copy(reasoning = true)
        for (changed in listOf(enabled.copy(uid = "other"), enabled.copy(apiUrl = "https://proxy.example/v1"), enabled.copy(model = "other"), enabled.copy(maxTokens = 4096), enabled.copy(disableAllTools = true), enabled.copy(topP = .5f))) {
            assertNotNull(benchmarkReasoningRepeatProfileIssue(original, changed, "device"))
        }
        assertNotNull(benchmarkReasoningRepeatProfileIssue(null, enabled, "device"))
        assertNotNull(benchmarkReasoningRepeatProfileIssue(original.copy(compatibleType = ClientType.LLAMA), enabled.copy(compatibleType = ClientType.LLAMA), "device"))
    }
}
