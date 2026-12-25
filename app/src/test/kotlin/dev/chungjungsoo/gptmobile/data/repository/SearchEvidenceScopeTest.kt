package dev.chungjungsoo.gptmobile.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class SearchEvidenceScopeTest {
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
