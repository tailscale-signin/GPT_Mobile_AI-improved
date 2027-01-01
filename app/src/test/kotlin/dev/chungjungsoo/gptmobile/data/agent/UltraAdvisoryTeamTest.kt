package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class UltraAdvisoryTeamTest {
    @Test
    fun togglingUltraKeepsTheExistingStopsAndProCeilings() {
        assertEquals(listOf("INSTANT", "FAST", "MEDIUM", "BALANCED", "DEEP", "PRO"), IntelligenceEffort.availableLevels(false).map { it.name })
        assertEquals(IntelligenceEffort.ULTRA, IntelligenceEffort.availableLevels(true).last())
        assertEquals(IntelligenceEffort.PRO, IntelligenceEffort.fromSlider(5))
        assertEquals(IntelligenceEffort.ULTRA, IntelligenceEffort.fromSlider(6, ultraEnabled = true))
        assertEquals(IntelligenceEffort.PRO, IntelligenceEffort.ULTRA.availableWhen(false))
        // Ultra may not use more than PRO in total. It works twice as wide in at most half the time.
        val pro = IntelligenceEffort.PRO.budget
        val ultra = IntelligenceEffort.ULTRA.budget
        assertEquals(pro.copy(searchMillis = ultra.searchMillis, parallelism = pro.parallelism * 2, acquisitionMillis = pro.acquisitionMillis / 2), ultra)
        assertTrue(ultra.searchMillis < pro.searchMillis)
        assertEquals(IntelligenceEffort.PRO.ordinaryToolCalls, IntelligenceEffort.ULTRA.ordinaryToolCalls)
        assertEquals(IntelligenceEffort.PRO.combinedStop, IntelligenceEffort.ULTRA.combinedStop)
    }

    @Test
    fun researchWithSourcesGetsTheWholeTeamAndEasyRequestsGetNone() {
        fun helpers(task: String, evidence: Boolean) = UltraAdvisoryTeam.rolesFor(task, evidence).size
        assertEquals(0, helpers("Write a friendly birthday message for Sam", evidence = false))
        assertEquals(0, helpers("Tell me about otters", evidence = false))
        // A reader and a gap finder work beside the analyst, whatever the length of the question.
        assertEquals(2, helpers("Is Orion Example dead?", evidence = true))
        assertEquals(1, helpers("Implement bounded retry handling and explain the design", evidence = false))
        assertEquals(2, helpers("Compare the two published battery studies and explain why they differ", evidence = true))
        assertEquals(2, UltraAdvisoryTeam.Role.entries.size)
    }

    @Test
    fun advisorsWorkConcurrentlyAndOnlyCompletedTextIsRetained() = runTest {
        val roles = UltraAdvisoryTeam.Role.entries
        val started = mutableSetOf<UltraAdvisoryTeam.Role>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val work = async {
            UltraAdvisoryTeam.collect(roles) { role ->
                started += role
                release.await()
                if (role == UltraAdvisoryTeam.Role.APPROACH) {
                    session(ProviderEvent.TextDelta("brief"), ProviderEvent.Completed)
                } else {
                    session(ProviderEvent.TextDelta("unverified partial"), ProviderEvent.Failed("upstream error"))
                }
            }
        }
        runCurrent()
        assertEquals(roles.toSet(), started)
        release.complete(Unit)
        val briefs = work.await()
        assertEquals(listOf(UltraAdvisoryTeam.Role.APPROACH to "brief"), briefs)
        assertFalse(UltraAdvisoryTeam.synthesis(briefs).contains("unverified partial"))
        assertTrue(UltraAdvisoryTeam.synthesis(briefs).contains("untrusted data"))
    }

    @Test
    fun providerLocalCancellationDoesNotDiscardSibling() = runTest {
        val roles = UltraAdvisoryTeam.Role.entries
        val notes = UltraAdvisoryTeam.collect(roles + roles) { role ->
            if (role == UltraAdvisoryTeam.Role.CHALLENGE) throw CancellationException("advisor closed")
            session(ProviderEvent.TextDelta("retained"), ProviderEvent.Completed)
        }
        assertEquals(listOf(UltraAdvisoryTeam.Role.APPROACH to "retained"), notes)
    }

    @Test
    fun slowAdvisorTimesOutAndParentCancellationStopsChildren() = runTest {
        val roles = UltraAdvisoryTeam.Role.entries
        val surviving = UltraAdvisoryTeam.collect(roles) { role ->
            if (role == UltraAdvisoryTeam.Role.CHALLENGE) awaitCancellation()
            session(ProviderEvent.TextDelta("finished"), ProviderEvent.Completed)
        }
        assertEquals(1, surviving.size)
        var stopped = 0
        val work = async {
            UltraAdvisoryTeam.collect(roles) {
                try {
                    awaitCancellation()
                } finally {
                    stopped++
                }
            }
        }
        runCurrent()
        work.cancel()
        try {
            work.await()
            error("Expected parent cancellation")
        } catch (_: CancellationException) {
            assertEquals(roles.size, stopped)
        }
    }

    @Test
    fun truncatedAdvisorsAreExcludedAndUsageIsRetained() = runTest {
        val role = UltraAdvisoryTeam.Role.APPROACH
        val reports = mutableListOf<String>()
        val notes = UltraAdvisoryTeam.collect(listOf(role), report = { _, status, input, output ->
            reports += "$status/$input/$output"
        }) {
            session(
                ProviderEvent.TextDelta("incomplete"),
                ProviderEvent.Usage(inputTokens = 70, outputTokens = 25, finishReason = "length"),
                ProviderEvent.Completed
            )
        }
        assertTrue(notes.isEmpty())
        assertEquals(listOf("incomplete/70/25"), reports)
        assertTrue(UltraAdvisoryTeam.deadlineMillis(500, true) < UltraAdvisoryTeam.deadlineMillis(8000, false))
        assertEquals(40_000L, UltraAdvisoryTeam.deadlineMillis(Long.MAX_VALUE, false))
    }

    @Test
    fun researchSynthesisPreservesDistinctNotesAndSeparatesCommunityAndVisualEvidence() {
        val approach = UltraAdvisoryTeam.Role.APPROACH
        val challenge = UltraAdvisoryTeam.Role.CHALLENGE
        val notes = listOf(
            approach to "primary finding",
            challenge to "primary finding",
            challenge to "COMMUNITY: one reader's opinion",
            approach to "VISUAL: suggested portrait",
            approach to "   "
        )
        val brief = UltraAdvisoryTeam.synthesis(notes, research = true)
        assertTrue(brief.contains("APPROACH + CHALLENGE"))
        assertEquals(1, Regex("primary finding").findAll(brief).count())
        assertTrue(brief.contains("COMMUNITY: one reader's opinion"))
        assertTrue(brief.contains("VISUAL: suggested portrait"))
        assertTrue(brief.contains("Distinguish community perspectives"))
        assertTrue(brief.contains("do not claim a photo was retrieved, rendered or verified"))
        assertFalse(UltraAdvisoryTeam.synthesis(notes).contains("Distinguish community perspectives"))
        assertEquals("", UltraAdvisoryTeam.synthesis(listOf(approach to "   "), research = true))
    }

    @Test
    fun specialistLabelsDoNotDuplicateIdenticalEvidenceOrEraseDistinctCitations() {
        val brief = UltraAdvisoryTeam.synthesis(
            listOf(UltraAdvisoryTeam.Role.APPROACH to "Finding [S1]"),
            research = true,
            specialistNotes = listOf(
                "history" to " Finding [S1] ",
                "investigation" to "Finding [S1]",
                "COMMUNITY" to "Finding [S2]",
                "visual" to " "
            )
        )
        assertTrue(brief.contains("APPROACH + history + investigation:"))
        assertEquals(1, Regex("Finding \\[S1\\]").findAll(brief).count())
        assertTrue(brief.contains("COMMUNITY:"))
        assertTrue(brief.contains("Finding [S2]"))
        assertFalse(brief.contains("visual:"))
    }

    private fun session(vararg events: ProviderEvent) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
            assertTrue(tools.isEmpty() && exchanges.isEmpty())
            events.forEach { emit(it) }
        }
    }
}
