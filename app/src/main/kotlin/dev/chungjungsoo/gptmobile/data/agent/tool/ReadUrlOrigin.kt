package dev.chungjungsoo.gptmobile.data.agent.tool

import java.net.URI
import java.util.Locale

/** A denial or cooldown observed at one origin does not establish another origin's availability. */
internal fun readUrlCacheOrigin(uri: URI): String {
    val scheme = uri.scheme.lowercase(Locale.ROOT)
    val port = when {
        uri.port != -1 -> uri.port
        scheme == "https" -> 443
        else -> 80
    }
    return "$scheme://${uri.host.lowercase(Locale.ROOT)}:$port"
}
