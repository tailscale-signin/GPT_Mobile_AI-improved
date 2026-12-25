package dev.chungjungsoo.gptmobile

import android.content.Context

/** The GitHub distribution uses its existing APK delivery path. */
internal object PlayPluginDelivery {
    fun attach(context: Context) = Unit
    fun initialize(context: Context) = Unit
    fun available(plugin: RuntimePlugin): Boolean = false
    fun loadImageLibrary(context: Context) = System.loadLibrary("gptmobile_diffusion")
}
