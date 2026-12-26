package dev.melo.gptmobile.plugin

/** Wire contract shared by independently released companion applications. */
object PluginProtocol {
    const val LOCAL_PACKAGE = "dev.melo.gptmobile.plugin.local"
    const val LOCAL_SERVICE = "dev.melo.gptmobile.plugin.local.LocalPluginService"
    const val LOCAL_PERMISSION = "dev.melo.gptmobile.plugin.local.BIND"
    const val VOICE_PACKAGE = "dev.melo.gptmobile.plugin.voice"
    const val VOICE_SERVICE = "dev.melo.gptmobile.plugin.voice.VoicePluginService"
    const val VOICE_PERMISSION = "dev.melo.gptmobile.plugin.voice.BIND"
    const val MEMORY_PACKAGE = "dev.melo.gptmobile.plugin.memory"
    const val MEMORY_SERVICE = "dev.melo.gptmobile.plugin.memory.MemoryPluginService"
    const val MEMORY_PERMISSION = "dev.melo.gptmobile.plugin.memory.BIND"
    const val IMAGE_PACKAGE = "dev.melo.gptmobile.imageplugin"
    const val IMAGE_SERVICE = "dev.melo.gptmobile.imageplugin.ImagePluginService"
    const val BIND_PERMISSION = "dev.melo.gptmobile.imageplugin.BIND"
    const val DOCUMENT_PACKAGE = "dev.melo.gptmobile.documentplugin"
    const val DOCUMENT_SERVICE = "dev.melo.gptmobile.documentplugin.DocumentPluginService"
    const val DOCUMENT_PERMISSION = "dev.melo.gptmobile.documentplugin.BIND"
    const val MAPS_PACKAGE = "dev.melo.gptmobile.mapsplugin"
    const val MAPS_ACTIVITY = "dev.melo.gptmobile.mapsplugin.MapsActivity"
    const val MAPS_PERMISSION = "dev.melo.gptmobile.mapsplugin.OPEN"
    const val CHECK_PDF_PERMISSION = 8
    const val NO_TEXT = 6
    const val INVALID_INPUT = 7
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
