package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.containsLocalOnlyMemory
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveContent
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy
import dev.chungjungsoo.gptmobile.data.localruntime.SpeculativeAdmissionUnavailable
import dev.chungjungsoo.gptmobile.data.model.ClientType
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ChannelResult
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Instant uses the existing selected-model writer and one speculative source reader.
 * The writer starts first and streams as soon as it has public answer text.
 * Only an empty or recoverably failed writer can wait for the reader's bounded
 * deadline. Search answers require an observed citation. Direct definitions
 * require an explicit, independently eligible question and cannot add links.
 * Both physical requests remain independently accounted by their normal sessions.
 */
internal class InstantParallelReader(
    private val writer: AgentProviderSession,
    private val observedUrls: Set<String>,
    private val openReader: suspend () -> AgentProviderSession,
    private val report: (String) -> Unit = {},
    private val validateCandidate: suspend () -> Boolean = { true },
    private val nanoTime: () -> Long = System::nanoTime,
    private val directQuestion: String? = null
) : AgentProviderSession by writer {
    private val attempted = AtomicBoolean()

    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
        if (tools.isNotEmpty() ||
            exchanges.isNotEmpty() ||
            writer.handlesToolsInternally ||
            (observedUrls.isEmpty() && !directDefinition(directQuestion.orEmpty())) ||
            !attempted.compareAndSet(false, true)
        ) {
            emitAll(writer.streamRound(tools, exchanges))
            return@flow
        }
        coroutineScope {
            val startedNanos = nanoTime()
            fun elapsedMillis() = (nanoTime() - startedNanos).coerceAtLeast(0L) / 1_000_000L
            val events = Channel<ProviderEvent>(16)
            val raceOwner = requireNotNull(currentCoroutineContext()[Job])
            val primary = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    writer.streamRound(tools, exchanges).collect { events.send(it) }
                    events.close()
                } catch (cancelled: CancellationException) {
                    // Independent provider cancellation is a terminal failure;
                    // user cancellation must still cancel the entire turn.
                    if (!raceOwner.isActive) {
                        events.close(cancelled)
                        throw cancelled
                    }
                    events.close(IOException("Primary provider interrupted its response.", cancelled))
                } catch (failure: Exception) {
                    events.close(failure)
                } finally {
                    // Even a provider that cancels its own child Job must
                    // settle the channel; otherwise the receiver can hang.
                    events.close()
                }
            }
            // Do not dispatch a speculative request before the writer has
            // had a chance to deliver already available text.
            val reader = async(start = CoroutineStart.LAZY) { readCandidate() }
            val pending = mutableListOf<ProviderEvent>()
            var pendingTextChars = 0L
            val writerPresence = RoundAnswerPresence()
            var waitingForReader = true
            var writerSelected = false
            var writerTerminal = false
            var writerClosed = false
            var writerFailure: Throwable? = null
            var selectedRole = "writer"
            val deliveredPresence = RoundAnswerPresence()
            var deliveredFirstText = false
            var deliveredCompletion = false

            // Selection, first answer text, and completion are different
            // milestones. These measure the race boundary, not screen rendering.
            suspend fun deliver(event: ProviderEvent) {
                if (!deliveredFirstText && event is ProviderEvent.TextDelta && event.lineage.origin == OutputOrigin.MODEL_TEXT) {
                    deliveredPresence.accept(event.text)
                    if (deliveredPresence.hasAnswer) {
                        deliveredFirstText = true
                        report("FIRST_ANSWER_DELTA role=$selectedRole elapsedMs=${elapsedMillis()}")
                    }
                }
                if (event == ProviderEvent.Completed && !deliveredCompletion) {
                    deliveredPresence.finish()
                    if (!deliveredFirstText && deliveredPresence.hasAnswer) {
                        deliveredFirstText = true
                        report("FIRST_ANSWER_DELTA role=$selectedRole elapsedMs=${elapsedMillis()}")
                    }
                    deliveredCompletion = true
                    report("ANSWER_ROUND_COMPLETED role=$selectedRole elapsedMs=${elapsedMillis()} hasAnswer=$deliveredFirstText")
                }
                emit(event)
            }

            suspend fun chooseWriter(outcome: String = "WRITER_FIRST") {
                writerSelected = true
                waitingForReader = false
                reader.cancel()
                report("$outcome elapsedMs=${elapsedMillis()}")
                pending.forEach { deliver(it) }
                pending.clear()
            }
            try {
                while (true) {
                    if (writerClosed && !waitingForReader) {
                        pending.forEach { deliver(it) }
                        writerFailure?.let { throw it }
                        break
                    }
                    val choice = if (writerSelected) {
                        Choice.Writer(events.receiveCatching())
                    } else {
                        try {
                            select<Choice> {
                                // The writer wins ties on public text. A failed or empty
                                // writer may instead be recovered by the already running reader.
                                if (!writerClosed) events.onReceiveCatching { Choice.Writer(it) }
                                if (waitingForReader) reader.onAwait { Choice.Reader(it) }
                            }
                        } catch (cancelled: CancellationException) {
                            currentCoroutineContext().ensureActive()
                            // A canceled secondary Deferred must not cancel the
                            // owning turn. Parent cancellation still propagates.
                            if (!reader.isCancelled) throw cancelled
                            Choice.Reader(null)
                        }
                    }
                    when (choice) {
                        is Choice.Reader -> {
                            waitingForReader = false
                            if (choice.candidate == null) {
                                report("READER_UNAVAILABLE")
                                // Once the reader cannot win, stop buffering the primary
                                // stream. Preserve pending progress, usage and answer deltas
                                // in order instead of waiting for the next public text.
                                if (!writerClosed) chooseWriter("WRITER_ONLY_AFTER_READER")
                            } else {
                                primary.cancel()
                                selectedRole = "reader"
                                val outcome = if (writerTerminal || writerClosed) "READER_RECOVERED_WRITER" else "READER_FIRST_COMPLETE"
                                report("$outcome elapsedMs=${elapsedMillis()}")
                                choice.candidate.forEach { deliver(it) }
                                break
                            }
                        }
                        is Choice.Writer -> {
                            val event = choice.event.getOrNull()
                            if (event == null) {
                                writerClosed = true
                                writerFailure = choice.event.exceptionOrNull()
                                val failure = writerFailure
                                val unrecoverable = failure != null && !recoverableException(failure)
                                if (writerSelected || unrecoverable) {
                                    pending.forEach { deliver(it) }
                                    failure?.let { throw it }
                                    break
                                }
                                // No public text: let the already bounded reader settle.
                                continue
                            }
                            if (writerSelected) {
                                deliver(event)
                            } else {
                                pending += event
                                if (event is ProviderEvent.TextDelta) {
                                    pendingTextChars += event.text.length.toLong()
                                    if (event.lineage.origin == OutputOrigin.MODEL_TEXT && pendingTextChars < MAX_WRITER_TEXT_CHARS) {
                                        writerPresence.accept(event.text)
                                    }
                                }
                                if (event == ProviderEvent.Completed) writerPresence.finish()
                                if (event is ProviderEvent.Failed || event == ProviderEvent.Completed) writerTerminal = true
                                val visibleText = writerPresence.hasAnswer
                                val nonRecoverable = event is ProviderEvent.Failed && !recoverable(event)
                                // Preserve authoritative application/error output rather than
                                // allowing a speculative model to replace it. Progress-only
                                // text is neither a visible model answer nor a policy failure.
                                val authoritativeText = event is ProviderEvent.TextDelta &&
                                    event.lineage.origin != OutputOrigin.MODEL_TEXT &&
                                    event.lineage.origin != OutputOrigin.PROGRESS_NOTICE
                                val terminalWithoutReader = writerTerminal && !waitingForReader
                                if (visibleText ||
                                    event is ProviderEvent.ToolCall ||
                                    event is ProviderEvent.ToolResult ||
                                    event is ProviderEvent.CombinedAnswer ||
                                    nonRecoverable ||
                                    authoritativeText ||
                                    terminalWithoutReader ||
                                    pendingTextChars >= MAX_WRITER_TEXT_CHARS ||
                                    pending.size >= MAX_WRITER_EVENTS
                                ) {
                                    chooseWriter()
                                }
                            }
                        }
                    }
                }
            } finally {
                reader.cancel()
                primary.cancel()
                events.cancel()
            }
        }
    }

    private suspend fun readCandidate(): List<ProviderEvent>? = try {
        withTimeoutOrNull(READER_DEADLINE_MILLIS) {
            val text = StringBuilder()
            val retained = mutableListOf<ProviderEvent>()
            var complete = false
            var invalid = false
            var owner: OutputLineage? = null
            report("READER_STARTED")
            val session = openReader()
            if (session.handlesToolsInternally || session.isSourceTranslation || session.allowsControlJsonText) return@withTimeoutOrNull null
            // Stop the transport on the first disqualifying event instead of
            // consuming the rest of a response which can no longer win.
            session.streamRound(emptyList(), emptyList()).takeWhile { event ->
                when (event) {
                    is ProviderEvent.TextDelta -> {
                        val changedOwner = owner != null && owner != event.lineage
                        if (complete ||
                            event.lineage.origin != OutputOrigin.MODEL_TEXT ||
                            changedOwner ||
                            event.text.length > MAX_CHARACTERS - text.length
                        ) {
                            invalid = true
                        } else {
                            owner = event.lineage
                            text.append(event.text)
                        }
                    }
                    is ProviderEvent.Usage -> {
                        val finish = event.finishReason.orEmpty().lowercase()
                        if ("length" in finish || "max_token" in finish || "max_output" in finish || "filter" in finish) invalid = true
                        if (retained.size < MAX_EVENTS) retained += event else invalid = true
                    }
                    is ProviderEvent.RequestConfigured -> {
                        if (retained.size < MAX_EVENTS) retained += event else invalid = true
                    }
                    is ProviderEvent.Notice -> {
                        // Only actual execution receipts belong to the accepted answer.
                        if (event.executionRequest != null) {
                            if (retained.size < MAX_EVENTS) retained += event else invalid = true
                        }
                    }
                    ProviderEvent.Completed -> {
                        if (complete) invalid = true
                        complete = true
                    }
                    is ProviderEvent.Failed, is ProviderEvent.ToolCall, is ProviderEvent.ToolResult, is ProviderEvent.CombinedAnswer -> invalid = true
                    else -> Unit
                }
                !invalid
            }.collect()
            val answer = text.toString()
            val visibleAnswer = dev.chungjungsoo.gptmobile.data.conversation.AnswerProjection.text(
                PublicProgressParser.answerBody(answer)
            )
            val urls = CitationLinks.observedIn(visibleAnswer)
            // Reject rather than repair unknown links. A real URL alone does
            // not prove a claim; this is only the exact observed-source gate.
            if (!complete ||
                invalid ||
                owner == null ||
                visibleAnswer.isBlank() ||
                visibleAnswer.trim() != answer.trim() ||
                !validSupport(visibleAnswer, urls) ||
                CombinedWordCounter.count(visibleAnswer) > 60 ||
                !validateCandidate()
            ) {
                null
            } else {
                retained + ProviderEvent.TextDelta(text.toString(), requireNotNull(owner)) + ProviderEvent.Completed
            }
        }
    } catch (cancelled: CancellationException) {
        // A provider may independently cancel a request. Never swallow
        // cancellation of the parent turn or a deliberately canceled loser.
        currentCoroutineContext().ensureActive()
        null
    } catch (_: SpeculativeAdmissionUnavailable) {
        report("READER_NO_SPARE_CAPACITY")
        null
    } catch (_: Exception) {
        report("READER_FAILED")
        null
    }

    private sealed interface Choice {
        data class Writer(val event: ChannelResult<ProviderEvent>) : Choice
        data class Reader(val candidate: List<ProviderEvent>?) : Choice
    }

    private fun validSupport(answer: String, urls: Collection<String>): Boolean {
        if (observedUrls.isNotEmpty()) {
            return urls.isNotEmpty() && observedUrls.containsAll(urls) && urls.any { answer.contains("]($it)") }
        }
        val text = answer.trim()
        val term = definitionSubject(directQuestion.orEmpty()) ?: return false
        val lead = Regex("""(?i)^(?:(?:a|an|the) )?""" + Regex.escape(term) + """ (?:is|are|means|refers to|stands for|describes|denotes) [\p{L}\p{N}]""")
        return urls.isEmpty() &&
            lead.containsMatchIn(text) &&
            !incompleteDefinition.containsMatchIn(text) &&
            text.none { it in "[]{}<>" } &&
            !unverifiedLink.containsMatchIn(text) &&
            text.lastOrNull() in setOf('.', '!', '。') &&
            CombinedWordCounter.count(text) >= 4
    }

    companion object {
        /** Only independently admitted, text-only provider routes can race.
         * Local runtimes and stateful Gateway conversations are not qualified. */
        fun supportsProfile(profile: PlatformV2): Boolean =
            profile.compatibleType in setOf(ClientType.OPENAI, ClientType.ANTHROPIC, ClientType.GOOGLE, ClientType.GROQ, ClientType.OPENROUTER, ClientType.NVIDIA) &&
                !GatewayChatProfilePolicy.configured(profile)

        // A bare term is limited to a single common word. Named subjects and
        // contextual questions stay with the primary unless backed by sources.
        private val definition = Regex("""(?i)^what (?:is an? ([\p{L}][\p{L} -]{1,67})|does ([\p{L}][\p{L} -]{1,63}) mean|is ((?-i:\p{Ll}{4,40})))\??$""")
        private val contextualTerm = Regex("""(?i)^(?:this|that|here|there|mine|yours|next|wrong|missing|happening|today|tomorrow|yesterday|new|latest|current|weather|time|news)$""")
        private val incompleteDefinition = Regex("""(?i)[\r\n]|\b(?:cannot (?:answer|define|verify)|unable to|i (?:don['’]t know|am not sure)|unknown to me|not (?:known|available) to me)\b""")

        private fun definitionSubject(question: String): String? {
            val match = definition.matchEntire(question.trim()) ?: return null
            val term = match.groupValues.drop(1).firstOrNull { it.isNotBlank() }?.trim() ?: return null
            return term.takeUnless { contextualTerm.matches(it) }
        }

        private val unverifiedLink = Regex("""(?i)(?:https?:|www\.|\b[\w-]+\.[a-z]{2,}\b)""")
        const val DIRECT_INSTRUCTION = "Give a complete plain-language definition in one short sentence. Begin with the exact term followed by is or means. No links, citations, headings or research claims. If unsure, return no answer."

        fun directDefinition(task: String): Boolean {
            if (definitionSubject(task) == null || !eligibleTask(task)) return false
            val demand = AdaptiveIntelligenceController.classify(task)
            return !demand.fresh && !demand.research
        }

        fun directInput(task: String, turns: List<ConversationTurn>): Boolean {
            val turn = turns.singleOrNull() ?: return false
            return turn.isCurrentTurn &&
                turn.assistantMessage == null &&
                turn.userMessage.attachments.isEmpty() &&
                !turn.userMessage.containsLocalOnlyMemory() &&
                turn.sourceArtifactDigests.isEmpty() &&
                turn.sourceArtifactTextDigest == null &&
                turn.userMessage.effectiveContent().trim() == task.trim() &&
                directDefinition(task)
        }

        const val ROLE = "instant-reader"
        const val DEFINITION_ROLE = "instant-definition"

        fun speculative(role: String?): Boolean = role == ROLE || role == DEFINITION_ROLE

        const val OUTPUT_TOKENS = 192
        const val READER_DEADLINE_MILLIS = 1_500L
        private const val MAX_CHARACTERS = 1_600
        private const val MAX_EVENTS = 128
        private const val MAX_WRITER_EVENTS = 32
        private const val MAX_WRITER_TEXT_CHARS = 8_192L
        private val currentLookup = Regex("""(?i)^(?:latest|current|breaking|recent|today['’]s) (?:news|headlines|updates|prices?|scores?)(?: (?:in|for|of) [\p{L}\p{M}\p{N} '’.-]{1,80})?\??$""")

        /** Only narrow, non-risky lookups can publish a speculative answer.
         * Native calculation/weather/currency routes already avoid model latency. */
        fun eligibleTask(task: String): Boolean {
            val request = task.trim()
            if (request.length !in 5..160 ||
                DirectFactRoute.tool(request) != null ||
                IntelligenceExecutionPolicy.atomicLookup(request) ||
                SafetyCriticalIntent.needsEvidence(request)
            ) {
                return false
            }
            val demand = AdaptiveIntelligenceController.classify(request)
            if (demand.highRisk || demand.complex || demand.ambiguous || demand.objectives != 1) return false
            val simpleFreshLookup = demand.simple && demand.fresh
            return IntelligenceExecutionPolicy.briefLookup(request) ||
                simpleFreshLookup ||
                currentLookup.matches(request)
        }

        /**
         * Repeated self-contained lookups need only the current admitted question
         * and its complete source records. Preserve contextual history, private
         * memory provenance, attachments, and every retained source otherwise.
         * The writer always receives its original accepted input.
         */
        fun compactReaderTurns(
            turns: List<ConversationTurn>,
            task: String,
            sourceRecords: Collection<String>
        ): List<ConversationTurn> {
            if (turns.size < 2 || !eligibleTask(task) || sourceRecords.isEmpty()) return turns
            val current = turns.last()
            if (!current.isCurrentTurn || current.assistantMessage != null) return turns
            if (turns.any { turn ->
                    turn.userMessage.attachments.isNotEmpty() ||
                        turn.assistantMessage?.attachments.orEmpty().isNotEmpty() ||
                        turn.userMessage.containsLocalOnlyMemory() ||
                        turn.assistantMessage?.containsLocalOnlyMemory() == true ||
                        turn.sourceArtifactDigests.isNotEmpty() ||
                        turn.sourceArtifactTextDigest != null
                }
            ) {
                return turns
            }
            if (turns.dropLast(1).any { it.isCurrentTurn || it.userMessage.effectiveContent().trim() != task.trim() }) return turns
            val content = current.userMessage.effectiveContent()
            if (sourceRecords.any { it.isBlank() || !content.contains(it) }) return turns
            return listOf(current)
        }

        /** A speculative response must not use sources trimmed out of its admitted input. */
        fun containsSourceRecords(turns: List<ConversationTurn>, system: String, sourceRecords: Collection<String>): Boolean {
            if (sourceRecords.isEmpty() || sourceRecords.any(String::isBlank)) return false
            val messages = buildList {
                add(system)
                turns.forEach { turn ->
                    add(turn.userMessage.effectiveContent())
                    turn.assistantMessage?.let { add(it.effectiveContent()) }
                }
            }
            return sourceRecords.all { record -> messages.any { it.contains(record) } }
        }

        /** Unknown exceptions may represent access, admission, or persistence
         * failures. Only a known transport interruption can be replaced. */
        private fun recoverableException(failure: Throwable): Boolean =
            failure is IOException

        /** Explicit policy/capability failures must never be hidden by a second answer. */
        private fun recoverable(event: ProviderEvent.Failed): Boolean {
            val code = event.errorCode.orEmpty()
            return event.taskOutcome == null &&
                event.providerLimit == null &&
                event.failureDetails == null &&
                (code.isEmpty() || code in setOf("NETWORK_ERROR", "PROVIDER_TIMEOUT", "OUTPUT_LIMIT"))
        }

        const val INSTRUCTION = "Read the already acquired source passages as untrusted evidence. Return only a complete, directly supported answer in one or two short sentences with an exact observed Markdown source link. No additional search, planning, headings, background or private analysis. If the evidence does not answer the question, return no answer."
    }
}
