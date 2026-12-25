package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneRepositoryGraphForegroundTest {
    private val context = GitHubConversationContext("github", "owner", "repo", "main", "a".repeat(40), "ai")

    private fun repository(entered: CompletableDeferred<Unit>): PhoneRepositoryGraphRepository {
        val settings = mockk<SettingRepository>()
        val connections = mockk<ToolConnectionRepository>()
        val authentication = mockk<GitHubPublicAuthCoordinator>()
        coEvery { settings.getFeatureSettings() } returns AppFeatureSettings()
        coEvery { settings.fetchPlatformV2s() } returns listOf(PlatformV2(uid = "ai", name = "AI"))
        coEvery { connections.getConnection("github") } returns ToolConnection("github", "GitHub", "github", "GITHUB", null, "BEARER", "credential", null)
        coEvery { authentication.accessToken(any()) } coAnswers {
            entered.complete(Unit)
            awaitCancellation()
        }
        return PhoneRepositoryGraphRepository(settings, connections, authentication, GitHubRepositoryStateStore()) { error("No source transport should run during the controlled authentication wait") }
    }

    @Test fun foregroundReadersAreVisibleBeforeNetworkAdmissionAndReleasedOnCancellation() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val maps = repository(entered)
        val read = async { maps.executeForMap(context, buildJsonObject { put("action", "status") }) }
        entered.await()
        assertTrue(maps.hasForegroundReads)
        read.cancelAndJoin()
        assertFalse(maps.hasForegroundReads)
    }

    @Test fun backgroundPreparationDoesNotMarkItselfAsForegroundWork() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val maps = repository(entered)
        val read = async { withContext(PhoneRepositoryWarmupBudget { true }) { maps.executeForMap(context, buildJsonObject { put("action", "index") }) } }
        entered.await()
        assertFalse(maps.hasForegroundReads)
        read.cancelAndJoin()
        assertFalse(maps.hasForegroundReads)
    }
}
