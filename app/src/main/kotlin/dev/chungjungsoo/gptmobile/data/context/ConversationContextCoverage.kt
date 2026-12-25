package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.github.GitHubRequestMaterial
import java.security.MessageDigest
import kotlinx.serialization.Serializable

/** Native source identities describe delivered context, never permission or semantic correctness. */
@Serializable
data class ConversationContextRow(
    val ordinal: Int,
    val messageId: Int,
    val sourceDigest: String,
    val state: String,
    val required: Boolean,
    val originalAttachmentCount: Int,
    val deliveredAttachmentCount: Int
)

@Serializable
data class ConversationContextManifest(
    val schema: String = "conversation.context-coverage.v1",
    val requestDigest: String,
    val subject: String,
    val rows: List<ConversationContextRow>,
    val missingReferencedConversation: Boolean = false
) {
    val missingRequiredTurnDigests: List<String>
        get() = rows.filter { it.required && it.state !in setOf("PRESENT", "SUMMARIZED") }.map { it.sourceDigest }
    val complete: Boolean get() = !missingReferencedConversation && missingRequiredTurnDigests.isEmpty()
    val notice: String
        get() = "Conversation context: ${rows.count { it.state == "PRESENT" }} present, " +
            "${rows.count { it.state == "SUMMARIZED" }} source-linked summaries, " +
            "${rows.count { it.state == "PARTIAL" }} partial, ${rows.count { it.state == "OMITTED" }} omitted. " +
            "Delivery and summary provenance do not establish that analysis is complete."
}

/** Only a native summary producer may issue this link after retaining its original sources. */
internal data class ConversationContextSummary(
    val sourceTurnDigests: Set<String>,
    val deliveredTurnDigest: String
)

internal class ConversationContextIncompleteException(val manifest: ConversationContextManifest, val sourcePreparationNotice: String? = null) :
    IllegalArgumentException(
        "CONTEXT_SUBJECT_INCOMPLETE: " + if (sourcePreparationNotice != null) {
            sourcePreparationNotice + " This context plan was not dispatched."
        } else if (manifest.missingReferencedConversation) {
            "The requested conversation is absent from the prepared input. Attach or select that conversation before analyzing it."
        } else {
            "${manifest.missingRequiredTurnDigests.size} referenced conversation turn(s) are missing or partial. " +
                "Select a larger context, a narrower explicit range, or a retained source-linked summary. This context plan was not dispatched."
        }
    ) {
    val code: String = "CONTEXT_SUBJECT_INCOMPLETE"
}

