package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceLatencyEstimate
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceLatencyForecast
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RunProgressFramesTest {
    private data class Run(val count: Int, val state: String = "working")

    private fun tick(count: Int, state: String = "working", id: String = "run") = mapOf(id to Run(count, state))

    @Test
    fun sustainedProgressRendersAtMostTenTimedFramesPerSecondWithoutStarvingTheLastUpdate() = runTest {
        val frames = flow {
            repeat(1000) {
                emit(tick(it))
                delay(1)
            }
            delay(500)
        }.renderRunProgress { a, b -> a.state == b.state }.toList()
        assertEquals(11, frames.size)
        assertEquals(tick(0), frames.first())
        assertEquals(tick(999), frames.last())
        frames.zipWithNext().forEach { (a, b) ->
            assertTrue(b.getValue("run").count - a.getValue("run").count in 98..101)
        }
    }

    @Test
    fun startRecoveryReplacementAndStopSupersedePendingFramesImmediately() = runTest {
        val frames = mutableListOf<Map<String, Run>>()
        val task = launch {
            flow {
                emit(emptyMap())
                emit(tick(0))
                emit(tick(1))
                emit(tick(2, "recovering"))
                emit(tick(3, "recovering"))
                emit(tick(4, "recovering", "replacement"))
                emit(tick(5, "recovering", "replacement"))
                emit(emptyMap())
                delay(1000)
            }.renderRunProgress { a, b -> a.state == b.state }.toList(frames)
        }
        runCurrent()
        assertEquals(listOf(emptyMap(), tick(0), tick(2, "recovering"), tick(4, "recovering", "replacement"), emptyMap()), frames)
        task.join()
        assertEquals(5, frames.size)
    }

    @Test
    fun aPhaseChangeOnAnyRunFlushesTheWholeCurrentSnapshot() = runTest {
        val initial = tick(0) + tick(1, id = "second")
        val changed = tick(2) + tick(3, "waiting", "second")
        val frames = flowOf(initial, initial + tick(2), changed, changed + tick(4))
            .renderRunProgress { a, b -> a.state == b.state }.toList()
        assertEquals(listOf(initial, changed, changed + tick(4)), frames)
    }

    @Test
    fun returningToTheRenderedValueDiscardsAnObsoletePendingCounter() = runTest {
        val frames = flowOf(tick(4), tick(5), tick(4)).renderRunProgress { _, _ -> true }.toList()
        assertEquals(listOf(tick(4)), frames)
    }

    @Test
    fun intelligenceEstimatePublishesInvalidationBeforeStoppingWithoutAnotherProgressEvent() = runTest {
        var qualified = true
        val forecast = IntelligenceLatencyForecast(IntelligenceLatencyEstimate(2000L, 4000L, 5)) { qualified }
        val frames = mutableListOf<Long?>()
        val task = launch {
            observeIntelligenceEstimate(forecast, { testScheduler.currentTime }) { frames += it }
        }
        runCurrent()
        assertEquals(listOf(0L), frames)
        advanceTimeBy(1000L)
        runCurrent()
        assertEquals(listOf(0L, 1000L), frames)
        qualified = false
        advanceTimeBy(1000L)
        runCurrent()
        assertEquals(listOf(0L, 1000L, null), frames)
        assertTrue(task.isCompleted)

        val alreadyInvalid = mutableListOf<Long?>()
        observeIntelligenceEstimate(forecast, { error("Invalid estimate must not read elapsed time") }) { alreadyInvalid += it }
        assertEquals(listOf<Long?>(null), alreadyInvalid)
    }

    @Test
    fun cancellationClearsPendingWorkAndClosesUpstream() = runTest {
        var closed = false
        val frames = mutableListOf<Map<String, Run>>()
        val task = launch {
            flow {
                try {
                    emit(tick(0))
                    emit(tick(1))
                    awaitCancellation()
                } finally {
                    closed = true
                }
            }.renderRunProgress { _, _ -> true }.toList(frames)
        }
        runCurrent()
        task.cancelAndJoin()
        advanceTimeBy(200)
        assertTrue(closed)
        assertEquals(listOf(tick(0)), frames)
    }

    @Test
    fun upstreamFailureDoesNotDeliverStaleProgressAfterTheFailure() = runTest {
        val frames = mutableListOf<Map<String, Run>>()
        val error = runCatching {
            flow {
                emit(tick(0))
                emit(tick(1))
                delay(10)
                error("disconnected")
            }.renderRunProgress { _, _ -> true }.toList(frames)
        }.exceptionOrNull()
        assertEquals("disconnected", error?.message)
        assertEquals(listOf(tick(0)), frames)
    }
}
