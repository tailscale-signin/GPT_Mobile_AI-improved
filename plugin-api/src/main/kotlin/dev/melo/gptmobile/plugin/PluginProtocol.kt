package dev.melo.gptmobile.plugin

/** Wire contract shared by independently released companion applications. */
object PluginProtocol {
    const val IMAGE_PACKAGE = "dev.melo.gptmobile.imageplugin"
    const val IMAGE_SERVICE = "dev.melo.gptmobile.imageplugin.ImagePluginService"
    const val BIND_PERMISSION = "dev.melo.gptmobile.imageplugin.BIND"
    const val VERSION = 1
    const val META_PROTOCOL = "dev.melo.gptmobile.plugin.protocol"
    const val RUN = 1
    const val CANCEL = 2
    const val DONE = 3
    const val FAILED = 4
    const val BUSY = 5

    fun acceptsProtocol(version: Int): Boolean = version == VERSION

    fun acceptsCaller(packageName: String, signaturesMatch: Boolean): Boolean =
        signaturesMatch && packageName in setOf("dev.melo.gptmobile.improved", "dev.melo.gptmobile.improved.geniex")
}
