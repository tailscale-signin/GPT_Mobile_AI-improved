package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ApprovedReadOnlyAgentTool
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.TrustedToolOperation
import dev.chungjungsoo.gptmobile.data.dto.ApiState
import dev.chungjungsoo.gptmobile.data.model.PluginExecutionSettings
import dev.chungjungsoo.gptmobile.data.photos.FreePhotoPlan
import dev.chungjungsoo.gptmobile.data.photos.FreePhotoSource
import dev.chungjungsoo.gptmobile.data.photos.FreePhotoTransport
import dev.chungjungsoo.gptmobile.data.photos.PhotoDeliveryTrace
import dev.chungjungsoo.gptmobile.data.photos.PhotoDetail
import dev.chungjungsoo.gptmobile.data.photos.PhotoGroup
import dev.chungjungsoo.gptmobile.data.photos.PhotoHit
import dev.chungjungsoo.gptmobile.data.photos.PhotoIntent
import dev.chungjungsoo.gptmobile.data.photos.PhotoRelevance
import dev.chungjungsoo.gptmobile.data.photos.PhotoRequest
import dev.chungjungsoo.gptmobile.data.photos.PhotoTopic
import dev.chungjungsoo.gptmobile.data.photos.PhotoTurn
import dev.chungjungsoo.gptmobile.data.photos.cachedPhotoQuality
import dev.chungjungsoo.gptmobile.data.repository.PhotoContinuationBudget
import dev.chungjungsoo.gptmobile.data.repository.collectFreePhotoResults
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** The network side of one lookup. Host allowlists, pacing and byte limits stay with the transport. */
internal class PhotoLookup(
    val search: suspend (PhotoRequest, suspend () -> Boolean) -> String?,
    val preview: suspend (PhotoHit) -> PhotoHit?,
    val canSearch: (FreePhotoSource) -> Boolean = { true }
) {
    constructor(transport: FreePhotoTransport) : this(transport::search, transport::preview, transport::canSearch)
}

/**
 * Lets the model place real photos in its answer. The app owns the pixels, page titles and links:
 * the model receives only its own subjects and the number of photos prepared for delivery.
 *
 * One instance serves one accepted turn.
 */
