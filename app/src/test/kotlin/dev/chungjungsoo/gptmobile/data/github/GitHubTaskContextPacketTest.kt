package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.context.TextTokenEstimate
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubTaskContextPacketTest {
    private val head = "a".repeat(40)
    private val blob = "b".repeat(40)
    private val path = "src/RuntimeQualification.kt"
    private val source = "fun qualifyRuntime() {\n" + (1..200).joinToString("\n") { "    check(runtime.sample($it).measuredLatency >= 0) // qualification evidence for candidate $it" } + "\n}"

    private suspend fun bundle(budget: Int, verbose: Boolean = false, load: suspend (String) -> GitHubContextSource? = { GitHubContextSource(it, blob, source) }, state: ((String) -> GitHubContextReadState?)? = null) =
        GitHubTaskContextBundle.build("owner/repo", head, "work", listOf(GitHubContextFile(path, blob)), "qualifyRuntime in $path", budgetBytes = budget, load = load, readState = state, verbose = verbose)

    @Test fun compactSourceWindowsUseTheBudgetBeforeDiagnosticMetadata() = runBlocking {
        val packet = bundle(12_000)
        val bytes = packet.toString().encodeToByteArray().size
        val sourceBytes = packet.getValue("coverage").jsonObject.getValue("selected_source_bytes").jsonPrimitive.int
        assertTrue("Useful source should receive at least 70% of the available 12KB when the selected definition is large", sourceBytes >= 8_400)
        assertTrue(bytes <= 12_000)
        assertFalse(packet.containsKey("test_paths"))
        assertFalse(packet.containsKey("source_read_progress"))
        assertEquals(JsonPrimitive("COMPACT"), packet["projection"])
        assertEquals(JsonPrimitive(true), packet["metadata_omitted"])
        assertEquals(JsonPrimitive(head), packet["source_sha"])
        assertEquals(JsonPrimitive(false), packet.getValue("coverage").jsonObject["exhaustive"])
    }

    @Test fun fittingAUnicodeWindowRetainsExactLinesHashesAndTruthfulTokenEstimates() = runBlocking {
        val unicode = "fun qualifyRuntime() {\n" + (1..160).joinToString("\n") { "    check(\"界🙂é$it\".length > 0) // qualification $it" } + "\n}"
        val packet = bundle(4096, load = { GitHubContextSource(it, blob, unicode) })
        val row = (packet.getValue("selected_ranges") as JsonArray).single().jsonObject
        val start = row.getValue("start_line").jsonPrimitive.int
        val end = row.getValue("end_line").jsonPrimitive.int
        val excerpt = row.getValue("excerpt").jsonPrimitive.content
        assertEquals(unicode.lines().subList(start - 1, end).joinToString("\n"), excerpt)
        assertEquals(JsonPrimitive(GitHubRepositoryStateStore.digest(excerpt)), row["content_sha256"])
        assertEquals(JsonPrimitive(blob), row["blob_sha"])
        assertTrue(packet.toString().encodeToByteArray().size <= 4096)
        assertEquals(JsonPrimitive(TextTokenEstimate.estimate(packet.toString())), packet["token_estimate"])
        assertEquals(JsonNull, packet["token_count"])
        assertEquals(JsonPrimitive("UTF8_BYTES_DIVIDED_BY_THREE"), packet["token_estimate_basis"])
    }

    @Test fun trimmedPacketCannotClaimCompleteDeliveredSelection() = runBlocking {
        val packet = bundle(4096)
        assertEquals(JsonPrimitive(true), packet["selection_truncated"])
        assertEquals(JsonPrimitive(false), packet["source_complete"])
        assertEquals(JsonPrimitive("DELIVERED_TASK_SELECTION"), packet["source_completeness_scope"])
    }

    @Test fun fullDetailRetainsDiagnosticsWithoutChangingSourceIdentity() = runBlocking {
        val full = bundle(24_000, verbose = true)
        assertEquals(JsonPrimitive("FULL"), full["projection"])
        assertEquals(JsonPrimitive(false), full["metadata_omitted"])
        assertTrue(full.containsKey("source_read_progress"))
        assertTrue(full.containsKey("limitations"))
        assertEquals(JsonPrimitive(head), full["source_sha"])
        assertTrue(full.toString().encodeToByteArray().size <= 24_000)
    }

    @Test fun aDeadlineReturnsALexicalRangePlanAndResumableHydrationWithoutInventingSource() = runBlocking {
        var attempted = 0
        val packet = bundle(4096, load = {
            attempted++
            null
        }, state = { GitHubContextReadState.PREPARATION_DEADLINE })
        assertEquals(1, attempted)
        assertEquals(JsonPrimitive("LEXICAL_PLAN_READY"), packet["source_readiness"])
        assertEquals(JsonPrimitive(true), packet["hydration_resumable"])
        assertEquals(JsonPrimitive(false), packet["automatic_retry"])
        val row = (packet.getValue("source_read_candidates") as JsonArray).single().jsonObject
        assertEquals(JsonPrimitive(path), row["path"])
        assertEquals(JsonPrimitive(blob), row["blob_sha"])
        assertEquals(JsonPrimitive(true), row["read_required"])
        assertEquals(JsonPrimitive(false), row["source_loaded"])
        assertEquals(JsonPrimitive(1), row["start_line"])
        assertEquals(JsonPrimitive(64), row["end_line"])
        assertTrue((packet.getValue("selected_ranges") as JsonArray).isEmpty())
    }

    @Test fun anInsufficientPacketAllowanceCannotFetchSourceOrRaiseItsOwnBudget() = runBlocking {
        val failure = runCatching { bundle(512, load = { error("No acquisition may precede byte admission") }) }.exceptionOrNull()
        assertTrue(failure is GitHubReadValidation)
        assertEquals("OUTPUT_LIMIT", (failure as GitHubReadValidation).code)
    }

    @Test fun hybridMetadataRankingCanDiscoverAnAuthorizedNonlexicalPathBeforeTheSourceCut() = runBlocking {
        val semanticPath = "src/Engine.kt"
        val files = (1..20).map { GitHubContextFile("src/Qualification$it.kt", "%040x".format(it)) } + GitHubContextFile(semanticPath, blob, documentation = "Scores measured runtime samples")
        val read = mutableListOf<String>()
        val packet = GitHubTaskContextBundle.build(
            "owner/repo",
            head,
            "work",
            files,
            "runtime qualification",
            variant = GitHubContextVariant.SEMANTIC,
            load = { name ->
                read += name
                val file = files.single { it.path == name }
                GitHubContextSource(name, file.blobSha, "fun qualification() = true")
            },
            candidateRanker = { _, candidates, _ ->
                assertEquals(files.map { it.path }.toSet(), candidates.map { it.path }.toSet())
                mapOf(semanticPath to 100.0, "src/Unauthorized.kt" to 200.0)
            }
        )
        assertEquals(semanticPath, read.first())
        assertEquals(JsonPrimitive(semanticPath), (packet.getValue("selected_ranges") as JsonArray).first().jsonObject["path"])
        assertFalse("src/Unauthorized.kt" in read)
        assertEquals(JsonPrimitive(true), packet["semantic_applied"])
        assertEquals(JsonPrimitive("BM25F_LOCAL_SUMMARY_EMBEDDINGS"), packet["ranking"])
        assertEquals(JsonPrimitive("BOUNDED_LOCAL_CANDIDATE_SUMMARIES_AND_SELECTED_SOURCE"), packet["semantic_scope"])
    }
}
