package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class GitHubSignInNoticeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun pausedWritesOfferAUserControlledTemplateOnlyForGitHubDotCom() {
        var origin by mutableStateOf("https://enterprise.example")
        var managed = 0
        var opened: String? = null
        compose.setContent {
            MaterialTheme {
                GitHubWriteRecovery("owner/private", "feature/branch", origin, { managed++ }, "This sign-in can delete repositories.") { opened = it }
            }
        }
        compose.onNodeWithTag("github_writes_paused").assertIsDisplayed()
        compose.onNodeWithText("This sign-in can delete repositories.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Create token on GitHub").assertDoesNotExist()
        compose.onNodeWithText("Manage connections").performClick()
        compose.runOnIdle {
            assertEquals(1, managed)
            origin = "https://github.com"
        }
        compose.onNodeWithText("Create token on GitHub").assertIsDisplayed()
        compose.runOnIdle { assertNull(opened) }
        compose.onNodeWithText("Create token on GitHub").performClick()
        compose.runOnIdle {
            assertEquals("https://github.com/settings/personal-access-tokens/new?name=Nexus+AI&contents=write&issues=write&pull_requests=write", opened)
        }
    }

    @Test fun missingAttachmentOffersEditingAndSeparateTextOnlyDelivery() {
        var picked = 0
        var kept = 0
        var sent = 0
        compose.setContent {
            MaterialTheme {
                GitHubMissingAttachmentNotice(onAttach = { picked++ }, onKeep = { kept++ }, onSend = { sent++ })
            }
        }
        compose.onNodeWithTag("github_missing_attachment").assertIsDisplayed()
        compose.onNodeWithText("Attach file").performClick()
        compose.runOnIdle {
            assertEquals(1, picked)
            assertEquals(0, kept)
            assertEquals(0, sent)
        }
        compose.onNodeWithText("Keep draft").performClick()
        compose.runOnIdle {
            assertEquals(1, kept)
            assertEquals(0, sent)
        }
        compose.onNodeWithText("Send without file").performClick()
        compose.runOnIdle { assertEquals(1, sent) }
    }

    private val limit = "GITHUB_PRIMARY_RATE_LIMITED · GitHub HTTP 403"

    private fun event(
        result: String,
        run: String = "run",
        sequence: Int = 1,
        tool: String = "github_context__a1",
        connection: String? = null,
        error: Boolean = true,
        at: Long = System.currentTimeMillis()
    ) = ToolEvent(
        eventId = "$run-$sequence", runId = run, sequence = sequence, callId = "call", connectionUidSnapshot = connection, connectionNameSnapshot = null,
        toolName = tool, modelToolName = tool, arguments = "{}", result = result, resultType = null,
        status = if (error) ToolEventStatus.FAILED else ToolEventStatus.COMPLETED, isError = error, startedAt = at, completedAt = at
    )

    @Test fun onlyAReadWithoutAnAccountAsksForOne() {
        val now = System.currentTimeMillis()
        fun need(vararg events: ToolEvent) = gitHubSignInNeed(events.toList(), now)
        assertEquals(GitHubSignInNeed("run", GitHubSignInReason.LIMIT), need(event(limit)))
        assertEquals(GitHubSignInNeed("run", GitHubSignInReason.LIMIT), need(event(limit, tool = "repository_graph")))
        assertEquals(GitHubSignInNeed("run", GitHubSignInReason.ACCOUNT), need(event("AUTH_REQUIRED · GitHub API returned HTTP 401")))
        // The account was used, the user refused the tool, GitHub slowed a burst, or another service failed.
        assertNull(need(event(limit, connection = "github")))
        assertNull(need(event("AUTH_REQUIRED · Tool permission was denied")))
        assertNull(need(event("GITHUB_SECONDARY_RATE_LIMITED · GitHub HTTP 403")))
        assertNull(need(event(limit, tool = "web_search")))
        assertNull(need(event(limit, error = false)))
        // The hourly limit of an old chat has ended. A newer run that worked settles the question.
        assertNull(need(event(limit, at = now - 2 * 60 * 60 * 1000)))
        assertNull(need(event(limit, run = "old", at = now - 60_000), event("{}", run = "new", error = false, at = now)))
    }

    @Test fun theNoticeOpensTheSignInAndLeavesOnceAnAccountIsConnected() {
        var connected by mutableStateOf(false)
        var opened = 0
        val events = listOf(event(limit))
        compose.setContent { MaterialTheme { GitHubSignInNotice(events, connected) { opened++ } } }

        compose.onNodeWithText("GitHub limit reached").assertIsDisplayed()
        compose.onNodeWithText("Sign in to GitHub").performClick()
        compose.runOnIdle {
            assertEquals(1, opened)
            connected = true
        }
        compose.onNodeWithTag("github_sign_in_notice").assertDoesNotExist()
    }

    @Test fun aDeclinedNoticeStaysAwayForItsRunOnly() {
        var events by mutableStateOf(listOf(event(limit)))
        compose.setContent { MaterialTheme { GitHubSignInNotice(events, connected = false) { } } }

        compose.onNodeWithText("Not now").performClick()
        compose.onNodeWithTag("github_sign_in_notice").assertDoesNotExist()
        compose.runOnIdle { events = events + event(limit, sequence = 2) }
        compose.onNodeWithTag("github_sign_in_notice").assertDoesNotExist()
        compose.runOnIdle { events = events + event("AUTH_REQUIRED · HTTP 401", run = "next", at = System.currentTimeMillis() + 1) }
        compose.onNodeWithText("GitHub needs an account").assertIsDisplayed()
    }
}