internal class ShowPhotosTool(
    private val settings: suspend () -> PluginExecutionSettings,
    private val allowed: suspend () -> Boolean,
    private val open: (permitted: suspend () -> Boolean) -> PhotoLookup
) : AgentTool,
    ApprovedReadOnlyAgentTool,
    TrustedToolOperation {
    override val approvedReadOnly = true
    override val operationEffect = ToolOperationEffect.READ_ONLY

    override val definition = AgentToolDefinition(
        name = NAME,
        description = "Search for real photos, pictures and images and show them to the user inside this chat, next to your text. " +
            "Use it when the user asks to see something, or when seeing a clearly identified public figure, places, landmarks, animals, plants, food, art, styles or objects makes the answer clearer. " +
            "Call it once, before writing the answer. It cannot generate, edit or read images. Do not use it for private people.",
        inputSchema = Json.parseToJsonElement(
            """{"type":"object","properties":{"subjects":{"type":"array","minItems":1,"maxItems":$MAX_ROWS,"items":{"type":"string","minLength":$MIN_SUBJECT,"maxLength":80},"description":"Short public search subjects, one per part of your answer, in the order you will write about them. Example: [\"Eiffel Tower Paris\",\"Montmartre Paris\"]. Use one subject for a simple request."},"per_subject":{"type":"integer","minimum":1,"maximum":4,"description":"Photos per subject. Use 1 for a single picture."}},"required":["subjects"],"additionalProperties":false}"""
        ) as JsonObject
    )

    private val turn = Mutex()
    private val shown = linkedSetOf<String>()
    private var calls = 0
    private var deliveredCandidates = 0

    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = turn.withLock {
        val context = currentCoroutineContext()
        val policy = context[AdaptiveWebSearch]
        val rules = policy?.rules ?: WebTurnRules()
        val effort = policy?.effort ?: IntelligenceEffort.BALANCED
        // Message-level web choices apply to photos too. These sources carry no dates to check.
        if (policy?.searchAllowed == false || rules.allowedLinks != null || !rules.acceptsDate(null) || "builtin-duckduckgo" in rules.avoid || !allowed()) {
            return refused(callId, "PHOTO_SEARCH_UNAVAILABLE", "Photo search is off for this message. Answer in words and do not mention a missing gallery unless the user asked for photos.")
        }
        val rows = (rowLimit(effort, rules.conserve) - shown.size).coerceAtMost(MAX_ROWS - shown.size)
        val plannedLimit = if (policy == null || context[PhotoTurn]?.intent == PhotoIntent.REQUESTED) {
            MAX_ROWS * 4
        } else {
            photoLimit(effort)
        }
        val remainingPhotos = plannedLimit - deliveredCandidates
        if (calls >= MAX_CALLS || rows <= 0 || remainingPhotos <= 0) return refused(callId, "PHOTO_LIMIT_REACHED", "The photo retrieval allowance is exhausted. Continue the answer without claiming photos are visible.")

        val requested = subjects(arguments)
        val topics = (rules.publicQuery?.let(::listOf) ?: requested)
            .map(::clean)
            .filter { it.length >= MIN_SUBJECT }
            .mapNotNull { FreePhotoPlan.approved(it).singleOrNull() }
            .distinctBy { key(it.query) }
            .filterNot { key(it.query) in shown }
        if (topics.isEmpty()) {
            return if (requested.any { key(clean(it)) in shown }) {
                refused(callId, "PHOTO_ALREADY_SHOWN", "Photo candidates for those subjects were already retrieved. Continue the answer without claiming they are visible.")
            } else {
                refused(callId, "PHOTO_SUBJECT_REQUIRED", "Use a short public subject such as a place, animal or object, without private details, links or symbols.")
            }
        }
        calls++
        val defaultEach = when (effort) {
            IntelligenceEffort.INSTANT -> 1
            IntelligenceEffort.FAST -> 2
            else -> DEFAULT_PER_SUBJECT
        }
        val each = ((arguments["per_subject"] as? JsonPrimitive)?.intOrNull ?: defaultEach).coerceIn(1, 4)
        val selectedTopics = topics.take(rows)
        val detail = PhotoDetail.forEffort(effort, rules.conserve)
        val portraitReview = effort == IntelligenceEffort.DEEP && !rules.conserve && selectedTopics.any { EditorialPhotoReview.isPortrait(it.query) }
        val editorial = detail.enhanced || portraitReview
        val candidates = when {
            portraitReview -> if (each > 1) 4 else 3
            else -> detail.candidates(each)
        }
        val found = collect(selectedTopics, candidates, effort, rules)
        val ranked = if (editorial) {
            withContext(Dispatchers.Default) { EditorialPhotoReview.select(found, each, detail, ::cachedPhotoQuality) }
        } else {
            found
        }
        var remaining = remainingPhotos
        // Give each requested subject a place before filling extra slots.
        val counts = IntArray(ranked.size)
        repeat(each) { index ->
            ranked.forEachIndexed { row, group ->
                if (remaining > 0 && index < group.photos.size) {
                    counts[row]++
                    remaining--
                }
            }
        }
        val groups = ranked.mapIndexedNotNull { index, group ->
            if (counts[index] == 0) null else group.copy(photos = group.photos.take(counts[index]))
        }
        deliveredCandidates += remainingPhotos - remaining
        // The collection can contain candidates that editorial ranking deliberately discards.
        // Only these final rows are eligible for answer rendering.
        groups.forEach { group ->
            group.photos.forEach { PhotoDeliveryTrace.record(PhotoDeliveryTrace.Stage.PREVIEW_SELECTED, it) }
        }
        shown += groups.map { key(it.title) }
        val missing = topics.map { it.title }.filterNot { title -> groups.any { it.title == title } }
        AgentToolResult(callId, ToolResultContent.Json(receipt(groups, missing)), isError = false, photos = groups)
    }

    private suspend fun collect(topics: List<PhotoTopic>, each: Int, effort: IntelligenceEffort, rules: WebTurnRules): List<PhotoGroup> {
        // Photos have their own small allowance, so an earlier web search cannot leave the answer without them.
        val budget = requireNotNull(AdaptiveWebSearch.forEffort(effort, searchAllowed = true, rules = rules))
        val base = settings().normalized()
        val config = base.copy(searchResults = minOf(base.searchResults, each), searchTotalResults = minOf(base.searchTotalResults, topics.size * each))
        val lookup = open(allowed)
        val requests = PhotoContinuationBudget(budget, budget.dispatches)
        val single = topics.size == 1 && each == 1
        val groups = mutableListOf<PhotoGroup>()
        val collector = FlowCollector<ApiState> { state -> (state as? ApiState.Success)?.photoGroup?.let(groups::add) }
        with(collector) {
            collectFreePhotoResults(
                topics.map { it.copy(single = single) }, config, rules, budget, budget.dispatches, allowed,
                search = { request -> lookup.search(request) { requests.reserve() } },
                preview = lookup.preview,
                canSearch = lookup.canSearch
            )
        }
        return groups.map { it.copy(photos = it.photos.take(each)) }
    }

    private fun receipt(groups: List<PhotoGroup>, missing: List<String>) = buildJsonObject {
        put("schema", "gptmobile.photos.v1")
        put("delivery_status", "UNVERIFIED")
        put(
            "available",
            JsonArray(
                groups.map {
                    buildJsonObject {
                        put("subject", it.title)
                        put("photos", it.photos.size)
                    }
                }
            )
        )
        if (missing.isNotEmpty()) put("not_found", JsonArray(missing.map(::JsonPrimitive)))
        put(
            "next",
            if (groups.isEmpty()) {
                "No photos were available. Continue in words; mention the missing photos only if explicitly requested."
            } else {
                "Photo candidates are available to the app; screen delivery is not verified. Write a natural answer to the question. " +
                    "Use ordinary subject names where relevant; do not invent photo headings or refer to image placement. " +
                    "Do not add image links, image Markdown or a gallery list. You have not seen the pixels, so do not describe individual photos."
            }
        )
    }

    private fun refused(callId: String, code: String, message: String) =
        AgentToolResult(callId, ToolResultContent.Text(message), isError = true, errorCode = code, dispatched = false)

    private fun subjects(arguments: JsonObject): List<String> = when (val value = arguments["subjects"]) {
        is JsonArray -> value.filterIsInstance<JsonPrimitive>().mapNotNull { it.contentOrNull }
        is JsonPrimitive -> listOfNotNull(value.contentOrNull)
        else -> emptyList()
    }

    companion object {
        const val NAME = "show_photos"
        private const val MAX_CALLS = 2
        private const val MAX_ROWS = 6
        private const val MIN_SUBJECT = 2
        private const val DEFAULT_PER_SUBJECT = 4
        private val decoration = Regex("""[()\[\]{}"“”.!?*_]+""")
        private val spaces = Regex("""\s+""")

        /** Drop only punctuation a model adds for display. Anything that could be an address or link is refused later. */
        private fun clean(value: String) = value.replace(decoration, " ").replace(spaces, " ").trim()
        private fun key(value: String) = value.lowercase(Locale.ROOT)
        private fun photoLimit(effort: IntelligenceEffort) = when (effort) {
            IntelligenceEffort.BALANCED -> 1
            IntelligenceEffort.DEEP -> 2
            IntelligenceEffort.PRO -> 3
            IntelligenceEffort.ULTRA -> 8
            else -> MAX_ROWS * 4
        }

        private fun rowLimit(effort: IntelligenceEffort, conserve: Boolean) = when (effort) {
            IntelligenceEffort.INSTANT -> 1
            IntelligenceEffort.FAST -> 2
            IntelligenceEffort.MEDIUM, IntelligenceEffort.BALANCED -> 4
            IntelligenceEffort.DEEP, IntelligenceEffort.PRO, IntelligenceEffort.ULTRA -> MAX_ROWS
        }.coerceAtMost(if (conserve) 2 else MAX_ROWS)
    }
}

