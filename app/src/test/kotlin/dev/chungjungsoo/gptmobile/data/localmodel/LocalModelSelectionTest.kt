package dev.chungjungsoo.gptmobile.data.localmodel

import dev.chungjungsoo.gptmobile.data.catalog.CatalogEntry
import dev.chungjungsoo.gptmobile.data.localruntime.LocalReadinessFailure
import dev.chungjungsoo.gptmobile.data.repository.FakeLocalModelRepository
import dev.chungjungsoo.gptmobile.data.repository.LocalModelRepository
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalModelSelectionTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test
    fun `missing download fails preflight without starting a download`() {
        val repo = FakeLocalModelRepository()
        for (accelerator in listOf("GPU", "CPU", "NPU")) {
            val error = assertThrows(LocalModelSelectionException::class.java) {
                runBlocking { repo.resolveLocalModelSelection("private-missing-model", accelerator) }
            }
            assertEquals(LocalModelSelectionException.Reason.MISSING_DOWNLOAD, error.reason)
            val wrapped = IllegalStateException("private wrapper details", error)
            val readiness = LocalReadinessFailure.from(wrapped)
            assertEquals(LocalReadinessFailure.MISSING_MODEL, readiness)
            assertEquals("This local model is not downloaded. Download it from Settings → Local Models, then retry.", readiness.userMessage(wrapped))
            assertFalse(readiness.userMessage(wrapped).contains("private"))
        }
        assertEquals(emptyList<String>(), repo.startDownloadCalls)
    }

    @Test
    fun `selection cancellation propagates without becoming a readiness rejection`() {
        val cancellation = CancellationException("fixture cancellation")
        val delegate = FakeLocalModelRepository()
        val repo = object : LocalModelRepository by delegate {
            override suspend fun resolveDownloadedPath(catalogEntryId: String): String? = throw cancellation
        }
        val propagated = assertThrows(CancellationException::class.java) {
            runBlocking { repo.resolveLocalModelSelection("missing", "GPU") }
        }
        assertEquals(cancellation.javaClass, propagated.javaClass)
        assertEquals(cancellation.message, propagated.message)
        // Coroutine stack-trace recovery can copy cancellation across withContext.
        val causes = generateSequence<Throwable>(propagated) { it.cause }.take(8).toList()
        assertTrue(causes.any { it === cancellation })
        assertTrue(causes.all { it is CancellationException })
        assertTrue(delegate.startDownloadCalls.isEmpty())
    }

    @Test
    fun `untyped local failure keeps generic guidance without exposing exception text`() {
        val error = IllegalStateException("private model path")
        val readiness = LocalReadinessFailure.from(error)
        assertEquals(LocalReadinessFailure.UNKNOWN, readiness)
        assertEquals("Local model readiness failed (UNKNOWN). Review the selected model and backend in Local AI before retrying.", readiness.userMessage(error))
        assertFalse(readiness.userMessage(error).contains("private"))
    }

    @Test
    fun `higher priority memory refusal keeps its own guidance`() {
        val selection = LocalModelSelectionException(LocalModelSelectionException.Reason.MISSING_DOWNLOAD)
        val error = IllegalStateException("MEMORY_ADMISSION_REJECTED private details", selection)
        val readiness = LocalReadinessFailure.from(error)
        assertEquals(LocalReadinessFailure.INSUFFICIENT_MEMORY, readiness)
        assertEquals("Local model readiness failed (INSUFFICIENT_MEMORY). Review the selected model and backend in Local AI before retrying.", readiness.userMessage(error))
    }

    @Test
    fun legacyImportedNpuModelCannotRunThroughGpuProfile() = runBlocking {
        val id = "local_legacy"
        val folder = temporaryFolder.newFolder(id, "local")
        val file = File(folder, "model.litertlm").apply { writeText("LITERTLM fixture") }
        LocalModelMetadata.save(
            folder,
            CatalogEntry(
                id = id,
                displayName = "gemma-4-E2B-it_qualcomm_sm8750",
                variantLabel = "LITERT_LM"
            )
        )
        val repo = FakeLocalModelRepository(downloadedPaths = mapOf(id to file.absolutePath))
        val error = assertThrows(LocalModelSelectionException::class.java) {
            runBlocking { repo.resolveLocalModelSelection(id, "GPU") }
        }
        assertEquals(LocalModelSelectionException.Reason.INCOMPATIBLE_ACCELERATOR, error.reason)
        val readiness = LocalReadinessFailure.from(error)
        assertEquals(LocalReadinessFailure.INCOMPATIBLE_MODEL, readiness)
        assertEquals("This download is an NPU package. Download its GPU / CPU edition in Local Models, or select NPU in this profile.", readiness.userMessage(error))
        assertTrue(error.message.orEmpty().contains("NPU package"))
        assertTrue(repo.startDownloadCalls.isEmpty())
        assertEquals(id, repo.resolveLocalModelSelection(id, "NPU").modelId)
    }

    @Test
    fun `legacy GPU profile resolves the installed GPU edition`() = runBlocking {
        val repo = FakeLocalModelRepository(downloadedPaths = mapOf("gemma" to "/models/gemma-sm8750.litertlm", "gemma-litert" to "/models/gemma-gpu.litertlm"))
        assertEquals("gemma-litert", repo.resolveLocalModelSelection("gemma", "GPU").modelId)
        assertEquals("gemma", repo.resolveLocalModelSelection("gemma", "NPU").modelId)
    }

    @Test
    fun `mislabelled GPU edition still rejects a compiled NPU package`() {
        val repo = FakeLocalModelRepository(downloadedPaths = mapOf("gemma-litert" to "/models/gemma-sm8750.litertlm"))
        val error = assertThrows(LocalModelSelectionException::class.java) {
            runBlocking { repo.resolveLocalModelSelection("gemma", "GPU") }
        }
        assertEquals(LocalReadinessFailure.INCOMPATIBLE_MODEL, LocalReadinessFailure.from(error))
        assertTrue(repo.startDownloadCalls.isEmpty())
    }
}
