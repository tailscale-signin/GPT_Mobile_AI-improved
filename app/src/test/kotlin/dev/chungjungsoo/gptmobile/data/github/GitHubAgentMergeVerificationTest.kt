package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GitHubAgentMergeVerificationTest {
    private val head = "a".repeat(40)

    @Test fun confirmsOnlyExactEnrollmentAndOpenCurrentPr() {
        val current = Json.parseToJsonElement("""{"state":"open","head":{"sha":"$head","repo":{"full_name":"Owner/Repo"}}}""").jsonObject
        val exact = Json.parseToJsonElement("""{"allowed_actions":["fix_ci"]}""").jsonObject
        assertEquals(JsonPrimitive("ENROLLMENT_VERIFIED"), verifyAgentMergeEnrollment(current, exact, head, setOf("fix_ci"), "owner/repo")?.get("state"))
        assertNull(verifyAgentMergeEnrollment(current, exact, "b".repeat(40), setOf("fix_ci"), "owner/repo"))
        assertNull(verifyAgentMergeEnrollment(JsonObject(emptyMap()), exact, head, setOf("fix_ci"), "owner/repo"))
        for (values in listOf("[]", "[false]", "[\"fix_ci\",\"fix_ci\"]", "[\"resolve_merge_conflicts\"]")) {
            val configuration = Json.parseToJsonElement("""{"allowed_actions":$values}""").jsonObject
            assertNull(verifyAgentMergeEnrollment(current, configuration, head, setOf("fix_ci"), "owner/repo"))
        }
    }

    @Test fun missingOrForeignRepositoryCannotConfirmEnrollment() {
        val exact = Json.parseToJsonElement("""{"allowed_actions":["fix_ci"]}""").jsonObject
        for (repo in listOf("null", "{}", """{"full_name":"fork/repo"}""")) {
            val current = Json.parseToJsonElement("""{"state":"open","head":{"sha":"$head","repo":$repo}}""").jsonObject
            assertNull(verifyAgentMergeEnrollment(current, exact, head, setOf("fix_ci"), "owner/repo"))
        }
    }

    @Test fun rejectsMixedInvalidAuthorityInsteadOfDroppingIt() {
        for (member in listOf("false", "null", "{}", "[]", "42", "\"auto_merge\"", "\"fix_ci\"")) {
            val args = Json.parseToJsonElement("""{"allowed_actions":["fix_ci",$member]}""").jsonObject
            assertNull(agentMergeActions(args["allowed_actions"] as? JsonArray))
        }
    }
}