/** Rank subject metadata first, then bounded local pixel quality. Pixels never reach the model. */
internal object EditorialPhotoReview {
    private val portrait = Regex("""(?i)\b(?:portrait|headshot|close[- ]up)\b""")

    fun isPortrait(query: String): Boolean = portrait.containsMatchIn(query)

    fun select(groups: List<PhotoGroup>, each: Int, detail: PhotoDetail = PhotoDetail.STANDARD, quality: (PhotoHit, Boolean) -> Int = { _, _ -> 0 }): List<PhotoGroup> {
        val pages = mutableSetOf<String>()
        val previews = mutableSetOf<String>()
        if (each <= 0 || groups.isEmpty()) return emptyList()
        val rankedGroups = groups.mapIndexed { index, group ->
            val matchCount = PhotoRelevance.subjectMatches(group.title)
            val portraitRow = isPortrait(group.title) || index == 0 && group.photos.any { isPortrait(it.title) }
            val ranked = group.photos.map { hit ->
                val title = hit.title.lowercase(Locale.ROOT)
                val matches = matchCount(hit)
                val portraitBonus = if (portraitRow && matches > 0 && isPortrait(title)) 3 else 0
                // One additional matching subject token outweighs the entire quality range.
                val penalty = if (PhotoRelevance.likelyMarked(hit)) 16 else 0
                val score = matches * 32 + portraitBonus + quality(hit, portraitRow).coerceIn(0, 12) - penalty
                hit to score
            }.sortedWith(
                compareByDescending<Pair<PhotoHit, Int>> { it.second }.thenByDescending { detail.displayPixels(it.first) }
            ).map { it.first }
            ranked
        }
        // Cover each distinct subject before filling secondary photo slots.
        // A career or location row must not lose its only usable preview to
        // an earlier portrait row's optional second photo.
        val selected = List(groups.size) { mutableListOf<PhotoHit>() }
        fun available(hit: PhotoHit): Boolean {
            val preview = hit.previewId.ifBlank { hit.thumbnail }
            return hit.page !in pages && (preview.isBlank() || preview !in previews)
        }
        repeat(minOf(each, rankedGroups.maxOf { it.size })) {
            // Give constrained subjects first choice, keeping editorial order on ties.
            val pending = rankedGroups.indices.toMutableList()
            while (pending.isNotEmpty()) {
                val options = pending.mapNotNull { index ->
                    val candidates = rankedGroups[index].filter(::available)
                    if (candidates.isEmpty()) {
                        null
                    } else {
                        val distinctPages = candidates.map { it.page }.distinct().size
                        val distinctPreviews = candidates.map { it.previewId.ifBlank { it.thumbnail }.ifBlank { it.page } }.distinct().size
                        Triple(index, minOf(distinctPages, distinctPreviews), candidates.first())
                    }
                }
                val choice = options.minByOrNull { it.second } ?: break
                pending.remove(choice.first)
                val hit = choice.third
                pages.add(hit.page)
                val preview = hit.previewId.ifBlank { hit.thumbnail }
                if (preview.isNotBlank()) previews.add(preview)
                selected[choice.first].add(hit)
            }
        }
        return groups.mapIndexedNotNull { index, group ->
            selected[index].takeIf { it.isNotEmpty() }?.let { group.copy(photos = it.toList()) }
        }
    }
}

