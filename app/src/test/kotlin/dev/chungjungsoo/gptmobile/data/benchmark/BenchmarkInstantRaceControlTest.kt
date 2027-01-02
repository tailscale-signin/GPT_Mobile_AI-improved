package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkInstantRaceControlTest {
    private val url = "https://example.org/news"
    private val task = "Latest news in Toronto"
    private val record = "Source: $url\nOrion Example announced the result."
    private val answer = "Orion Example announced the result. [Source]($url)"

    @Test
    fun singleNeverOpensReaderAndDualUsesProductionRace() = runTest {
        val reports = mutableListOf<String>()
        var opens = 0
        fun writer() = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                delay(500)
                emit(ProviderEvent.TextDelta("writer", OutputLineage(OutputOrigin.MODEL_TEXT)))
                emit(ProviderEvent.Completed)
            }
        }
        fun reader() = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                delay(100)
                emit(ProviderEvent.TextDelta(answer, OutputLineage(OutputOrigin.MODEL_TEXT)))
                emit(ProviderEvent.Completed)
            }
        }
        val single = BenchmarkInstantRaceControl(BenchmarkInstantVariant.SINGLE, task, mapOf(url to record))
        val dual = BenchmarkInstantRaceControl(BenchmarkInstantVariant.DUAL, task, mapOf(url to record))
        for ((control, expected) in listOf(single to "writer", dual to answer)) {
            val session = control.session(
                writer(),
                {
                    opens++
                    reader()
                },
                reports::add
            )
            assertEquals(expected, session.streamRound(emptyList(), emptyList()).toList().filterIsInstance<ProviderEvent.TextDelta>().single().text)
        }
        assertEquals(1, opens)
        assertTrue(reports.any { it.startsWith("READER_FIRST_COMPLETE") })
        assertEquals(emptyList<String>(), single.raceTrace())
        val observed = requireNotNull(dual.raceTrace())
        assertTrue("READER_STARTED" in observed)
        assertTrue(observed.any { it.startsWith("READER_FIRST_COMPLETE") })
        assertTrue(observed.any { it.startsWith("FIRST_ANSWER_DELTA role=reader") })
    }

    @Test
    fun replayManifestQualifiesOnlyTheExactSerializedFixture() {
        val control = BenchmarkInstantRaceControl(BenchmarkInstantVariant.DUAL, task, mapOf(url to record))
        val manifest = control.fixtureDeliveryManifest()
        assertEquals("FIXTURE_REPLAY", manifest.sources.single().kind)
        assertTrue(manifest.sources.single().spanIdentityComplete)
        val valid = kotlinx.serialization.json.buildJsonObject {
            put("prompt", kotlinx.serialization.json.JsonPrimitive("$task\n$record"))
        }.toString()
        val missing = """{"prompt":"No source supplied"}"""
        assertEquals(kotlinx.serialization.json.JsonPrimitive(true), manifest.compare(valid)["serialized_evidence_complete"])
        assertEquals(kotlinx.serialization.json.JsonPrimitive(false), manifest.compare(missing)["serialized_evidence_complete"])
    }

    @Test
    fun missingSourceRecordAndUntrustedHistoryAreRejected() {
        val control = BenchmarkInstantRaceControl(BenchmarkInstantVariant.DUAL, task, mapOf(url to record))
        fun turn(text: String, current: Boolean) = ConversationTurn(MessageV2(id = 1, chatId = 1, content = text, platformType = null), null, current)
        val admitted = turn("$task\n$record", true)
        control.validate(listOf(admitted), "")
        assertTrue(runCatching { control.validate(listOf(turn(task, true)), "") }.isFailure)
        assertTrue(runCatching { control.validate(listOf(turn("Earlier message", false), admitted), "") }.isFailure)
        assertTrue(
            runCatching {
                BenchmarkInstantRaceControl(BenchmarkInstantVariant.DUAL, task, mapOf("https://user:secret@example.org" to "https://user:secret@example.org")).validate(listOf(admitted), "")
            }.isFailure
        )
    }
}
