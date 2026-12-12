package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticExportGate
import dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkGate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubCompactPreparationAdmissionTest {
    private val path = "src/Parser.kt"
    private val blobSha = "b".repeat(40)
    private val source = "fun Parser() = 42\n"
    private val context = GitHubTaskSnapshot("account", "connection", "conversation", "task", "owner", "repo", "main", "a".repeat(40), "c".repeat(40))
    private val tree = buildJsonObject {
        put("truncated", false)
        put(
            "tree",
            JsonArray(
                listOf(
                    buildJsonObject {
                        put("path", path)
                        put("type", "blob")
                        put("mode", "100644")
                        put("sha", blobSha)
                        put("size", source.toByteArray().size)
                    }
                )
            )
        )
    }

    @Test fun exportWinsWhileAlreadyAuthorizedCompactMetadataIsPending() = runBlocking {
        val allowedBeforeMetadata = DiagnosticExportGate.preparationAllowed
        assertTrue(allowedBeforeMetadata)
        val metadataStarted = CompletableDeferred<Unit>()
        val metadataReady = CompletableDeferred<Unit>()
        var hydrated = 0
        val compact = async(start = CoroutineStart.UNDISPATCHED) {
            metadataStarted.complete(Unit)
            metadataReady.await()
            GitHubCompactTaskContext.prepare(context, tree, "Parser.kt") {
                if (allowedBeforeMetadata) {
                    hydrated++
                    blob()
                } else {
                    null
                }
            }
        }
        try {
            metadataStarted.await()
            DiagnosticExportGate.run {
                metadataReady.complete(Unit)
                val result = compact.await()
                assertEquals(0, hydrated)
                assertHintsOnly(result)
            }
        } finally {
            metadataReady.complete(Unit)
            compact.cancelAndJoin()
        }
        assertFalse(DiagnosticExportGate.isActive)
    }

    @Test fun normalHydrationUsesAHeapLeaseAndReleasesItAfterTheWindowIsBuilt() = runBlocking {
        var hydrated = 0
        val result = GitHubCompactTaskContext.prepare(context, tree, "Parser.kt") { sha ->
            assertEquals(blobSha, sha)
            assertTrue(JavaHeapWorkGate.activeOperations.contains("repository_preparation"))
            hydrated++
            blob()
        }
        assertEquals(1, hydrated)
        assertWindow(result)
        assertFalse(JavaHeapWorkGate.activeOperations.contains("repository_preparation"))
        DiagnosticExportGate.run { assertTrue(DiagnosticExportGate.isActive) }
    }

    @Test fun exportWaitsForAnAlreadyAdmittedCacheReadAndParsing() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val compact = async(start = CoroutineStart.UNDISPATCHED) {
            GitHubCompactTaskContext.prepare(context, tree, "Parser.kt") {
                entered.complete(Unit)
                release.await()
                blob()
            }
        }
        entered.await()
        var captured = false
        val export = async(start = CoroutineStart.UNDISPATCHED) {
            DiagnosticExportGate.run {
                assertFalse(JavaHeapWorkGate.activeOperations.contains("repository_preparation"))
                captured = true
            }
        }
        try {
            assertTrue(DiagnosticExportGate.isActive)
            assertFalse(captured)
            release.complete(Unit)
            assertWindow(compact.await())
            export.await()
            assertTrue(captured)
        } finally {
            release.complete(Unit)
            compact.cancelAndJoin()
            export.cancelAndJoin()
        }
    }

    @Test fun cancelledHydrationReleasesCapacityForTheWaitingCapture() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val compact = async(start = CoroutineStart.UNDISPATCHED) {
            GitHubCompactTaskContext.prepare(context, tree, "Parser.kt") {
                entered.complete(Unit)
                awaitCancellation()
            }
        }
        entered.await()
        var captured = false
        val export = async(start = CoroutineStart.UNDISPATCHED) { DiagnosticExportGate.run { captured = true } }
        try {
            assertFalse(captured)
            compact.cancelAndJoin()
            export.await()
            assertTrue(compact.isCancelled)
            assertTrue(captured)
            assertFalse(JavaHeapWorkGate.activeOperations.contains("repository_preparation"))
            DiagnosticExportGate.tryPreparation().use { assertNotNull(it) }
        } finally {
            compact.cancelAndJoin()
            export.cancelAndJoin()
        }
    }

    @Test fun occupiedCapacityKeepsHintsAndAnExistingCallerLeaseCanHydrate() = runBlocking {
        val held = mutableListOf<JavaHeapWorkGate.PreparationLease>()
        try {
            while (true) held += DiagnosticExportGate.tryPreparation() ?: break
            assertTrue(held.isNotEmpty())
            val hints = GitHubCompactTaskContext.prepare(context, tree, "Parser.kt") { error("Occupied heap capacity must not hydrate source") }
            assertHintsOnly(hints)
            val admitted = withTimeout(1000) {
                held.first().run { GitHubCompactTaskContext.prepare(context, tree, "Parser.kt") { blob() } }
            }
            assertWindow(admitted)
        } finally {
            held.forEach { it.close() }
        }
        DiagnosticExportGate.run { assertTrue(DiagnosticExportGate.isActive) }
    }

    private fun blob() = buildJsonObject {
        put("sha", blobSha)
        put("content", source)
    }

    private fun assertHintsOnly(result: JsonObject) {
        assertFalse(result.containsKey("source_window"))
        assertEquals(JsonArray(listOf(JsonPrimitive(path))), result["source_read_candidates"])
        assertEquals(JsonPrimitive(path), (result["next_read"] as JsonObject)["path"])
        assertEquals(JsonPrimitive(context.commitSha), result["source_sha"])
    }

    private fun assertWindow(result: JsonObject) {
        val window = result["source_window"] as JsonObject
        assertEquals(JsonPrimitive(path), window["path"])
        assertEquals(JsonPrimitive(blobSha), window["blob_sha"])
        assertEquals(JsonPrimitive(source.trimEnd()), window["excerpt"])
    }
}
