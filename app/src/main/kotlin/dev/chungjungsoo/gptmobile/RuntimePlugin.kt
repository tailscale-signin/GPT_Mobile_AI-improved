package dev.chungjungsoo.gptmobile

import android.content.Context

internal enum class RuntimePlugin(val id: String, val title: String, vararg val dependencies: String) {
    LOCAL("local", "Local AI Engine", "compute"),
    IMAGES("images", "On-device image engine"),
    VOICE("voice", "Voice Engine", "compute", "speech"),
    MEMORY("memory", "Offline Memory", "speech"),
    DOCUMENTS("documents", "Document Studio"),
    MAPS("maps", "Maps Engine");

    val kind: CompanionUpdates.Kind
        get() = when (this) {
            LOCAL -> CompanionUpdates.Kind.LOCAL
            IMAGES -> CompanionUpdates.Kind.IMAGE
            VOICE -> CompanionUpdates.Kind.VOICE
            MEMORY -> CompanionUpdates.Kind.MEMORY
            DOCUMENTS -> CompanionUpdates.Kind.DOCUMENT
            MAPS -> CompanionUpdates.Kind.MAPS
        }

    val companionInstalled: Boolean
        get() = modular && companionContext?.let { CompanionUpdates.endpoint(it, kind) } != null

    // Documents, maps and images route IPC explicitly before using their in-process fallback.
    val available: Boolean
        get() = bundled || ((this == LOCAL || this == VOICE || this == MEMORY) && companionInstalled)

    val bundled: Boolean
        get() = if (BuildConfig.PLAY_FEATURE_DELIVERY) {
            PlayPluginDelivery.available(this)
        } else {
            splitNames?.let { id in it && dependencies.all(it::contains) } ?: true
        }
    val guidance: String get() = "Install $title from Plugin Marketplace."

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

        @Volatile var companionContext: Context? = null
            private set

        fun initialize(context: Context) {
            companionContext = context.applicationContext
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
