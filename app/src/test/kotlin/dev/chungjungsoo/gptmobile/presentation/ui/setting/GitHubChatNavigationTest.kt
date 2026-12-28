package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.NavBackStackEntry
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatScreen
import dev.chungjungsoo.gptmobile.presentation.ui.chat.chatViewModelOwner
import dev.chungjungsoo.gptmobile.presentation.ui.chat.gitHubTopFadeHeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class GitHubChatNavigationTest {
    @get:Rule val compose = createComposeRule()

    private class ChatOwner :
        LifecycleOwner,
        ViewModelStoreOwner {
        override val lifecycle: LifecycleRegistry = LifecycleRegistry(this)
        override val viewModelStore = ViewModelStore()
    }

    @Test fun unreadyChatDoesNotResolveDefaultHiltModels() {
        val pending = ChatOwner()
        val retired = ChatOwner()
        var composed = false
        compose.runOnIdle {
            retired.lifecycle.currentState = Lifecycle.State.CREATED
            retired.lifecycle.currentState = Lifecycle.State.DESTROYED
        }
        compose.setContent {
            CompositionLocalProvider(LocalViewModelStoreOwner provides pending) {
                ChatScreen(onBackAction = {})
            }
            CompositionLocalProvider(LocalViewModelStoreOwner provides retired) {
                ChatScreen(onBackAction = {})
            }
            SideEffect { composed = true }
        }
        compose.runOnIdle { assertTrue(composed) }
    }

    @Test fun chatWaitsForCreationAndDropsThePoppedOwnerEvenBelowStarted() {
        val first = ChatOwner()
        val second = ChatOwner()
        var selected by mutableStateOf(first)
        var resolved: ViewModelStoreOwner? = first
        compose.setContent {
            CompositionLocalProvider(LocalViewModelStoreOwner provides selected) {
                val owner = chatViewModelOwner()
                SideEffect { resolved = owner }
            }
        }
        compose.runOnIdle {
            assertNull(resolved)
            first.lifecycle.currentState = Lifecycle.State.CREATED
        }
        compose.runOnIdle {
            assertSame(first, resolved)
            first.lifecycle.currentState = Lifecycle.State.RESUMED
        }
        compose.runOnIdle {
            assertSame(first, resolved)
            first.lifecycle.currentState = Lifecycle.State.CREATED
        }
        compose.runOnIdle {
            assertSame(first, resolved)
            first.lifecycle.currentState = Lifecycle.State.DESTROYED
        }
        compose.runOnIdle {
            assertNull(resolved)
            second.lifecycle.currentState = Lifecycle.State.CREATED
            selected = second
        }
        compose.runOnIdle {
            assertSame(second, resolved)
            second.lifecycle.currentState = Lifecycle.State.DESTROYED
        }
        compose.runOnIdle { assertNull(resolved) }
    }

    @Test fun replacingALiveChatWithAPoppedEntryClearsTheOwnerAndDetachesItsObserver() {
        val live = ChatOwner()
        val popped = ChatOwner()
        var selected by mutableStateOf(live)
        var resolved: ViewModelStoreOwner? = null
        compose.runOnIdle {
            live.lifecycle.currentState = Lifecycle.State.RESUMED
            popped.lifecycle.currentState = Lifecycle.State.CREATED
            popped.lifecycle.currentState = Lifecycle.State.DESTROYED
        }
        compose.setContent {
            val owner = chatViewModelOwner(selected)
            SideEffect { resolved = owner }
        }
        compose.runOnIdle {
            assertSame(live, resolved)
            selected = popped
        }
        compose.runOnIdle {
            assertNull(resolved)
            assertEquals(0, live.lifecycle.observerCount)
            selected = live
        }
        compose.runOnIdle {
            assertSame(live, resolved)
            live.lifecycle.currentState = Lifecycle.State.DESTROYED
        }
        compose.runOnIdle { assertNull(resolved) }
    }

    @Test fun openingAFavouritePassesItsReplyToTheNestedChatEntry() {
        lateinit var entry: NavBackStackEntry
        compose.setContent {
            GitHubChatNavigation(9, "profile", 0.dp, targetMessageId = 42) {
                val current = LocalViewModelStoreOwner.current as NavBackStackEntry
                SideEffect { entry = current }
            }
        }
        compose.runOnIdle {
            assertEquals(9, requireNotNull(entry.arguments).getInt("chatRoomId"))
            assertEquals(42, requireNotNull(entry.arguments).getInt("targetMessageId"))
        }
    }

    @Test fun measuredExpansionAndCollapseReachTheSameRetainedConversation() {
        var measuredHeader by mutableStateOf(48.dp)
        var binding by mutableStateOf("original")
        lateinit var projection: Projection
        var density = 1f
        compose.setContent {
            MaterialTheme {
                Scaffold(
                    modifier = Modifier.size(320.dp, 600.dp).testTag("workspace"),
                    topBar = { Box(Modifier.height(measuredHeader)) }
                ) { padding ->
                    val capturedBinding = binding
                    GitHubChatNavigation(9, "profile", padding.calculateTopPadding()) { headerHeight ->
                        val identity = remember { Any() }
                        val entry = LocalViewModelStoreOwner.current as NavBackStackEntry
                        density = LocalDensity.current.density
                        SideEffect {
                            projection = Projection(identity, entry, headerHeight, gitHubTopFadeHeight(headerHeight.value, 800f, true), capturedBinding)
                        }
                        Box(Modifier.fillMaxSize().padding(top = headerHeight)) {
                            Box(Modifier.size(1.dp).testTag("first_message"))
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        val original = projection
        assertEquals(9, requireNotNull(original.entry.arguments).getInt("chatRoomId"))
        assertEquals(-1, requireNotNull(original.entry.arguments).getInt("targetMessageId"))
        assertEquals("profile", original.entry.arguments?.getString("enabledPlatforms"))
        assertEquals("STANDARD", original.entry.arguments?.getString("conversationMode"))
        for (height in listOf(48.dp, 96.dp, 144.dp, 96.dp, 48.dp)) {
            compose.runOnIdle {
                measuredHeader = height
                binding = "header:${height.value}"
            }
            compose.waitForIdle()
            assertSame(original.identity, projection.identity)
            assertSame(original.entry, projection.entry)
            assertEquals(height, projection.headerHeight)
            assertEquals(height.value + 24f, projection.fadeHeight, 0f)
            assertEquals("header:${height.value}", projection.binding)
            val workspace = compose.onNodeWithTag("workspace").fetchSemanticsNode().boundsInRoot
            val message = compose.onNodeWithTag("first_message").fetchSemanticsNode().boundsInRoot
            assertEquals(height.value * density, message.top - workspace.top, 1f)
        }
    }

    private data class Projection(
        val identity: Any,
        val entry: NavBackStackEntry,
        val headerHeight: Dp,
        val fadeHeight: Float,
        val binding: String
    )
}
