package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.openrouter.BatchModeModel
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchPreparationTest {
    @Test
    fun cleanupKeepsTheFirstOccurrenceAndPreservesUnlinkedRows() {
        val text = "  Edge\n\nSky\nEdge\nSky"
        val refs = mapOf("row-1" to "A", "row-3" to "B", "row-4" to "C", "row-5" to "D")
        val merged = mapOf("row-1" to "A", "row-2" to "B", "row-3" to "C")
        assertEquals(merged, cleanedBatchSources(text, cleanBatch(text, true), refs))
        assertEquals(merged + ("row-4" to "D"), cleanedBatchSources(text, cleanBatch(text, false), refs))
        assertEquals(mapOf("row-2" to "C", "row-4" to "D"), cleanedBatchSources(text, groupBatch(text), refs - "row-1" - "row-3"))
        assertTrue(cleanedBatchSources("Sky\nSky", "Sky", mapOf("row-2" to "D")).isEmpty())
    }

    @Test
    fun cancelledImportDuplicateRowsAndRetriesPreserveSeparateReportReferences() {
        for (level in IntelligenceEffort.entries.take(6)) {
            val prompt = "Compare UV seams"
            val original = BatchPreset("First", "$prompt\n", null, level, rowSources = mapOf("row-1" to "Report A · v2"))
            val incoming = PendingBatchDraft(prompt, null, level.ordinal, rowSources = mapOf("row-1" to "Report B · v5"))
            val merged = incoming.appendTo(original)
            // Building the preview, then dismissing it, must never mutate the current draft.
            assertEquals(mapOf("row-1" to "Report A · v2"), original.rowSources)
            assertEquals(mapOf("row-1" to "Report B · v5"), incoming.rowSources)
            assertEquals("$prompt\n$prompt", merged.text)
            assertEquals(mapOf("row-1" to "Report A · v2", "row-2" to "Report B · v5"), merged.rowSources)
            assertEquals(merged.rowSources, incoming.appendTo(original.copy(text = prompt)).rowSources)
            val retried = listOf(BatchOutput("row-2", "Rejected", true, source = merged.rowSources["row-2"]))
            assertEquals(incoming.rowSources, retryBatchReferences(retried))
            assertEquals(mapOf("row-2" to "Report B · v5"), retryBatchReferences(listOf(retried.single().copy(source = null)) + retried))
        }
    }

    @Test fun sixEffortsChangePreparationAndResultReviewWithoutGeneratingExtraRows() {
        val text = "Name a temple\nName a temple\n NAME a Temple!\nUse previous answer\nRate {subject}\nFix"
        val plans = mutableSetOf<String>()
        val summaries = mutableSetOf<String>()
        assertEquals(6, IntelligenceEffort.entries.take(6).size)
        IntelligenceEffort.entries.take(6).forEachIndexed { i, effort ->
            assertEquals(effort, batchEffort(i))
            val checks = checkBatch(text, i)
            assertEquals(6, checks.count)
            assertEquals(listOf(2), checks.duplicates)
            assertEquals(i >= 1, checks.similar == listOf(3))
            assertEquals(i >= 2, checks.example == "name")
            assertEquals(listOf(4), checks.dependent)
            assertEquals(listOf(5), checks.placeholders)
            assertEquals(i >= 5, checks.unclear == listOf(6))
            val plan = requireNotNull(batchPlannerRequest("Compare caves\r\nand trees", 8, i))
            assertEquals(1, plan.lines().size)
            assertTrue(plan.contains("exactly 8 independent prompts"))
            assertTrue(plan.contains("Compare caves and trees"))
            assertEquals(effort.isProOrUltra, plan.contains("acceptance criteria"))
            plans.add(plan)
            summaries.add(batchResultInsights(text.lines(), i))
        }
        assertEquals(6, plans.size)
        assertEquals(6, summaries.size)
        assertNull(batchPlannerRequest("empty", 0, 1))
        assertNull(batchPlannerRequest("  ", 3, 4))
        assertNull(batchPlannerRequest("oversize", 101, 2))
    }

    @Test fun everyLevelFlagsCommonErrorsAndKeepsPhysicalNumbersWhenBlankRowsArePresent() {
        val text = "A full prompt\n\nA full prompt\nUse previous result\nReview {{material}}\n" + "x".repeat(8193)
        for (level in 0..5) {
            val checks = checkBatch(text, level)
            assertEquals(5, checks.count)
            assertNull(checks.issueAt(1))
            assertNull(checks.issueAt(2))
            assertEquals("Duplicate", checks.issueAt(3))
            assertEquals("Needs context", checks.issueAt(4))
            assertEquals("Missing value", checks.issueAt(5))
            assertEquals("Check length", checks.issueAt(6))
        }
    }

    @Test fun groupRelatedSubjectsEvenWhenTheirInstructionsDiffer() {
        val input = "Check brick seams\nReview puddle normals\nInspect brick colour\nCompare puddle depth"
        assertEquals("Check brick seams\nInspect brick colour\nReview puddle normals\nCompare puddle depth", groupBatch(input))
        assertEquals(2, checkBatch(input, 2).groups)
    }

    @Test fun localAnswerChecksAreCumulativeAndNeverTurnWarningsIntoRetries() {
        val rows = listOf(
            "The driveway contains a yellow bollard.",
            "The driveway contains a yellow bollard.",
            "Review {subject}.",
            "One line",
            "The coast is clear.",
            "The wall is reflective.",
            "The wall is not reflective."
        ).mapIndexed { i, text -> BatchOutput("row-$i", text, false) }
        val prompts = mapOf(
            "row-0" to "Describe the driveway",
            "row-1" to "Describe the yellow bollard",
            "row-3" to "Return exactly 2 lines",
            "row-4" to "Review brick seams"
        )
        for (level in 0..5) {
            val review = reviewBatchAnswers(rows, prompts, level)
            assertEquals(level >= 1, review[1].advice?.contains("Same answer") == true)
            assertEquals(level >= 2, review[2].advice?.contains("placeholder") == true)
            assertEquals(level >= 3, review[3].advice?.contains("Expected 2 lines") == true)
            assertEquals(level >= 4, review[4].advice?.contains("coverage") == true)
            assertEquals(level >= 5, review[5].advice?.contains("conflict with row-6") == true)
            assertEquals(level >= 5, review[6].advice?.contains("conflict with row-5") == true)
            assertNull(failedBatchDraft(review, prompts))
            assertEquals(rows.map { it.text }, review.map { it.text })
        }
    }

    @Test fun requestedJsonValidityIsCheckedWithoutRewritingTheResponse() {
        val prompts = mapOf("row-1" to "Return valid JSON", "row-2" to "JSON only")
        val rows = listOf(BatchOutput("row-1", "{\"a\":1}", false), BatchOutput("row-2", "{broken", false))
        val review = reviewBatchAnswers(rows, prompts, 3)
        assertTrue(review[0].ready)
        assertFalse(review[1].ready)
        assertTrue(review[1].advice.orEmpty().contains("JSON"))
        assertEquals("{broken", review[1].text)
    }

    @Test fun fuzzyAndCaseVariantsAreNeverDeletedAndGroupingPreservesOccurrences() {
        val first = "Write a title for the red wagon"
        val second = "Write a title for the blue wagon"
        val text = "$first\nScore it\n$second\n$first"
        assertEquals(listOf(3), checkBatch(text, 1).similar)
        assertEquals("$first\nScore it\n$second", cleanBatch(text, true))
        assertEquals("$first\n$second\n$first\nScore it", groupBatch(text))
        assertEquals("ABC\nabc", cleanBatch("ABC\nabc\nABC", true))
        assertEquals("a\nb", cleanBatch("   a\n\n b ", false))
    }

    @Test fun templateExpansionIsLiteralBoundedAndAllOrNothing() {
        assertEquals("Name basalt\nName gneiss", expandBatchTemplate("Name", "basalt\n \ngneiss"))
        assertEquals("été / été", expandBatchTemplate("{subject} / {subject}", "été"))
        assertNull(expandBatchTemplate("x\ny", "z"))
        assertNull(expandBatchTemplate("Design", "\n"))
        assertEquals(65536, expandBatchTemplate("{subject}", "a".repeat(65536))?.length)
        assertNull(expandBatchTemplate("{subject}{subject}", "a".repeat(32769)))
        assertNull(expandBatchTemplate("{subject}".repeat(850), "a".repeat(65536)))
    }

    @Test fun rateProjectionUsesBothPricesAndHandlesBlankInputsAndSmallRates() {
        val m = BatchModeModel("a/m:batch", "First", "2", "1")
        val cheaperInput = m.copy(id = "b/m:batch", inputPrice = "0", outputPrice = "2")
        val invalid = m.copy(inputPrice = "-1")
        val list = listOf(m, invalid, cheaperInput)
        assertEquals("≈ USD 0.00012 · ~10 input + 100 output tokens", batchForecast("abcd\n\nabcd", m, 50))
        assertEquals("Estimate unavailable", batchForecast("x", invalid, 50))
        assertEquals("Estimate unavailable", batchForecast("x", m, 0))
        assertTrue(batchForecast("x", m.copy(inputPrice = "0", outputPrice = "0.01"), 1).contains("0.000001"))
        val tiny = m.copy(inputPrice = "0", outputPrice = "0.01")
        assertEquals("0.00000001", batchForecastAmount("x", tiny, 1)?.toPlainString())
        assertNull(batchForecastAmount("x", invalid, 1))
        assertEquals(m, bestBatchRate("hi", list, 100))
        assertEquals(cheaperInput, bestBatchRate("hi", list, 1))
        assertNull(bestBatchRate(" ", list, 1))
    }

    @Test fun estimatesAndChecksUseTheSameMultilineRequestBoundaries() {
        val model = BatchModeModel("a/m:batch", "First", "2", "1")
        val draft = batchPastedRows("ab\nc\r\n---\r\nd\n\nf")
        assertEquals("ab\u2028c\nd\u2028\u2028f", draft)
        assertEquals(2, checkBatch(draft, 5).count)
        assertEquals("0.00007" to "0.00012", batchCostRange(draft, model, 50))
        assertNull(batchCostRange(draft, model, 0))
        assertNull(batchCostRange(draft, model.copy(outputPrice = "-1"), 50))
        assertEquals("a\nb", batchPastedRows("a\nb"))
        assertEquals("a---b", batchPastedRows("a---b"))
    }

    @Test fun encryptedShelfRoundTripsEveryEffortTemplatesAndMultibyteDrafts() = runBlocking {
        val vault = MemoryVault()
        val shelf = BatchShelf(vault)
        val items = IntelligenceEffort.entries.take(6).mapIndexed { i, effort ->
            BatchPreset(
                "Draft $i",
                if (i == 5) "雪".repeat(65536) else "secret subject",
                "studio/model:batch",
                effort,
                if (i == 0) "Rate {subject}" else null,
                rowSources = if (i == 0) emptyMap() else mapOf("row-1" to "Study $i")
            )
        }
        items.forEach { shelf.save(it) }
        assertFalse(vault.rows.keys.any { it.contains("subject") || it.contains("Draft") })
        assertFalse(items.first().toString().contains("secret subject"))
        assertEquals(items.toSet(), BatchShelf(vault).list().toSet())
        items.forEach { shelf.remove(it) }
        assertTrue(vault.rows.isEmpty())
    }

    @Test fun interruptedSaveNeverPublishesPartialPrompts() = runBlocking {
        val vault = MemoryVault(failSecondPage = true)
        val shelf = BatchShelf(vault)
        val item = BatchPreset("Long", "雪".repeat(65536), null, IntelligenceEffort.PRO)
        assertTrue(runCatching { shelf.save(item) }.isFailure)
        assertTrue(vault.rows.isEmpty())
        assertTrue(shelf.list().isEmpty())
    }

    @Test fun plannerSeparatorsAreInterpretedOnlyForNewDrafts() {
        val source = "a\nb\n---\nc"
        val planned = BatchDraftReview(source, "Use as prompts", useAsPrompts = true)
        assertEquals("a\u2028b\nc", planned.content)
        assertEquals(2, planned.count)
        assertTrue(planned.fits)
        assertEquals(source, BatchDraftReview(source, "Retry").content)
        assertFalse(BatchDraftReview("x\n".repeat(1001), "Draft", true).fits)
        assertFalse(BatchDraftReview("x".repeat(65_537), "Draft", true).fits)
        assertFalse(BatchDraftReview("---", "Draft", true).fits)
        assertTrue(BatchDraftReview("x".repeat(65_536), "Draft", true).fits)
    }

    private class MemoryVault(private val failSecondPage: Boolean = false) : SecretVault {
        val rows = mutableMapOf<String, ByteArray>()
        override suspend fun put(secretRef: String, secret: ByteArray) {
            check(secret.size <= 65536)
            if (failSecondPage && secretRef.endsWith("_1")) error("disk full")
            rows[secretRef] = secret.copyOf()
        }
        override suspend fun read(secretRef: String) = rows[secretRef]?.copyOf()
        override suspend fun delete(secretRef: String) {
            rows.remove(secretRef)
        }
        override suspend fun references(): Set<String> = rows.keys.toSet()
    }
}
