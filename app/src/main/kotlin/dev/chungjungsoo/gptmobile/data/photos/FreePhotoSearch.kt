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
    private val preview: suspend (PhotoHit) -> PhotoHit?,
    private val parse: (FreePhotoSource, String) -> List<PhotoHit> = FreePhotoSources::parse,
    private val detail: PhotoDetail = PhotoDetail.STANDARD
) {
    private val workers = parallelism.coerceIn(1, 3)

    private class Row(val topic: PhotoTopic, val providers: List<FreePhotoSource>, val target: Int) {
        val candidates = ArrayDeque<PhotoHit>()

        // Pictures that only partly match the subject wait until every engine has had its turn.
        val doubtful = mutableListOf<PhotoHit>()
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
            // Split broad tours across providers without spending extra search grants.
            // An explicit engine still produces a one-entry list and has no fallback.
            val sources = providers(topic)
            val start = index % sources.size.coerceAtLeast(1)
            Row(topic, sources.drop(start) + sources.take(start), minOf(4, share))
        }
        val seen = Seen()
        var published = 0
        suspend fun publishReady(finished: Boolean) {
            while (published < rows.size) {
                val row = rows[published]
                if (!finished && row.photos.size < if (rows.size == 1) row.target else 4) break
                currentCoroutineContext().ensureActive()
                if (row.photos.isNotEmpty()) {
                    val ordered = if (detail.enhanced) {
                        row.photos.sortedWith(
                            compareByDescending(PhotoRelevance.subjectMatches(row.topic.query))
                                .thenBy { PhotoRelevance.likelyMarked(it) }
                                .thenByDescending { PhotoDetail.resolution(it.previewWidth, it.previewHeight) }
                                .thenByDescending { detail.displayPixels(it) }
                        )
                    } else {
                        row.photos.toList()
                    }
                    publish(PhotoGroup(row.topic.title, ordered))
                    row.photos.forEach { PhotoDeliveryTrace.record(PhotoDeliveryTrace.Stage.PREVIEW_COLLECTED, it) }
                }
                published++
            }
        }

        // Give each subject a first attempt before any subject requests a fallback.
        var exhausted = false
        for (round in 0 until rows.maxOf { it.providers.size }) {
            val pending = rows.filter { round < it.providers.size && it.photos.size < it.target && it.attempts < MAX_ATTEMPTS }
                .sortedBy { it.photos.size }
            var cursor = 0
            while (cursor < pending.size) {
                val approved = mutableListOf<Row>()
                while (cursor < pending.size && approved.size < workers) {
                    currentCoroutineContext().ensureActive()
                    val row = pending[cursor]
                    val source = row.providers[round]
                    // Let a refusal settle before reserving a second grant for the same engine.
                    if (approved.any { it.providers[round] == source }) break
                    cursor++
                    if (!allowed(source)) continue
                    if (!reserve()) {
                        exhausted = true
                        break
                    }
                    approved.add(row)
                }
                val results = parallel(approved) { row ->
                    val provider = row.providers[round]
                    search(FreePhotoSources.request(provider, row.topic.query))?.let { parse(provider, it) }
                }
                for ((row, hits) in approved.zip(results)) {
                    // Give the next source a chance even when the first returned only broken links.
                    val found = PhotoRelevance.select(row.topic.query, hits.orEmpty().filter { accepts(it.page) })
                    val relevant = rankCandidates(row.topic.query, found.relevant)
                    val doubtful = rankCandidates(row.topic.query, found.doubtful)
                    row.candidates.addAll(0, if (perSearch < 4) relevant.take(perSearch) else relevant)
                    row.doubtful += if (perSearch < 4) doubtful.take(perSearch) else doubtful
                }
                fill(approved, seen, limit, redistribute = false)
                publishReady(finished = false)
                if (exhausted) break
            }
            if (exhausted) break
        }
        rows.filter { it.photos.isEmpty() && it.candidates.isEmpty() }.forEach { it.candidates.addAll(it.doubtful) }
        // Spare slots from a missing subject can use already retrieved candidates without new searches.
        fill(rows, seen, limit - rows.sumOf { it.photos.size }, redistribute = true)
        publishReady(finished = true)
        return rows.sumOf { it.photos.size }
    }

    /** Prefer photographic portraits over decorative results before consuming preview slots. */
    private fun rankCandidates(query: String, hits: List<PhotoHit>): List<PhotoHit> {
        val portrait = portraitWords.containsMatchIn(query)
        if (!portrait && !detail.enhanced) return hits
        val matches = PhotoRelevance.subjectMatches(query)
        return hits.map { hit ->
            val title = hit.title
            val metadata = "$title ${hit.page}"
            val composition = if (!portrait) {
                0
            } else {
                (if (portraitWords.containsMatchIn(title)) 6 else 0) +
                    (if (documentaryWords.containsMatchIn(title)) 3 else 0) -
                    (if (decorativeWords.containsMatchIn(metadata)) 12 else 0) -
                    (if (groupWords.containsMatchIn(title)) 4 else 0)
            }
            // Precompute expensive text matches once per candidate, before spending any download slots.
            val relevance = if (detail.enhanced) matches(hit) else 0
            val marked = detail.enhanced && PhotoRelevance.likelyMarked(hit)
            // A single-photo request still gets only one slot. Use preview hints to break ties
            // before downloading, then let actual admitted dimensions drive gallery ranking.
            val width = if (detail.enhanced) detail.preferredWidth(hit) ?: hit.previewWidth else 0
            Candidate(hit, relevance, marked, composition, width.coerceIn(0, detail.edge))
        }.sortedWith(
            compareByDescending<Candidate> { it.matches }.thenBy { it.marked }.thenByDescending { it.composition }.thenByDescending { it.width }
        ).map { it.hit }
    }

    private class Candidate(val hit: PhotoHit, val matches: Int, val marked: Boolean, val composition: Int, val width: Int)

    private class Seen {
        val thumbnails = mutableSetOf<String>()
        val pages = mutableSetOf<String>()
        val previews = mutableSetOf<String>()
        val originals = mutableSetOf<String>()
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
                    // An in-flight duplicate page is not a permanent rejection.
                    // Set it aside until this batch settles, allowing an unrelated
                    // candidate to use the otherwise idle preview worker.
                    val deferred = mutableListOf<PhotoHit>()
                    while (row.candidates.isNotEmpty()) {
                        val hit = row.candidates.removeFirst()
                        val page = identity(hit.page)
                        val original = identity(hit.original)
                        if (page in seen.pages || original in seen.originals) continue
                        val alreadyScheduled = batch.any { (_, pending) ->
                            val sameOriginal = original.isNotEmpty() && identity(pending.original) == original
                            identity(pending.page) == page || sameOriginal
                        }
                        if (alreadyScheduled) {
                            deferred.add(hit)
                            continue
                        }
                        if (!seen.thumbnails.add(identity(hit.thumbnail))) continue
                        row.attempts++
                        batch.add(row to hit)
                        break
                    }
                    row.candidates.addAll(0, deferred)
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
                val originalId = identity(original.original)
                if (hit.previewId.isBlank() || hit.previewId in seen.previews || originalId in seen.originals) return@forEachIndexed
                // Commit all delivery identities together, only for an accepted preview.
                seen.previews.add(hit.previewId)
                if (originalId.isNotEmpty()) seen.originals.add(originalId)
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
        val candidates = topic.source?.let { listOf(it) } ?: FreePhotoSource.entries
        return candidates.filter { (!strict || it in strictSources) && allowed(it) }
    }

    private companion object {
        const val MAX_ATTEMPTS = 8
        val portraitWords = Regex("""(?i)\b(?:portrait|headshot|close[- ]up)\b""")
        val decorativeWords = Regex("""(?i)\b(?:wallpapers?|collages?|posters?|illustrations?|fan[- ]art|logos?|screenshots?|promotional[- ]art|artwork|trading[- ]card)\b""")
        val documentaryWords = Regex("""(?i)\b(?:photograph|editorial|press conference|interview|public appearance|archive photo)\b""")
        val groupWords = Regex("""(?i)\b(?:group photo|group portrait|team photo|pictured with|alongside)\b""")
        val strictSources = setOf(
            FreePhotoSource.BRAVE,
            FreePhotoSource.GOOGLE,
            FreePhotoSource.BING,
            FreePhotoSource.DUCKDUCKGO,
            FreePhotoSource.GOOGLE_CSE,
            FreePhotoSource.QWANT
        )
        fun identity(url: String): String = url.substringBefore('#').trimEnd('/')
    }
}
