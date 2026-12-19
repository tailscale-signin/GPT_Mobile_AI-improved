package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubApiContractTest {
    private fun json(value: String) = Json.parseToJsonElement(value)

    @Test fun successfulListRequiresItsConsumedArrayButAcceptsAdditiveFields() {
        assertEquals(JsonPrimitive("PASSED"), GitHubApiContract.assess("/repos/o/r/actions/runs?page=2", 200, json("""{"workflow_runs":[],"total_count":0,"new_upstream_field":{"v":2}}"""))["status"])
        for (body in listOf("{}", "[]", "{\"workflow_runs\":null}", "{\"workflow_runs\":[],\"total_count\":\"0\"}")) {
            val observed = GitHubApiContract.assess("/repos/o/r/actions/runs", 200, json(body))
            assertEquals(body, JsonPrimitive("FAILED"), observed["status"])
            assertEquals(JsonPrimitive("UNDETERMINED"), observed["breaking_change_cause"])
        }
    }

    @Test fun mutationResourceIsAnObjectEvenOnTheCorrespondingListRoute() {
        val created = json("""{"id":12,"number":4,"unexpected_additive":"accepted"}""")
        assertEquals(JsonPrimitive("FAILED"), GitHubApiContract.assess("/repos/o/r/issues", 200, created)["status"])
        assertEquals(JsonPrimitive("NOT_COVERED"), GitHubApiContract.assess("/repos/o/r/issues", 201, created, method = "POST")["status"])
        assertEquals(JsonPrimitive("NOT_COVERED"), GitHubApiContract.assess("/repos/o/r/git/refs/heads/fixture", 204, JsonObject(emptyMap()), method = "DELETE")["status"])
    }

    @Test fun graphQlErrorsAreValidEnvelopesWithoutClaimingQuerySuccess() {
        for (body in listOf("{\"data\":{}}", "{\"data\":null,\"errors\":[{\"message\":\"denied\"}]}")) {
            assertEquals(JsonPrimitive("PASSED"), GitHubApiContract.assess("/graphql", 200, json(body), "GRAPHQL")["status"])
        }
        for (body in listOf("{}", "{\"data\":[]}", "{\"data\":{},\"errors\":{}}")) {
            assertEquals(JsonPrimitive("FAILED"), GitHubApiContract.assess("/graphql", 200, json(body), "GRAPHQL")["status"])
        }
    }

    @Test fun absentScopesRemainUnknownAndEndpointRequirementsNeverGrantAccess() {
        val header = mapOf("X-Accepted-GitHub-Permissions" to "actions=write", "X-GitHub-SSO" to "required; url=https://example.invalid/private-auth-code", "Authorization" to "secret")
        val observed = GitHubApiContract.headers("2026-03-10", "REST", header::get)
        val permissions = observed.getValue("permission_observation").jsonObject
        assertEquals(JsonPrimitive("NOT_REPORTED"), permissions["token_scopes_state"])
        assertEquals(JsonPrimitive("UNVERIFIED"), permissions["grant_status"])
        assertEquals(JsonPrimitive("actions=write"), permissions["accepted_github_permissions"])
        assertEquals(JsonPrimitive("required"), permissions["sso_requirement"])
        assertFalse(observed.toString().contains("private-auth-code"))
        assertFalse(observed.toString().contains("secret"))
    }

    @Test fun deprecationVersionAndRateLimitRemainBoundedTypedObservations() {
        val values = mapOf("Deprecation" to "@1790000000", "Sunset" to "Wed, 01 Dec 2027 00:00:00 GMT", "X-GitHub-Api-Version-Selected" to "2026-03-10", "X-RateLimit-Remaining" to "0", "X-RateLimit-Reset" to "1790000001", "X-RateLimit-Limit" to "invalid", "X-OAuth-Scopes" to "repo, workflow")
        val result = GitHubApiContract.headers("2026-03-10", "REST", values::get)
        assertEquals(JsonPrimitive(true), result["deprecation_observed"])
        assertEquals(JsonPrimitive(0), result.getValue("rate_limit").jsonObject["remaining"])
        assertEquals(null, result.getValue("rate_limit").jsonObject["limit"])
        assertEquals(JsonPrimitive("REPORTED"), result.getValue("permission_observation").jsonObject["token_scopes_state"])
        assertTrue((GitHubApiContract.assess("/repos/o/r/tags", 200, JsonArray(emptyList()))["missing_or_invalid_fields"] as JsonArray).isEmpty())
    }
}
