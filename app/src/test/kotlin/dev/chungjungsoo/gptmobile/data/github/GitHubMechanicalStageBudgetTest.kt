package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.context.RequestAdmission
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubMechanicalStageBudgetTest {
    @Test fun largeServingContextDoesNotTurnCursorSelectionIntoAnotherFullEvidenceInference() {
        val mechanical = GitHubStageBudget.resolve(1_048_576, Int.MAX_VALUE, GitHubStageBudget.CONTINUATION_ROLE)
        assertEquals(8192, mechanical.input)
        assertEquals(16384, mechanical.output)
        assertEquals(4096, mechanical.visibleOutput)
        val diagnosis = GitHubStageBudget.resolve(1_048_576, Int.MAX_VALUE, GitHubStageBudget.VISIBLE_OUTPUT_REPAIR_ROLE)
        assertTrue(diagnosis.input > mechanical.input)
        assertEquals(16_384, diagnosis.output)
        val small = GitHubStageBudget.resolve(4096, 256, GitHubStageBudget.CONTINUATION_ROLE)
        val serializedInput = small.input.toLong() + 1536
        assertEquals(256, small.output)
        assertTrue(serializedInput + RequestAdmission.estimateSafety(serializedInput) + small.output <= 4096)
        val draft = GitHubStageBudget.resolve(65536, 4096, GitHubStageBudget.CONTINUATION_ROLE, hasDraft = true)
        assertEquals(4096, draft.output)
        assertTrue(draft.input > 8192)

    }
}
