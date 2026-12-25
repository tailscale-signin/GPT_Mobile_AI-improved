package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubActionIdentityTest {
    private val arguments = buildJsonObject {
        put("action", "delete_fixture_branch")
        put("branch", "codex-self-test/owned")
        put("origin_head_sha", "a".repeat(40))
        put("expected_head_sha", "b".repeat(40))
    }

    @Test fun repositoryEnrichmentAndObjectOrderShareTheExactActionIdentity() {
        val enriched = GitHubActionIdentity.bind(arguments, GitHubRepositoryContext("Owner", "Repo", "main"))
        val original = GitHubActionIdentity.digest("account-and-connection-scope", "owner/repo", "github_commit__selected", arguments)
        assertEquals(original, GitHubActionIdentity.digest("account-and-connection-scope", "Owner/Repo", "github_commit__selected", JsonObject(enriched.entries.reversed().associate { it.toPair() })))
    }

    @Test fun authorityResourcesRevisionsContentAndLiveIntentRemainDifferentIdentities() {
        val original = GitHubActionIdentity.digest("scope", "owner/repo", "github_commit__selected", arguments)
        for ((field, value) in mapOf("branch" to "another-branch", "expected_head_sha" to "c".repeat(40), "origin_head_sha" to "d".repeat(40), "content" to "different-content", "verify_live" to "true")) {
            assertNotEquals(original, GitHubActionIdentity.digest("scope", "owner/repo", "github_commit__selected", JsonObject(arguments + (field to JsonPrimitive(value)))))
        }
        assertNotEquals(original, GitHubActionIdentity.digest("other-account-or-connection", "owner/repo", "github_commit__selected", arguments))
        assertNotEquals(original, GitHubActionIdentity.digest("scope", "owner/repo", "github_commit__other", arguments))
        assertNotEquals(original, GitHubActionIdentity.digest("scope", "owner/other", "github_commit__selected", arguments))
        assertNull(GitHubActionIdentity.digest("scope", "owner/repo", "github_commit__selected", JsonObject(arguments + ("repo" to JsonPrimitive("other")))))
        assertFalse(
            GitHubActionIdentity.matches(
                "github_commit__other",
                arguments,
                buildJsonObject {
                    put("binding", "scope")
                    put("repository", "owner/repo")
                    put("tool", "github_commit__selected")
                    put("arguments", arguments)
                }
            )
        )
    }

    /** Matching compares the arguments directly. It must decide exactly like the two retained digests. */
    @Test fun matchingAgreesWithTheDigestForEveryVariant() {
        val variants = listOf(
            arguments,
            JsonObject(arguments.entries.reversed().associate { it.toPair() }),
            JsonObject(arguments + mapOf("owner" to JsonPrimitive("OWNER"), "repo" to JsonPrimitive("Repo"))),
            JsonObject(arguments + ("repo" to JsonPrimitive("https://github.com/owner/repo"))),
            JsonObject(arguments + ("repo" to JsonPrimitive("other"))),
            JsonObject(arguments + ("repo" to JsonPrimitive(7))),
            JsonObject(arguments + ("branch" to JsonPrimitive("another"))),
            JsonObject(arguments + ("page" to JsonPrimitive(1))),
            JsonObject(arguments + ("page" to JsonPrimitive("1"))),
            JsonObject(arguments - "action"),
            buildJsonObject { put("page", 1) },
            buildJsonObject {
                put("page", 1)
                put("action", "list")
            },
            buildJsonObject { put("action", "rerun") },
            buildJsonObject { put("action", "rerun_failed_jobs") },
            buildJsonObject { put("action", "workflows") },
            buildJsonObject { put("action", "") },
            buildJsonObject { put("action", 3) },
            JsonObject(emptyMap())
        )
        var matched = 0
        for (tool in listOf("github_commit__selected", "github_pr__selected", "github_ci")) {
            for ((binding, repository) in listOf("scope" to "Owner/Repo", "" to "owner/repo", "scope" to "", "scope" to "owner")) {
                for (observed in variants) {
                    val receipt = buildJsonObject {
                        put("binding", binding)
                        put("repository", repository)
                        put("tool", tool)
                        put("arguments", observed)
                    }
                    for (requested in variants) {
                        val expected = GitHubActionIdentity.digest(receipt)?.let { it == GitHubActionIdentity.digest(binding, repository, tool, requested) } == true
                        assertEquals("$tool $binding $repository $observed $requested", expected, GitHubActionIdentity.matches(tool, requested, receipt))
                        if (expected) matched++
                    }
                }
            }
        }
        // Equal calls written in different ways were part of the comparison.
        assertTrue("$matched", matched > 3 * variants.size)
    }

    @Test fun readKeysIgnoreObjectOrderAndRepositoryCaseWhilePreservingScope() {
        val first = buildJsonObject {
            put("owner", "Owner")
            put("repo", "Repo")
            put(
                "filter",
                buildJsonObject {
                    put("a", 1)
                    put("b", 2)
                }
            )
        }
        val reordered = buildJsonObject {
            put(
                "filter",
                buildJsonObject {
                    put("b", 2)
                    put("a", 1)
                }
            )
            put("repo", "repo")
            put("owner", "owner")
        }
        val key = GitHubActionIdentity.readKey("github_read__selected", first)
        assertEquals(key, GitHubActionIdentity.readKey("github_read__selected", reordered))
        assertNotEquals(key, GitHubActionIdentity.readKey("github_read__other", reordered))
        assertNotEquals(key, GitHubActionIdentity.readKey("github_read__selected", JsonObject(reordered + ("view_cursor" to JsonPrimitive("different")))))
    }
}
