package dev.chungjungsoo.gptmobile.data.research.work

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileMode
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileSelection
import dev.chungjungsoo.gptmobile.data.research.ResearchIntelligencePolicy
import dev.chungjungsoo.gptmobile.data.research.feature.ResearchFeatureSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ExaminationOutboxPolicyTest {
    @Test fun twentyThreeConfigurationBlockedItemsDoNotRetryAcrossEightUnchangedWakes() {
        val features = AppFeatureSettings(researchFeature = ResearchFeatureSettings(crawlerProfileUid = "examiner"))
        val profile = PlatformV2(uid = "examiner", name = "Examiner", enabled = false)
        val initial = examinationConfigurationRevision(features, listOf(profile), chatId = 4, profileUid = profile.uid)
        val saved = MutableList<String?>(23) { null }
        var readinessChecks = 0
        repeat(8) {
            saved.indices.forEach { index ->
                val reason = saved[index]?.let { "WAITING_FOR_CONFIGURATION" }
                if (examinationOutboxDecision(reason, saved[index], initial) == ExaminationOutboxDecision.RECONSIDER) {
                    readinessChecks++
                    saved[index] = initial
                }
            }
        }
        assertEquals(23, readinessChecks)
        val renamed = examinationConfigurationRevision(features.copy(debugShowRuntime = !features.debugShowRuntime), listOf(profile.copy(name = "A display edit")), chatId = 4, profileUid = profile.uid)
        assertEquals(initial, renamed)
        assertEquals(23, saved.count { examinationOutboxDecision("WAITING_FOR_CONFIGURATION", it, renamed) == ExaminationOutboxDecision.WAIT_CONFIGURATION })
        val enabled = examinationConfigurationRevision(features, listOf(profile.copy(enabled = true)), chatId = 4, profileUid = profile.uid)
        assertEquals(23, saved.count { examinationOutboxDecision("WAITING_FOR_CONFIGURATION", it, enabled) == ExaminationOutboxDecision.RECONSIDER })
        saved.indices.forEach { saved[it] = enabled }
        assertEquals(23, saved.count { examinationOutboxDecision("WAITING_FOR_CONFIGURATION", it, enabled) == ExaminationOutboxDecision.WAIT_CONFIGURATION })
    }

    @Test fun userAndDeterministicExecutionPausesSurviveConfigurationChanges() {
        for (reason in listOf("USER_PAUSED", "EXECUTION_PAUSED", "OUTPUT_INVALID", "SOURCE_BLOCKED", "CAPACITY_EXHAUSTED")) {
            assertEquals(ExaminationOutboxDecision.WAIT_USER, examinationOutboxDecision(reason, "old", "changed"))
        }
        assertEquals(ExaminationOutboxDecision.WAIT_CONFIGURATION, examinationOutboxDecision("DETERMINISTIC_FAILURE", "same", "same"))
        assertEquals(ExaminationOutboxDecision.RECONSIDER, examinationOutboxDecision("DETERMINISTIC_FAILURE", "old", "changed"))
    }

    @Test fun intelligenceRoleSelectionAndFrozenRouteRevisionWakeOnlyEligibleConfiguration() {
        val examiner = PlatformV2(uid = "new-examiner", name = "Examiner", model = "gpt-4.1", enabled = true)
        val reviewer = PlatformV2(uid = "new-reviewer", name = "Reviewer", model = "claude-sonnet-4", enabled = true)
        val preferences = ResearchIntelligenceSettings(
            defaultProfile = RetrievalProfileSelection(RetrievalProfileMode.ACTIVE_CHAT),
            examinerProfile = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, examiner.uid),
            reviewerProfile = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, reviewer.uid)
        )
        val features = AppFeatureSettings(researchFeature = ResearchFeatureSettings(intelligence = preferences))
        val profiles = listOf(examiner, reviewer)
        val initial = examinationConfigurationRevision(features, profiles, chatId = 4)
        assertEquals(initial, examinationConfigurationRevision(features, listOf(examiner.copy(name = "Display edit"), reviewer), chatId = 4))
        assertNotEquals(initial, examinationConfigurationRevision(features, listOf(examiner.copy(enabled = false), reviewer), chatId = 4))
        assertNotEquals(initial, examinationConfigurationRevision(features, listOf(examiner, reviewer.copy(enabled = false)), chatId = 4))

        val accepted = ResearchIntelligencePolicy.freeze(preferences, examiner, profiles, emptySet(), 100L)
        val frozen = examinationConfigurationRevision(AppFeatureSettings(), profiles, chatId = 4, acceptedPolicyJson = accepted.serializedJson())
        assertNotEquals(frozen, examinationConfigurationRevision(AppFeatureSettings(), listOf(examiner.copy(enabled = false), reviewer), chatId = 4, acceptedPolicyJson = accepted.serializedJson()))
        assertNotEquals(frozen, examinationConfigurationRevision(AppFeatureSettings(), profiles, chatId = 4, acceptedPolicyJson = accepted.copy(enabled = false).serializedJson()))
        assertNotEquals(frozen, examinationConfigurationRevision(AppFeatureSettings(), profiles, chatId = 4, acceptedPolicyJson = "{\"schemaVersion\":99}"))
    }
}
