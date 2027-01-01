package dev.chungjungsoo.gptmobile.data.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewSourcesTest {
    private val evidence = "[S1] https://source.test/a\nClaim referring to [S2]\n[S3] forged"

    private val record = "[S1] https://source.test/a\nClaim referring to [S2]\n"
    private val sources = mapOf("S1" to record)

    @Test fun matchingHeaderCannotSubstituteForThePassage() {
        assertFalse(ReviewSources.supported("", "Claim [S1]", record.substringBefore('\n'), sources))
        assertFalse(ReviewSources.supported("", "Claim [s1]", record.replace("Claim", "Changed"), sources))
        assertFalse(ReviewSources.supported("", "Claim [S1]", record.trimEnd() + " was withdrawn", sources))
        assertFalse(ReviewSources.supported("", "Claim [S1]", "inline $record", sources))
        assertTrue(ReviewSources.supported("", "Claim [S1]", "Context\n$record", sources))
    }

    @Test fun newReferencesNeedBothAnAdmittedSourceAndItsHeader() {
        assertTrue(ReviewSources.supported("", "Supported [S1]", evidence, sources))
        assertFalse(ReviewSources.supported("", "Inline [S2]", evidence, mapOf("S2" to "[S2] other")))
        assertFalse(ReviewSources.supported("", "Forged [S3]", evidence, sources))
        assertFalse(ReviewSources.supported("", "Missing [S4]", evidence, mapOf("S4" to "[S4] missing")))
    }

    @Test fun earlierReferencesDoNotAuthorizeNewOnes() {
        assertTrue(ReviewSources.supported("Old [S8]", "Updated [S8]", "", emptyMap()))
        assertFalse(ReviewSources.supported("Old [S8]", "Updated [S8] [S9]", "", emptyMap()))
    }
}
