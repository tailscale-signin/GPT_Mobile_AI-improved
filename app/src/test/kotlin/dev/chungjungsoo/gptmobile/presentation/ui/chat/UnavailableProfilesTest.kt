package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import org.junit.Assert.assertEquals
import org.junit.Test

class UnavailableProfilesTest {
    private fun reply(profile: String, failure: String? = null) = MessageV2(
        chatId = 1,
        content = "Answer",
        platformType = profile,
        timeline = listOfNotNull(
            AssistantTimelineItem(AssistantTimelineItemType.TEXT, "Answer"),
            failure?.let { AssistantTimelineItem(AssistantTimelineItemType.TEXT, "Failed", profileFailure = ProfileFailureRecord.classify(it)) }
        )
    )

    /** Three of eight profiles could not answer at all, and each of them showed its own technical text. */
    @Test fun onlyProfilesThatNeedAChangeAreCounted() {
        val replies = listOf(
            reply("a"),
            reply("b", "HTTP 410: this model endpoint has been retired."),
            reply("c", "MODEL_UNAVAILABLE"),
            reply("d", "BILLING_UNAVAILABLE"),
            reply("e", "GITHUB_TASK_INCOMPLETE"),
            reply("f", "HTTP 429 too many requests")
        )
        assertEquals(3, UnavailableProfiles.count(replies))
        assertEquals("3 profiles unavailable", UnavailableProfiles.label(3))
        assertEquals("1 profile unavailable", UnavailableProfiles.label(1))
        assertEquals("A single profile explains its own failure", 0, UnavailableProfiles.count(listOf(reply("b", "MODEL_UNAVAILABLE"))))
        assertEquals("A newer reply of the same profile replaces the failed one", 0, UnavailableProfiles.count(listOf(reply("a"), reply("b", "MODEL_UNAVAILABLE"), reply("b"))))
    }
}
