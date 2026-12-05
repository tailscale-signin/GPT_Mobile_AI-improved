package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.GitHubSchemaBudget
import dev.chungjungsoo.gptmobile.data.agent.GitHubToolContextBudgetException
import dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord
import dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityObservation
import dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityStatus
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileRecoveryControlsTest {
    private val profile = PlatformV2(uid = "llama", name = "Private model", model = "exact-model", compatibleType = ClientType.LLAMA, apiUrl = "https://gateway.example", token = "private-token")
    private val request = ReasoningRecoveryRequest(profile, ReasoningMode.OFF)
    private fun observation(mode: ReasoningMode = ReasoningMode.OFF, status: ReasoningCapabilityStatus = ReasoningCapabilityStatus.SUPPORTED, supportVerified: Boolean = true) = ReasoningCapabilityObservation(
        profile.uid, profile.model, mode, status, "opaque-config", "runtime-template", 1000L, null, true, supportVerified
    )

    @Test fun retainedFailureAndProcessRestartRequireExplicitSuccessfulQualification() {
        val gate = ReasoningRecoveryGate { 1000 }
        assertFalse(gate.permits("run", request))
        assertTrue(gate.record("run", request, observation()))
        assertTrue(gate.permits("run", request))
        assertFalse(ReasoningRecoveryGate { 1000 }.permits("run", request))
        assertFalse(gate.permits("other-run", request))
    }

    @Test fun proofExpiresAtTwentySecondsAndRejectsClockRollback() {
        var now = 1000L
        val gate = ReasoningRecoveryGate { now }
        assertTrue(gate.record("run", request, observation()))
        now = 20_999
        assertTrue(gate.permits("run", request))
        now = 21_000
        assertFalse(gate.permits("run", request))
        now = 999
        assertFalse(gate.permits("run", request))
    }

    @Test fun changingExactModelRouteCredentialsOrModeInvalidatesTheCheckedAttempt() {
        val gate = ReasoningRecoveryGate { 1000 }
        assertTrue(gate.record("run", request, observation()))
        listOf(profile.copy(model = "other"), profile.copy(apiUrl = "https://other.example"), profile.copy(token = "replacement"), profile.copy(uid = "another"), profile.copy(secretRef = "new-record"), profile.copy(providerConnectionUid = "different-connection")).forEach {
            assertFalse(gate.permits("run", request.copy(profile = it)))
        }
        assertFalse(gate.permits("run", request.copy(mode = ReasoningMode.AUTO)))
    }

    @Test fun unsupportedUnverifiedAndUnprovenSupportCannotAuthorizeRetry() {
        val gate = ReasoningRecoveryGate { 1000 }
        for (status in listOf(ReasoningCapabilityStatus.UNSUPPORTED, ReasoningCapabilityStatus.UNVERIFIED)) assertFalse(gate.record("run", request, observation(status = status)))
        assertFalse(gate.record("run", request, observation(supportVerified = false)))
        assertFalse(gate.record("run", request, observation().copy(routeVerified = false)))
        assertFalse(gate.record("run", request, observation().copy(model = "another")))
        assertFalse(gate.record("run", request, observation().copy(profileUid = "another")))
        assertFalse(gate.record("run", request, observation(ReasoningMode.AUTO)))
    }

    @Test fun aFailedRequalificationRetiresAnEarlierSuccessfulProof() {
        val gate = ReasoningRecoveryGate { 1000 }
        assertTrue(gate.record("run", request, observation()))
        assertFalse(gate.record("run", request, observation(status = ReasoningCapabilityStatus.UNSUPPORTED)))
        assertFalse(gate.permits("run", request))
    }

    @Test fun onlyExactAnthropicAccountRouteExposesTheProviderBillingAction() {
        val direct = profile.copy(compatibleType = ClientType.ANTHROPIC, apiUrl = "https://api.anthropic.com/v1/")
        assertEquals("https://platform.claude.com/settings/billing", profileBillingUrl(direct))
        assertNull(profileBillingUrl(direct.copy(apiUrl = "https://api.anthropic.com.attacker.example/v1")))
        assertNull(profileBillingUrl(direct.copy(apiUrl = "https://user@api.anthropic.com/v1")))
        assertNull(profileBillingUrl(direct.copy(apiUrl = "http://api.anthropic.com/v1")))
        assertNull(profileBillingUrl(direct.copy(apiUrl = "https://api.anthropic.com:8080/v1")))
        assertNull(profileBillingUrl(direct.copy(compatibleType = ClientType.OPENROUTER)))
        assertNull(profileBillingUrl(direct.copy(apiUrl = "https://proxy.example/anthropic")))
    }

    @Test fun directOpenAiAndOpenRouterProfilesOpenTheirOwnApiBillingAccount() {
        val direct = profile.copy(compatibleType = ClientType.OPENAI, apiUrl = "https://api.openai.com/v1")
        assertEquals("https://platform.openai.com/account/billing/overview", profileBillingUrl(direct))
        val router = direct.copy(compatibleType = ClientType.OPENROUTER, apiUrl = "https://openrouter.ai/api/v1")
        assertEquals("https://openrouter.ai/settings/credits", profileBillingUrl(router))
        assertEquals("https://openrouter.ai/settings/credits", profileBillingUrl(router.copy(compatibleType = ClientType.OPENAI)))
        for (url in listOf("http://api.openai.com/v1", "https://api.openai.com.attacker.example/v1", "https://user@api.openai.com/v1", "https://api.openai.com:8080/v1", "https://proxy.example/openai")) {
            assertNull(profileBillingUrl(direct.copy(apiUrl = url)))
        }
        assertNull(profileBillingUrl(router.copy(apiUrl = "https://proxy.example/openrouter")))
    }

    @Test fun deterministicFailuresUseRepairActionsWhileDnsStillUsesBoundedRetry() {
        assertEquals(ProfileRecoveryKind.REASONING, profileRecoveryKind("INCOMPATIBLE_CONFIGURATION", "REASONING_OFF_UNSUPPORTED: saved mode"))
        assertEquals(ProfileRecoveryKind.REASONING, profileRecoveryKind("UNAVAILABLE", "REASONING_CAPABILITY_UNVERIFIED"))
        assertEquals(ProfileRecoveryKind.BILLING, profileRecoveryKind("BILLING_UNAVAILABLE", "provider balance"))
        assertEquals(ProfileRecoveryKind.BILLING, profileRecoveryKind("SOURCE_PAYMENT_REQUIRED", "provider quota"))
        assertEquals(ProfileRecoveryKind.BILLING, profileRecoveryKind("INCOMPLETE", "BILLING_UNAVAILABLE"))
        assertEquals(ProfileRecoveryKind.SETTINGS, profileRecoveryKind("INCOMPLETE", "GATEWAY_REMOTE_SURFACE_NOT_ADMITTED"))
        assertEquals(ProfileRecoveryKind.CHECKPOINT, profileRecoveryKind("GATEWAY_OUTCOME_UNKNOWN", "Reconcile the original command"))
        assertEquals(ProfileRecoveryKind.SETTINGS, profileRecoveryKind("REQUEST_REJECTED", "invalid configuration"))
        assertEquals(ProfileRecoveryKind.SETTINGS, profileRecoveryKind("DISPATCH_POLICY_CHANGED", "selected profile tools changed"))
        assertEquals(ProfileRecoveryKind.NONE, profileRecoveryKind("DNS_FAILURE", "Unrelated quoted SOURCE_PAYMENT_REQUIRED and DISPATCH_POLICY_CHANGED codes"))
        assertEquals(ProfileRecoveryKind.NONE, profileRecoveryKind("DNS_FAILURE", "DNS could not resolve"))
        assertEquals(ProfileRecoveryKind.NONE, profileRecoveryKind("INCOMPLETE", "ordinary incomplete answer"))
    }

    @Test fun schemaCapacityFailureRequiresSettingsInsteadOfAnUnchangedOrModelRecheckRetry() {
        val event = GitHubToolContextBudgetException(2481, 1675, GitHubSchemaBudget(5632, 2485, 512, 256, 704)).providerFailure()
        val failure = ProfileFailureRecord.fromProvider(event.message, event.errorCode, event.failureDetails)
        val kind = profileRecoveryKind(failure.category, event.message)
        assertEquals("GITHUB_TOOL_CONTEXT_BUDGET", failure.category)
        assertFalse(failure.retryAllowed)
        assertEquals(ProfileRecoveryKind.SETTINGS, kind)
        assertFalse(kind.requiresModelRecheck)
        assertEquals(ProfileRecoveryKind.NONE, profileRecoveryKind("DNS_RESOLUTION_FAILED", "Connection failed; GITHUB_TOOL_CONTEXT_BUDGET is an unrelated quoted code"))
    }
}
