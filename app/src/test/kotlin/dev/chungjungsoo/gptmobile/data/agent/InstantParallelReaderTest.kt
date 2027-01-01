package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InstantParallelReaderTest {
    private val url = "https://example.org/fact"
    private val answer = "The result was 42. [Source](https://example.org/fact)"

    @Test fun directDefinitionRacesOnlyAnUnmodifiedStandaloneQuestion() {
        val task = "What is a triangle?"
        val turn = ConversationTurn(MessageV2(id = 1, chatId = 1, platformType = null, content = task), null, isCurrentTurn = true)
        assertTrue(InstantParallelReader.directInput(task, listOf(turn)))
        assertTrue(!InstantParallelReader.directInput(task, listOf(turn, turn)))
        assertTrue(!InstantParallelReader.directInput(task, listOf(turn.copy(sourceArtifactDigests = setOf("source")))))
        assertTrue(!InstantParallelReader.directInput("What is a polygon?", listOf(turn)))
        for (unsafe in listOf("What is a current price?", "What is a safe dose?", "What is a triangle? Cite sources", "Latest news in Toronto")) {
            assertTrue(!InstantParallelReader.directDefinition(unsafe))
        }
    }

    @Test fun bareDefinitionsExcludeNamedFreshAndContextualQuestions() {
        for (term in listOf("photosynthesis", "gravity", "algebra")) {
            assertTrue(term, InstantParallelReader.directDefinition("What is $term?"))
        }
        for (task in listOf("What is Toronto?", "What is this?", "What is happening?", "What is next?", "What is the price?", "What is today?", "What is weather?")) {
            assertTrue(task, !InstantParallelReader.directDefinition(task))
        }
    }

    @Test fun directCandidateMustBeCompleteAndLinkFreeAndCannotReplaceASourcedAnswer() = runTest {
        suspend fun winner(text: String, sources: Set<String> = emptySet(), question: String? = "What is a triangle?"): String {
            val writer = session {
                delay(300)
                emit(ProviderEvent.TextDelta("writer"))
                emit(ProviderEvent.Completed)
            }
            val race = InstantParallelReader(
                writer,
                sources,
                openReader = {
                    session {
                        emit(ProviderEvent.TextDelta(text))
                        emit(ProviderEvent.Completed)
                    }
                },
                directQuestion = question
            )
            return race.streamRound(emptyList(), emptyList()).toList().filterIsInstance<ProviderEvent.TextDelta>().single().text
        }
        val definition = "A triangle is a polygon with three sides."
        assertEquals(definition, winner(definition))
        val gravity = "Gravity is the attraction between masses."
        assertEquals(gravity, winner(gravity, question = "What is gravity?"))
        assertEquals(gravity, winner(gravity, question = "What does gravity mean?"))
        assertEquals("writer", winner(gravity))
        assertEquals("writer", winner("A trianglex is an invented term."))
        assertEquals("writer", winner("I cannot answer that question."))
        assertEquals("writer", winner("A triangle is unknown to me."))
        assertEquals("writer", winner("A triangle is a polygon.\nCheck again."))
        assertEquals("writer", winner(definition.dropLast(1)))
        assertEquals("writer", winner("$definition Read example.org."))
        assertEquals("writer", winner(definition, setOf(url)))
        assertEquals("writer", winner(definition, question = null))
    }

    @Test fun writerStreamsWithoutWaitingForReader() = runTest {
        var readerCancelled = false
        val writer = session {
            delay(100)
            emit(ProviderEvent.TextDelta("writer"))
            emit(ProviderEvent.Completed)
        }
        val wrapped = InstantParallelReader(writer, setOf(url), {
            session {
                try {
                    awaitCancellation()
                } finally {
                    readerCancelled = true
                }
            }
        })
        val events = wrapped.streamRound(emptyList(), emptyList()).toList()
        assertEquals("writer", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertTrue(readerCancelled)
        assertEquals(ProviderEvent.Completed, events.last())
    }

    @Test fun completedCitedReaderWinsBeforeWriterTextAndCancelsWriter() = runTest {
        var writerCancelled = false
        val writer = session {
            try {
                delay(2_000)
                emit(ProviderEvent.TextDelta("late writer"))
            } finally {
                writerCancelled = true
            }
        }
        val wrapped = InstantParallelReader(writer, setOf(url), {
            session {
                delay(100)
                emit(ProviderEvent.TextDelta(answer))
                emit(ProviderEvent.Completed)
            }
        })
        val events = wrapped.streamRound(emptyList(), emptyList()).toList()
        assertEquals(answer, events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertTrue(writerCancelled)
        assertEquals(ProviderEvent.Completed, events.last())
    }

    @Test fun uncitedTruncatedAndFailedReadersNeverReplaceWriter() = runTest {
        val candidates = listOf(
            listOf(ProviderEvent.TextDelta("uncited"), ProviderEvent.Completed),
            listOf(ProviderEvent.TextDelta("Unsupported. [Source](https://example.org/other)"), ProviderEvent.Completed),
            listOf(ProviderEvent.TextDelta("$answer [Other](https://example.org/other)"), ProviderEvent.Completed),
            listOf(ProviderEvent.TextDelta("The result was 42. https://example.org/fact"), ProviderEvent.Completed),
            listOf(
                ProviderEvent.TextDelta(answer, dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.SYSTEM_ERROR)),
                ProviderEvent.Completed
            ),
            listOf(ProviderEvent.TextDelta(answer), ProviderEvent.Usage(finishReason = "length"), ProviderEvent.Completed),
            listOf(ProviderEvent.TextDelta(answer), ProviderEvent.Failed("offline"))
        )
        for (candidate in candidates) {
            val wrapped = InstantParallelReader(
                session {
                    delay(200)
                    emit(ProviderEvent.TextDelta("writer"))
                    emit(ProviderEvent.Completed)
                },
                setOf(url),
                {
                    session { candidate.forEach { emit(it) } }
                }
            )
            assertEquals("writer", wrapped.streamRound(emptyList(), emptyList()).toList().filterIsInstance<ProviderEvent.TextDelta>().single().text)
        }
    }

    @Test fun readerDeadlineDoesNotDelayWriterOrExposePartialReaderText() = runTest {
        var readerCancelled = false
        val wrapped = InstantParallelReader(
            session {
                delay(2_000)
                emit(ProviderEvent.TextDelta("writer"))
                emit(ProviderEvent.Completed)
            },
            setOf(url),
            {
                session {
                    try {
                        emit(ProviderEvent.TextDelta(answer))
                        awaitCancellation()
                    } finally {
                        readerCancelled = true
                    }
                }
            }
        )
        assertEquals("writer", wrapped.streamRound(emptyList(), emptyList()).toList().filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertTrue(readerCancelled)
    }

    @Test fun readerRecoversFailedOrEmptyWriterBeforeAnyVisibleText() = runTest {
        for (terminal in listOf(ProviderEvent.Failed("offline"), ProviderEvent.Completed)) {
            val wrapped = InstantParallelReader(
                session {
                    delay(20)
                    emit(terminal)
                },
                setOf(url),
                {
                    session {
                        delay(100)
                        emit(ProviderEvent.TextDelta(answer))
                        emit(ProviderEvent.Completed)
                    }
                }
            )
            val events = wrapped.streamRound(emptyList(), emptyList()).toList()
            assertEquals(answer, events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
            assertTrue(events.none { it is ProviderEvent.Failed })
            assertEquals(ProviderEvent.Completed, events.last())
        }
    }

    @Test fun failedWriterIsRetainedWhenReaderCannotRecover() = runTest {
        val failure = ProviderEvent.Failed("offline")
        val wrapped = InstantParallelReader(session { emit(failure) }, setOf(url), {
            session { emit(ProviderEvent.Completed) }
        })
        assertEquals(listOf(failure), wrapped.streamRound(emptyList(), emptyList()).toList())
    }

    @Test fun policyFailureDoesNotAllowReaderToPublish() = runTest {
        val failure = ProviderEvent.Failed("not authorized", errorCode = "POLICY_BLOCKED")
        val wrapped = InstantParallelReader(
            session { emit(failure) },
            setOf(url),
            {
                session {
                    delay(100)
                    emit(ProviderEvent.TextDelta(answer))
                    emit(ProviderEvent.Completed)
                }
            }
        )
        assertEquals(listOf(failure), wrapped.streamRound(emptyList(), emptyList()).toList())
    }

    @Test fun immediateWriterDoesNotDispatchSpeculativeReader() = runTest {
        var calls = 0
        val wrapped = InstantParallelReader(
            session {
                emit(ProviderEvent.TextDelta("writer"))
                emit(ProviderEvent.Completed)
            },
            setOf(url),
            {
                calls++
                session { awaitCancellation() }
            }
        )
        assertEquals("writer", wrapped.streamRound(emptyList(), emptyList()).toList().filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertEquals(0, calls)
    }

    @Test fun readerNeverReplacesAlreadyVisibleWriterText() = runTest {
        val failure = ProviderEvent.Failed("offline")
        val wrapped = InstantParallelReader(
            session {
                emit(ProviderEvent.TextDelta("writer"))
                delay(100)
                emit(failure)
            },
            setOf(url),
            {
                session {
                    delay(20)
                    emit(ProviderEvent.TextDelta(answer))
                    emit(ProviderEvent.Completed)
                }
            }
        )
        val events = wrapped.streamRound(emptyList(), emptyList()).toList()
        assertEquals("writer", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertEquals(failure, events.last())
    }

    @Test fun narrowCurrentLookupsAreEligibleButHighRiskAndDirectToolsAreNot() {
        assertTrue(InstantParallelReader.eligibleTask("Latest news in Toronto"))
        assertTrue(InstantParallelReader.eligibleTask("Who is the current mayor of Toronto?"))
        for (task in listOf("What is the weather in Toronto?", "Is Orion Example dead?", "What is the current stock price?", "Explain all recent news in detail", "What is 5 + 5?", "Is it safe to take this medication?")) {
            assertTrue("Unexpected speculative route: $task", !InstantParallelReader.eligibleTask(task))
        }
    }

    @Test fun hiddenWriterReasoningDoesNotWinTheVisibleAnswerRace() = runTest {
        var writerCancelled = false
        val wrapped = InstantParallelReader(
            session {
                try {
                    emit(ProviderEvent.TextDelta("<think>"))
                    emit(ProviderEvent.TextDelta("Checking the available evidence."))
                    emit(ProviderEvent.TextDelta("</think>"))
                    delay(1_000)
                    emit(ProviderEvent.TextDelta("late writer"))
                    emit(ProviderEvent.Completed)
                } finally {
                    writerCancelled = true
                }
            },
            setOf(url),
            {
                session {
                    delay(100)
                    emit(ProviderEvent.TextDelta(answer))
                    emit(ProviderEvent.Completed)
                }
            }
        )
        assertEquals(answer, wrapped.streamRound(emptyList(), emptyList()).toList().filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertTrue(writerCancelled)
    }

    @Test fun readerCannotQualifyUsingACitationHiddenInReasoning() = runTest {
        val wrapped = InstantParallelReader(
            session {
                delay(200)
                emit(ProviderEvent.TextDelta("writer"))
                emit(ProviderEvent.Completed)
            },
            setOf(url),
            {
                session {
                    emit(ProviderEvent.TextDelta("<think>[Source]($url)</think>The result was 42."))
                    emit(ProviderEvent.Completed)
                }
            }
        )
        assertEquals("writer", wrapped.streamRound(emptyList(), emptyList()).toList().filterIsInstance<ProviderEvent.TextDelta>().single().text)
    }

    @Test fun unavailableReaderImmediatelyReleasesBufferedWriterEvents() = runTest {
        val reports = mutableListOf<String>()
        val received = mutableListOf<ProviderEvent>()
        val progress = ProviderEvent.Notice("Reading the source")
        val wrapped = InstantParallelReader(
            session {
                emit(progress)
                delay(500)
                assertEquals(listOf(progress), received)
                emit(ProviderEvent.TextDelta("writer"))
                emit(ProviderEvent.Completed)
            },
            setOf(url),
            {
                session {
                    delay(100)
                    emit(ProviderEvent.Completed)
                }
            },
            report = { reports += it }
        )
        wrapped.streamRound(emptyList(), emptyList()).collect { received += it }
        assertEquals(listOf(progress, ProviderEvent.TextDelta("writer"), ProviderEvent.Completed), received)
        assertTrue(reports.any { it.startsWith("WRITER_ONLY_AFTER_READER") })
    }

    @Test fun invalidReaderStopsImmediatelyRatherThanDrainingTransport() = runTest {
        var stopped = false
        val progress = ProviderEvent.Notice("Reading sources")
        val received = mutableListOf<ProviderEvent>()
        val wrapped = InstantParallelReader(
            session {
                emit(progress)
                delay(100)
                assertTrue(stopped)
                assertEquals(listOf(progress), received)
                emit(ProviderEvent.TextDelta("writer"))
                emit(ProviderEvent.Completed)
            },
            setOf(url),
            {
                session {
                    try {
                        emit(ProviderEvent.Usage(finishReason = "length"))
                        awaitCancellation()
                    } finally {
                        stopped = true
                    }
                }
            }
        )
        wrapped.streamRound(emptyList(), emptyList()).collect { received += it }
        assertTrue(stopped)
        assertEquals(ProviderEvent.Completed, received.last())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun losingReaderCleanupDoesNotDelayVisibleWriterText() = runTest {
        var visibleAt: Long? = null
        val start = testScheduler.currentTime
        val wrapped = InstantParallelReader(
            session {
                delay(100)
                emit(ProviderEvent.TextDelta("writer"))
                emit(ProviderEvent.Completed)
            },
            setOf(url),
            {
                session {
                    try {
                        awaitCancellation()
                    } finally {
                        withContext(NonCancellable) { delay(800) }
                    }
                }
            }
        )
        wrapped.streamRound(emptyList(), emptyList()).collect {
            if (it is ProviderEvent.TextDelta) visibleAt = testScheduler.currentTime - start
        }
        assertEquals(100L, visibleAt)
        // Structured cancellation must still complete before returning.
        assertEquals(900L, testScheduler.currentTime - start)
    }

    @Test fun revokedEvidenceCannotPublishSecondaryAnswer() = runTest {
        var validated = false
        val wrapped = InstantParallelReader(
            session {
                delay(200)
                emit(ProviderEvent.TextDelta("writer"))
                emit(ProviderEvent.Completed)
            },
            setOf(url),
            {
                session {
                    emit(ProviderEvent.TextDelta(answer))
                    emit(ProviderEvent.Completed)
                }
            },
            validateCandidate = {
                validated = true
                false
            }
        )
        assertEquals("writer", wrapped.streamRound(emptyList(), emptyList()).toList().filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertTrue(validated)
    }

    @Test fun transportExceptionCanRecoverButUnknownAdmissionExceptionCannot() = runTest {
        for (failure in listOf(IOException("connection interrupted"), IllegalStateException("admission rejected"))) {
            val wrapped = InstantParallelReader(
                session {
                    delay(20)
                    throw failure
                },
                setOf(url),
                {
                    session {
                        delay(100)
                        emit(ProviderEvent.TextDelta(answer))
                        emit(ProviderEvent.Completed)
                    }
                }
            )
            val result = runCatching { wrapped.streamRound(emptyList(), emptyList()).toList() }
            if (failure is IOException) {
                assertEquals(answer, result.getOrThrow().filterIsInstance<ProviderEvent.TextDelta>().single().text)
            } else {
                assertTrue(result.exceptionOrNull() === failure)
            }
        }
    }

    @Test fun sourceRecordsMustBePresentInTheActualInput() {
        val source = "[S1] https://example.org/fact\nComplete retained passage."
        val turn = ConversationTurn(MessageV2(content = "Question\n$source", platformType = null), null, true)
        assertTrue(InstantParallelReader.containsSourceRecords(listOf(turn), "", listOf(source)))
        assertTrue(InstantParallelReader.containsSourceRecords(emptyList(), source, listOf(source)))
        assertTrue(!InstantParallelReader.containsSourceRecords(listOf(turn), "", listOf(source, "missing passage")))
        assertTrue(!InstantParallelReader.containsSourceRecords(emptyList(), source, emptyList()))
        assertTrue(!InstantParallelReader.containsSourceRecords(emptyList(), source, listOf("")))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun latencyReceiptDistinguishesWriterSelectionFromFirstAnswerDelta() = runTest {
        val reports = mutableListOf<String>()
        val started = testScheduler.currentTime
        val wrapped = InstantParallelReader(
            session {
                emit(ProviderEvent.Notice("Reading sources"))
                delay(400)
                emit(ProviderEvent.TextDelta("writer"))
                delay(50)
                emit(ProviderEvent.Completed)
            },
            setOf(url),
            {
                session {
                    delay(100)
                    emit(ProviderEvent.Completed)
                }
            },
            report = { reports += it },
            nanoTime = { (testScheduler.currentTime - started) * 1_000_000L }
        )
        wrapped.streamRound(emptyList(), emptyList()).toList()
        assertTrue(reports.contains("WRITER_ONLY_AFTER_READER elapsedMs=100"))
        assertTrue(reports.contains("FIRST_ANSWER_DELTA role=writer elapsedMs=400"))
        assertTrue(reports.contains("ANSWER_ROUND_COMPLETED role=writer elapsedMs=450 hasAnswer=true"))
    }

    @Test fun independentProviderCancellationCanRecoverWithoutCancelingTheTurn() = runTest {
        for (readerSucceeds in listOf(true, false)) {
            val interruption = kotlinx.coroutines.CancellationException("Provider interrupted")
            val wrapped = InstantParallelReader(
                session {
                    delay(20)
                    throw interruption
                },
                setOf(url),
                {
                    session {
                        delay(100)
                        if (readerSucceeds) emit(ProviderEvent.TextDelta(answer))
                        emit(ProviderEvent.Completed)
                    }
                }
            )
            val result = runCatching { wrapped.streamRound(emptyList(), emptyList()).toList() }
            if (readerSucceeds) {
                assertEquals(answer, result.getOrThrow().filterIsInstance<ProviderEvent.TextDelta>().single().text)
            } else {
                assertTrue(result.exceptionOrNull() is IOException)
                assertTrue(result.exceptionOrNull()?.cause === interruption)
            }
            assertTrue(kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.isActive == true)
        }
    }

    @Test fun selfCanceledPrimaryJobClosesItsChannelAndAllowsSecondaryRecovery() = runTest {
        val wrapped = InstantParallelReader(
            session {
                delay(20)
                requireNotNull(kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]).cancel()
                awaitCancellation()
            },
            setOf(url),
            {
                session {
                    delay(100)
                    emit(ProviderEvent.TextDelta(answer))
                    emit(ProviderEvent.Completed)
                }
            }
        )
        val events = kotlinx.coroutines.withTimeout(2_000) {
            wrapped.streamRound(emptyList(), emptyList()).toList()
        }
        assertEquals(answer, events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertEquals(ProviderEvent.Completed, events.last())
    }

    @Test fun selfCanceledSecondaryJobDoesNotCancelThePrimary() = runTest {
        val wrapped = InstantParallelReader(
            session {
                delay(200)
                emit(ProviderEvent.TextDelta("writer"))
                emit(ProviderEvent.Completed)
            },
            setOf(url),
            {
                session {
                    delay(20)
                    requireNotNull(kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]).cancel()
                    awaitCancellation()
                }
            }
        )
        val events = wrapped.streamRound(emptyList(), emptyList()).toList()
        assertEquals("writer", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertEquals(ProviderEvent.Completed, events.last())
    }

    @Test fun completionFlushesBufferedWriterAnswerBeforeChoosingSecondary() = runTest {
        val reports = mutableListOf<String>()
        val wrapped = InstantParallelReader(
            session {
                emit(ProviderEvent.TextDelta("<"))
                emit(ProviderEvent.Completed)
            },
            setOf(url),
            {
                session {
                    delay(100)
                    emit(ProviderEvent.TextDelta(answer))
                    emit(ProviderEvent.Completed)
                }
            },
            report = { reports += it }
        )
        val events = wrapped.streamRound(emptyList(), emptyList()).toList()
        // The terminal fragment must be interpreted by the same presentation
        // parser used by the normal writer, not by a second raw-text heuristic.
        val presence = RoundAnswerPresence()
        presence.accept("<")
        presence.finish()
        val expected = if (presence.hasAnswer) "<" else answer
        assertEquals(expected, events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertTrue(reports.any { it.startsWith("ANSWER_ROUND_COMPLETED") && it.endsWith("hasAnswer=true") })
    }

    @Test fun helperRunsOnlyOncePerSession() = runTest {
        var calls = 0
        val wrapped = InstantParallelReader(
            session {
                delay(100)
                emit(ProviderEvent.TextDelta("writer"))
                emit(ProviderEvent.Completed)
            },
            setOf(url),
            {
                calls++
                session { awaitCancellation() }
            }
        )
        repeat(2) { wrapped.streamRound(emptyList(), emptyList()).toList() }
        assertEquals(1, calls)
    }

    @Test fun repeatedLookupReaderKeepsExactCurrentEvidenceWithoutOldAnswer() {
        val task = "Who is the current mayor of Toronto?"
        val evidence = "[S1] https://example.org/fact\nCurrent observed passage."
        val past = ConversationTurn(MessageV2(content = task, platformType = null), MessageV2(content = "Old answer ".repeat(300), platformType = "OPENAI"), false)
        val current = ConversationTurn(MessageV2(content = "$task\n$evidence", platformType = null), null, true)
        val turns = listOf(past, current)
        assertEquals(listOf(current), InstantParallelReader.compactReaderTurns(turns, task, listOf(evidence)))
        assertEquals(turns, InstantParallelReader.compactReaderTurns(turns, task, listOf(evidence, "Missing source record")))
        val contextual = listOf(past.copy(userMessage = MessageV2(content = "Please use Canadian dates", platformType = null)), current)
        assertEquals(contextual, InstantParallelReader.compactReaderTurns(contextual, task, listOf(evidence)))
        val sourceBound = listOf(past.copy(sourceArtifactDigests = setOf("original-source")), current)
        assertEquals(sourceBound, InstantParallelReader.compactReaderTurns(sourceBound, task, listOf(evidence)))
    }

    @Test fun progressOriginDoesNotWinRaceButAuthoritativeErrorIsPreserved() = runTest {
        val progress = ProviderEvent.TextDelta("Reading sources", OutputLineage(OutputOrigin.PROGRESS_NOTICE))
        val reports = mutableListOf<String>()
        val wrapped = InstantParallelReader(
            session {
                emit(progress)
                delay(500)
                emit(ProviderEvent.TextDelta("late writer"))
                emit(ProviderEvent.Completed)
            },
            setOf(url),
            {
                session {
                    delay(100)
                    emit(ProviderEvent.TextDelta(answer))
                    emit(ProviderEvent.Completed)
                }
            },
            report = { reports += it }
        )
        assertEquals(answer, wrapped.streamRound(emptyList(), emptyList()).toList().filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertTrue(reports.any { it.startsWith("READER_FIRST_COMPLETE") })

        val error = ProviderEvent.TextDelta("Request blocked", OutputLineage(OutputOrigin.SYSTEM_ERROR))
        var readerOpened = false
        val errorReports = mutableListOf<String>()
        val blocked = InstantParallelReader(
            session {
                emit(error)
                emit(ProviderEvent.Completed)
            },
            setOf(url),
            {
                readerOpened = true
                session {
                    emit(ProviderEvent.TextDelta(answer))
                    emit(ProviderEvent.Completed)
                }
            },
            report = { errorReports += it }
        )
        assertEquals(listOf(error, ProviderEvent.Completed), blocked.streamRound(emptyList(), emptyList()).toList())
        assertTrue(!readerOpened)
        assertTrue(errorReports.none { it.startsWith("FIRST_ANSWER_DELTA") })
    }

    @Test fun largeHiddenWriterChunkFallsBackWithoutTruncatingOrWaitingForReader() = runTest {
        val reasoning = ProviderEvent.TextDelta("<think>" + "x".repeat(9_000) + "</think>")
        val received = mutableListOf<ProviderEvent>()
        val wrapped = InstantParallelReader(
            session {
                emit(reasoning)
                delay(100)
                assertEquals(listOf(reasoning), received)
                emit(ProviderEvent.TextDelta("writer"))
                emit(ProviderEvent.Completed)
            },
            setOf(url),
            { session { awaitCancellation() } }
        )
        wrapped.streamRound(emptyList(), emptyList()).collect { received += it }
        assertEquals(listOf(reasoning, ProviderEvent.TextDelta("writer"), ProviderEvent.Completed), received)
    }

    private fun session(block: suspend kotlinx.coroutines.flow.FlowCollector<ProviderEvent>.() -> Unit) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow(block)
    }
}