/** Protect an explicitly requested analysis subject; ordinary follow-ups do not require all history. */
internal object ConversationContextCoverage {
    private val analysis = "(?:analy[sz]e|examine|review|inspect|audit|summari[sz]e|evaluate|assess|compare|diagnose|identify)"
    private val subject = "(?:(?:this|our|current|the current|whole|entire|the whole|the entire|previous|earlier)\\s+(?:conversation|chat|session|interaction|exchange|discussion)|all\\s+(?:the\\s+)?(?:messages|turns)(?:\\s+above)?)"
    private val conversation = Regex("(?i)\\b$analysis\\s+(?:(?:all|the|issues|problems|failures|errors|mistakes|messages|history|behavior|performance|context|tool|results|in|of|from|throughout|during|within)\\s+){0,8}$subject\\b")
    private val localizedConversation = listOf(
        "(?:analis[ae]r?|examin[ae]r?|revis[ae]r?|resum[aei]r?)\\s+(?:(?:toda|a|esta|essa|nossa|essa nossa|toda a)\\s+)(?:conversa|conversaç[aã]o|interaç[aã]o|sess[aã]o)",
        "(?:analiza|analice|analices|analizar|examina|examine|revisa|revise|resume|resuma)\\s+(?:(?:esta|nuestra|toda la|la)\\s+)(?:conversaci[oó]n|interacci[oó]n|sesi[oó]n|charla)",
        "(?:analyse[rz]?|examine[rz]?|r[eé]sume[rz]?|compare[rz]?)\\s+(?:(?:cette|notre|toute la|la)\\s+)(?:conversation|discussion|interaction|session)",
        "(?:analysier(?:e|en)|untersuch(?:e|en)|[uü]berpr[uü]f(?:e|en))\\s+(?:(?:dieses|diese|diesen|unser|unsere|unseren|das gesamte|die gesamte)\\s+)(?:gespr[aä]ch|unterhaltung|konversation|chat)",
        "(?:analyseer|onderzoek|bekijk|beoordeel)\\s+(?:(?:dit|deze|ons|onze|het hele|de hele)\\s+)(?:gesprek|conversatie|chat|discussie)",
        "vat\\s+(?:dit|deze|ons|onze)\\s+(?:gesprek|chat|conversatie)\\s+samen",
        "(?:analizza|esamina|rivedi|riassumi)\\s+(?:(?:questa|la nostra|tutta la|la)\\s+)(?:conversazione|discussione|interazione|chat)"
    ).map { Regex("(?iu)\\b(?:$it)\\b") }
    private val everythingAbove = Regex("(?i)\\b(?:summari[sz]e|review|analy[sz]e)\\s+(?:everything|all (?:of )?our messages)\\s+(?:above|so far)\\b")
    private val retrospective = Regex("(?i)\\b(?:what went wrong|what happened|which (?:issues|problems|errors|failures))\\s+(?:(?:in|during|throughout)\\s+)?$subject\\b")
    private val previous = Regex("(?iu)\\b(?:$analysis\\s+(?:the\\s+)?(?:previous|last|preceding|above)\\s+(?:answer|response|reply|message|turn)|(?:analise|analisa|revise|examine)\\s+(?:a\\s+)?(?:resposta|mensagem)\\s+anterior|(?:analiza|analice|revisa)\\s+(?:la\\s+)?respuesta\\s+anterior|(?:analyse|examine|r[eé]sume)\\s+(?:la\\s+)?r[eé]ponse\\s+pr[eé]c[eé]dente|(?:analysiere|[uü]berpr[uü]fe)\\s+(?:die\\s+)?(?:vorherige|letzte)\\s+antwort|(?:analizza|rivedi)\\s+(?:la\\s+)?risposta\\s+precedente)\\b")
    private val negation = Regex("(?iu)\\b(?:do not|don['’]t|never|without|no need to|n[aã]o|no|ne pas|sans|nicht|ohne|niet)\\s+(?:please\\s+|bitte\\s+)?$")
    private val followingNegation = Regex("(?iu)^\\s+(?:bitte\\s+)?(?:nicht|niet)\\b")

    private fun matches(request: String, pattern: Regex): Boolean {
        val intent = GitHubRequestMaterial.project(request).intent
        return pattern.findAll(intent).any { match ->
            !negation.containsMatchIn(intent.substring(maxOf(0, match.range.first - 48), match.range.first)) &&
                !followingNegation.containsMatchIn(intent.substring(match.range.last + 1))
        }
    }

    fun referencesConversation(request: String): Boolean = matches(request, conversation) ||
        matches(request, retrospective) ||
        matches(request, everythingAbove) ||
        localizedConversation.any { matches(request, it) }

    fun requiresHistoryDiagnostics(request: String): Boolean = referencesConversation(request) || matches(request, previous)

    fun protectedHistory(history: List<ConversationTurn>, request: String): List<ConversationTurn> = when {
        referencesConversation(request) -> history
        matches(request, previous) -> listOfNotNull(history.lastOrNull())
        else -> emptyList()
    }

