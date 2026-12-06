package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubChatPolicyChildSelectionTest {
    private val context = GitHubConversationContext("c", "owner", "repo", "main", "a".repeat(40), "p")
    private val features = AppFeatureSettings()
    private fun candidates(operation: String) = listOf("c:$operation", "${operation}__github_api", operation, "c", "github", "c:github")
    private fun selection(vararg selected: String) = ChatMcpToolConfig(github = context, allowAllByDefault = false, enabledToolIds = selected.toSet())
    private fun apply(request: ChatMcpToolConfig, settings: AppFeatureSettings = features) = requireNotNull(GitHubChatPolicy.tools(request, settings, "p"))

    @Test fun explicitQualifiedChildSurvivesWithoutGrantingItsParentOrSiblings() {
        for (selected in listOf("c:github_context", "github_context__github_api")) {
            val request = selection(selected)
            assertTrue(request.isToolEnabled(candidates("github_context")))
            val effective = apply(request)
            assertTrue(effective.isToolEnabled(candidates("github_context")))
            assertFalse(effective.isToolEnabled(candidates("github_ci")))
            assertFalse(effective.isToolEnabled(listOf("other:github_context", "github_context__other", "github_context", "other", "github", "other:github")))
            assertFalse(effective.isToolEnabled("c"))
            assertFalse("c" in effective.disabledToolIds)
            assertEquals(request.enabledToolIds, effective.enabledToolIds)
            assertFalse(effective.allowAllByDefault)
        }
    }

    @Test fun explicitDenialsRemainStrongerThanAQualifiedChildGrant() {
        val request = selection("c:github_context")
        for (denied in listOf("c", "c:github_context", "github_context__github_api", "github_context")) {
            val effective = apply(request.copy(disabledToolIds = setOf(denied)))
            assertFalse(denied, effective.isToolEnabled(candidates("github_context")))
            assertTrue(denied in effective.disabledToolIds)
        }
        assertFalse(apply(request.copy(allToolsDisabled = true)).isToolEnabled(candidates("github_context")))
    }

    @Test fun workspaceAndPluginOptOutsStillDenyTheQualifiedChild() {
        val request = selection("c:github_context")
        val denied = listOf(
            features.copy(githubProfileOverrides = mapOf("p" to GitHubChatProfileOverride(githubTools = false))),
            features.withToolPluginEnabled(ToolPluginId.GITHUB, false),
            features.withProfileToolPluginEnabled("p", ToolPluginId.GITHUB, false),
            features.withToolPluginEnabled(ToolPluginId.connection("c"), false),
            features.withProfileToolPluginEnabled("p", ToolPluginId.connection("c"), false)
        )
        for (settings in denied) {
            val effective = apply(request, settings)
            assertFalse(effective.isToolEnabled(candidates("github_context")))
            assertTrue("c" in effective.disabledToolIds)
        }
    }

    @Test fun anEmptyAllowlistGrantsNothingAndAnExplicitParentKeepsItsScope() {
        val empty = apply(selection())
        assertFalse(empty.isToolEnabled(candidates("github_context")))
        assertFalse(empty.isToolEnabled(candidates("github_ci")))
        assertTrue(empty.enabledToolIds.isEmpty())
        val parent = apply(selection("c"))
        assertTrue(parent.isToolEnabled(candidates("github_context")))
        assertTrue(parent.isToolEnabled(candidates("github_ci")))
        assertEquals(setOf("c"), parent.enabledToolIds)
    }
}
