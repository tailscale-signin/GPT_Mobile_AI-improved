package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayGitHubHostPolicyTest {
    @Test fun legacyPublicGatewayRetainsItsExistingWireContract() {
        assertEquals(null, GatewayGitHubHostPolicy.requireMatch(null, null, 0))
        assertEquals(null, GatewayGitHubHostPolicy.requireMatch("https://api.github.com", "github.com", 1))
        val request = GatewayGraphRequestBinding.bind("owner/repo", "main", "a".repeat(40), buildJsonObject { put("action", "status") })
        assertFalse("github_host" in request)
    }

    @Test fun enterpriseRequiresAnExplicitMatchingGatewayHostProtocol() {
        assertEquals("git.example.test:8443", GatewayGitHubHostPolicy.requireMatch("https://git.example.test:8443/api/v3", "git.example.test:8443", 1))
        for ((advertised, protocol) in listOf(null to 0, null to 1, "git.example.test:8443" to 0, "git.example.test:8443" to 2, "github.com" to 1, "other.test:8443" to 1, "git.example.test" to 1)) {
            assertTrue(runCatching { GatewayGitHubHostPolicy.requireMatch("git.example.test:8443", advertised, protocol) }.isFailure)
        }
    }

    @Test fun aPublicRepositoryCannotBeSilentlyRoutedToAnEnterpriseGateway() {
        assertTrue(runCatching { GatewayGitHubHostPolicy.requireMatch(null, "git.example.test", 1) }.isFailure)
        assertTrue(runCatching { GatewayGitHubHostPolicy.requireMatch("github.com", null, 1) }.isFailure)
        assertEquals("git.example.test", GatewayGitHubHostPolicy.identity("https://GIT.EXAMPLE.TEST:443/api/v3"))
    }

    @Test fun graphArgumentsCannotOverrideTheSelectedHostOrPinnedRevision() {
        val allowed = buildJsonObject {
            put("action", "query")
            put("query", "dispatch")
        }
        val bound = GatewayGraphRequestBinding.bind("owner/repo", "work", "a".repeat(40), allowed, "git.example.test")
        assertEquals(JsonPrimitive("git.example.test"), bound["github_host"])
        assertEquals(JsonPrimitive("dispatch"), bound["query"])
        for ((field, value) in listOf("github_host" to JsonPrimitive("github.com"), "github_host" to JsonNull, "repository" to JsonPrimitive("other/repo"), "branch" to JsonPrimitive("WORK"), "commit_sha" to JsonPrimitive("b".repeat(40)))) {
            val changed = buildJsonObject {
                allowed.forEach { (key, entry) -> put(key, entry) }
                put(field, value)
            }
            assertTrue(runCatching { GatewayGraphRequestBinding.bind("owner/repo", "work", "a".repeat(40), changed, "git.example.test") }.isFailure)
        }
    }

    @Test fun matchingHostAndCaseInsensitiveRepositoryShaKeepTheOriginalCanonicalRequest() {
        val arguments = buildJsonObject {
            put("action", "status")
            put("repository", "OWNER/REPO")
            put("branch", "work")
            put("commit_sha", "A".repeat(40))
            put("github_host", "git.example.test")
        }
        val request = GatewayGraphRequestBinding.bind("owner/repo", "work", "a".repeat(40), arguments, "git.example.test")
        assertEquals(JsonPrimitive("owner/repo"), request["repository"])
        assertEquals(JsonPrimitive("a".repeat(40)), request["commit_sha"])
        assertEquals(JsonPrimitive("git.example.test"), request["github_host"])
        assertTrue(runCatching { GatewayGraphRequestBinding.bind("owner/repo", "work", "main", arguments, "git.example.test") }.isFailure)
    }

    @Test fun apiContinuationsCannotTraverseTheEnterpriseApiRoot() {
        val origins = GitHubApiOrigins.fromEndpoint("https://git.example.test")
        for (path in listOf("/api/v3/../../user", "/api/v3/%2e%2e/user", "/api/v3/%252e%252e/user", "/api/v3/%25252e%25252e/user", "/api/v3/..%5cuser")) {
            assertFalse(path, origins.acceptsApiUrl("https://git.example.test$path"))
        }
        assertTrue(origins.acceptsApiUrl("https://git.example.test/api/v3/repos/a/b/issues?page=2"))
        assertTrue(origins.acceptsApiUrl("https://git.example.test/api/v3/repos/a/b/contents/file+name.txt"))
    }

    @Test fun configuredOriginsRejectCredentialAndAmbiguousHosts() {
        for (value in listOf("https://@git.example.test", "https://git.example.test.", "https://git.example.test/other", "https://git.example.test\\@other", "https://git.example.test\n")) {
            assertTrue(value, runCatching { GitHubApiOrigins.fromEndpoint(value) }.isFailure)
        }
    }
}
