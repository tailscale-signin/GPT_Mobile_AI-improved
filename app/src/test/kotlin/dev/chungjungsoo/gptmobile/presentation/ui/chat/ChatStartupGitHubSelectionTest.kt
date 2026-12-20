package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionType
import dev.chungjungsoo.gptmobile.data.github.GitHubComposerReadiness
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryContext
import dev.chungjungsoo.gptmobile.presentation.ui.setting.GitHubWorkspaceState
import dev.chungjungsoo.gptmobile.presentation.ui.setting.matchesStartupWorkspace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatStartupGitHubSelectionTest {
    private val connection = ToolConnection(
        connectionUid = "selected-account",
        name = "Personal GitHub",
        alias = "github",
        type = ToolConnectionType.GITHUB,
        endpointUrl = "https://api.github.com",
        authType = "OAUTH",
        secretRef = null,
        oauthClientId = null
    )
    private val ready = GitHubWorkspaceState(
        connection = connection,
        uiReady = true,
        composerReadiness = GitHubComposerReadiness.READY,
        selection = GitHubRepositoryContext("owner", "repository", "feature/startup"),
        headSha = "a".repeat(40),
        observedAt = 1234L
    )

    @Test fun readySelectionRetainsExactAccountBranchProfileAndObservedHead() {
        val context = requireNotNull(startupGitHubContext(ready, "selected-account", "selected-profile"))
        assertEquals("selected-account", context.connectionUid)
        assertEquals("owner", context.owner)
        assertEquals("repository", context.repo)
        assertEquals("feature/startup", context.ref)
        assertEquals("a".repeat(40), context.commitSha)
        assertEquals("selected-profile", context.mainProfileUid)
        assertEquals(1234L, context.observedAtMillis)
    }

    @Test fun choosingWorkspaceEnablesTaskScopedToolsWithoutPreparingTheIndex() {
        val context = requireNotNull(startupGitHubContext(ready.copy(canWrite = true), "selected-account", "profile"))
        assertTrue(context.toolsAutomaticallyAllowed)
        assertFalse(context.prepareIndex)
    }

    @Test fun cachedSelectionRequiresLiveReadyState() {
        GitHubComposerReadiness.entries.filter { it != GitHubComposerReadiness.READY }.forEach { readiness ->
            assertNull(startupGitHubContext(ready.copy(composerReadiness = readiness), "selected-account", "profile"))
        }
        assertNull(startupGitHubContext(ready.copy(uiReady = false), "selected-account", "profile"))
    }

    @Test fun unfinishedRefreshOrFailureCannotConfirmPreviouslyReadySelection() {
        listOf(
            ready.copy(busy = true),
            ready.copy(authRefresh = true),
            ready.copy(repositoryRefresh = true),
            ready.copy(error = "Repository is no longer available")
        ).forEach { assertNull(startupGitHubContext(it, "selected-account", "profile")) }
    }

    @Test fun removedOrReplacedAccountCannotSupplyTheRetainedSelection() {
        assertNull(startupGitHubContext(ready.copy(connection = null), "selected-account", "profile"))
        assertNull(startupGitHubContext(ready.copy(connection = connection.copy(connectionUid = "another-account")), "selected-account", "profile"))
        assertNull(startupGitHubContext(ready, "another-account", "profile"))
        assertNull(startupGitHubContext(ready.copy(connection = connection.copy(type = ToolConnectionType.MCP)), "selected-account", "profile"))
    }

    @Test fun missingProfileOrRepositoryDoesNotProduceContext() {
        assertNull(startupGitHubContext(ready, "selected-account", ""))
        assertNull(startupGitHubContext(ready, "selected-account", "  "))
        assertNull(startupGitHubContext(ready.copy(selection = null), "selected-account", "profile"))
    }

    @Test fun malformedRepositoryRefAndCommitRemainUnconfirmed() {
        listOf("", "a".repeat(39), "g".repeat(40), "a".repeat(41)).forEach { sha ->
            assertNull(startupGitHubContext(ready.copy(headSha = sha), "selected-account", "profile"))
        }
        listOf(
            GitHubRepositoryContext("owner/path", "repository", "main"),
            GitHubRepositoryContext("owner", "other/repository", "main"),
            GitHubRepositoryContext("owner", "repository", " ")
        ).forEach { repository ->
            assertNull(startupGitHubContext(ready.copy(selection = repository), "selected-account", "profile"))
        }
    }

    @Test fun changedBranchWaitsForItsOwnResolvedHead() {
        val branch = GitHubRepositoryContext("owner", "repository", "feature/next")
        val refreshing = ready.copy(selection = branch, headSha = "", repositoryRefresh = true)
        assertNull(startupGitHubContext(refreshing, "selected-account", "profile"))
        val refreshed = refreshing.copy(headSha = "b".repeat(40), repositoryRefresh = false, observedAt = 2345L)
        val context = requireNotNull(startupGitHubContext(refreshed, "selected-account", "profile"))
        assertEquals("feature/next", context.ref)
        assertEquals("b".repeat(40), context.commitSha)
        assertEquals(2345L, context.observedAtMillis)
    }

    @Test fun confirmationRequiresTheSameAccountRepositoryBranchAndHead() {
        val context = requireNotNull(startupGitHubContext(ready, "selected-account", "profile"))
        assertTrue(ready.matchesStartupWorkspace(context))
        assertFalse(ready.copy(connection = connection.copy(connectionUid = "other")).matchesStartupWorkspace(context))
        assertFalse(ready.copy(selection = GitHubRepositoryContext("owner", "repository", "other")).matchesStartupWorkspace(context))
        assertFalse(ready.copy(headSha = "b".repeat(40)).matchesStartupWorkspace(context))
        assertFalse(ready.copy(composerReadiness = GitHubComposerReadiness.REFRESH_REQUIRED).matchesStartupWorkspace(context))
        assertFalse(ready.copy(selection = null).matchesStartupWorkspace(context))
    }

    @Test fun absentObservationTimeIsPreservedWithoutInventingFreshness() {
        val context = startupGitHubContext(ready.copy(observedAt = null), "selected-account", "profile")
        assertNotNull(context)
        assertNull(requireNotNull(context).observedAtMillis)
    }
}
