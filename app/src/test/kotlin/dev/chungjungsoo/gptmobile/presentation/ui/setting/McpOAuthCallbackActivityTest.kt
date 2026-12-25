package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.app.Application
import android.content.Intent
import android.net.Uri
import dev.chungjungsoo.gptmobile.data.agent.tool.mcpOAuthRedirectUri
import dev.chungjungsoo.gptmobile.presentation.ui.main.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class McpOAuthCallbackActivityTest {
    private val callback = Uri.parse(mcpOAuthRedirectUri("connection-1") + "?code=fixture&state=fixture")

    @Test fun browserRedirectOpensThisAppAndReturnsToTheScreenThatStartedSignIn() {
        // Resolve through the merged manifest, as a browser without Auth Tab does.
        val link = Intent(Intent.ACTION_VIEW, callback).addCategory(Intent.CATEGORY_BROWSABLE)
        val target = requireNotNull(RuntimeEnvironment.getApplication().packageManager.resolveActivity(link, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY))
        assertEquals(McpOAuthCallbackActivity::class.java.name, target.activityInfo.name)

        val activity = Robolectric.buildActivity(McpOAuthCallbackActivity::class.java, link).create().get()
        val started = shadowOf(activity).nextStartedActivity
        assertEquals(MainActivity::class.java.name, started.component?.className)
        assertEquals(callback, started.data)
        val reuse = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        assertEquals(reuse, started.flags and reuse)
        assertTrue(activity.isFinishing)
    }

    @Test fun otherLinksNeverReachTheApp() {
        for (address in listOf("dev.chungjungsoo.gptmobile://oauth/other/connection-1", "dev.chungjungsoo.gptmobile://elsewhere/mcp/connection-1", "https://example.org/mcp/connection-1")) {
            val activity = Robolectric.buildActivity(McpOAuthCallbackActivity::class.java, Intent(Intent.ACTION_VIEW, Uri.parse(address))).create().get()
            assertNull(address, shadowOf(activity).nextStartedActivity)
            assertTrue(activity.isFinishing)
        }
    }
}
