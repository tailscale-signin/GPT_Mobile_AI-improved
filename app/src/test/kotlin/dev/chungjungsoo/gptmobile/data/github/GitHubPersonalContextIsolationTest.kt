package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.database.entity.AssistantRevision
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedModelResponse
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.permissions.PersonalDataCategory
import dev.chungjungsoo.gptmobile.data.permissions.PersonalDataProvenance
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubPersonalContextIsolationTest {
    private fun history(label: PersonalDataProvenance) = listOf(
        listOf(
            MessageV2(
                chatId = 7,
                content = "A reply derived from saved context",
                platformType = "local",
                timeline = listOf(AssistantTimelineItem(AssistantTimelineItemType.NOTICE, personalData = listOf(label)))
            )
        )
    )
    private val repository = PersonalDataProvenance(
        sourceToolId = "github_engineering_memory",
        sourceProfileUid = "local",
        sourceRef = "digest",
        categories = setOf(PersonalDataCategory.PRIVATE_CONTENT),
        localOnly = true,
        sourceConnectionUid = "github-connection",
        retentionChatId = 7
    )

    @Test fun generalPersonalMemoryRequiresPhysicallyCleanHistory() {
        assertTrue(GitHubPersonalContextIsolation.requiresFreshTurn(history(repository.copy(sourceToolId = "memory")), "github-connection", 7))
    }

    @Test fun repositoryMemoryCanReturnOnlyToTheSameChatAndConnection() {
        assertFalse(GitHubPersonalContextIsolation.requiresFreshTurn(history(repository), "github-connection", 7))
        assertTrue(GitHubPersonalContextIsolation.requiresFreshTurn(history(repository), "other-connection", 7))
        assertTrue(GitHubPersonalContextIsolation.requiresFreshTurn(history(repository), "github-connection", 8))
        assertTrue(GitHubPersonalContextIsolation.requiresFreshTurn(history(repository.copy(sourceConnectionUid = null)), "github-connection", 7))
    }

    @Test fun cleanProjectionDropsPrivateRepliesAndRecoveryButPreservesTheCurrentUserRequest() {
        val previous = MessageV2(chatId = 7, content = "Earlier request", platformType = null)
        val current = MessageV2(chatId = 7, content = "Fix this repository", platformType = null)
        val privateHistory = history(repository.copy(sourceToolId = "memory"))
        val projected = GitHubPersonalContextIsolation.project(listOf(previous, current), privateHistory, "github-connection", emptyList())
        assertTrue(projected.fresh)
        assertTrue(projected.assistants.isEmpty())
        assertTrue(projected.users == listOf(current))
        assertTrue(privateHistory.flatten().single().content.isNotEmpty())
        val legacy = GitHubPersonalContextIsolation.project(listOf(current), emptyList(), "github-connection", listOf(repository.copy(sourceConnectionUid = null)))
        assertTrue(legacy.fresh)
    }

    @Test fun changingToARemoteProfileDropsLocalRepositoryMemoryAndDerivedReplies() {
        val current = MessageV2(chatId = 7, content = "status", platformType = null)
        val remote = GitHubPersonalContextIsolation.project(listOf(current), history(repository), "github-connection", emptyList(), privateDestination = false)
        assertTrue(remote.fresh)
        assertTrue(remote.assistants.isEmpty())
        assertTrue(remote.users == listOf(current))
        val local = GitHubPersonalContextIsolation.project(listOf(current), history(repository), "github-connection", emptyList(), privateDestination = true)
        assertFalse(local.fresh)
        assertTrue(local.assistants.isNotEmpty())
    }

    @Test fun archivedCombinedLocalOnlySourceRequiresCleanHistoryEvenWhenLatestAnswerIsPublic() {
        val current = MessageV2(chatId = 7, content = "Current request", platformType = null)
        val archived = CombinedModelResponse(
            platformUid = "local",
            platformName = "Local",
            content = "Local source",
            localOnly = true
        )
        val prior = MessageV2(
            chatId = 7,
            content = "Public latest answer",
            platformType = "local",
            revisions = listOf(AssistantRevision(content = "Archived answer", createdAt = 1, combinedSources = listOf(archived)))
        )
        for (destination in listOf(true, false)) {
            val projected = GitHubPersonalContextIsolation.project(
                listOf(current),
                listOf(listOf(prior)),
                "github-connection",
                emptyList(),
                privateDestination = destination
            )
            assertTrue(projected.fresh)
            assertTrue(projected.assistants.isEmpty())
            assertTrue(projected.users == listOf(current))
        }
        val publicRevision = prior.copy(revisions = listOf(prior.revisions.single().copy(combinedSources = listOf(archived.copy(localOnly = false)))))
        assertFalse(GitHubPersonalContextIsolation.requiresFreshTurn(listOf(listOf(publicRevision)), "github-connection", 7))
    }

    @Test fun firstRestrictedTurnDoesNotMaterializeOrVisitLaterTurns() {
        val first = history(repository.copy(sourceToolId = "memory")).single()
        val turns = object : AbstractList<List<MessageV2>>() {
            override val size = 100_000
            override fun get(index: Int): List<MessageV2> {
                check(index == 0) { "A known restriction must stop the history scan" }
                return first
            }
        }
        assertTrue(GitHubPersonalContextIsolation.requiresFreshTurn(turns, "github-connection", 7))
    }

    @Test fun ordinaryRepositoryHistoryRemainsAvailable() {
        assertFalse(GitHubPersonalContextIsolation.requiresFreshTurn(listOf(listOf(MessageV2(content = "Read source file", platformType = "local"))), "github-connection", 7))
    }
}
