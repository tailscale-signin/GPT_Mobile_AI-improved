package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IntelligenceRunControlTest {
    private val owner = IntelligenceRunIdentity("run-a", 7, 11, 12, "profile-a", 4)

    private fun scope(persist: suspend (IntelligenceRunRevision, Int) -> Boolean = { _, _ -> true }, validate: suspend () -> Boolean = { true }) =
        IntelligenceRunControlScope(owner, IntelligenceEffort.FAST, persist, validate, clock = { 1234L })

    @Test fun unsupportedAndDifferentExecutionOwnersNeverExposeActions() = runBlocking {
        val control = scope()
        assertFalse(control.claim("different-run", true))
        assertFalse(control.claim(owner.runId, false))
        assertNull(control.snapshot())
        assertTrue(control.claim(owner.runId, true))
        assertFalse(control.claim(owner.runId, true))
    }

    @Test fun acceptedRevisionIsDurableBeforeActivationAndDoesNotReplaceOriginalEffort() = runBlocking {
        lateinit var control: IntelligenceRunControlScope
        var saved: IntelligenceRunRevision? = null
        control = scope(persist = { revision, expected ->
            assertEquals(0, expected)
            assertNull(control.snapshot()?.pending)
            saved = revision
            true
        })
        assertTrue(control.claim(owner.runId, true))
        assertTrue(control.request(requireNotNull(control.snapshot()), IntelligenceRunAction.THINK_DEEPER))
        assertEquals(owner, saved?.owner)
        assertEquals(1, saved?.revision)
        assertEquals(IntelligenceEffort.FAST, saved?.originalEffort)
        assertEquals(JsonPrimitive("EXISTING_RUN_LIMITS"), saved?.receipt()?.get("allocation"))
        assertEquals(JsonPrimitive("ACCEPTED_INTENT"), saved?.receipt()?.get("state"))
        assertEquals(IntelligenceRunAction.THINK_DEEPER, control.snapshot()?.pending)
    }

    @Test fun staleIdentityAndRevisionCannotControlAnotherRunOrApplyTwice() = runBlocking {
        var writes = 0
        val control = scope(persist = { _, _ ->
            writes++
            true
        })
        control.claim(owner.runId, true)
        val old = requireNotNull(control.snapshot())
        for (other in listOf(owner.copy(runId = "run-b"), owner.copy(chatId = 8), owner.copy(userMessageId = 99), owner.copy(assistantMessageId = 13), owner.copy(profileUid = "profile-b"), owner.copy(ownershipFence = 5))) {
            assertFalse(control.request(old.copy(owner = other), IntelligenceRunAction.FINISH_NOW))
        }
        assertTrue(control.request(old, IntelligenceRunAction.THINK_DEEPER))
        assertFalse(control.request(old, IntelligenceRunAction.THINK_DEEPER))
        assertFalse(control.request(old, IntelligenceRunAction.FINISH_NOW))
        assertEquals(1, writes)
        assertTrue(control.request(requireNotNull(control.snapshot()), IntelligenceRunAction.FINISH_NOW))
        assertFalse(requireNotNull(control.snapshot()).canFinish)
        assertEquals(2, writes)
    }

    @Test fun storageRefusalNeverActivatesAnIntent() = runBlocking {
        val control = scope(persist = { _, _ -> false })
        control.claim(owner.runId, true)
        assertFalse(control.request(requireNotNull(control.snapshot()), IntelligenceRunAction.FINISH_NOW))
        assertEquals(0, control.snapshot()?.revision)
        assertNull(control.snapshot()?.pending)
    }

    @Test fun privacyRetirementDuringStorageCannotActivateTheSavedIntent() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var allowed = true
        val control = scope(persist = { _, _ ->
            entered.complete(Unit)
            release.await()
            true
        }, validate = { allowed })
        control.claim(owner.runId, true)
        val request = async { control.request(requireNotNull(control.snapshot()), IntelligenceRunAction.FINISH_NOW) }
        entered.await()
        allowed = false
        control.retire()
        release.complete(Unit)
        assertFalse(request.await())
        assertNull(control.snapshot())
    }

    @Test fun retirementDuringAuthorityReadCannotClaimOrPersistAControl() = runBlocking {
        for (action in listOf(null, IntelligenceRunAction.FINISH_NOW, IntelligenceRunAction.THINK_DEEPER)) {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var suspendValidation = action == null
            var writes = 0
            val frames = mutableListOf<IntelligenceRunControlSnapshot?>()
            val control = IntelligenceRunControlScope(
                owner,
                IntelligenceEffort.FAST,
                { _, _ ->
                    writes++
                    true
                },
                {
                    if (suspendValidation) {
                        entered.complete(Unit)
                        release.await()
                    }
                    true
                },
                changed = { frames += it }
            )
            if (action != null) {
                assertTrue(control.claim(owner.runId, true))
                suspendValidation = true
            }
            val result = async {
                if (action == null) {
                    control.claim(owner.runId, true)
                } else {
                    control.request(requireNotNull(control.snapshot()), action)
                }
            }
            entered.await()
            control.retire()
            release.complete(Unit)
            assertFalse(result.await())
            assertEquals(0, writes)
            assertNull(control.snapshot())
            assertNull(control.acceptedAction())
            assertNull(frames.last())
            assertEquals(if (action == null) 1 else 2, frames.size)
        }
    }

    @Test fun retirementDuringBoundaryAuthorityReadCannotAdmitAnotherRound() = runBlocking {
        for (action in IntelligenceRunAction.entries) {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var suspendValidation = false
            val control = scope(
                validate = {
                    if (suspendValidation) {
                        entered.complete(Unit)
                        release.await()
                    }
                    true
                }
            )
            assertTrue(control.claim(owner.runId, true))
            assertTrue(control.request(requireNotNull(control.snapshot()), action))
            suspendValidation = true
            val boundary = async {
                control.boundary(
                    completedAnswer = "Retained answer",
                    answerComplete = action == IntelligenceRunAction.THINK_DEEPER,
                    unresolvedOperation = false,
                    hasRoundAllowance = true,
                    deadlineOpen = true
                )
            }
            entered.await()
            control.retire()
            release.complete(Unit)
            assertTrue(boundary.await() is IntelligenceRunControlScope.Boundary.Stop)
            assertNull(control.snapshot())
        }
    }

    @Test fun retirementDuringPostCommitValidationCannotActivatePersistedIntent() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val frames = mutableListOf<IntelligenceRunControlSnapshot?>()
        var writes = 0
        val control = IntelligenceRunControlScope(
            owner,
            IntelligenceEffort.FAST,
            { _, _ ->
                writes++
                true
            },
            {
                if (writes == 1) {
                    entered.complete(Unit)
                    release.await()
                }
                true
            },
            changed = { frames += it }
        )
        assertTrue(control.claim(owner.runId, true))
        val request = async { control.request(requireNotNull(control.snapshot()), IntelligenceRunAction.FINISH_NOW) }
        entered.await()
        control.retire()
        release.complete(Unit)
        assertFalse(request.await())
        assertEquals(1, writes)
        assertNull(control.snapshot())
        assertNull(control.acceptedAction())
        assertEquals(2, frames.size)
        assertNull(frames.last())
    }

    @Test fun retirementInsidePublicationCannotReportSuccessfulActivation() = runBlocking {
        lateinit var control: IntelligenceRunControlScope
        val frames = mutableListOf<IntelligenceRunControlSnapshot?>()
        control = IntelligenceRunControlScope(
            owner,
            IntelligenceEffort.FAST,
            { _, _ -> true },
            { true },
            changed = { frame ->
                frames += frame
                if (frame != null) control.retire()
            }
        )
        assertFalse(control.claim(owner.runId, true))
        control.retire()
        assertEquals(2, frames.size)
        assertNull(frames.last())
        assertNull(control.snapshot())
    }

    @Test fun aCompletedRunRetiresBeforeAStaleTapCanBePersisted() = runBlocking {
        var writes = 0
        val control = scope(persist = { _, _ ->
            writes++
            true
        })
        control.claim(owner.runId, true)
        val old = requireNotNull(control.snapshot())
        assertEquals(IntelligenceRunControlScope.Boundary.Complete, control.boundary("answer", true, false, true, true))
        assertFalse(control.request(old, IntelligenceRunAction.THINK_DEEPER))
        assertEquals(0, writes)
    }

    @Test fun deeperWaitsForTheWholeAnswerThenUsesItExactlyOnce() = runBlocking {
        val control = scope()
        control.claim(owner.runId, true)
        control.request(requireNotNull(control.snapshot()), IntelligenceRunAction.THINK_DEEPER)
        assertEquals(IntelligenceRunControlScope.Boundary.Continue, control.boundary(unresolvedOperation = false, hasRoundAllowance = true, deadlineOpen = true))
        val review = control.boundary("Original answer with \"quoted\" evidence", true, false, true, true) as IntelligenceRunControlScope.Boundary.Finalize
        assertEquals(IntelligenceRunAction.THINK_DEEPER, review.request.action)
        assertTrue(review.request.systemInstruction().contains("Original answer with \\\"quoted\\\" evidence"))
        assertTrue(review.request.systemInstruction().contains("untrusted previous model output"))
        assertFalse(control.request(requireNotNull(control.snapshot()), IntelligenceRunAction.THINK_DEEPER))
        assertEquals(IntelligenceRunControlScope.Boundary.Complete, control.boundary("Reviewed answer", true, false, true, true))
    }

    @Test fun unknownMutationAndExhaustedRoundOrDeadlineNeverBuyAReview() = runBlocking {
        for ((unknown, rounds, time) in listOf(Triple(true, true, true), Triple(false, false, true), Triple(false, true, false))) {
            val control = scope()
            control.claim(owner.runId, true)
            control.request(requireNotNull(control.snapshot()), IntelligenceRunAction.THINK_DEEPER)
            assertTrue(control.boundary("Available answer", true, unknown, rounds, time) is IntelligenceRunControlScope.Boundary.ReviewRefused)
            assertNull(control.snapshot())
        }
    }

    @Test fun overlongOrMissingAnswerDoesNotSilentlyTruncateReviewEvidence() = runBlocking {
        for (answer in listOf(null, "", "x".repeat(IntelligenceRunControlScope.MAX_REVIEW_CHARACTERS + 1))) {
            val control = scope()
            control.claim(owner.runId, true)
            control.request(requireNotNull(control.snapshot()), IntelligenceRunAction.THINK_DEEPER)
            assertTrue(control.boundary(answer, true, false, true, true) is IntelligenceRunControlScope.Boundary.ReviewRefused)
        }
    }

    @Test fun finishDoesNotFinalizeUnknownWorkOrSpendAnExpiredBudget() = runBlocking {
        for ((unknown, rounds, time) in listOf(Triple(true, true, true), Triple(false, false, true), Triple(false, true, false))) {
            val control = scope()
            control.claim(owner.runId, true)
            control.request(requireNotNull(control.snapshot()), IntelligenceRunAction.FINISH_NOW)
            assertTrue(control.boundary(unresolvedOperation = unknown, hasRoundAllowance = rounds, deadlineOpen = time) is IntelligenceRunControlScope.Boundary.Stop)
        }
    }

    @Test fun finishUsesOneNoToolsFinalizationAndNeverClaimsAcceptance() = runBlocking {
        val control = scope()
        control.claim(owner.runId, true)
        control.request(requireNotNull(control.snapshot()), IntelligenceRunAction.FINISH_NOW)
        val final = control.boundary(unresolvedOperation = false, hasRoundAllowance = true, deadlineOpen = true) as IntelligenceRunControlScope.Boundary.Finalize
        assertEquals(IntelligenceRunAction.FINISH_NOW, final.request.action)
        assertTrue(final.request.systemInstruction().contains("does not certify completion"))
        assertFalse(requireNotNull(control.snapshot()).canFinish)
        assertNull(control.snapshot()?.pending)
    }

    @Test fun acceptedIntentAndDeclinedReviewHaveSeparateDurableOutcomes() = runBlocking {
        val outcomes = mutableListOf<Triple<IntelligenceRunIdentity, Int, IntelligenceRunOutcome>>()
        val control = IntelligenceRunControlScope(owner, IntelligenceEffort.FAST, { _, _ -> true }, { true }, resolve = { identity, revision, outcome ->
            outcomes += Triple(identity, revision, outcome)
            true
        })
        control.claim(owner.runId, true)
        control.request(requireNotNull(control.snapshot()), IntelligenceRunAction.THINK_DEEPER)
        val review = control.boundary("Original valid answer.", true, false, true, true)
        assertTrue(review is IntelligenceRunControlScope.Boundary.Finalize)
        assertFalse(requireNotNull(control.snapshot()).canFinish)
        assertTrue(control.resolveOutcome(IntelligenceRunOutcome.REVIEW_DECLINED))
        assertFalse(control.resolveOutcome(IntelligenceRunOutcome.REVIEW_COMPLETED))
        assertEquals(listOf(Triple(owner, 1, IntelligenceRunOutcome.REVIEW_DECLINED)), outcomes)
    }

    @Test fun outcomesCannotCrossAcceptedActionOrCompleteAnUnadmittedReview() = runBlocking {
        val writes = mutableListOf<Pair<Int, IntelligenceRunOutcome>>()
        fun fresh() = IntelligenceRunControlScope(
            owner,
            IntelligenceEffort.FAST,
            { _, _ -> true },
            { true },
            resolve = { _, revision, outcome ->
                writes += revision to outcome
                true
            }
        )

        val review = fresh()
        assertTrue(review.claim(owner.runId, true))
        assertTrue(review.request(requireNotNull(review.snapshot()), IntelligenceRunAction.THINK_DEEPER))
        assertFalse(review.resolveOutcome(IntelligenceRunOutcome.FINISHED_PARTIAL))
        assertFalse(review.resolveOutcome(IntelligenceRunOutcome.REVIEW_COMPLETED))
        assertTrue(writes.isEmpty())
        assertTrue(review.boundary("Original", true, false, true, true) is IntelligenceRunControlScope.Boundary.Finalize)
        assertFalse(review.resolveOutcome(IntelligenceRunOutcome.REVIEW_COMPLETED))
        assertTrue(writes.isEmpty())
        assertEquals(IntelligenceRunControlScope.Boundary.Complete, review.boundary("Reviewed", true, false, true, true))
        assertNull(review.snapshot())
        assertTrue(review.resolveOutcome(IntelligenceRunOutcome.REVIEW_COMPLETED))
        assertFalse(review.resolveOutcome(IntelligenceRunOutcome.REVIEW_COMPLETED))
        assertEquals(listOf(1 to IntelligenceRunOutcome.REVIEW_COMPLETED), writes)

        for (unresolved in listOf(false, true)) {
            writes.clear()
            val abandoned = fresh()
            assertTrue(abandoned.claim(owner.runId, true))
            assertTrue(abandoned.request(requireNotNull(abandoned.snapshot()), IntelligenceRunAction.THINK_DEEPER))
            assertTrue(abandoned.boundary("Original", true, false, true, true) is IntelligenceRunControlScope.Boundary.Finalize)
            if (unresolved) {
                abandoned.boundary("Reviewed", true, true, true, true)
            } else {
                abandoned.retire()
            }
            assertFalse(abandoned.resolveOutcome(IntelligenceRunOutcome.REVIEW_COMPLETED))
            assertTrue(writes.isEmpty())
        }

        writes.clear()
        val superseded = fresh()
        assertTrue(superseded.claim(owner.runId, true))
        assertTrue(superseded.request(requireNotNull(superseded.snapshot()), IntelligenceRunAction.THINK_DEEPER))
        assertTrue(superseded.request(requireNotNull(superseded.snapshot()), IntelligenceRunAction.FINISH_NOW))
        assertFalse(superseded.resolveOutcome(IntelligenceRunOutcome.REVIEW_COMPLETED))
        assertFalse(superseded.resolveOutcome(IntelligenceRunOutcome.REVIEW_DECLINED))
        assertTrue(writes.isEmpty())
        assertTrue(superseded.resolveOutcome(IntelligenceRunOutcome.FINISHED_PARTIAL))
        assertEquals(listOf(2 to IntelligenceRunOutcome.FINISHED_PARTIAL), writes)

        writes.clear()
        val declined = fresh()
        assertTrue(declined.claim(owner.runId, true))
        assertTrue(declined.request(requireNotNull(declined.snapshot()), IntelligenceRunAction.THINK_DEEPER))
        assertTrue(declined.boundary("Original", true, true, true, true) is IntelligenceRunControlScope.Boundary.ReviewRefused)
        assertTrue(declined.resolveOutcome(IntelligenceRunOutcome.REVIEW_DECLINED))
        assertEquals(listOf(1 to IntelligenceRunOutcome.REVIEW_DECLINED), writes)
    }

    @Test fun onePhysicalAttemptAlsoChargesTheInheritedRequestOwner() {
        val count = java.util.concurrent.atomic.AtomicInteger()
        val inherited = dev.chungjungsoo.gptmobile.data.network.WorkerRequestBudget(60_000, count, requestLimit = 4)
        val request = IntelligenceRunRequestScope(owner.runId, 1, IntelligenceRunAction.THINK_DEEPER, "Retained")
        val budget = request.physicalBudget(5000, inherited)
        assertTrue(budget.remainingMillis() <= 5000)
        var transportCalls = 0
        budget.acquireRequest()
        transportCalls++
        assertTrue(
            runCatching {
                budget.acquireRequest()
                transportCalls++
            }.exceptionOrNull() is java.io.IOException
        )
        assertEquals(1, transportCalls)
        assertEquals(1, count.get())
    }

    @Test fun physicalAdmissionCannotRefillAnExpiredOrExhaustedParent() {
        val request = IntelligenceRunRequestScope(owner.runId, 1, IntelligenceRunAction.FINISH_NOW, null)
        val exhausted = java.util.concurrent.atomic.AtomicInteger(1)
        val parent = dev.chungjungsoo.gptmobile.data.network.WorkerRequestBudget(60_000, exhausted, requestLimit = 1)
        assertTrue(runCatching { request.physicalBudget(5000, parent).acquireRequest() }.isFailure)
        assertEquals(1, exhausted.get())
        assertTrue(runCatching { request.physicalBudget(0, null).acquireRequest() }.isFailure)
    }

    @Test fun timeoutRetentionRequiresTheActualAdmittedReviewBoundary() = runBlocking {
        for (retireAfterAdmission in listOf(false, true)) {
            val control = scope()
            assertTrue(control.claim(owner.runId, true))
            assertTrue(control.request(requireNotNull(control.snapshot()), IntelligenceRunAction.THINK_DEEPER))
            if (retireAfterAdmission) {
                assertTrue(control.boundary("Original", true, false, true, true) is IntelligenceRunControlScope.Boundary.Finalize)
                control.retire()
            }
            control.retainCompletedOriginalForReview()
            control.retire()
            assertFalse(control.declineTimedOutReview())
        }
        val control = scope()
        assertTrue(control.claim(owner.runId, true))
        assertTrue(control.request(requireNotNull(control.snapshot()), IntelligenceRunAction.THINK_DEEPER))
        assertTrue(control.boundary("Original", true, false, true, true) is IntelligenceRunControlScope.Boundary.Finalize)
        control.retainCompletedOriginalForReview()
        assertFalse(control.declineTimedOutReview())
        assertTrue(requireNotNull(control.snapshot()).reviewing)
        control.retire()
        assertTrue(control.declineTimedOutReview())
        assertFalse(control.declineTimedOutReview())
    }

    @Test fun timeoutCanRetainOnlyAnAlreadyValidatedOriginalWithCurrentAuthority() = runBlocking {
        var allowed = true
        val control = scope(validate = { allowed })
        control.claim(owner.runId, true)
        control.request(requireNotNull(control.snapshot()), IntelligenceRunAction.THINK_DEEPER)
        assertFalse(control.declineTimedOutReview())
        control.boundary("Validated original", true, false, true, true)
        control.retainCompletedOriginalForReview()
        control.retire()
        assertTrue(control.declineTimedOutReview())
        assertFalse(control.declineTimedOutReview())
        val revoked = scope(validate = { allowed })
        revoked.claim(owner.runId, true)
        revoked.request(requireNotNull(revoked.snapshot()), IntelligenceRunAction.THINK_DEEPER)
        assertTrue(revoked.boundary("Validated original", true, false, true, true) is IntelligenceRunControlScope.Boundary.Finalize)
        revoked.retainCompletedOriginalForReview()
        revoked.retire()
        allowed = false
        assertFalse(revoked.declineTimedOutReview())
    }
}
