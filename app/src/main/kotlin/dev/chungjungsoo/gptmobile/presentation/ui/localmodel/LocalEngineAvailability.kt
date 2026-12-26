package dev.chungjungsoo.gptmobile.presentation.ui.localmodel

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.chungjungsoo.gptmobile.RuntimePlugin

/** Package installation and uninstall return through the system UI. Re-check the signed endpoint. */
@Composable
internal fun rememberLocalEngineAvailable(): Boolean {
    val owner = LocalLifecycleOwner.current
    var installed by remember(owner) { mutableStateOf(RuntimePlugin.LOCAL.available) }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) installed = RuntimePlugin.LOCAL.available
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    return installed
}
