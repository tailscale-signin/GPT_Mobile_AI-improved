package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UltraPreviewTest {
    private val evidence = "[S1] https://news.example/a\nPage excerpt: Orion Example died on July 24, 2025 at age 71. Police closed the case in June 2026."
    private val summary = "Orion Example died on July 24, 2025 at age 71, several outlets report. Police closed their review of the case in June 2026."

    private fun session(vararg events: ProviderEvent) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
            assertTrue(tools.isEmpty() && exchanges.isEmpty())
            events.forEach { emit(it) }
        }
    }

    private suspend fun write(text: String, vararg end: ProviderEvent = arrayOf(ProviderEvent.Completed)) =
        UltraPreview.write(evidence) { session(ProviderEvent.TextDelta(text), *end) }

    @Test fun onlyACompleteSummaryWithFiguresFromTheEvidenceIsShown() = runTest {
        val shown = requireNotNull(write(summary))
        assertTrue(shown.startsWith("So far: ") && "July 24, 2025" in shown)
        assertNull(write(summary.replace("71", "72")))
        assertNull(write(summary + " See https://news.example/a"))
        assertNull(write(summary, ProviderEvent.Failed("upstream error")))
        assertNull(write(summary, ProviderEvent.ToolCall("call", "web_search", kotlinx.serialization.json.JsonObject(emptyMap())), ProviderEvent.Completed))
        assertNull(UltraPreview.write("") { error("Nothing to report on") })
        assertNull(UltraPreview.write(evidence) { error("route unavailable") })
        assertNull(
            UltraPreview.write(evidence) {
                object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> { awaitCancellation() }
                }
            }
        )
    }

    @Test fun theAnalystWorksBesideTheTeamAndCannotHoldTheWriterBack() = runTest {
        val order = mutableListOf<String>()
        val teamStarted = CompletableDeferred<Unit>()
        suspend fun run(preview: suspend () -> Unit): Long {
            order.clear()
            val started = testScheduler.currentTime
            UltraConcurrentSession(
                session(ProviderEvent.Failed("A brief is available")),
                "Is Orion Example dead?",
                { role, _ ->
                    teamStarted.complete(Unit)
                    object : AgentProviderSession {
                        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                            kotlinx.coroutines.delay(1_000)
                            emit(ProviderEvent.TextDelta(role.name))
                            emit(ProviderEvent.Completed)
                        }
                    }
                },
                {
                    order += "writer"
                    session(ProviderEvent.TextDelta("answer"), ProviderEvent.Completed)
                },
                roles = UltraAdvisoryTeam.Role.entries,
                preview = preview
            ).streamRound(emptyList(), emptyList()).toList()
            return testScheduler.currentTime - started
        }
        assertEquals(
            1_000L,
            run {
                teamStarted.await()
                order += "preview"
            }
        )
        assertEquals(listOf("preview", "writer"), order)
        assertEquals(1_000L + UltraConcurrentSession.PREVIEW_GRACE_MILLIS, run { awaitCancellation() })
        assertEquals(listOf("writer"), order)
        assertEquals(1_000L, run { error("route unavailable") })
        assertEquals(listOf("writer"), order)
    }
}
