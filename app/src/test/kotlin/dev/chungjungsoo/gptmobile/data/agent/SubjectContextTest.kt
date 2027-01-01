package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchEvidenceContract
import dev.chungjungsoo.gptmobile.data.repository.SearchAnswerGuidance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubjectContextTest {
    @Test fun sevenLevelsKeepTheirDepthAndToolLimitsAfterPolicyRestore() {
        val routes = mapOf(
            "Single" to IntelligenceExecutionOwner.ORDINARY,
            "GitHub" to IntelligenceExecutionOwner.GITHUB,
            "Embedded GitHub" to IntelligenceExecutionOwner.GITHUB,
            "Private" to IntelligenceExecutionOwner.ORDINARY,
            "Research" to IntelligenceExecutionOwner.RESEARCH,
            "Gateway" to IntelligenceExecutionOwner.GATEWAY,
            "Voice" to IntelligenceExecutionOwner.ORDINARY,
            "Multi" to IntelligenceExecutionOwner.ORDINARY,
            "Combined" to IntelligenceExecutionOwner.COMBINED
        )
        val task = "Is Orion Example dead?"
        for ((route, owner) in routes) {
            val voice = route == "Voice"
            val cap = if (route == "Private") 0 else 12
            val searchPrompts = mutableSetOf<String>()
            val guidance = IntelligenceEffort.orderedLevels.map { effort ->
                val policy = IntelligenceExecutionPolicy.accept(task, effort, owner, route, cap, 2048, 4, 1000)
                val restored = IntelligenceExecutionPolicy.restore(policy.receipt())
                assertEquals(policy.id, restored.id)
                assertEquals(owner, restored.owner)
                assertTrue(restored.effectiveToolCalls <= cap)
                val level = restored.effort
                val detail = ResponseDetail.forNewMessage(level, null, voice)
                val prompt = SubjectContext.writer(task, level, detail, voice)
                assertEquals(voice, "spoken reply" in prompt)
                val policyForSearch = AdaptiveWebSearch.forEffort(level, searchAllowed = cap > 0, answerDetail = detail)
                val contract = SearchEvidenceContract.resolve(task, policyForSearch, emptyList())
                val search = SearchAnswerGuidance.forTurn(contract, policyForSearch?.answerDetail)
                searchPrompts += search
                assertEquals(level.rank <= IntelligenceEffort.FAST.rank, "one to three sentences" in search)
                prompt.substringBefore(". Include only")
            }
            assertEquals(route, 7, searchPrompts.size)
            assertEquals(7, guidance.distinct().size)
            assertTrue(route, guidance.zipWithNext().all { (a, b) -> b.startsWith(a) })
        }
    }

    @Test fun outputContractsSurviveSearchAndAutomaticLengthDefaults() {
        for (effort in IntelligenceEffort.orderedLevels) {
            val detail = ResponseDetail.forEffort(effort)
            val policy = AdaptiveWebSearch.forEffort(effort, answerDetail = detail)
            fun search(task: String) = SearchAnswerGuidance.forTurn(SearchEvidenceContract.resolve(task, policy, emptyList()), detail)
            for (task in listOf("Answer in one sentence about tides", "Return only a JSON object about tides", "Is Orion Example dead? Yes or no only")) {
                assertEquals(task, "", SubjectContext.writer(task, effort, detail, false))
                assertEquals("", SubjectContext.instantPrecision(task, detail))
                val instructions = search(task)
                assertTrue(task, "Do not describe previews" in instructions)
                assertFalse(task, "paragraph" in instructions || "comprehensive" in instructions || "three sentences" in instructions)
            }
            assertFalse("three sentences" in search("Explain tides in detail"))
            assertTrue("three sentences" in search("Briefly explain tides"))
        }
    }

    @Test fun automaticVoiceRetryKeepsDepthWithoutChangingExplicitPreferences() {
        val task = "Explain the tides"
        for (effort in IntelligenceEffort.orderedLevels) {
            val fresh = SubjectContext.writer(task, effort, null, voice = true)
            val restored = SubjectContext.writer(task, effort, ResponseDetail.NORMAL, voice = true)
            assertEquals(effort.name, fresh, restored)
            assertTrue("voice limit" in restored)
            val short = SubjectContext.writer(task, effort, ResponseDetail.CONCISE, voice = true)
            assertTrue("concise" in short && "voice limit" in short)
            val contract = SearchEvidenceContract.resolve(task, AdaptiveWebSearch.forEffort(effort), emptyList())
            val neutral = SearchAnswerGuidance.forTurn(contract, ResponseDetail.NORMAL)
            val freshSearch = SearchAnswerGuidance.forTurn(contract, null)
            assertEquals(effort.name, "three sentences" in freshSearch, "three sentences" in neutral)
            assertEquals(effort.name, "comprehensive" in freshSearch, "comprehensive" in neutral)
        }
    }

    @Test fun explicitRequestsAndOverridesTakePriority() {
        for (level in IntelligenceEffort.orderedLevels) {
            assertEquals("", SubjectContext.writer("Briefly explain tides", level, null, false))
        }
        assertTrue("concise" in SubjectContext.writer("What causes tides?", IntelligenceEffort.ULTRA, ResponseDetail.CONCISE, false))
        assertTrue("detailed" in SubjectContext.writer("What causes tides?", IntelligenceEffort.INSTANT, ResponseDetail.DETAILED, false))
        assertEquals("", SubjectContext.instantPrecision("What causes tides?", ResponseDetail.DETAILED))
        assertTrue(SubjectContext.instantPrecision("What causes tides?", null).isNotEmpty())
        assertFalse(SubjectContext.needsNarration("Is Orion Example dead?"))
        assertTrue(SubjectContext.needsNarration("Compare studies and explain differences"))
        assertTrue(AdaptiveIntelligenceController.classify("What is the historical context?").analytical)
        assertTrue(UltraAdvisoryTeam.rolesFor("What is basalt?", true).isEmpty())
    }
}
