package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GitHubAgentMergeVerificationTest {
    private val head = "a".repeat(40)

    @Test fun confirmsOnlyExactEnrollmentAndOpenCurrentPr() {
        val current = Json.parseToJsonElement("""{"state":"open","head":{"sha":"$head"}}""").jsonObject
        val exact = Json.parseToJsonElement("""{"allowed_actions":["fix_ci"]}""").jsonObject
        assertEquals(JsonPrimitive("ENROLLMENT_VERIFIED"), verifyAgentMergeEnrollment(current, exact, head, setOf("fix_ci"))?.get("state"))
        assertNull(verifyAgentMergeEnrollment(current, exact, "b".repeat(40), setOf("fix_ci")))
        assertNull(verifyAgentMergeEnrollment(JsonObject(emptyMap()), exact, head, setOf("fix_ci")))
        for (values in listOf("[]", "[false]", "[\"fix_ci\",\"fix_ci\"]", "[\"resolve_merge_conflicts\"]")) {
            val configuration = Json.parseToJsonElement("""{"allowed_actions":$values}""").jsonObject
            assertNull(verifyAgentMergeEnrollment(current, configuration, head, setOf("fix_ci")))
        }
    }
}
