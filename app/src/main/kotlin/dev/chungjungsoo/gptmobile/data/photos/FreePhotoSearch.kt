package dev.chungjungsoo.gptmobile.data.photos

import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One collection per turn. Only network work runs in children. Grants and publication stay with the caller. */
internal class FreePhotoSearch(
    private val perSearch: Int = 4,
    private val strict: Boolean,
    private val maxResults: Int,
    parallelism: Int,
    private val allowed: (FreePhotoSource) -> Boolean,
    private val accepts: (String) -> Boolean,
    private val reserve: suspend () -> Boolean,
    private val search: suspend (PhotoRequest) -> String?,
    private val preview: suspend (PhotoHit) -> PhotoHit?
) {
    private val workers = parallelism.coerceIn(1, 3)

    private class Row(val topic: PhotoTopic, val providers: List<FreePhotoSource>, val target: Int) {
        val candidates = ArrayDeque<PhotoHit>()
        val photos = mutableListOf<PhotoHit>()
        var attempts = 0
    }

    suspend fun collect(topics: List<PhotoTopic>, publish: suspend (PhotoGroup) -> Unit): Int {
        if (perSearch < 1) return 0
        val limit = maxResults.coerceIn(0, if (topics.singleOrNull()?.single == true) 1 else 24)
        val subjects = topics.filter { it.query.isNotBlank() }.distinctBy { it.query.trim().lowercase(Locale.ROOT) }.take(minOf(6, limit))
        if (subjects.isEmpty()) return 0
        val rows = subjects.mapIndexed { index, topic ->
            val share = limit / subjects.size + if (index < limit % subjects.size) 1 else 0
            Row(topic, providers(topic), minOf(4, share))
        }
        val seen = Seen()
        var published = 0
        suspend fun publishReady(finished: Boolean) {
            while (published < rows.size) {
                val row = rows[published]
                if (!finished && row.photos.size < 4) break
                currentCoroutineContext().ensureActive()
                if (row.photos.isNotEmpty()) publish(PhotoGroup(row.topic.title, row.photos.toList()))
                published++
            }
        }

        // Give each subject a first attempt before any subject requests a fallback.
        var exhausted = false
        for (round in 0 until rows.maxOf { it.providers.size }) {
            val pending = rows.filter { round < it.providers.size && it.photos.size < it.target && it.attempts < MAX_ATTEMPTS }
                .sortedBy { it.photos.size }
            for (batch in pending.chunked(workers)) {
                val approved = mutableListOf<Row>()
                for (row in batch) {
                    currentCoroutineContext().ensureActive()
                    if (!reserve()) {
                        exhausted = true
                        break
                    }
                    approved.add(row)
                }
                val results = parallel(approved) { row ->
                    val provider = row.providers[round]
                    search(FreePhotoSources.request(provider, row.topic.query))?.let { FreePhotoSources.parse(provider, it) }
                }
                for ((row, hits) in approved.zip(results)) {
                    // Give the next source a chance even when the first returned only broken links.
                    val eligible = hits.orEmpty().filter { accepts(it.page) }
                    row.candidates.addAll(0, if (perSearch < 4) eligible.take(perSearch) else eligible)
                }
                fill(approved, seen, limit, redistribute = false)
                publishReady(finished = false)
                if (exhausted) break
            }
            if (exhausted) break
        }
        // Spare slots from a missing subject can use already retrieved candidates without new searches.
        fill(rows, seen, limit - rows.sumOf { it.photos.size }, redistribute = true)
        publishReady(finished = true)
        return rows.sumOf { it.photos.size }
    }

    private class Seen {
        val thumbnails = mutableSetOf<String>()
        val pages = mutableSetOf<String>()
        val previews = mutableSetOf<String>()
    }

    private suspend fun fill(rows: List<Row>, seen: Seen, remaining: Int, redistribute: Boolean) {
        var left = remaining
        val starts = rows.associateWith { it.attempts }
        while (left > 0) {
            val batch = mutableListOf<Pair<Row, PhotoHit>>()
            // Give each topic one worker first, then use spare workers for other previews in the same row.
            val capacity = minOf(left, workers)
            while (batch.size < capacity) {
                val before = batch.size
                for (row in rows) {
                    val target = if (redistribute) 4 else row.target
                    if (row.photos.size + batch.count { it.first === row } >= target || row.attempts >= MAX_ATTEMPTS) continue
                    if (!redistribute && row.attempts - starts.getValue(row) >= 5) continue
                    while (row.candidates.isNotEmpty()) {
                        val hit = row.candidates.first()
                        val page = identity(hit.page)
                        if (batch.any { identity(it.second.page) == page }) break
                        row.candidates.removeFirst()
                        if (page in seen.pages || !seen.thumbnails.add(identity(hit.thumbnail))) continue
                        row.attempts++
                        batch.add(row to hit)
                        break
                    }
                    if (batch.size == capacity) break
                }
                if (batch.size == before) break
            }
            if (batch.isEmpty()) break
            val ready = parallel(batch) { (_, hit) -> preview(hit) }
            batch.forEachIndexed { index, (row, original) ->
                val hit = ready[index] ?: return@forEachIndexed
                val page = identity(original.page)
                if (hit.page != original.page || page in seen.pages) return@forEachIndexed
                if (hit.previewId.isBlank() || !seen.previews.add(hit.previewId)) return@forEachIndexed
                seen.pages.add(page)
                row.photos.add(hit)
                left--
            }
        }
    }

    private suspend fun <T, R> parallel(batch: List<T>, work: suspend (T) -> R?): List<R?> = coroutineScope {
        batch.map { item ->
            async {
                try {
                    work(item)
                } catch (_: TimeoutCancellationException) {
                    // A timed-out request can fall back. An expired turn must cancel the collection.
                    currentCoroutineContext().ensureActive()
                    null
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                    null
                }
            }
        }.awaitAll()
    }

    private fun providers(topic: PhotoTopic): List<FreePhotoSource> {
        // Do not send a source-specific request elsewhere if the named provider is blocked or unavailable.
        val candidates = topic.source?.let { listOf(it) } ?: buildList {
            if (space.containsMatchIn(topic.query)) add(FreePhotoSource.NASA)
            if (art.containsMatchIn(topic.query)) add(FreePhotoSource.ART_INSTITUTE)
            if (archives.containsMatchIn(topic.query)) add(FreePhotoSource.LIBRARY_OF_CONGRESS)
            add(FreePhotoSource.OPENVERSE)
            add(FreePhotoSource.COMMONS)
            add(FreePhotoSource.WORDPRESS)
            add(FreePhotoSource.TAVILY)
        }
        return candidates.filter { (!strict || it in strictSources) && allowed(it) }
    }

    private companion object {
        const val MAX_ATTEMPTS = 8
        val strictSources = setOf(FreePhotoSource.OPENVERSE, FreePhotoSource.WORDPRESS, FreePhotoSource.TAVILY)
        val space = Regex("""(?iu)\b(?:space|nasa|astronom\w*|astronauts?|apollo|satellites?|stars?|galax(?:y|ies)|nebulae?|planets?|moon|lunar|solar|mars|venus|jupiter|saturn|neptune|hubble|james webb)\b""")
        val art = Regex("""(?iu)\b(?:art|artworks?|paintings?|portraits?|sculptures?|impressionism|monet|manet|van gogh|renoir|rembrandt|picasso)\b""")
        val archives = Regex("""(?iu)\b(?:archiv(?:e[sd]?|al)|history|historic(?:al)?|vintage|civil war|world war|19\d{2}s?|18\d{2}s?)\b""")
        fun identity(url: String): String = url.substringBefore('#').trimEnd('/')
    }
}
