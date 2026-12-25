package dev.chungjungsoo.gptmobile.data.agent.tool

import java.net.URI
import java.util.Locale
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Marks one page as a result of a public web search in this turn. The optional second reader
 * normally resolves a host on this device to rule out private destinations. When the device
 * cannot resolve it, only this mark on the same public host lets that reader continue.
 */
internal class PublicSearchPage(private val url: String) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PublicSearchPage> {
        private val reserved = setOf("local", "localhost", "internal", "intranet", "private", "lan", "home", "corp", "test", "invalid", "example", "onion", "arpa", "alt")

        fun publicName(host: String?): Boolean {
            val labels = host?.lowercase(Locale.ROOT)?.trimEnd('.')?.split('.') ?: return false
            val suffix = labels.last()
            return labels.size >= 2 && labels.all { it.isNotEmpty() } && suffix.length >= 2 && suffix.any(Char::isLetter) && suffix !in reserved
        }
    }

    fun covers(candidate: String): Boolean = canonicalSearchUrl(candidate) == canonicalSearchUrl(url) &&
        publicName(runCatching { URI(candidate).host }.getOrNull())
}
