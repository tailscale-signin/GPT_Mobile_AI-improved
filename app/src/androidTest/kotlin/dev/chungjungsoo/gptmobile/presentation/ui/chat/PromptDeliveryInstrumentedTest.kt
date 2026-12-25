package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PromptDeliveryInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test fun cardUsesDistinctCallbacksAndDismissDoesNotDispatch() {
        val choices = mutableListOf<Boolean>()
        var dismissed = false
        compose.setContent {
            MaterialTheme {
                PromptDeliveryCard(PromptDelivery(7, false, "answer", null, "Draft") { true }, { choices += it }, { dismissed = true })
            }
        }
        compose.onNodeWithTag("prompt_follow_up").assertIsDisplayed().performClick()
        compose.onNodeWithTag("prompt_queue").assertIsDisplayed().performClick()
        compose.onNodeWithTag("keep_prompt_draft").performClick()
        compose.runOnIdle {
            assertEquals(listOf(true, false), choices)
            assertTrue(dismissed)
        }
    }

    @Test fun attachmentOffersOnlyASeparateTurn() {
        var queued = false
        compose.setContent {
            MaterialTheme {
                PromptDeliveryCard(PromptDelivery(7, false, "answer", PromptDelivery.Restriction.ATTACHMENTS, "") { true }, { queued = !it }, {})
            }
        }
        compose.onNodeWithTag("prompt_follow_up").assertIsNotEnabled()
        compose.onNodeWithTag("prompt_queue").performClick()
        compose.runOnIdle { assertTrue(queued) }
    }

    @Test fun firstArrivalFollowsAndAFreshSwipeRevealsTheQueueWithoutReattaching() {
        var following by mutableStateOf(false)
        var open by mutableStateOf(false)
        var opens = 0
        compose.setContent {
            val list = rememberLazyListState()
            val input = rememberChatScrollInput(
                listState = list,
                touchSlop = 8f,
                followingAnswer = following,
                queueOpen = open,
                onRevealQueue = {
                    opens++
                    open = true
                    following = false
                },
                onDetach = { following = false },
                onFollow = { following = true }
            )
            LazyColumn(
                modifier = Modifier.width(224.dp).height(180.dp).then(input.modifier).testTag("messages"),
                state = list
            ) {
                items(5) { Spacer(Modifier.height(40.dp)) }
                item(key = "chat-bottom-anchor") { Spacer(Modifier.size(1.dp)) }
            }
        }
        compose.onNodeWithTag("messages").performTouchInput { swipeUp() }
        compose.runOnIdle {
            assertTrue(following)
            assertFalse(open)
        }
        compose.onNodeWithTag("messages").performTouchInput { swipeUp() }
        compose.runOnIdle {
            assertTrue(open)
            assertFalse(following)
            assertEquals(1, opens)
        }
    }
}
