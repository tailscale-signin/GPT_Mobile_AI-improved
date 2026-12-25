package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.github.GitHubPublicAuthCoordinator
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.FreeAiProvider
import dev.chungjungsoo.gptmobile.data.permissions.FreeGitHubAccess
import dev.chungjungsoo.gptmobile.data.permissions.FreeModelToolConsentStore
import dev.chungjungsoo.gptmobile.data.permissions.PersonalDataCategory
import dev.chungjungsoo.gptmobile.data.permissions.PersonalDataContext
import dev.chungjungsoo.gptmobile.data.permissions.PersonalDataGrant
import dev.chungjungsoo.gptmobile.data.permissions.ProviderPrivacyPolicy
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TemporaryGitHubResolutionTest {
    private val workspace = GitHubConversationContext("work", "sample", "selected", "main", "a".repeat(40), "writer")
    private val chat = ChatMcpToolConfig(github = workspace)
    private val request = MessageV2(id = 42, chatId = 7, content = "Inspect this repository", platformType = null)
    private val connection = ToolConnection("work", "Account", "selected", "GITHUB", "https://api.github.com", "OAUTH", "vault", "app")
    private val vault = mockk<SecretVault>()
    private val auth = mockk<GitHubPublicAuthCoordinator>()
    private val consent = mockk<FreeModelToolConsentStore>()
    private val grantId = FreeGitHubAccess.grantId(workspace)
    private val status = buildJsonObject { put("action", "status") }
    private var selection = workspace
    private var authorized = true
    private val observed = mutableListOf<Map<String, String>>()
    private var onRead: () -> Unit = {}

    private fun resolver(profile: PlatformV2): AgentToolResolver {
        val connections = mockk<ToolConnectionRepository>()
        val settings = mockk<SettingRepository>()
        coEvery { connections.listConnections() } returns listOf(connection)
        coEvery { connections.listBindingsWithConnections(any()) } returns emptyList()
        coEvery { connections.getConnection("work") } returns connection
        coEvery { settings.fetchPlatformV2s() } returns listOf(profile)
        coEvery { settings.getFeatureSettings() } answers { AppFeatureSettings(conversationGitHub = mapOf(7 to selection)) }
        every { auth.canAuthorize(connection) } returns true
        coEvery { auth.durableIdentity("work") } returns "verified-account"
        coEvery { auth.temporaryRead(connection, "verified-account", any()) } answers {
            observed += thirdArg<Map<String, String>>()
            onRead()
            buildJsonObject { put("description", "scoped result") }
        }
        val now = System.currentTimeMillis()
        val grant = PersonalDataGrant(
            profileUid = profile.uid, destinationScope = ProviderPrivacyPolicy.scope(profile), toolId = grantId,
            recipients = setOf("OVHcloud"), chatId = 7, issuedAt = now, expiresAt = now + 600_000L,
            categories = setOf(PersonalDataCategory.PRIVATE_CONTENT), downstreamRecipients = setOf("tool-service:$grantId")
        )
        every { consent.grantFor(any(), any(), any()) } answers {
            grant.takeIf { authorized && secondArg<String>() == grantId && thirdArg<Int?>() == 7 }
        }
        every { consent.isGranted(any<PlatformV2>(), any(), any()) } answers { authorized && secondArg<String>() == grantId }
        return AgentToolResolver(
            connections, settings, vault, mockk(), mockk(), mockk(), mockk(),
            freeModelToolConsentStore = consent, gitHubPublicAuth = auth
        )
    }

    @Test fun restrictedProviderNeverReceivesPrivateOrWriteOperationsEvenWithAStaleGrant() = runBlocking {
        val profile = FreeAiProvider.KILO.applyTo(PlatformV2(uid = "writer", name = "Writer"))
        val resolver = resolver(profile)
        val tools = resolver.resolve(profile.uid, chat, request).filter { it.nativeGitHub }
        assertEquals(TemporaryGitHubTool.operations.toSet(), tools.map { it.realToolName }.toSet())
        assertTrue(tools.all { it.temporaryGitHub != null && it.temporaryGitHub.privateGrantId == null })
        val read = tools.single { it.realToolName == "github_context" }
        assertFalse(read.tool.execute("1", status).isError)
        assertEquals("public", observed.single()["visibility"])
        selection = workspace.copy(repo = "other")
        assertTrue(read.tool.execute("2", status).isError)
        assertEquals(1, observed.size)
        coVerify(exactly = 0) { auth.accessToken(any()) }
        coVerify(exactly = 0) { vault.read(any()) }
    }

    @Test fun privateReadsRequireTheExactGrantBeforeAndAfterEveryCall() = runBlocking {
        val profile = FreeAiProvider.OVHCLOUD.applyTo(PlatformV2(uid = "writer", name = "Writer"))
        val resolver = resolver(profile)
        val context = PersonalDataContext(7, consent)
        withContext(context) {
            val read = resolver.resolve(profile.uid, chat, request).single { it.realToolName == "github_context" }
            assertEquals(grantId, read.externalServiceId())
            val first = read.tool.execute("first", status)
            assertFalse(first.isError)
            assertEquals(grantId, first.personalData.single().sourceToolId)
            assertEquals("private", observed.single()["visibility"])
            context.validateModel(profile)
            assertNull(context.externalToolRejection(profile, grantId))
            assertTrue(context.externalToolRejection(profile, "another-service") != null)
            onRead = { authorized = false }
            val during = runCatching { read.tool.execute("second", status) }
            assertTrue(during.isFailure || during.getOrNull()?.isError == true)
            assertFalse("scoped result" in during.toString())
            assertEquals(2, observed.size)
            assertFalse(requireNotNull(read.canReuseResult).invoke())
            assertTrue(runCatching { context.validateModel(profile) }.isFailure)
            assertTrue(runCatching { read.tool.execute("third", status) }.isFailure)
            assertEquals(2, observed.size)
        }
    }

    @Test fun missingBrokerAndDisabledPluginCannotFallBackToTheVault() = runBlocking {
        val profile = FreeAiProvider.OVHCLOUD.applyTo(PlatformV2(uid = "writer", name = "Writer"))
        val resolver = resolver(profile)
        assertFalse(resolver.resolve(profile.uid, chat.withToolDisabled("work"), request).any { it.nativeGitHub })
        every { auth.canAuthorize(connection) } returns false
        assertFalse(resolver.resolve(profile.uid, chat, request).any { it.nativeGitHub })
        coVerify(exactly = 0) { vault.read(any()) }
        coVerify(exactly = 0) { auth.accessToken(any()) }
        coVerify(exactly = 0) { auth.temporaryRead(any(), any(), any()) }
    }
}
