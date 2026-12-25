package dev.chungjungsoo.gptmobile

import android.content.Context

internal enum class RuntimePlugin(val id: String, val title: String, vararg val dependencies: String) {
    LOCAL("local", "Local AI Engine", "compute"),
    IMAGES("images", "Image Studio"),
    VOICE("voice", "Voice Engine", "compute", "speech"),
    MEMORY("memory", "Offline Memory", "speech"),
    DOCUMENTS("documents", "Document Studio"),
    MAPS("maps", "Maps Engine");

    val available: Boolean
        get() = if (BuildConfig.PLAY_FEATURE_DELIVERY) {
            PlayPluginDelivery.available(this)
        } else {
            splitNames?.let { id in it && dependencies.all(it::contains) } ?: true
        }
    val guidance: String get() = if (BuildConfig.PLAY_FEATURE_DELIVERY) {
        "Install $title from Plugin Marketplace."
    } else {
        "Install $title from the matching GPT Mobile split release."
    }

    fun requireInstalled() = check(available) { guidance }

    companion object {
        internal fun removableModules(plugin: RuntimePlugin, installed: Set<String>): Set<String> {
            val remainingDependencies = entries
                .filter { it != plugin && it.id in installed }
                .flatMap { it.dependencies.toList() }
                .toSet()
            return (plugin.dependencies.toSet() + plugin.id)
                .intersect(installed) - remainingDependencies
        }

        // A null inventory denotes the original all-in-one distribution.
        @Volatile private var splitNames: Set<String>? = null

        val modular: Boolean get() = splitNames != null

        fun initialize(context: Context) {
            if (dev.chungjungsoo.gptmobile.BuildConfig.PLAY_FEATURE_DELIVERY) {
                PlayPluginDelivery.initialize(context)
                return
            }
            try {
                context.assets.open("modular-core").use { check(it.read() == '1'.code) }
            } catch (_: java.io.FileNotFoundException) {
                return
            }
            splitNames = context.packageManager.getPackageInfo(context.packageName, 0).splitNames.orEmpty().toSet()
        }
    }
}
