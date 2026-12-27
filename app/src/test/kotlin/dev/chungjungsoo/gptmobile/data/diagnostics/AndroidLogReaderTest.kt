package dev.chungjungsoo.gptmobile.data.diagnostics

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.time.LocalDateTime
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidLogReaderTest {
    private class FakeLogcat(private val input: InputStream) : Process() {
        val stopped = CountDownLatch(1)
        override fun getInputStream() = input
        override fun getOutputStream() = ByteArrayOutputStream()
        override fun getErrorStream() = ByteArrayInputStream(byteArrayOf())
        override fun destroy() = stopped.countDown()
        override fun waitFor() = 0
        override fun exitValue() = 0
    }

    // Simulates a buffered line returned even after destroy() and Job cancellation.
    private class DelayedLine(line: String) : ByteArrayInputStream("$line\n".toByteArray()) {
        val reading = CountDownLatch(1)
        val resume = CountDownLatch(1)
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            reading.countDown()
            check(resume.await(5, TimeUnit.SECONDS))
            return super.read(bytes, offset, length)
        }
    }

    @Test fun launchIsProcessScopedAndExcludesTheEntirePrivacyExitMillisecond() {
        val now = LocalDateTime.of(2026, 6, 21, 23, 59, 59, 999_999_999)
        assertEquals(listOf("logcat", "--pid=42", "-v", "brief", "-T", "06-22 00:00:00.000"), androidLogCommand(42, now))
    }

    @Test fun deniedReaderDoesNotRetryOrLeakExceptionTextAndExplicitRetryWorks() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val starts = AtomicInteger()
        val lines = ConcurrentLinkedQueue<String>()
        val reader = AndroidLogReader(scope, {
            if (starts.incrementAndGet() == 1) throw SecurityException("private message")
            FakeLogcat("available\n".byteInputStream())
        }, { true }) { _, line -> lines.add(line) }
        try {
            reader.update(null, paused = true)
            assertEquals(AndroidLogState.PAUSED_PRIVATE, reader.state.value)
            assertEquals(0, starts.get())
            reader.update(1, paused = false)
            withTimeout(5_000) { reader.state.first { it == AndroidLogState.UNAVAILABLE } }
            assertTrue(lines.isEmpty())
            assertEquals(1, starts.get())
            reader.update(null, paused = false)
            assertEquals(AndroidLogState.OFF, reader.state.value)
            reader.update(2, paused = false)
            withTimeout(5_000) { reader.state.first { it == AndroidLogState.ENDED } }
            assertEquals(listOf("available"), lines.toList())
        } finally {
            scope.cancel()
        }
    }

    @Test fun blockedReadCannotCrossPrivacyTrackingOrClearAndOldExitCannotEndTheNewReader() = runBlocking {
        for (transition in listOf("privacy", "off", "clear")) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val first = DelayedLine("old")
            val second = DelayedLine("current")
            val oldProcess = FakeLogcat(first)
            val epoch = AtomicLong(1)
            val starts = AtomicInteger()
            val lines = ConcurrentLinkedQueue<Pair<Long, String>>()
            val reader = AndroidLogReader(scope, {
                if (starts.incrementAndGet() == 1) oldProcess else FakeLogcat(second)
            }, { it == epoch.get() }) { owner, text -> lines.add(owner to text) }
            try {
                assertTrue(reader.update(1, paused = false))
                assertTrue(first.reading.await(5, TimeUnit.SECONDS))
                val oldJob = scope.coroutineContext.job.children.single()
                assertFalse(reader.update(1, paused = false))
                epoch.incrementAndGet()
                if (transition != "clear") {
                    reader.update(null, paused = transition == "privacy")
                    assertEquals(if (transition == "privacy") AndroidLogState.PAUSED_PRIVATE else AndroidLogState.OFF, reader.state.value)
                }
                assertTrue(reader.update(2, paused = false))
                assertTrue(second.reading.await(5, TimeUnit.SECONDS))
                assertTrue(oldProcess.stopped.await(5, TimeUnit.SECONDS))
                first.resume.countDown()
                withTimeout(5_000) { oldJob.join() }
                assertEquals(AndroidLogState.ACTIVE, reader.state.value)
                assertTrue(lines.isEmpty())
                second.resume.countDown()
                withTimeout(5_000) { reader.state.first { it == AndroidLogState.ENDED } }
                assertEquals(listOf(2L to "current"), lines.toList())
                assertEquals(2, starts.get())
            } finally {
                first.resume.countDown()
                second.resume.countDown()
                scope.cancel()
            }
        }
    }

    @Test fun staleLaunchFailureCannotReplaceNewReaderState() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val opening = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val starts = AtomicInteger()
        val second = DelayedLine("live")
        val reader = AndroidLogReader(scope, {
            if (starts.incrementAndGet() == 1) {
                opening.countDown()
                check(resume.await(5, TimeUnit.SECONDS))
                throw SecurityException()
            }
            FakeLogcat(second)
        }, { true }) { _, _ -> }
        try {
            reader.update(1, paused = false)
            assertTrue(opening.await(5, TimeUnit.SECONDS))
            assertEquals(AndroidLogState.STARTING, reader.state.value)
            val oldJob = scope.coroutineContext.job.children.single()
            reader.update(null, paused = true)
            reader.update(2, paused = false)
            assertTrue(second.reading.await(5, TimeUnit.SECONDS))
            resume.countDown()
            withTimeout(5_000) { oldJob.join() }
            assertEquals(AndroidLogState.ACTIVE, reader.state.value)
        } finally {
            second.resume.countDown()
            resume.countDown()
            scope.cancel()
        }
    }
}
