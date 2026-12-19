package dev.chungjungsoo.gptmobile.data.permissions

import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.github.GitHubToolAccess
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubModeToolPolicyTest {
    private val workspace = GitHubConversationContext("account", "owner", "repo", "main", "a".repeat(40), "profile")
    private val connection = ToolConnection("account", "GitHub", "github", "GITHUB", null, "BEARER", null, null)

    @Test fun legacyStartupFalseMigratesButExplicitRevocationSurvivesSerialization() {
        val legacy = Json.decodeFromString<GitHubConversationContext>("""{"connectionUid":"account","owner":"owner","repo":"repo","ref":"main","commitSha":"${"a".repeat(40)}","mainProfileUid":"profile","autoApproveTools":false}""")
        assertTrue(legacy.toolsAutomaticallyAllowed)
        assertFalse(legacy.prepareIndex)
        val revoked = legacy.copy(toolAccess = GitHubToolAccess.REVOKED)
        assertFalse(Json.decodeFromString<GitHubConversationContext>(Json.encodeToString(revoked)).toolsAutomaticallyAllowed)
    }

    @Test fun modeAdmitsReviewedNativeOperationsAndNeverUnknownOrForeignWrites() {
        for (action in listOf("repo_status", "create_branch", "commit_files", "create_pull_request", "pr_edit_comment")) {
            assertEquals(GitHubModeToolPolicy.Admission.AUTOMATIC, GitHubModeToolPolicy.admission(workspace, connection, "github", buildJsonObject { put("action", action) }))
        }
        assertEquals(GitHubModeToolPolicy.Admission.DENIED, GitHubModeToolPolicy.admission(workspace, connection, "github", buildJsonObject { put("action", "unknown_write") }))
        assertEquals(
            GitHubModeToolPolicy.Admission.DENIED,
            GitHubModeToolPolicy.admission(
                workspace,
                connection,
                "github",
                buildJsonObject {
                    put("action", "create_branch")
                    put("owner", "other")
                }
            )
        )
        assertEquals(GitHubModeToolPolicy.Admission.DENIED, GitHubModeToolPolicy.admission(workspace.copy(toolAccess = GitHubToolAccess.REVOKED), connection, "github", buildJsonObject { put("action", "repo_status") }))
    }

    @Test fun verifiedMcpIdentityAndNativeIdentityShareModeAdmission() {
        val args = buildJsonObject {
            put("owner", "owner")
            put("repo", "repo")
        }
        val mcp = connection.copy(type = "MCP", endpointUrl = "https://api.githubcopilot.com/mcp")
        assertEquals(GitHubModeToolPolicy.Admission.AUTOMATIC, GitHubModeToolPolicy.admission(workspace, mcp, "create_pull_request", args))
        assertEquals(GitHubModeToolPolicy.Admission.OUTSIDE_MODE, GitHubModeToolPolicy.admission(workspace, mcp.copy(endpointUrl = "https://api.githubcopilot.com.evil.example/mcp"), "create_pull_request", args))
        assertEquals(GitHubModeToolPolicy.Admission.DENIED, GitHubModeToolPolicy.admission(workspace, mcp.copy(connectionUid = "other"), "create_pull_request", args))
        assertEquals(GitHubModeToolPolicy.Admission.DENIED, GitHubModeToolPolicy.admission(workspace, mcp, "unknown_remote_write", args))
    }

    @Test fun modeSelectionDoesNotGrantAdministrativeAuthority() {
        assertEquals(GitHubModeToolPolicy.Admission.SPECIALIZED_AUTHORITY, GitHubModeToolPolicy.admission(workspace, connection, "github", buildJsonObject { put("action", "create_repository") }))
        assertEquals(GitHubModeToolPolicy.Admission.SPECIALIZED_AUTHORITY, GitHubModeToolPolicy.admission(workspace, connection, "github", buildJsonObject { put("action", "delete_repository") }))
        assertEquals(GitHubModeToolPolicy.Admission.OUTSIDE_MODE, GitHubModeToolPolicy.admission(null, connection, "github", buildJsonObject { put("action", "create_branch") }))
    }

    @Test fun retainedFixtureAndOtherNativeCallsCannotBypassTypedRevocationUnderAnyPolicy() {
        for (policy in listOf("READ_ONLY", "ASK_WRITES", "TRUSTED")) {
            val current = connection.copy(toolPolicy = policy)
            val commit = buildJsonObject { put("action", "commit_files") }
            assertEquals(policy, GitHubModeToolPolicy.Admission.AUTOMATIC, GitHubModeToolPolicy.admission(workspace.copy(autoApproveTools = false), current, "github", commit))
            assertEquals(policy, GitHubModeToolPolicy.Admission.DENIED, GitHubModeToolPolicy.admission(workspace.copy(toolAccess = GitHubToolAccess.REVOKED), current, "github", commit))
        }
    }
}
