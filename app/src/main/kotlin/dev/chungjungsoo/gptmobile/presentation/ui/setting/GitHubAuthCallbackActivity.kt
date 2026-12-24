package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.os.Bundle
import androidx.activity.ComponentActivity
import dev.chungjungsoo.gptmobile.data.github.GitHubPublicAuthConfiguration

/** Verified HTTPS callback; encrypted state and PKCE are validated before exchange. */
class GitHubAuthCallbackActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        returnOAuthCallback(GitHubPublicAuthConfiguration.project()::acceptsCallback)
    }
}
