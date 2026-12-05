package dev.chungjungsoo.gptmobile.data.chat.search

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ConversationSearchInvalidationsTest {
    @Test fun indexBatchesAreCoalescedBeforeReadbackWhileOwnerChangesArriveImmediately() = runTest {
        val owners = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
        val progress = MutableStateFlow(0L)
        val reads = mutableListOf<Long>()
        backgroundScope.launch { conversationSearchInvalidations(owners, progress).collect { reads += testScheduler.currentTime } }
        runCurrent()
        repeat(30) {
            progress.value++
            advanceTimeBy(10)
        }
        runCurrent()
        assertTrue(reads.isEmpty())
        owners.emit(Unit)
        runCurrent()
        assertEquals(listOf(300L), reads)
        repeat(70) {
            progress.value++
            advanceTimeBy(10)
        }
        runCurrent()
        assertEquals(listOf(300L, 350L, 700L), reads)
        owners.emit(Unit)
        runCurrent()
        assertEquals(1000L, reads.last())
        advanceTimeBy(51)
        runCurrent()
        assertEquals(1050L, reads.last())
        assertEquals(5, reads.size)
    }
}
