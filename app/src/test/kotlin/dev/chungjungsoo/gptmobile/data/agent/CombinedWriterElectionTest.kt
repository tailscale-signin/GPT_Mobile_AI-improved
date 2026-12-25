package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.context.TokenBudgetSettings
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.ConversationCombinedSettings
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test fun retiredProviderRotatesAndRemainsBlockedUntilExplicitRecheck() {
        fun failure(status: Int, stage: String, reconcile: Boolean = false) = ProviderEvent.Failed(
            "Provider request failed",
            errorCode = "HTTP_ERROR",
            failureDetails = buildJsonObject {
                put("http_status", status)
                put("failed_stage", stage)
                put("requires_reconciliation", reconcile)
            }
        )
        val retired = failure(410, "model_invocation")
        assertTrue(CombinedRecoveryFailure.from(retired).rotateWriter)
        assertEquals(CombinedRecoveryCategory.PROVIDER_UNAVAILABLE, CombinedRecoveryFailure.from(retired).category)
        assertFalse(CombinedRecoveryFailure.isRetiredProvider(failure(410, "tool_execution")))
        assertFalse(CombinedRecoveryFailure.isRetiredProvider(failure(410, "model_invocation", true)))
        val directory = java.nio.file.Files.createTempDirectory("combined-writer-test").toFile()
        try {
            val failures = dev.chungjungsoo.gptmobile.data.delegation.KnownWriterFailures(directory)
            failures.observe(primary, retired)
            assertEquals("endpoint_retired", failures.blocked(primary)?.code)
            assertNull(failures.blocked(backup))
            failures.recheck(primary)
            assertNull(failures.blocked(primary))
            failures.observe(primary, failure(410, "model_invocation", true))
            assertNull(failures.blocked(primary))
        } finally {
            directory.deleteRecursively()
        }
    }
}
