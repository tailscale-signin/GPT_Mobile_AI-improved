package dev.chungjungsoo.gptmobile.data.agent

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class DurableTransitionJournalTest {
    private val origin = DurableTransitionJournal.Position(0, "a".repeat(64))
    private fun <T> journal(block: (File, DurableTransitionJournal) -> T): T {
        val directory = Files.createTempDirectory("durable-transitions").toFile()
        return try {
            val file = File(directory, "journal")
            val journal = DurableTransitionJournal(file)
            journal.initialize(origin)
            block(file, journal)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun reconstructsDurableFramesAndAcceptsSnapshotPublishedBeforeRotation() = journal { file, journal ->
        val first = journal.append(origin, "claimed original mutation")
        val second = journal.append(first, "saved exact result")
        val accepted = mutableListOf<String>()
        assertEquals(second, DurableTransitionJournal(file).replay(origin, accepted::add).position)
        assertEquals(listOf("claimed original mutation", "saved exact result"), accepted)
        accepted.clear()
        assertEquals(second, DurableTransitionJournal(file).replay(second, accepted::add).position)
        assertTrue(accepted.isEmpty())
        journal.reset()
        assertEquals(second, DurableTransitionJournal(file).replay(second, accepted::add).position)
        val third = journal.append(second, "delivered exact result")
        assertEquals(third, DurableTransitionJournal(file).replay(second, accepted::add).position)
        assertEquals(listOf("delivered exact result"), accepted)
    }

    @Test fun tornFrameAndLossOfACompleteCommittedTailBothRequireReconciliation() = journal { file, journal ->
        val first = journal.append(origin, "dispatch started")
        val prefix = file.readBytes()
        journal.append(first, "result saved")
        val complete = file.readBytes()
        file.writeBytes(complete.dropLast(1).toByteArray())
        assertTrue(runCatching { DurableTransitionJournal(file).replay(origin) {} }.isFailure)
        file.writeBytes(prefix)
        assertTrue(runCatching { DurableTransitionJournal(file).replay(origin) {} }.exceptionOrNull()?.message.orEmpty().contains("lost a committed outcome"))
        file.writeBytes(byteArrayOf())
        assertTrue(runCatching { DurableTransitionJournal(file).replay(origin) {} }.isFailure)
        file.delete()
        assertTrue(runCatching { DurableTransitionJournal(file).replay(origin) {} }.isFailure)
    }

    @Test fun changedFrameOrHeadNeverBecomesDispatchPermission() = journal { file, journal ->
        journal.append(origin, "do not repeat")
        val original = file.readBytes()
        RandomAccessFile(file, "rw").use {
            it.seek(80)
            it.writeByte(7)
        }
        assertTrue(runCatching { DurableTransitionJournal(file).replay(origin) {} }.isFailure)
        file.writeBytes(original)
        val head = File(file.path + ".head")
        val changed = head.readBytes().also { it[12] = (it[12].toInt() xor 1).toByte() }
        head.writeBytes(changed)
        assertTrue(runCatching { DurableTransitionJournal(file).replay(origin) {} }.isFailure)
    }

    @Test fun durableTailMaySafelyLeadTheHeadAfterInterruptedReceiptPublication() = journal { file, journal ->
        val first = journal.append(origin, "dispatch started")
        val head = File(file.path + ".head")
        val oldHead = head.readBytes()
        val second = journal.append(first, "result saved")
        head.writeBytes(oldHead)
        val accepted = mutableListOf<String>()
        assertEquals(second, DurableTransitionJournal(file).replay(origin, accepted::add).position)
        assertEquals(listOf("dispatch started", "result saved"), accepted)
    }

    @Test fun initializationCannotOverwriteACommittedHeadAfterRotation() = journal { file, journal ->
        val claimed = journal.append(origin, "dispatch started")
        val head = File(file.path + ".head")
        val retainedHead = head.readBytes()
        journal.reset()
        assertEquals(0L, file.length())
        assertTrue(DurableTransitionJournal(file).hasRetainedState())
        assertTrue(runCatching { DurableTransitionJournal(file).initialize(origin) }.isFailure)
        assertTrue(retainedHead.contentEquals(head.readBytes()))
        assertEquals(claimed, DurableTransitionJournal(file).replay(claimed) { error("Rotation has no new transition") }.position)
    }
}
