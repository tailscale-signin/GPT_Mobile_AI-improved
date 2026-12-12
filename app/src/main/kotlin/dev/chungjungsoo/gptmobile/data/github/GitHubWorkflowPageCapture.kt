package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.ReplayUtf8
import java.util.Locale

/** A task reads one captured workflow page until it explicitly requests fresh remote evidence. */
internal class GitHubWorkflowPageCapture(
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val wallClock: () -> Long = System::currentTimeMillis
) {
    internal data class Captured(val payload: String, val observedAtMillis: Long, val at: Long)
    private data class Entry(val captured: Captured, val bytes: Long)
    private val pages = linkedMapOf<String, Entry>()
    private var bytes = 0L
    private fun stream(owner: String, repo: String, perPage: Int) = "${owner.lowercase(Locale.ROOT)}/${repo.lowercase(Locale.ROOT)}|$perPage|"
    private fun remove(key: String) {
        pages.remove(key)?.let { bytes -= it.bytes }
    }

    @Synchronized fun read(owner: String, repo: String, page: Int, perPage: Int, verifyLive: Boolean): Captured? {
        val prefix = stream(owner, repo, perPage)
        if (verifyLive) {
            if (page == 1) pages.keys.filter { it.startsWith(prefix) }.forEach(::remove) else remove(prefix + page)
            return null
        }
        val key = prefix + page
        val captured = pages[key]?.captured ?: return null
        if (now() - captured.at !in 0..300_000) {
            remove(key)
            return null
        }
        return captured
    }

    @Synchronized fun remember(owner: String, repo: String, page: Int, perPage: Int, payload: String) {
        // Every UTF-16 code unit costs at least one UTF-8 byte, including
        // malformed surrogates. Never allocate a payload-sized byte buffer
        // merely to decide whether it fits the cache.
        if (payload.length > MAX_BYTES) return
        val size = ReplayUtf8.byteCount(payload)
        if (size > MAX_BYTES) return
        val key = stream(owner, repo, perPage) + page
        remove(key)
        pages[key] = Entry(Captured(payload, wallClock(), now()), size)
        bytes += size
        while (pages.size > 128 || bytes > MAX_BYTES) remove(pages.keys.first())
    }

    @Synchronized fun clear() {
        pages.clear()
        bytes = 0
    }

    companion object {
        private const val MAX_BYTES = 2 * 1024 * 1024
    }
}
