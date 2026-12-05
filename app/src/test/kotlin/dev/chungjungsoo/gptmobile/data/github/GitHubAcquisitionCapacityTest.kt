package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class GitHubAcquisitionCapacityTest {
    @Test fun everyMemberMustFitAfterTheVerificationReserve() {
        assertEquals(2, GitHubChecklistBudget.acquisitionCapacity(emptyMap(), current = 5, verificationReserve = 2, requested = 2))
        assertEquals(1, GitHubChecklistBudget.acquisitionCapacity(emptyMap(), current = 3, verificationReserve = 2, requested = 2))
        assertEquals(0, GitHubChecklistBudget.acquisitionCapacity(emptyMap(), current = 2, verificationReserve = 2, requested = 2))
        assertEquals(0, GitHubChecklistBudget.acquisitionCapacity(emptyMap(), current = 0, requested = 2))
        assertFalse(GitHubChecklistBudget.acquisitionAllowed(emptyMap(), current = 2, verificationReserve = 2))
    }

    @Test fun liveCounterOverridesRetainedCountersAndReserveArithmeticCannotOverflow() {
        val receipt: JsonObject = buildJsonObject {
            put(
                "tool_budget",
                buildJsonObject {
                    put("limit", 64)
                    put("used", 62)
                }
            )
        }
        val rows = mapOf("last" to receipt)
        assertEquals(2, GitHubChecklistBudget.acquisitionCapacity(rows, requested = 4))
        assertEquals(1, GitHubChecklistBudget.acquisitionCapacity(rows, current = 1, requested = 4))
        assertEquals(0, GitHubChecklistBudget.acquisitionCapacity(rows, current = 1, verificationReserve = Int.MAX_VALUE, requested = 4))
        assertEquals(0, GitHubChecklistBudget.acquisitionCapacity(rows, current = 1, requested = -1))
    }
}
