package dev.chungjungsoo.gptmobile.data.github

import java.security.MessageDigest

/** Keep a small set of open workspace pages in memory. Every use needs a fresh authorized GET. */
internal class GatewayResultPages(
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000 },
    private val maxCharacters: Int = 256 * 1024,
    private val maxEntries: Int = 12
) {
    private class Page(val tag: String, val body: String, val saved: Long)

    private val pages = LinkedHashMap<String, Page>(16, 0.75f, true)
    private var characters = 0

    @Synchronized
    private fun remove(key: String) {
        characters -= pages.remove(key)?.body?.length ?: 0
    }

    @Synchronized
    private fun current(key: String): Page? {
        val now = nowMillis()
        pages.filterValues { now - it.saved !in 0L until 60_000L }.keys.forEach(::remove)
        return pages[key]
    }

    @Synchronized
    private fun save(key: String, page: Page) {
        remove(key)
        pages[key] = page
        characters += page.body.length
        while (characters > maxCharacters || pages.size > maxEntries) remove(pages.keys.first())
    }

    /** Hash the identity and full query so paths and search terms do not become retained keys. */
    fun key(authority: String, path: String): String = digest("${authority.length}:$authority$path")

    fun validator(key: String): String? = current(key)?.tag

    fun resolve(key: String, sent: String?, status: Int, tag: String?, body: String): String {
        if (status == 304) {
            val page = current(key)
            check(page != null && sent == page.tag && tag == sent && body.isEmpty()) {
                "The Gateway did not validate the selected page. Refresh the workspace."
            }
            return page.body
        }
        if (status == 200 && body.isNotEmpty() && body.length <= maxCharacters && tag != null && tag == entityTag(body)) {
            save(key, Page(tag, body, nowMillis()))
        } else {
            remove(key)
        }
        return body
    }

    companion object {
        private fun digest(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).toHexString()

        internal fun entityTag(text: String): String = "\"${digest(text)}\""
    }
}
