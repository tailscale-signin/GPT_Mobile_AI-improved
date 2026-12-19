package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.context.TokenBudgetSettings
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.ConversationCombinedSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class CombinedWriterElectionTest {
    private val request = CombinedPolicyResolver.accept(
        ConversationCombinedSettings(),
        listOf("primary", "backup"),
        mapOf("primary" to "model-a", "backup" to "model-b"),
        "Explain the history of France in 200 words",
        singlePass = true,
        preferredOwnerUid = "primary"
    )
    private val primary = PlatformV2(uid = "primary", name = "Primary", compatibleType = ClientType.CUSTOM, model = "model-a", apiUrl = "https://primary.example/v1", enabled = true, maxTokens = 16384)
    private val backup = primary.copy(uid = "backup", name = "Backup", model = "model-b", apiUrl = "https://backup.example/v1")
    private val limits = TokenBudgetSettings(contextTokens = 32768)

    @Test fun unavailablePrimaryDoesNotBlockAnotherAcceptedWriterOrChangeThePreference() {
        val selected = CombinedWriterElection.preflight(listOf(primary, backup), request, limits, setOf(primary.uid))
        assertEquals(backup.uid, selected?.uid)
        assertEquals("primary", request.preferredOwnerUid)
    }

    @Test fun electionNeverAddsAnUnselectedDisabledOrDeniedProfile() {
        val outsider = primary.copy(uid = "outsider")
        assertNull(CombinedWriterElection.preflight(listOf(primary, backup.copy(enabled = false), outsider), request, limits, setOf(primary.uid)))
    }

    @Test fun anInsufficientPrimaryDoesNotInvalidateTheFullTurnWhenBackupFits() {
        assertEquals(backup.uid, CombinedWriterElection.preflight(listOf(primary.copy(maxTokens = 64), backup), request, limits)?.uid)
        assertNull(CombinedWriterElection.preflight(listOf(primary, backup), request, limits.copy(contextTokens = 512)))
    }

    @Test fun viablePrimaryKeepsItsPreferenceAndTheAcceptedModelIsUsed() {
        val selected = CombinedWriterElection.preflight(listOf(backup, primary.copy(model = "edited-model")), request, limits)
        assertEquals(primary.uid, selected?.uid)
        assertEquals("model-a", selected?.model)
    }

    @Test fun finalReadinessAlsoRejectsMissingCredentialsAndInsufficientUserOutputAllowance() {
        val withoutCredentials = primary.copy(compatibleType = ClientType.OPENAI, token = null)
        assertFalse(CombinedWriterElection.isReady(withoutCredentials, request, limits))
        assertEquals(backup.uid, CombinedWriterElection.preflight(listOf(withoutCredentials, backup), request, limits)?.uid)
        assertFalse(CombinedWriterElection.isReady(primary, request, limits.copy(outputTokens = 128)))
        assertFalse(CombinedWriterElection.isReady(primary, request, limits.copy(profileContextCeilings = mapOf(primary.uid to 512))))
    }
}
