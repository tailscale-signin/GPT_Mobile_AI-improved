package dev.chungjungsoo.gptmobile

import android.content.Context
import com.google.android.play.core.splitcompat.SplitCompat
import com.google.android.play.core.splitinstall.SplitInstallHelper
import com.google.android.play.core.splitinstall.SplitInstallManagerFactory

internal object PlayPluginDelivery {
    const val IMAGE_MODULE = "images"
    private lateinit var application: Context

    fun attach(context: Context) {
        SplitCompat.install(context)
    }

    fun initialize(context: Context) {
        application = context.applicationContext
    }

    fun imageInstalled(): Boolean =
        ::application.isInitialized && IMAGE_MODULE in SplitInstallManagerFactory.create(application).installedModules

    fun loadImageLibrary(context: Context) {
        check(imageInstalled()) { "Install Image Studio from Plugin Marketplace first." }
        SplitInstallHelper.loadLibrary(context, "gptmobile_diffusion")
    }
}
