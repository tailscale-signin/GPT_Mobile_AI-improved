package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.CombinedDocumentBlock
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedManifestReference
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedModelResponse
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedSourceReference
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class CombinedChatSourcesTest {
    @Test fun originalTabsStayIsolatedAndFinalUnionsPagedCitations() = runBlocking {
        val manifest = CombinedManifestReference("id", "run", "revision", 100, 1, "digest")
        val a = CombinedModelResponse("a", "A", content = "", originalDocument = CombinedSourceReference("run", "a", 2, 80, "digest"))
        val b = CombinedModelResponse("b", "B", content = "https://example.org/b", evidenceRefs = listOf("https://example.org/shared"))
        fun block(index: Int, text: String) = CombinedDocumentBlock(index, 0, text, "digest", emptyList())
        suspend fun urls(profiles: List<CombinedModelResponse>, final: Boolean) = combinedChatSources(
            "",
            emptyList(),
            profiles,
            manifest,
            final,
            { _, _, _ ->
                check(final)
                listOf(block(0, "https://example.org/final"))
            },
            { _, source, _, _ ->
                check(source == a)
                listOf(block(0, "https://example.org/shared\nPMID 123"), block(1, "45678"))
            }
        ).sources.map { it.url }.toSet()
        val first = urls(listOf(a), false)
        val second = urls(listOf(b), false)
        assertEquals(setOf("https://example.org/shared", "https://pubmed.ncbi.nlm.nih.gov/12345678/"), first)
        assertEquals(setOf("https://example.org/b", "https://example.org/shared"), second)
        assertEquals(first + second + "https://example.org/final", urls(listOf(a, b), true))
    }
}
