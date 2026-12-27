package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.agent.provider.ProviderRouteCapacity
import dev.chungjungsoo.gptmobile.data.context.TokenBudgetSettings
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompiledResearchEnvelopeTest {
    private val route = PlatformV2(uid = "worker", name = "Gateway", compatibleType = ClientType.LLAMA, apiUrl = "http://127.0.0.1:8080/v1", model = "compact-instruct")
    private val task = "Compare the supplied evidence. Do not infer causality or send private attachments to cloud profiles."
    private fun observed(tokens: Int) = ResearchContextCapacity(route.uid, route.model, ProviderRouteCapacity.key(route), "capability-7", tokens, 1000)
    private fun compile(prompt: String = task, settings: TokenBudgetSettings = TokenBudgetSettings(), observation: ResearchContextCapacity? = null) = ResearchProviderBudget.compile(route, ResearchModelStage.EXTRACT, prompt, 512, settings, observation)

    @Test fun unknownCapacityIsBoundedPolicyAndDoesNotBecomeAnObservation() {
        val envelope = compile()
        assertEquals(4096, envelope.effectiveContextTokens)
        assertEquals(ResearchContextSource.CONSERVATIVE_POLICY, envelope.capacitySource)
        assertNull(envelope.observedContextTokens)
        assertEquals(ResearchTokenCountSource.CONSERVATIVE_ESTIMATE, envelope.tokenCountSource)
        assertEquals(0, envelope.toolCatalogTokens)
        assertEquals(0, envelope.toolResultReserveTokens)
        assertTrue(envelope.fits)
        assertEquals(task, envelope.prompt)
    }

    @Test fun verifiedSelectedRouteDoesNotInheritTheSmallerHelpersCapacity() {
        val helper = route.copy(uid = "helper", model = "tiny")
        val settings = TokenBudgetSettings(profileContextCeilings = mapOf(helper.uid to 4096))
        val selected = compile(settings = settings, observation = observed(32768))
        val helperBudget = ResearchProviderBudget.request(helper, 512, settings)
        assertEquals(32768, selected.effectiveContextTokens)
        assertEquals(ResearchContextSource.VERIFIED_ROUTE, selected.capacitySource)
        assertTrue(helperBudget.inputTokens < selected.effectiveContextTokens)
    }

    @Test fun completeEnvelopeFitsOrDeclinesWithoutClippingTheTask() {
        assertTrue(compile().fits)
        assertTrue(runCatching { compile("Original negative instruction. " + "evidence ".repeat(5000)) }.exceptionOrNull()?.message.orEmpty().contains("RESEARCH_CONTEXT_ALLOWANCE"))
        assertEquals(task, compile().prompt)
    }

    @Test fun dispatchMustMatchAllAdmittedMessagesOutputRouteAndCapabilities() {
        val envelope = compile(observation = observed(8192))
        envelope.validateDispatch(route, envelope.systemPrompt, envelope.prompt, envelope.outputTokens, "capability-7")
        assertTrue(runCatching { envelope.validateDispatch(route, "changed", envelope.prompt, envelope.outputTokens) }.isFailure)
        assertTrue(runCatching { envelope.validateDispatch(route, envelope.systemPrompt, envelope.prompt + " appended", envelope.outputTokens) }.isFailure)
        assertTrue(runCatching { envelope.validateDispatch(route, envelope.systemPrompt, envelope.prompt, envelope.outputTokens + 1) }.isFailure)
        assertTrue(runCatching { envelope.validateDispatch(route.copy(model = "other"), envelope.systemPrompt, envelope.prompt, envelope.outputTokens) }.isFailure)
        assertTrue(runCatching { envelope.validateDispatch(route, envelope.systemPrompt, envelope.prompt, envelope.outputTokens, "capability-8") }.isFailure)
    }

    @Test fun observationForDifferentRouteIsRejectedBeforePacketCompilation() {
        assertTrue(runCatching { compile(observation = observed(32768).copy(routeKey = "another-route")) }.isFailure)
    }

    @Test fun exactTokenMeasurementRequiresTokenizerIdentityAndKeepsSeparateEvidenceSource() {
        assertTrue(runCatching { ResearchProviderBudget.compile(route, ResearchModelStage.PLAN, task, 512, TokenBudgetSettings(), exactInputTokens = 100) }.isFailure)
        val exact = ResearchProviderBudget.compile(route, ResearchModelStage.PLAN, task, 512, TokenBudgetSettings(), exactInputTokens = 100, tokenizerRevision = "tokenizer-sha")
        assertEquals(100, exact.inputTokens)
        assertEquals(ResearchTokenCountSource.EXACT_TOKENIZER, exact.tokenCountSource)
        assertFalse(exact.digest == compile().digest)
    }

    @Test fun outputAndConfiguredContextRemainHardCapsDespiteLargerObservedRoute() {
        val envelope = compile(settings = TokenBudgetSettings(contextTokens = 2048, outputTokens = 256), observation = observed(32768))
        assertEquals(2048, envelope.effectiveContextTokens)
        assertEquals(256, envelope.outputTokens)
        assertEquals(32768, envelope.observedContextTokens)
        assertEquals(ResearchContextSource.DECLARED, envelope.capacitySource)
    }

    @Test fun reportEnvelopeUsesGroundedProseInstructionWithSameRouteAndFiniteReserve() {
        val report = ResearchProviderBudget.compileReport(route, task, 512, TokenBudgetSettings())
        assertEquals(ResearchModelStage.REPORT, report.stage)
        assertTrue(report.systemPrompt.contains("readable prose"))
        assertTrue(report.systemPrompt.contains("supplied source IDs"))
        assertFalse(report.systemPrompt.contains("Return only the JSON"))
        assertEquals(0, report.toolCatalogTokens)
        report.validateDispatch(route, ResearchProviderBudget.reportSystemPrompt(report.outputTokens), task, report.outputTokens)
    }

    @Test fun diagnosticReceiptNeverContainsPromptOrRawRouteAndDigestCoversReserves() {
        val original = compile()
        val receipt = original.diagnosticReceipt().toString()
        assertFalse(receipt.contains(task))
        assertFalse(receipt.contains(route.apiUrl))
        assertFalse(receipt.contains(original.systemPrompt))
        assertTrue(original.digest != original.copy(wrapperTokens = original.wrapperTokens + 1).digest)
        assertTrue(original.digest != original.copy(toolResultReserveTokens = 512).digest)
    }

    @Test fun reportRepairCanUseSpareOutputRoomWithoutExceedingTheSelectedRoute() {
        val settings = TokenBudgetSettings(contextTokens = 4096)
        val allowance = ResearchProviderBudget.request(route, 2048, settings, report = true)
        val prompt = "界".repeat(allowance.inputTokens + 97)
        val report = ResearchProviderBudget.compileReport(route, prompt, 2048, settings)
        assertEquals(2048 - 97, report.outputTokens)
        assertEquals(prompt, report.prompt)
        assertTrue(report.fits)
        assertEquals(4096L, report.totalReservedTokens)
    }

    @Test fun impossibleReportNeverBypassesReasoningOrSafetyReserves() {
        val settings = TokenBudgetSettings(contextTokens = 4096)
        val reasoning = route.copy(reasoning = true)
        val allowance = ResearchProviderBudget.request(reasoning, 2048, settings, report = true)
        val prompt = "界".repeat(allowance.inputTokens + 1)
        val failed = runCatching { ResearchProviderBudget.compileReport(reasoning, prompt, 2048, settings) }.exceptionOrNull()
        assertTrue(failed?.message.orEmpty().contains("RESEARCH_CONTEXT_ALLOWANCE"))
    }
}
