package dev.chungjungsoo.gptmobile

import android.content.Context
import com.google.android.play.core.splitcompat.SplitCompat
import com.google.android.play.core.splitinstall.SplitInstallHelper
import com.google.android.play.core.splitinstall.SplitInstallManagerFactory

internal object PlayPluginDelivery {
    private lateinit var application: Context

    fun attach(context: Context) {
        SplitCompat.install(context)
    }

    fun initialize(context: Context) {
        application = context.applicationContext
    }

    fun modules(plugin: RuntimePlugin): Set<String> = when (plugin) {
        RuntimePlugin.LOCAL -> setOf("local", "compute")
        RuntimePlugin.IMAGES -> setOf("images")
        RuntimePlugin.VOICE -> setOf("voice", "compute", "speech")
        RuntimePlugin.MEMORY -> setOf("memory", "speech")
        RuntimePlugin.DOCUMENTS -> setOf("documents")
        RuntimePlugin.MAPS -> setOf("maps")
    }

    fun installedModules(): Set<String> =
        if (::application.isInitialized) SplitInstallManagerFactory.create(application).installedModules else emptySet()

    fun available(plugin: RuntimePlugin): Boolean = installedModules().containsAll(modules(plugin))

    fun loadImageLibrary(context: Context) {
        check(available(RuntimePlugin.IMAGES)) { "Install Image Studio from Plugin Marketplace first." }
        SplitInstallHelper.loadLibrary(context, "gptmobile_diffusion")
    }
}
