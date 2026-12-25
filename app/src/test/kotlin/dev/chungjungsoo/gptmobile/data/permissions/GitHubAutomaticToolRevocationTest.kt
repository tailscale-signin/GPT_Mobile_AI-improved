package dev.chungjungsoo.gptmobile.data.permissions

import android.content.Context
import android.content.SharedPreferences
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.dao.AgentRunDao
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubAutomaticToolRevocationTest {
    private val values = mutableMapOf<String, Any?>()
    private val editor = mockk<SharedPreferences.Editor> {
        every { putBoolean(any(), any()) } answers {
            values[firstArg()] = secondArg<Boolean>()
            this@mockk
        }
        every { putString(any(), any()) } answers {
            values[firstArg()] = secondArg<String?>()
            this@mockk
        }
        every { putLong(any(), any()) } answers {
            values[firstArg()] = secondArg<Long>()
            this@mockk
        }
        every { remove(any()) } answers {
            values.remove(firstArg<String>())
            this@mockk
        }
        every { commit() } returns true
    }
    private val preferences = mockk<SharedPreferences> {
        every { all } answers { values.toMap() }
        every { edit() } returns editor
        every { getBoolean(any(), any()) } answers { values[firstArg()] as? Boolean ?: secondArg<Boolean>() }
        every { getString(any(), any()) } answers { values[firstArg()] as? String ?: secondArg<String?>() }
        every { getLong(any(), any()) } answers { values[firstArg()] as? Long ?: secondArg<Long>() }
    }
    private val context = mockk<Context> { every { getSharedPreferences(any(), any()) } returns preferences }
    private val connection = ToolConnection(UUID.randomUUID().toString(), "GitHub", "github", "GITHUB", null, "BEARER", null, null)

    @Test fun explicitRevocationSurvivesAStoreRestartAndCannotBecomeAnAutomaticGrant() {
        val first = ToolTrustStore(context)
        first.allow(connection, "github")
        val captured = requireNotNull(first.captureApproval(connection, "github"))
        val key = first.grants().single().first
        first.revokeGrant(key)
        assertFalse(first.isApprovalCurrent(captured, connection))
        val reopened = ToolTrustStore(context)
        assertTrue(reopened.explicitlyRevoked(connection, "github"))
        assertFalse(reopened.allows(connection, "github"))
        assertTrue(reopened.grants().isEmpty())
        assertTrue(reopened.revokedModeAccess().any { it.first == key })
        reopened.restoreModeAccess(key)
        assertFalse(reopened.explicitlyRevoked(connection, "github"))
        assertFalse(reopened.allows(connection, "github"))
    }

    @Test fun pendingRevocationCannotBeClearedBeforeItsDurableCommit() {
        val trust = ToolTrustStore(context)
        trust.allow(connection, "github")
        val key = trust.grants().single().first
        val pending = trust.denyGrant(key)
        assertTrue(runCatching { trust.restoreModeAccess(key) }.isFailure)
        trust.revokeGrant(key, pending)
        assertTrue(trust.explicitlyRevoked(connection, "github"))
        trust.allow(connection, "github")
        assertFalse(trust.explicitlyRevoked(connection, "github"))
        assertTrue(trust.allows(connection, "github"))
    }

    @Test fun connectionRevocationBlocksFreshNativeAndMcpModeCallsAfterItsFenceCompletesAndRestarts() = runTest {
        for (mcp in listOf(false, true)) {
            val selected = connection.copy(connectionUid = connection.connectionUid + mcp, type = if (mcp) "MCP" else "GITHUB", endpointUrl = if (mcp) "https://api.githubcopilot.com/mcp" else null)
            val trust = ToolTrustStore(context)
            val old = requireNotNull(trust.captureApproval(selected, if (mcp) "get_file_contents" else "github"))
            ToolGrantPersistence.prepareConnectionRevocation(trust, null, selected.connectionUid).commit()
            assertFalse(trust.isApprovalCurrent(old, selected))
            val reopened = ToolTrustStore(context)
            val fresh = requireNotNull(reopened.captureApproval(selected, if (mcp) "get_file_contents" else "github"))
            assertTrue(reopened.isApprovalCurrent(fresh, selected))
            assertTrue(reopened.explicitlyRevoked(selected, "get_file_contents"))
            val (manager, dao) = modeManager(selected, reopened)
            val tool = if (mcp) "get_file_contents" else "github"
            val args = buildJsonObject {
                put("action", "repo_status")
                put("owner", "owner")
                put("repo", "repo")
            }
            assertFalse(manager.authorize(selected.connectionUid, "run", "after-revoke", tool, args))
            coVerify(exactly = 0) { dao.insert(any()) }
            val key = reopened.revokedModeAccess().single { it.first == "${selected.connectionUid}:connection" }.first
            reopened.restoreModeAccess(key)
            assertTrue(manager.authorize(selected.connectionUid, "run", "after-explicit-reenable", tool, args))
            assertTrue(reopened.grants().isEmpty())
        }
    }

    @Test fun credentialActivationInvalidatesOldClaimsWithoutCreatingOrClearingUserRevocation() = runTest {
        val trust = ToolTrustStore(context)
        val captured = requireNotNull(trust.captureApproval(connection, "github"))
        ToolGrantPersistence.prepareCredentialActivation(trust, null, connection.connectionUid).activate { Unit }
        assertFalse(trust.isApprovalCurrent(captured, connection))
        assertFalse(trust.explicitlyRevoked(connection, "github"))
        val (manager, _) = modeManager(connection, trust)
        assertTrue(manager.authorize(connection.connectionUid, "run", "rotated", "github", buildJsonObject { put("action", "repo_status") }))
        val revocation = ToolGrantPersistence.prepareConnectionRevocation(trust, null, connection.connectionUid)
        assertTrue(runCatching { trust.restoreModeAccess("${connection.connectionUid}:connection") }.isFailure)
        revocation.commit()
        ToolGrantPersistence.prepareCredentialActivation(trust, null, connection.connectionUid).activate { Unit }
        assertTrue(trust.explicitlyRevoked(connection, "github"))
        assertFalse(manager.authorize(connection.connectionUid, "run", "still-revoked", "github", buildJsonObject { put("action", "repo_status") }))
    }

    private fun modeManager(selected: ToolConnection, trust: ToolTrustStore): Pair<ToolApprovalManager, ToolApprovalDao> {
        val state = MutableStateFlow<ToolApproval?>(null)
        val dao = mockk<ToolApprovalDao>(relaxed = true) {
            coEvery { previousMatchingAction(any(), any(), any(), any(), any()) } returns null
            coEvery { insert(any()) } coAnswers {
                state.value = firstArg()
                1L
            }
            every { observe(any()) } returns state
            coEvery { claim(any()) } returns 1
        }
        val runs = mockk<AgentRunDao> { coEvery { getById("run") } returns AgentRun("run", 7, 1, 2, "profile", "provider", "model") }
        val database = mockk<ChatDatabaseV2> {
            every { toolApprovalDao() } returns dao
            every { agentRunDao() } returns runs
        }
        val connections = mockk<ToolConnectionRepository> { coEvery { getConnection(selected.connectionUid) } returns selected }
        val settings = mockk<SettingRepository> {
            coEvery { getFeatureSettings() } returns AppFeatureSettings(conversationGitHub = mapOf(7 to GitHubConversationContext(selected.connectionUid, "owner", "repo", "main", "a".repeat(40), "profile")))
        }
        return ToolApprovalManager(database, connections, trust, settings = settings) to dao
    }
}
