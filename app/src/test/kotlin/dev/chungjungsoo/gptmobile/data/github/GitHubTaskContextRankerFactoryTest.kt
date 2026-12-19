package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubTaskContextRankerFactoryTest {
    private val context = GitHubConversationContext("github", "owner", "repo", "main", "a".repeat(40), "cloud-ai")
    private val connection = ToolConnection("github", "GitHub", "github", "GITHUB", null, "BEARER", "credential", null)
    private val profile = PlatformV2(uid = "cloud-ai", name = "Cloud AI", compatibleType = ClientType.OPENAI, apiUrl = "https://provider.example/v1", model = "cloud-model")
    private val account = "verified-account"
    private val records = mapOf("issued-summary" to "Qualified repository symbol summary")
    private val scores = mapOf("issued-summary" to 0.75)
    private var mode = GitHubEngineeringMemoryMode.HYBRID

    @Test fun admittedIdentityBindsTheLocalEncoderAndRevocationDiscardsItsScores() = runTest {
        var current = true
        var seenScope: String? = null
        var calls = 0
        val factory = GitHubTaskContextRankerFactory { query, scope, source ->
            assertEquals("inspect parser", query)
            assertEquals(records, source)
            seenScope = scope
            calls++
            current = false
            scores
        }
        val ranker = factory.create(context, connection, mode, account) { current }
        assertNull(ranker.rank("inspect parser", records, "different-account"))
        assertEquals(0, calls)
        assertNull(ranker.rank("inspect parser", records, account))
        assertEquals(1, calls)
        assertEquals(GitHubTaskContextRankerFactory.semanticScope(context, connection, account), seenScope)
        assertNotEquals(seenScope, GitHubTaskContextRankerFactory.semanticScope(context, connection, "different-account"))
        assertNull(ranker.rank("inspect parser", records, account))
        assertEquals("A revoked invocation cannot reach the encoder again", 1, calls)
    }

    @Test fun unknownOrSessionOnlyPoliciesCarryDenyOnlyRestrictions() = runTest {
        val factory = GitHubTaskContextRankerFactory { _, _, _ -> error("A denied policy must never encode") }
        for ((memory, reason, restriction) in listOf(
            Triple(null, "ENGINEERING_MEMORY_POLICY_UNAVAILABLE", GitHubTaskContextMemoryRestriction.POLICY_UNAVAILABLE),
            Triple(GitHubEngineeringMemoryMode.SESSION_ONLY, "SESSION_ONLY_MEMORY_POLICY", GitHubTaskContextMemoryRestriction.SESSION_ONLY)
        )) {
            val ranker = factory.create(context, connection, memory, account) { error("No grant is necessary for a denied ranker") }
            assertEquals(reason, ranker.fallbackReason)
            assertEquals(restriction, ranker.memoryRestriction)
            assertNull(ranker.rank("inspect parser", records, account))
        }
    }

    @Test fun cancellationPropagatesWithoutPublishingLateScores() = runTest {
        val cancelled = CancellationException("caller stopped optional ranking")
        val factory = GitHubTaskContextRankerFactory { _, _, _ -> throw cancelled }
        val ranker = factory.create(context, connection, mode, account) { true }
        val failure = runCatching { ranker.rank("inspect parser", records, account) }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertEquals(cancelled.message, failure?.message)
        assertTrue("Coroutine stack recovery must preserve the original cancellation", generateSequence(failure) { it.cause }.take(16).any { it === cancelled })
    }

    @Test fun ordinarySemanticDispatchInstallsCurrentLocalRankerAndRestoresCallerContext() = runTest {
        var calls = 0
        val factory = GitHubTaskContextRankerFactory { _, scope, supplied ->
            assertEquals(GitHubTaskContextRankerFactory.semanticScope(context, connection, account), scope)
            assertEquals(records, supplied)
            calls++
            scores
        }
        val inherited = GitHubTaskContextRanking { _, _, _ -> error("An inherited grant must not replace native admission") }
        val reader = reader(factory) {
            val ranker = requireNotNull(currentCoroutineContext()[GitHubTaskContextRanking])
            assertTrue(ranker !== inherited)
            assertNull(ranker.fallbackReason)
            assertEquals(scores, ranker.rank("inspect parser", records, account))
        }
        withContext(inherited) {
            for (allowed in listOf(GitHubEngineeringMemoryMode.HYBRID, GitHubEngineeringMemoryMode.PERSISTENT)) {
                mode = allowed
                reader.executeForMap(context, arguments(), forModel = true)
                assertSame(inherited, currentCoroutineContext()[GitHubTaskContextRanking])
            }
        }
        assertEquals(2, calls)
        assertNull(currentCoroutineContext()[GitHubTaskContextRanking])
    }

    @Test fun currentSessionOnlyPolicyRejectsAnInheritedGrant() = runTest {
        mode = GitHubEngineeringMemoryMode.SESSION_ONLY
        val factory = GitHubTaskContextRankerFactory { _, _, _ -> error("SESSION_ONLY must never encode") }
        val inherited = GitHubTaskContextRanking { _, _, _ -> error("A stale inherited grant must never execute") }
        val reader = reader(factory) {
            val ranker = requireNotNull(currentCoroutineContext()[GitHubTaskContextRanking])
            assertEquals("SESSION_ONLY_MEMORY_POLICY", ranker.fallbackReason)
            assertNull(ranker.rank("inspect parser", records, account))
        }
        withContext(inherited) { reader.executeForMap(context, arguments()) }
    }

    @Test fun callerSessionOnlyAndUnknownRestrictionsSurviveAnAdmittedHybridProfile() = runTest {
        val factory = GitHubTaskContextRankerFactory { _, _, _ -> error("Current profile admission must not widen caller memory policy") }
        for (restriction in listOf(null, GitHubEngineeringMemoryMode.SESSION_ONLY)) {
            val inherited = factory.create(context, connection, restriction, account) { true }
            val reader = reader(factory) {
                val ranker = requireNotNull(currentCoroutineContext()[GitHubTaskContextRanking])
                assertTrue(ranker !== inherited)
                assertEquals(inherited.memoryRestriction, ranker.memoryRestriction)
                assertEquals(inherited.fallbackReason, ranker.fallbackReason)
                assertNull(ranker.rank("inspect parser", records, account))
            }
            withContext(inherited) {
                reader.executeForMap(context, arguments())
                assertSame(inherited, currentCoroutineContext()[GitHubTaskContextRanking])
            }
        }
    }

    @Test fun changingCurrentMemoryPolicyBeforeEncodingPreventsTheLocalCall() = runTest {
        val factory = GitHubTaskContextRankerFactory { _, _, _ -> error("Changed current policy must be checked before encoding") }
        val reader = reader(factory) {
            val ranker = requireNotNull(currentCoroutineContext()[GitHubTaskContextRanking])
            mode = GitHubEngineeringMemoryMode.SESSION_ONLY
            assertNull(ranker.rank("inspect parser", records, account))
        }
        reader.executeForMap(context, arguments())
    }

    private fun arguments() = buildJsonObject {
        put("action", "task_context_bundle")
        put("query", "inspect parser")
        put("variant", "SEMANTIC")
    }

    /** Native admission and dispatch run normally; only account/settings and source HTTP are fixture I/O. */
    private fun reader(factory: GitHubTaskContextRankerFactory, inspect: suspend () -> Unit): PhoneRepositoryGraphRepository {
        val settings = mockk<SettingRepository>()
        val connections = mockk<ToolConnectionRepository>()
        val authentication = mockk<GitHubPublicAuthCoordinator>()
        val client = mockk<GitHubWorkspaceClient>()
        coEvery { settings.fetchPlatformV2s() } returns listOf(profile)
        coEvery { settings.getFeatureSettings() } coAnswers {
            AppFeatureSettings(githubProfileOverrides = mapOf(profile.uid to GitHubChatProfileOverride(engineeringMemory = mode)))
        }
        coEvery { connections.getConnection(connection.connectionUid) } returns connection
        coEvery { authentication.accessToken(connection) } returns "test-only-token"
        coEvery { authentication.durableIdentity(connection.connectionUid) } returns account
        coEvery { authentication.cachedPreparationToken(connection) } returns null
        coEvery { client.execute("get_repository", any()) } returns buildJsonObject { put("full_name", context.repository.fullName) }
        coEvery { client.repositoryMap(context.owner, context.repo, any()) } coAnswers {
            val arguments = thirdArg<JsonObject>()
            assertEquals(context.commitSha, (arguments.getValue("commit_sha") as kotlinx.serialization.json.JsonPrimitive).content)
            inspect()
            buildJsonObject {
                put("repository", context.repository.fullName)
                put("branch", context.ref)
                put("commit_sha", context.commitSha)
                put("source_sha", context.commitSha)
                put("variant", "SEMANTIC")
            }
        }
        return PhoneRepositoryGraphRepository(settings, connections, authentication, GitHubRepositoryStateStore(), taskRankers = factory) { client }
    }
}
