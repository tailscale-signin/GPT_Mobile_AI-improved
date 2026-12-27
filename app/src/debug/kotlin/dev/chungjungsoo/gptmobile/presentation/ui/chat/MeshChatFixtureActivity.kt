package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import dagger.hilt.android.AndroidEntryPoint
import dev.chungjungsoo.gptmobile.presentation.ui.main.ProtectedActivity

/** Debug-only Hilt and privacy owner for the real chat, without the launcher's splash or navigation. */
@AndroidEntryPoint
class MeshChatFixtureActivity : ProtectedActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
    }
}
