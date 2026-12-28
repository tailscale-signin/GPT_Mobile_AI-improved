package dev.chungjungsoo.gptmobile.data.openrouter

import dev.chungjungsoo.gptmobile.data.security.SecretVault
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscountedBatchArchiveTest {
    private class MemoryVault : SecretVault {
        val pages = mutableMapOf<String, ByteArray>()
        var failPage = false
        var corruptPage = false

        override suspend fun put(secretRef: String, secret: ByteArray) {
            require(secretRef.length <= 128 && secret.size <= 64 * 1024)
            if (failPage && '_' in secretRef) error("Disk full")
            pages[secretRef] = secret.copyOf()
        }

        override suspend fun read(secretRef: String): ByteArray? = pages[secretRef]?.copyOf()?.also {
            if (corruptPage && '_' in secretRef) it[0] = 0
        }

        override suspend fun delete(secretRef: String) {
            pages.remove(secretRef)
        }

        override suspend fun references() = pages.keys.toSet()
    }

    private val vault = MemoryVault()
    private val archive = DiscountedBatchArchive(vault)
    private val response = BatchStatusResponse(
        BatchMeta("batch-1", "completed", "/v1/chat/completions", "studio/model", 1234, 2, 1, 1),
        listOf(
            BatchResultEntry("row-3", error = """{"message":"failed"}"""),
            BatchResultEntry("row-1", response = """{"body":{"choices":[{"message":{"content":"answer"}}]}}""")
        )
    )

    private suspend fun track() = archive.track("owner", "batch-1", "studio/model:batch", setOf("row-1", "row-3"))

    @Test
    fun onlyAcknowledgedDiscountedJobsOnTheSameConnectionCanBeDeleted() = runBlocking {
        assertNull(archive.remoteDeleted("owner", "batch-1"))
        track()
        assertEquals(false, archive.remoteDeleted("owner", "batch-1"))
        for ((revision, id) in listOf("different" to "batch-1", "owner" to "external")) {
            assertNull(archive.finish(revision, id, { error("Untracked download") }) { error("Untracked delete") })
            assertTrue(archive.archived(revision).isEmpty())
        }
        assertTrue(runCatching { track() }.isFailure)
        assertTrue(runCatching { archive.track("owner", "..", "studio/model:batch", setOf("row-1")) }.isFailure)
        assertTrue(runCatching { archive.track("owner", "private", "studio/model", setOf("row-1")) }.isFailure)
    }

    @Test
    fun datedModelMustBeBoundToTheActualSubmissionReceiptBeforeCleanup() = runBlocking {
        val accepted = response.meta.copy(status = "validating", model = "studio/model-20261007")
        val ids = setOf("row-1", "row-3")
        val wrong = accepted.copy(id = "someone-else")
        assertTrue(runCatching { archive.track("owner", "batch-1", "studio/model:batch", ids, acknowledgement = wrong) }.isFailure)
        archive.track("owner", "batch-1", "studio/model:batch", ids, acknowledgement = accepted)
        val restarted = DiscountedBatchArchive(vault)
        var deletions = 0
        val other = response.copy(meta = response.meta.copy(model = "studio/other"))
        assertTrue(runCatching { restarted.finish("owner", "batch-1", { other }) { deletions++ } }.isFailure)
        assertEquals(0, deletions)
        val done = response.copy(meta = response.meta.copy(model = accepted.model))
        restarted.finish("owner", "batch-1", { done }) { deletions++ }
        assertEquals(1, deletions)
        assertEquals(done.exportJson(done.meta), restarted.savedExport("owner", "batch-1"))
    }

    @Test
    fun pendingCancelledAndPartialResultsNeverTriggerDeletion() = runBlocking {
        track()
        val rows = response.results!!
        val meta = response.meta
        val invalid = listOf(
            response.copy(meta = meta.copy(id = "foreign")),
            response.copy(meta = meta.copy(privateBatch = true)),
            response.copy(results = listOf(rows.first(), rows.last().copy(response = "{}"))),
            response.copy(meta = meta.copy(model = "wrong/model")),
            response.copy(meta = meta.copy(endpoint = "/v1/responses")),
            response.copy(meta = meta.copy(completedRequests = 2)),
            response.copy(results = null),
            response.copy(results = rows.drop(1)),
            response.copy(results = listOf(rows.first(), rows.last().copy(customId = "row-2"))),
            response.copy(results = listOf(rows.first(), rows.last().copy(customId = "row-3"))),
            response.copy(results = listOf(rows.first(), rows.last().copy(error = "\"error\"")))
        )
        var deletes = 0
        for (result in invalid) {
            assertTrue(runCatching { archive.finish("owner", "batch-1", { result }) { deletes++ } }.isFailure)
            assertNull(archive.savedExport("owner", "batch-1"))
        }
        for (status in listOf("in_progress", "finalizing", "cancelled")) {
            assertEquals(status, archive.finish("owner", "batch-1", { response.copy(meta = meta.copy(status = status)) }) { deletes++ }?.status)
        }
        assertNull(archive.finish("owner", "batch-1", { response }) { deletes++ })
        assertEquals(0, deletes)
        assertTrue(vault.pages.isEmpty())
    }

    @Test
    fun failedWriteOrReadBackLeavesTheRemoteCopyAlone() = runBlocking {
        track()
        var deletes = 0
        vault.failPage = true
        assertTrue(runCatching { archive.finish("owner", "batch-1", { response }) { deletes++ } }.isFailure)
        vault.failPage = false
        vault.corruptPage = true
        assertTrue(runCatching { archive.finish("owner", "batch-1", { response }) { deletes++ } }.isFailure)
        vault.corruptPage = false
        assertEquals(0, deletes)
        assertTrue(archive.archived("owner").isEmpty())
        archive.finish("owner", "batch-1", { response }) { deletes++ }
        assertEquals(1, deletes)
    }

    @Test
    fun restartHandlesLostDeleteAcknowledgementOnlyAfterVerifiedDownload() = runBlocking {
        for (absent in listOf(404, 410)) {
            val storage = MemoryVault()
            val original = DiscountedBatchArchive(storage)
            original.track("owner", "batch-1", "studio/model:batch", setOf("row-1", "row-3"))
            for (status in listOf(404, 410)) {
                val result = runCatching {
                    original.finish("owner", "batch-1", { throw BatchHttpException(status) }) { error("Deleted without results") }
                }
                assertEquals(status, (result.exceptionOrNull() as BatchHttpException).status)
                assertNull(original.savedExport("owner", "batch-1"))
            }
            val lost = runCatching {
                original.finish("owner", "batch-1", { response }) { throw java.io.IOException("Lost acknowledgement") }
            }
            assertTrue(lost.exceptionOrNull() is java.io.IOException)
            val restarted = DiscountedBatchArchive(storage)
            for (status in listOf(403, 429, 503)) {
                val failed = runCatching {
                    restarted.finish("owner", "batch-1", { error("Repeated download") }) { throw BatchHttpException(status) }
                }
                assertEquals(status, (failed.exceptionOrNull() as BatchHttpException).status)
                assertEquals(false, restarted.remoteDeleted("owner", "batch-1"))
                assertEquals(1, restarted.pending("owner").size)
            }
            val done = restarted.finish("owner", "batch-1", { error("Repeated download") }) { throw BatchHttpException(absent) }
            assertEquals("completed", done?.status)
            assertEquals(true, restarted.remoteDeleted("owner", "batch-1"))
            assertTrue(restarted.pending("owner").isEmpty())
            assertEquals(response.exportJson(response.meta), restarted.savedExport("owner", "batch-1"))
            restarted.finish("owner", "batch-1", { error("Repeated download") }) { error("Repeated delete") }
        }
    }

    @Test
    fun multiPageReadBackAndRestartResumeOnlyThePendingDelete() = runBlocking {
        track()
        val rows = response.results!!
        val large = response.copy(results = listOf(rows.first(), rows.last().copy(response = """{"text":"${"雪".repeat(60000)}"}""")))
        val expected = large.exportJson(large.meta)
        assertTrue(
            runCatching {
                archive.finish("owner", "batch-1", { large }) { error("Lost connection") }
            }.isFailure
        )
        val restarted = DiscountedBatchArchive(vault)
        assertEquals(expected, restarted.savedExport("owner", "batch-1"))
        assertNull(restarted.savedExport("different", "batch-1"))
        assertEquals(false, restarted.remoteDeleted("owner", "batch-1"))
        assertEquals(1, restarted.archived("owner").single().failedRequests)
        var deletes = 0
        vault.corruptPage = true
        assertTrue(runCatching { restarted.finish("owner", "batch-1", { error("Repeat download") }) { deletes++ } }.isFailure)
        vault.corruptPage = false
        repeat(2) {
            restarted.finish("owner", "batch-1", { error("Repeat download") }) { id ->
                assertEquals("batch-1", id)
                assertEquals(expected, restarted.savedExport("owner", id))
                deletes++
            }
        }
        assertEquals(1, deletes)
        assertEquals(true, restarted.remoteDeleted("owner", "batch-1"))
        restarted.forget("owner", "batch-1")
        assertNull(restarted.savedExport("owner", "batch-1"))
        assertTrue(vault.pages.isEmpty())
    }

    @Test
    fun restartSchedulesOnlyThisAccountsOutstandingJobsAndRetainsAlerts() = runBlocking {
        track()
        archive.track("owner", "batch-2", "studio/model:batch", setOf("row-1"), alerts = true)
        archive.track("other", "batch-3", "studio/model:batch", setOf("row-1"))
        val restarted = DiscountedBatchArchive(vault)
        assertTrue(restarted.hasSpace("owner", MAX_BATCH_JOBS - 2))
        assertFalse(restarted.hasSpace("owner", MAX_BATCH_JOBS - 1))
        assertEquals(setOf("batch-1" to false, "batch-2" to true), restarted.pending("owner").toSet())
        restarted.finish("owner", "batch-1", { response }) {}
        assertEquals(listOf("batch-2" to true), restarted.pending("owner"))
        restarted.forget("owner", "batch-1")
        assertTrue(restarted.hasSpace("owner", MAX_BATCH_JOBS - 1))
    }

    @Test
    fun simultaneousWorkerAndForegroundExportPerformOneDelete() = runBlocking {
        track()
        var downloads = 0
        var deletes = 0
        List(4) {
            async {
                archive.finish("owner", "batch-1", {
                    downloads++
                    response
                }) {
                    deletes++
                }
            }
        }.awaitAll()
        assertEquals(1, downloads)
        assertEquals(1, deletes)
        assertEquals(response.exportJson(response.meta), archive.savedExport("owner", "batch-1"))
    }
}
