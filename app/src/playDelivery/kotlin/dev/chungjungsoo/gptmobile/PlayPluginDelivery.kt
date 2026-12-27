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
        PlayInstallSessions.initialize(application)
    }

    fun modules(plugin: RuntimePlugin): Set<String> = plugin.dependencies.toSet() + plugin.id

    fun installedModules(): Set<String> =
        if (::application.isInitialized) SplitInstallManagerFactory.create(application).installedModules else emptySet()

    fun available(plugin: RuntimePlugin): Boolean = installedModules().containsAll(modules(plugin))

    fun loadImageLibrary(context: Context) {
        check(available(RuntimePlugin.IMAGES)) { "Install the on-device image engine from Plugin Marketplace first." }
        SplitInstallHelper.loadLibrary(context, "gptmobile_diffusion")
    }
}
