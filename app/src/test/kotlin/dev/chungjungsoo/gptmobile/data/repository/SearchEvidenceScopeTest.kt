package dev.chungjungsoo.gptmobile.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class SearchEvidenceScopeTest {
    @Test fun changingResultOrderOrCeilingDoesNotReuseAnEarlierSelection() {
        fun scope(policy: dev.chungjungsoo.gptmobile.data.agent.tool.SearchMergePolicy) = SearchEvidenceScope.create(7, "profile", "revision", listOf("search" to null), policy)
        val default = dev.chungjungsoo.gptmobile.data.agent.tool.SearchMergePolicy()
        assertNotEquals(scope(default), scope(default.copy(totalResultLimit = 4)))
        assertNotEquals(scope(default), scope(default.copy(resultOrder = dev.chungjungsoo.gptmobile.data.model.SearchResultOrder.NEWEST)))
    }

    @Test fun scopeIsStableAcrossTurnsAndBoundToAuthority() {
        val engines = listOf("search" to "credential")
        val original = SearchEvidenceScope.create(7, "profile", "revision", engines)
        assertEquals(original, SearchEvidenceScope.create(7, "profile", "revision", engines.toList()))
        assertNotEquals(
            original,
            SearchEvidenceScope.create(7, "profile", "revision", engines, dev.chungjungsoo.gptmobile.data.agent.tool.SearchMergePolicy(dedupeUrls = false))
        )
        assertNotEquals(original, SearchEvidenceScope.create(8, "profile", "revision", engines))
        assertNotEquals(original, SearchEvidenceScope.create(7, "other", "revision", engines))
        assertNotEquals(original, SearchEvidenceScope.create(7, "profile", "changed", engines))
        assertNotEquals(original, SearchEvidenceScope.create(7, "profile", "revision", listOf("search" to "new")))
        assertNotEquals(
            SearchEvidenceScope.create(7, "profile", "revision", listOf("a:b" to null)),
            SearchEvidenceScope.create(7, "profile", "revision", listOf("a" to "b"))
        )
        assertNotEquals(
            SearchEvidenceScope.create(7, "profile", "revision", listOf("a" to null)),
            SearchEvidenceScope.create(7, "profile", "revision", listOf("a" to ""))
        )
    }
}
