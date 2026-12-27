package dev.chungjungsoo.gptmobile.data.backup

import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringBinding
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringRequest
import dev.chungjungsoo.gptmobile.data.model.ConversationCombinedSettings
import dev.chungjungsoo.gptmobile.data.queue.GatewayQueuedSelection
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubBackupPreferencesTest {
    private fun prefs(raw: String) = mapOf(ConversationCombinedPortable.FEATURE_KEY to BackupValue("string", raw))
    private val incoming = prefs("""{"conversationGitHub":{"12":{"connectionUid":"github","owner":"owner","repo":"repo","ref":"main","commitSha":"${"a".repeat(40)}","mainProfileUid":"model","autoApproveTools":true,"observedAtMillis":123}},"githubDefaultProfileUid":"model","githubProfileOverrides":{"model":{"webSearch":false,"engineeringMode":"ULTRA_MAX"},"missing":{"webSearch":true}},"githubMainProfiles":{"github":"model"},"githubPrepareIndex":["github"]}""")
    private val snapshot = ConversationCombinedPortableSnapshot(conversations = listOf(PortableConversationCombinedSettings("identity", 12, ConversationCombinedSettings())))

    @Test fun gatewayPinsAreRebuiltAfterSanitizingGlobalSettings() {
        val saved = prefs("""{"gatewayExclusiveChats":{"12":"owner","25":"deleted"}}""")
        val base = PluginBackupPreferences.sanitizeAcademic(saved)
        assertFalse(base.values.single().value.contains("gatewayExclusiveChats"))
        val current = prefs("""{"conversationIdentities":{"24":"identity","12":"other"}}""")
        val settings = GitHubBackupPreferences.restore(current, current, saved, snapshot, false, true, setOf(12, 24), emptySet(), emptySet())
        val full = GitHubBackupPreferences.restore(base, emptyMap(), saved, snapshot, true, true, setOf(12, 24), emptySet(), emptySet())
        fun pins(values: Map<String, BackupValue>) = Json.parseToJsonElement(values.values.single().value).jsonObject.getValue("gatewayExclusiveChats")
        assertEquals(Json.parseToJsonElement("""{"24":"owner"}"""), pins(settings))
        assertEquals(Json.parseToJsonElement("""{"12":"owner"}"""), pins(full))
    }

    @Test fun settingsOnlyRestoreMatchesIdentityAndResetsWriteApprovalAndFreshness() {
        val current = prefs("""{"conversationIdentities":{"24":"identity","12":"different"}}""")
        val restored = GitHubBackupPreferences.restore(current, current, incoming, snapshot, false, true, setOf(12, 24), setOf("github"), setOf("model"))
        val root = Json.parseToJsonElement(restored.getValue(ConversationCombinedPortable.FEATURE_KEY).value).jsonObject
        val contexts = root.getValue("conversationGitHub").jsonObject
        assertEquals(setOf("24"), contexts.keys)
        assertTrue(contexts.getValue("24").jsonObject.getValue("autoApproveTools").toString().toBoolean())
        assertEquals("null", contexts.getValue("24").jsonObject.getValue("observedAtMillis").toString())
        assertTrue(root.getValue("githubMainProfiles").toString().contains("model"))
        assertEquals("\"model\"", root.getValue("githubDefaultProfileUid").toString())
        assertEquals(setOf("model"), root.getValue("githubProfileOverrides").jsonObject.keys)
        assertTrue(root.getValue("githubProfileOverrides").toString().contains("ULTRA_MAX"))
    }

    @Test fun restoredChatsAdoptWorkspacesButMissingConnectionsAndProfilesDoNot() {
        val full = GitHubBackupPreferences.restore(emptyMap(), emptyMap(), incoming, snapshot, true, true, setOf(12), setOf("github"), setOf("model"))
        assertTrue(full.values.single().value.contains("owner"))
        val missing = GitHubBackupPreferences.restore(emptyMap(), emptyMap(), incoming, snapshot, true, true, setOf(12), emptySet(), setOf("model"))
        assertFalse(missing.values.single().value.contains("owner"))
        val collision = GitHubBackupPreferences.restore(emptyMap(), emptyMap(), incoming, snapshot, false, true, setOf(12), setOf("github"), setOf("model"))
        assertFalse(collision.values.single().value.contains("owner"))
    }

    @Test fun engineeringRestoreMapsLocalChatButPreservesRemoteRequestIdentity() {
        val binding = GatewayEngineeringBinding("model", "https://gateway/v1", GatewayEngineeringRequest("owner/repo", "feature/job", "main", "Fix CI", "local", chatId = 12, requestId = "stable"), principalId = "tailnet:owner")
        val saved = JsonObject(Json.parseToJsonElement(incoming.values.single().value).jsonObject + ("gatewayEngineeringJobs" to JsonArray(listOf(Json.encodeToJsonElement(GatewayEngineeringBinding.serializer(), binding)))))
        val current = prefs("""{"conversationIdentities":{"24":"identity","12":"different"}}""")
        val restored = GitHubBackupPreferences.restore(current, current, prefs(saved.toString()), snapshot, false, true, setOf(12, 24), setOf("github"), setOf("model"))
        val jobs = Json.parseToJsonElement(restored.values.single().value).jsonObject.getValue("gatewayEngineeringJobs").jsonArray
        val resumed = Json.decodeFromJsonElement(GatewayEngineeringBinding.serializer(), jobs.single())
        assertEquals(24, resumed.chatId)
        assertEquals(12, resumed.request.chatId)
        assertEquals(binding.request, resumed.request)
        assertEquals(binding.principalId, resumed.principalId)
    }

    @Test fun legacyGatewayRestoreKeepsAllUnavailableBindingsAndDoesNotRemapMessageSlotsByCoincidence() {
        val bindings = (1..80).map { number -> GatewayEngineeringBinding("missing-profile", "https://gateway/v1", GatewayEngineeringRequest("owner/repo", "feature/job", "main", "Saved task", "local", chatId = 12, requestId = "stable-$number"), principalId = "tailnet:owner", localUserMessageId = 5, localAssistantMessageId = 6, localRunId = "original-run") }
        val saved = JsonObject(mapOf("gatewayEngineeringJobs" to JsonArray(bindings.map { Json.encodeToJsonElement(GatewayEngineeringBinding.serializer(), it) })))
        val current = prefs("""{"conversationIdentities":{"24":"identity"}}""")
        val restored = GitHubBackupPreferences.restore(current, current, prefs(saved.toString()), snapshot, false, true, setOf(24), emptySet(), emptySet())
        val jobs = Json.parseToJsonElement(restored.values.single().value).jsonObject.getValue("gatewayEngineeringJobs").jsonArray.map { Json.decodeFromJsonElement(GatewayEngineeringBinding.serializer(), it) }
        assertEquals(80, jobs.size)
        assertTrue(jobs.all { it.chatId == 24 && it.request.chatId == 12 && it.profileUid == "missing-profile" })
        assertNull(jobs.first().localUserMessageId)
        assertNull(jobs.first().localAssistantMessageId)
        assertNull(jobs.first().localRunId)
    }

    @Test fun gatewayChatSelectionRestoresOnlyToTheSameConversationIdentity() {
        val selection = GatewayQueuedSelection("missing-original-profile", "original-model", "http://192.168.1.4:8090", "LLAMA", "a".repeat(64))
        val saved = prefs(JsonObject(mapOf("conversationGateway" to JsonObject(mapOf("12" to Json.encodeToJsonElement(GatewayQueuedSelection.serializer(), selection))))).toString())
        val current = prefs("""{"conversationIdentities":{"24":"identity","12":"unrelated"}}""")
        val restored = GitHubBackupPreferences.restore(current, current, saved, snapshot, false, true, setOf(12, 24), emptySet(), emptySet())
        val map = Json.parseToJsonElement(restored.values.single().value).jsonObject.getValue("conversationGateway").jsonObject
        assertEquals(setOf("24"), map.keys)
        assertEquals(selection, Json.decodeFromJsonElement(GatewayQueuedSelection.serializer(), map.getValue("24")))

        val noIdentity = GitHubBackupPreferences.restore(current, current, saved, null, false, true, setOf(12, 24), emptySet(), emptySet())
        assertTrue(Json.parseToJsonElement(noIdentity.values.single().value).jsonObject.getValue("conversationGateway").jsonObject.isEmpty())
        val sanitized = PluginBackupPreferences.sanitizeAcademic(saved)
        assertFalse(Json.parseToJsonElement(sanitized.values.single().value).jsonObject.containsKey("conversationGateway"))
    }

    @Test fun completeChatRestoreKeepsItsFrozenGatewaySelectionWithoutGrantingAReplacementProfile() {
        val selection = GatewayQueuedSelection("missing-profile", "original-model", "http://192.168.1.4:8090", "LLAMA", "a".repeat(64))
        val saved = prefs(JsonObject(mapOf("conversationGateway" to JsonObject(mapOf("12" to Json.encodeToJsonElement(GatewayQueuedSelection.serializer(), selection))))).toString())
        val restored = GitHubBackupPreferences.restore(emptyMap(), emptyMap(), saved, snapshot, true, true, setOf(12), emptySet(), emptySet())
        val map = Json.parseToJsonElement(restored.values.single().value).jsonObject.getValue("conversationGateway").jsonObject
        assertEquals(selection, Json.decodeFromJsonElement(GatewayQueuedSelection.serializer(), map.getValue("12")))
        assertEquals(setOf("12"), map.keys)
    }
}
