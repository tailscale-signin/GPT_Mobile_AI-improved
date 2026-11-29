package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneRepositoryCachedPreparationTest {
    @Test fun changedCredentialDuringLiveAdmissionCannotIssueAnOfflineReceiptForTheEarlierToken() = runBlocking {
        for (rotate in listOf(false, true)) {
            val context = GitHubConversationContext("github", "owner", "repo", "main", "a".repeat(40), "ai", prepareIndex = true)
            val connection = ToolConnection("github", "GitHub", "github", "GITHUB", null, "BEARER", "credential", null)
            val settings = mockk<SettingRepository>()
            val connections = mockk<ToolConnectionRepository>()
            val authentication = mockk<GitHubPublicAuthCoordinator>()
            var currentToken = "initial-credential"
            coEvery { settings.getFeatureSettings() } returns AppFeatureSettings(githubPrepareIndex = setOf("github"))
            coEvery { settings.fetchPlatformV2s() } returns listOf(PlatformV2(uid = "ai", name = "AI"))
            coEvery { connections.getConnection("github") } returns connection
            coEvery { authentication.accessToken(connection) } returns currentToken
            coEvery { authentication.cachedPreparationToken(connection) } coAnswers { currentToken }
            coEvery { authentication.durableIdentity("github") } returns "identity"
            val transport = mockk<GitHubWorkspaceClient>()
            coEvery { transport.execute("get_repository", any()) } coAnswers {
                if (rotate) currentToken = "rotated-credential"
                buildJsonObject { put("full_name", "owner/repo") }
            }
            coEvery { transport.repositoryMap("owner", "repo", any()) } returns buildJsonObject {
                put(
                    "graph",
                    buildJsonObject {
                        put("repository", "owner/repo")
                        put("commit_sha", context.commitSha)
                        put("branch", context.ref)
                    }
                )
            }
            val state = GitHubRepositoryStateStore()
            val maps = PhoneRepositoryGraphRepository(settings, connections, authentication, state) { transport }
            maps.executeForMap(context, buildJsonObject { put("action", "status") })
            val authority = "${GitHubApiOrigins.GITHUB_COM.rest}:identity:${GitHubRepositoryStateStore.digest("initial-credential")}"
            assertEquals(!rotate, PhoneRepositoryCachedAccess(state, "github", authority, context).current())
        }
    }

    @Test fun offlineMaintenanceRequiresBothCurrentLocalPolicyAndAnUnrevokedLiveReceipt() = runBlocking {
        val context = GitHubConversationContext("github", "owner", "repo", "main", "a".repeat(40), "ai", prepareIndex = true)
        val connection = ToolConnection("github", "GitHub", "github", "GITHUB", null, "BEARER", "credential", null)
        val settings = mockk<SettingRepository>()
        val connections = mockk<ToolConnectionRepository>()
        val authentication = mockk<GitHubPublicAuthCoordinator>()
        var features = AppFeatureSettings(githubPrepareIndex = setOf("github"))
        var token: String? = "local-credential"
        coEvery { settings.getFeatureSettings() } coAnswers { features }
        coEvery { settings.fetchPlatformV2s() } returns listOf(PlatformV2(uid = "ai", name = "AI"))
        coEvery { connections.getConnection("github") } returns connection
        coEvery { authentication.cachedPreparationToken(connection) } coAnswers { token }
        coEvery { authentication.durableIdentity("github") } returns "identity"
        val store = GitHubRepositoryStateStore()
        val tree = "b".repeat(40)
        val blob = "c".repeat(40)
        store.write("identity:owner/repo", "phone-graph:revision:${context.commitSha}", buildJsonObject { put("tree_sha", tree) })
        store.write(
            "identity:owner/repo",
            "phone-graph:tree-v$GITHUB_TREE_CACHE_VERSION:$tree",
            buildJsonObject {
                put("tree_sha", tree)
                put("truncated", false)
                put(
                    "tree",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("path", "src/Cached.kt")
                                put("sha", blob)
                                put("type", "blob")
                                put("mode", "100644")
                                put("size", 40)
                            }
                        )
                    )
                )
            }
        )
        store.write("identity:owner/repo", "blob:$blob", buildJsonObject { put("content", "fun privateCachedSource() = 1") })
        val maps = PhoneRepositoryGraphRepository(settings, connections, authentication, store) { error("Offline preparation must not create a network client") }
        val authority = "${GitHubApiOrigins.GITHUB_COM.rest}:identity:${GitHubRepositoryStateStore.digest(requireNotNull(token))}"
        val access = PhoneRepositoryCachedAccess(store, "github", authority, context)
        assertNull(maps.prepareCached(context))
        withContext(PhoneRepositoryWarmupBudget(cachedOnly = true) { true }) {
            assertNull(maps.prepareCached(context))
            access.retain(access.capture())
            val result = requireNotNull(maps.prepareCached(context))
            assertEquals(JsonPrimitive(1), result["parsed_cached_this_batch"])
            assertEquals(JsonPrimitive(0), result["fetched_this_batch"])
            assertFalse(result.toString().contains("privateCachedSource"))
            features = features.copy(githubBlobCache = false)
            assertNull(maps.prepareCached(context))
            features = features.copy(githubBlobCache = true)
            token = null
            assertNull(maps.prepareCached(context))
            token = "local-credential"
            GitHubImmutableDiffCache(store, "github").invalidate(authority, "/repos/owner/repo/issues", 403)
            assertNull(maps.prepareCached(context))
        }
        coVerify(exactly = 0) { authentication.accessToken(any()) }
    }
}
