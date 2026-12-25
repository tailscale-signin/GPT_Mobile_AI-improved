package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import dev.chungjungsoo.gptmobile.data.agent.tool.isMcpOAuthCallbackUri
import dev.chungjungsoo.gptmobile.presentation.ui.main.MainActivity

/**
 * Receives the sign-in result when the browser has no Auth Tab and opens the redirect as a link.
 * Any app can send this link, so the saved state and PKCE verifier are checked before the exchange.
 */
class McpOAuthCallbackActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        returnOAuthCallback(::isMcpOAuthCallbackUri)
    }
}

/** Closes the browser tab above the app and hands the callback to the screen that started sign-in. */
internal fun ComponentActivity.returnOAuthCallback(accepts: (String) -> Boolean) {
    val callback = intent?.data
    if (intent?.action == Intent.ACTION_VIEW && callback != null && accepts(callback.toString())) {
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = callback
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
        )
    }
    finish()
}
