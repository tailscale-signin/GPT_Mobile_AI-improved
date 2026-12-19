package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.database.dao.ChatRoomV2Dao
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class PhoneRepositoryWarmupAdmissionTest {
    private val context = GitHubConversationContext("github", "owner", "repo", "main", "a".repeat(40), "ai", prepareIndex = true)
    private val profile = PlatformV2(uid = "ai", name = "AI")
    private var profiles = listOf(profile)
    private var features = AppFeatureSettings(githubPrepareIndex = setOf("github"), conversationGitHub = mapOf(7 to context))
    private val connection = ToolConnection("github", "GitHub", "github", "GITHUB", null, "BEARER", "credential", null)
    private val settings = mockk<SettingRepository>()
    private val rooms = mockk<ChatRoomV2Dao>()
    private val connections = mockk<ToolConnectionRepository>()
    private val authentication = mockk<GitHubPublicAuthCoordinator>()
    private val room = mockk<ChatRoomV2>()

    @Before fun configure() {
        coEvery { settings.getFeatureSettings() } coAnswers { features }
        coEvery { settings.fetchPlatformV2s() } coAnswers { profiles }
        coEvery { connections.getConnection("github") } returns connection
        coEvery { authentication.durableIdentity("github") } returns "account-identity"
        coEvery { rooms.getChatRoom(7) } returns room
        every { room.isTemporary } returns false
        every { room.isArchived } returns false
        every { room.activePlatform } returns listOf(profile.uid)
        every { room.privacyModeEnabled } returns false
        every { room.privacyModeLocked } returns false
    }

    private suspend fun admitted(chatId: Int = 0, selected: GitHubConversationContext = context) =
        PhoneRepositoryWarmupAdmission.authority(selected, chatId, settings, rooms, connections, authentication)

    @Test fun optedInNormalSelectedRevisionCanWarmWithoutGatewayConfiguration() = runBlocking {
        assertEquals("account-identity", admitted())
        assertEquals("account-identity", admitted(7))
    }

    @Test fun eitherCacheOptOutStopsBeforeAccountLookup() = runBlocking {
        assertNull(admitted(selected = context.copy(prepareIndex = false)))
        features = features.copy(githubPrepareIndex = emptySet())
        assertNull(admitted())
        features = features.copy(githubPrepareIndex = setOf("github"), githubBlobCache = false)
        assertNull(admitted())
        coVerify(exactly = 0) { authentication.durableIdentity(any()) }
    }

    @Test fun privateTemporaryMissingAndReboundConversationsNeverAuthorizeBackgroundSource() = runBlocking {
        every { room.isTemporary } returns true
        assertNull(admitted(7))
        every { room.isTemporary } returns false
        every { room.privacyModeEnabled } returns true
        assertNull(admitted(7))
        every { room.privacyModeEnabled } returns false
        every { room.privacyModeLocked } returns true
        assertNull(admitted(7))
        every { room.privacyModeLocked } returns false
        features = features.copy(conversationGitHub = mapOf(7 to context.copy(commitSha = "b".repeat(40))))
        assertNull(admitted(7))
        features = features.copy(conversationGitHub = emptyMap())
        assertNull(admitted(7))
        coVerify(exactly = 0) { authentication.durableIdentity(any()) }
    }

    @Test fun savedWarmupCannotOutliveLiveConversationOptOutOrInactiveProfile() = runBlocking {
        features = features.copy(conversationGitHub = mapOf(7 to context.copy(prepareIndex = false)))
        assertNull(admitted(7))
        features = features.copy(conversationGitHub = mapOf(7 to context))
        every { room.isArchived } returns true
        assertNull(admitted(7))
        every { room.isArchived } returns false
        every { room.activePlatform } returns listOf("other-profile")
        assertNull(admitted(7))
        coVerify(exactly = 0) { authentication.durableIdentity(any()) }
        every { room.activePlatform } returns listOf(profile.uid)
        assertEquals("account-identity", admitted(7))
    }

    @Test fun liveProfilePluginAndMemoryRestrictionsRemainAuthoritative() = runBlocking {
        profiles = listOf(profile.copy(enabled = false))
        assertNull(admitted())
        profiles = listOf(profile.copy(disableRemoteTools = true))
        assertNull(admitted())
        profiles = listOf(profile)
        features = features.copy(toolPluginStates = mapOf(ToolPluginId.GITHUB to false))
        assertNull(admitted())
        features = features.copy(toolPluginStates = emptyMap(), githubProfileOverrides = mapOf(profile.uid to GitHubChatProfileOverride(engineeringMemory = GitHubEngineeringMemoryMode.SESSION_ONLY)))
        assertNull(admitted())
        features = features.copy(githubProfileOverrides = mapOf(profile.uid to GitHubChatProfileOverride(githubTools = false)))
        assertNull(admitted())
        features = features.copy(githubProfileOverrides = emptyMap())
        assertNotNull(admitted())
    }
}