/** A relevant visual answer can use the native tool, subject to its existing live authorization. */
internal fun List<ResolvedAgentTool>.offerAnswerPhotos(intent: PhotoIntent): Boolean =
    intent != PhotoIntent.NONE && any { it.connectionUid == null && it.realToolName == ShowPhotosTool.NAME }

/** Use only a name from the question corroborated by distinct public publishers. Never search a snippet. */
internal object AutomaticEditorialPhotos {
    private val biography = Regex("""(?i)^(?:who (?:is|was)|biography of) (.+?)\??$""")
    private val name = Regex("""[\p{L}\p{M}’'-]+(?: [\p{L}\p{M}’'-]+){1,4}""")
    private val privateTerms = Regex("""(?i)\b(?:my|our|your|neighbor|neighbour|friend|relative|wife|husband|child|daughter|son)\b""")
    private val publicRole = Regex("""(?i)\b(?:wrestler|wrestling|WWE|actor|actress|singer|musician|Olympic|Grammy|celebrity|film director|prime minister|president|public figure|professional athlete)\b""")

    fun plan(task: String, sources: List<JsonObject>, effort: IntelligenceEffort): JsonObject? {
        if (PhotoIntent.of(task) != PhotoIntent.HELPFUL) return null
        val atomicStatus = dev.chungjungsoo.gptmobile.data.agent.IntelligenceExecutionPolicy.atomicLookup(task)
        val place = if (effort.rank >= IntelligenceEffort.BALANCED.rank) {
            PhotoIntent.namedLandmark(task.trim())
        } else {
            null
        }
        val subject = (place ?: dev.chungjungsoo.gptmobile.data.agent.IntelligenceExecutionPolicy.statusSubject(task) ?: biography.matchEntire(task.trim())?.groupValues?.get(1))
            ?.trim()?.trimEnd('?') ?: return null
        if (subject.length > 65 || !name.matches(subject) || privateTerms.containsMatchIn(subject)) return null
        val landscape = place != null && PhotoIntent.naturalLandmark(subject)

        val subjectPattern = Regex("(?i)(?<![\\p{L}\\p{M}\\p{N}])" + Regex.escape(subject) + "(?![\\p{L}\\p{M}\\p{N}])")
        fun JsonObject.field(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
        val supporting = sources.filter {
            subjectPattern.containsMatchIn(it.field("title")) &&
                (place != null || publicRole.containsMatchIn(it.field("title") + " " + it.field("snippet").take(800)))
        }
        val publishers = supporting.mapNotNull { SearchEvidenceContract.publisher(it) }.distinct().size
        if (publishers < 2) return null
        val subjects = buildList {
            if (place != null) {
                add(subject)
                if (effort.rank >= IntelligenceEffort.DEEP.rank) add(if (landscape) "$subject panorama" else "$subject architecture")
                if (effort == IntelligenceEffort.PRO) add(if (landscape) "$subject sunset" else "$subject detail")
            } else {
                add("$subject portrait")
                if (!atomicStatus && effort.isProOrUltra) add("$subject public career")
                if (!atomicStatus && effort == IntelligenceEffort.PRO && publishers >= 3) add("$subject interview")
            }
        }
        val each = when {
            atomicStatus -> 1
            effort == IntelligenceEffort.ULTRA -> 4
            effort == IntelligenceEffort.DEEP && place == null -> 2
            else -> 1
        }
        return buildJsonObject {
            put("subjects", JsonArray(subjects.map(::JsonPrimitive)))
            put("per_subject", each)
        }
    }
}
