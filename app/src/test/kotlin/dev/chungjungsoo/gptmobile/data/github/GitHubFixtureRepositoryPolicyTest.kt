package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

class GitHubFixtureRepositoryPolicyTest {
    private fun receipt(privateRepository: Boolean = true, topic: String = GitHubFixtureRepositoryPolicy.TOPIC, fullName: String = "test/fixtures"): JsonObject =
        Json.parseToJsonElement(
            """{"receipt_id":"status","trusted":true,"success":true,"repository":"test/fixtures","tool":"github_context","arguments":{"action":"status"},"result":{"repository":{"full_name":"$fullName","private":$privateRepository,"topics":["$topic"]}}}"""
        ).jsonObject

    @Test fun dedicatedPrivateRepositoryIsAdmittedWithoutGrantingTaskApproval() {
        val policy = GitHubFixtureRepositoryPolicy.snapshot(receipt())
        assertEquals(JsonPrimitive(true), policy["allow_create"])
        assertEquals(JsonPrimitive("status"), policy["source_receipt"])
    }

    @Test fun explicitActorDenialBlocksFixturePlanningButUnknownEndpointRightsNeverGrantAuthority() {
        fun status(metadata: String): JsonObject {
            val original = receipt()
            val result = original.getValue("result").jsonObject
            val repository = result.getValue("repository").jsonObject
            val extra = Json.parseToJsonElement(metadata).jsonObject
            return JsonObject(original + ("result" to JsonObject(result + ("repository" to JsonObject(repository + extra)))))
        }
        val denied = GitHubFixtureRepositoryPolicy.snapshot(status("""{"permissions":{"push":false,"maintain":false,"admin":false}}"""))
        assertEquals(JsonPrimitive(true), denied["isolated_repository"])
        assertEquals(JsonPrimitive("DENIED"), denied["repository_actor_write"])
        assertEquals(JsonPrimitive(false), denied["allow_create"])
        assertEquals(JsonPrimitive("AUTHORIZATION_REQUIRED"), denied["blocker_code"])
        assertEquals(JsonPrimitive(true), denied["cleanup_existing_owned_resources"])
        val graph = GitHubFixtureRepositoryPolicy.snapshot(status("""{"viewer_permission":"READ"}"""))
        assertEquals(JsonPrimitive(false), graph["allow_create"])
        val allowed = GitHubFixtureRepositoryPolicy.snapshot(status("""{"permissions":{"push":true}}"""))
        assertEquals(JsonPrimitive("ALLOWED"), allowed["repository_actor_write"])
        assertEquals(JsonPrimitive(true), allowed["allow_create"])
        assertEquals(JsonPrimitive("UNVERIFIED"), allowed["credential_endpoint_write"])
        assertEquals(JsonPrimitive(false), allowed["task_approval_granted"])
        assertEquals(JsonPrimitive(false), allowed["mutation_authorized"])
        val unknown = GitHubFixtureRepositoryPolicy.snapshot(status("""{"permissions":{"push":"true"}}"""))
        assertEquals(JsonPrimitive("UNKNOWN"), unknown["repository_actor_write"])
        assertEquals(JsonPrimitive(false), unknown["mutation_authorized"])
    }

    @Test fun productionPublicUnmarkedAndForeignRepositoriesCannotCreateFixtures() {
        listOf(null, receipt(privateRepository = false), receipt(topic = "production"), receipt(fullName = "other/fixtures")).forEach {
            val policy = GitHubFixtureRepositoryPolicy.snapshot(it)
            assertEquals(JsonPrimitive(false), policy["allow_create"])
            assertEquals(JsonPrimitive("BLOCKED_PREREQUISITE"), policy["state"])
            assertEquals(JsonPrimitive(true), policy["cleanup_existing_owned_resources"])
        }
    }

    @Test fun untrustedFailedAndSupersededStatusCannotAdmitFixtureCreation() {
        listOf("trusted" to false, "success" to false, "verification_eligible" to false).forEach { (key, value) ->
            assertEquals(JsonPrimitive(false), GitHubFixtureRepositoryPolicy.snapshot(JsonObject(receipt() + (key to JsonPrimitive(value))))["allow_create"])
        }
    }
}
