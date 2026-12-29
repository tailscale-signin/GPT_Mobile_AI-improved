package dev.chungjungsoo.gptmobile.presentation.ui.setting

import java.io.File
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RetainedLogShareTest {
    @get:Rule val directory = TemporaryFolder()

    @Test fun selectedFormatStaysConsistentAndSharedFileRemainsReadable() = runBlocking {
        for (structured in listOf(false, true)) {
            var selection = structured
            val request = RetainedLogShare(selection) { 4L }
            val file = directory.newFile()
            selection = !selection
            val sent = request.share(
                export = {
                    assertEquals(structured, it)
                    file
                },
                uriFor = File::getName
            ) { name, mime ->
                assertEquals(file.name, name)
                assertEquals(if (structured) "application/x-ndjson" else "text/plain", mime)
            }
            assertTrue(sent)
            assertTrue(file.exists())
            assertEquals(!structured, selection)
        }
    }

    @Test fun privateOrStaleTapCannotAcquirePermissionWhenWorkStarts() = runBlocking {
        for (origin in listOf(null, 1L)) {
            var epoch = origin
            val request = RetainedLogShare(false) { epoch }
            epoch = 2L
            assertFalse(request.share({ error("export started") }, File::getName) { _, _ -> error("shared") })
        }
    }

    @Test fun revocationDuringExportDiscardsFileBeforeCreatingUri() = runBlocking {
        val file = directory.newFile()
        var epoch: Long? = 5L
        val request = RetainedLogShare(true) { epoch }
        val sent = request.share<String>(
            export = {
                epoch = null
                file
            },
            uriFor = { error("URI created") }
        ) { _, _ -> error("shared") }
        assertFalse(sent)
        assertFalse(file.exists())
    }

    @Test fun completedPrivacyOrTrackingRoundTripBeforeHandoffStillRevokesFile() = runBlocking {
        val file = directory.newFile()
        var epoch = 5L
        val request = RetainedLogShare(true) { epoch }
        val sent = request.share({ file }, {
            epoch += 2
            it.name
        }) { _, _ -> error("shared") }
        assertFalse(sent)
        assertFalse(file.exists())
    }

    @Test fun chooserFailureAndCancellationBothCleanUpUnsharedFiles() = runBlocking {
        val request = RetainedLogShare(true) { 4L }
        val denied = directory.newFile()
        val error = runCatching { request.share({ denied }, File::getName) { _, _ -> throw SecurityException() } }.exceptionOrNull()
        assertTrue(error is SecurityException)
        assertFalse(denied.exists())

        val cancelled = directory.newFile()
        val job = launch {
            request.share({
                currentCoroutineContext().cancel()
                cancelled
            }, File::getName) { _, _ -> error("shared after cancellation") }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertFalse(cancelled.exists())
    }
}
