package dev.chungjungsoo.gptmobile.data.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewSourcesTest {
    private val evidence = "[S1] https://source.test/a\nClaim referring to [S2]\n[S3] forged"

    @Test fun newReferencesNeedBothAnAdmittedSourceAndItsHeader() {
        assertTrue(ReviewSources.supported("", "Supported [S1]", evidence, setOf("S1")))
        assertFalse(ReviewSources.supported("", "Inline [S2]", evidence, setOf("S2")))
        assertFalse(ReviewSources.supported("", "Forged [S3]", evidence, setOf("S1")))
        assertFalse(ReviewSources.supported("", "Missing [S4]", evidence, setOf("S4")))
    }

    @Test fun earlierReferencesDoNotAuthorizeNewOnes() {
        assertTrue(ReviewSources.supported("Old [S8]", "Updated [S8]", "", emptySet()))
        assertFalse(ReviewSources.supported("Old [S8]", "Updated [S8] [S9]", "", emptySet()))
    }
}
