package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class GitHubSelectedProfileIdentityTest {
    private val selected = PlatformV2(name = "selected", uid = "selected", compatibleType = ClientType.LLAMA, model = "", apiUrl = "http://100.64.0.2:8090/v1", providerConnectionUid = "connection")

    @Test fun promptAndSamplingPreparationPreserveTheSelectedRoute() {
        GitHubSelectedProfileIdentity.requireSelected(selected, selected.copy(temperature = 0.2f, systemPrompt = "bounded analysis"), selected.uid)
    }

    @Test fun staleConversationModelRequiresAnExplicitRebindWithoutChangingAcceptedWork() {
        val configured = selected.copy(model = "qwen-48k")
        val original = mapOf(selected.uid to "previous-model")
        assertEquals("previous-model", GitHubSelectedProfileIdentity.conflictingChatModel(configured, original))
        val next = original + (configured.uid to configured.model)
        assertNull(GitHubSelectedProfileIdentity.conflictingChatModel(configured, next))
        assertNull(GitHubSelectedProfileIdentity.conflictingChatModel(configured, mapOf("other" to "previous-model")))
        assertThrows(IllegalStateException::class.java) {
            GitHubSelectedProfileIdentity.requireSelected(configured, configured.copy(model = original.getValue(configured.uid)), configured.uid)
        }
    }

    @Test fun everyPreparedIdentityChangeFailsClosedBeforeAnyFactory() {
        for (changed in listOf(
            selected.copy(uid = "other"),
            selected.copy(model = "guessed-default"),
            selected.copy(compatibleType = ClientType.OPENROUTER),
            selected.copy(apiUrl = "https://other.example/v1"),
            selected.copy(providerConnectionUid = "other-credentials")
        )) {
            assertThrows(IllegalStateException::class.java) { GitHubSelectedProfileIdentity.requireSelected(selected, changed, selected.uid) }
        }
        assertThrows(IllegalStateException::class.java) { GitHubSelectedProfileIdentity.requireSelected(selected, selected, "other") }
    }
}