    fun inspect(
        original: List<ConversationTurn>,
        delivered: List<ConversationTurn>,
        request: String,
        summaries: List<ConversationContextSummary> = emptyList()
    ): ConversationContextManifest {
        val historical = original.filterNot { it.isCurrentTurn }
        val optionalHistoryCount = historical.size - protectedHistory(historical, request).size
        // Match newest occurrences first. An identical current turn cannot stand in
        // for a history entry, and each received turn can discharge only one row.
        val copies = delivered.groupingBy { turnDigest(it) to it.isCurrentTurn }.eachCount().toMutableMap()
        val deliveredById = delivered.filter { it.userMessage.id > 0 }.groupBy { it.userMessage.chatId to it.userMessage.id }
        val deliveredByUser = delivered.filter { it.userMessage.id <= 0 }.groupBy { it.userMessage }
        val originalSources = original.map(::turnDigest)
        val originalCounts = originalSources.groupingBy { it }.eachCount()
        val exactMatches = BooleanArray(original.size)
        for (index in original.indices.reversed()) {
            val key = originalSources[index] to original[index].isCurrentTurn
            val available = copies[key] ?: continue
            if (available <= 0) continue
            exactMatches[index] = true
            copies[key] = available - 1
        }
        val summarized = summaries.filter {
            it.sourceTurnDigests.isNotEmpty() &&
                it.sourceTurnDigests.all { digest -> originalCounts[digest] == 1 } &&
                (it.deliveredTurnDigest to false in copies || it.deliveredTurnDigest to true in copies) &&
                it.deliveredTurnDigest !in it.sourceTurnDigests
        }.flatMapTo(hashSetOf()) { it.sourceTurnDigests }
        val subject = when {
            referencesConversation(request) -> "CONVERSATION_ANALYSIS"
            matches(request, previous) -> "PREVIOUS_TURN_ANALYSIS"
            else -> "CURRENT_REQUEST"
        }
        var historyIndex = 0
        return ConversationContextManifest(
            requestDigest = digest(request),
            subject = subject,
            rows = original.mapIndexed { index, turn ->
                val source = originalSources[index]
                val required = if (turn.isCurrentTurn) {
                    subject != "CURRENT_REQUEST" && historical.isEmpty()
                } else {
                    historyIndex++ >= optionalHistoryCount
                }
                val exact = if (exactMatches[index]) turn else null
                val candidate = if (exact != null) {
                    null
                } else if (turn.userMessage.id > 0) {
                    deliveredById[turn.userMessage.chatId to turn.userMessage.id]?.singleOrNull()
                } else {
                    deliveredByUser[turn.userMessage]?.singleOrNull()
                }
                val partial = candidate?.takeIf { it.isCurrentTurn == turn.isCurrentTurn && turnDigest(it) != source }
                ConversationContextRow(
                    ordinal = index,
                    messageId = turn.userMessage.id,
                    sourceDigest = source,
                    state = when {
                        exact != null -> "PRESENT"
                        source in summarized -> "SUMMARIZED"
                        partial != null -> "PARTIAL"
                        else -> "OMITTED"
                    },
                    required = required,
                    originalAttachmentCount = attachmentCount(turn),
                    deliveredAttachmentCount = (exact ?: partial)?.let(::attachmentCount) ?: 0
                )
            },
            missingReferencedConversation = subject != "CURRENT_REQUEST" &&
                historical.isEmpty() &&
                original.none {
                    it.isCurrentTurn && (attachmentCount(it) > 0 || it.sourceArtifactDigests.any { source -> source.matches(Regex("[a-f0-9]{64}")) })
                }
        )
    }

    fun requireComplete(
        original: List<ConversationTurn>,
        delivered: List<ConversationTurn>,
        request: String,
        summaries: List<ConversationContextSummary> = emptyList()
    ): ConversationContextManifest = inspect(original, delivered, request, summaries).also {
        if (!it.complete) throw ConversationContextIncompleteException(it)
    }

    fun turnDigest(turn: ConversationTurn): String = digest(
        buildString {
            fun field(value: String) {
                append(value.length).append(':').append(value)
            }
            fun message(value: MessageV2?) {
                if (value == null) {
                    field("ABSENT")
                    return
                }
                field(value.id.toString())
                field(value.chatId.toString())
                field(value.content)
                field(value.attachments.size.toString())
                value.attachments.forEach { attachment ->
                    field(attachment.filePathForDisplay)
                    field(attachment.mimeType)
                    field(attachment.sizeBytes.toString())
                    field(attachment.extractedText.orEmpty())
                    field(attachment.extractionNote.orEmpty())
                }
            }
            message(turn.userMessage)
            message(turn.assistantMessage)
            field(turn.sourceArtifactDigests.size.toString())
            turn.sourceArtifactDigests.sorted().forEach(::field)
            field(turn.sourceArtifactTextDigest.orEmpty())
        }
    )

    private fun attachmentCount(turn: ConversationTurn) = turn.userMessage.attachments.size + turn.assistantMessage?.attachments.orEmpty().size
    private fun digest(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
