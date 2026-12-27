package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import dev.chungjungsoo.gptmobile.data.conversation.ResponseHighlightStore
import dev.chungjungsoo.gptmobile.data.conversation.ResponseMark
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HighlightEditingTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun retainedCombinedSourceCannotReadOrEraseFinalAnswerOrAnotherProfile() {
        val key = sharedHighlightPageKey("prose:0:0", "Hello")
        val mark = ResponseMark(key, 0, 5)
        fun source(profile: String, attempt: String) =
            ResponseHighlightStore.forResponse(files.root, 9, retainedHighlightIdentity(39, "final:1", profile, attempt))
        val final = ResponseHighlightStore.forResponse(files.root, 9, "39:lead:final:1:-1:", "final:1")
        val lead = source("lead", "reply:1")
        final.save(emptyList(), listOf(mark))
        assertTrue(lead.load().isEmpty())
        lead.save(emptyList(), listOf(mark))
        assertTrue(source("lead:reply", "1").load().isEmpty())
        assertTrue(source("lead", "reply:2").load().isEmpty())
        source("lead", "reply:1").save(listOf(mark), emptyList())
        assertEquals(listOf(mark), final.load())
    }

    private val first = ResponseMark("prose", 0, 5)
    private val second = ResponseMark("code", 9, 12, opacity = 84)
    private val blue = first.copy(start = 6, end = 12, color = 0xFF64B5F6.toInt(), label = "Blue")
    private val original = listOf(first, blue, second)

    @Test fun adjustingPartOfASavedHighlightStartsWithItsInkAndAvoidsUnnecessarySplits() {
        val mint = first.copy(page = "older", color = 0xFF138C78.toInt(), label = "Mint", opacity = 83, block = 3)
        val other = first.copy(block = 4)
        val state = ResponseHighlights(false)
        state.marks = listOf(other, mint)
        val range = HighlightSelection("prose", "legacy", "Hello world", 1, 4, block = 3, previousKey = "older")
        state.create(range)
        val request = checkNotNull(state.sheet)
        val draft = request.entries.single().mark
        assertEquals(mint.copy(page = "prose", start = 1, end = 4), draft)
        assertEquals(state.marks, request.saved(listOf(draft)))
        assertEquals(
            listOf(other, mint.copy(page = "prose", end = 1), mint.copy(page = "prose", start = 4), draft.copy(opacity = 55)),
            request.saved(listOf(draft.copy(opacity = 55)))
        )
        state.create(range.copy(end = 8))
        assertEquals(first.copy(start = 1, end = 8, block = 3), checkNotNull(state.sheet).entries.single().mark)
    }

    @Test fun groupEditsFollowOriginalRgbDespiteOpacityAndCanBeRevertedBeforeSaving() {
        val editor = HighlightDraft(original, 0)
        editor.colour(0xFF8EE8DD.toInt(), "Mint")
        editor.opacity(70)
        assertEquals(original.drop(1), editor.result().drop(1))
        editor.group = true
        assertEquals(listOf(first, second), editor.targets)
        assertEquals(listOf(70, 48, 70), editor.result().map { it.opacity })
        editor.group = false
        assertEquals(second, editor.result().last())
        editor.group = true
        editor.moveTo(-1)
        assertEquals("Mint", editor.mark.label)
        assertEquals(84, original.last().opacity)
        editor.moveTo(1)
        assertEquals(blue, editor.mark)
        assertEquals(original.map { it.page to it.start }, editor.result().map { it.page to it.start })
    }

    @Test fun selectionReplacesOnlyItsOwnRangeAndKeepsUnrenderedPages() {
        val range = HighlightSelection("prose", "legacy", "Hello world!", 1, 4)
        val provisional = HighlightEntry(first.copy(start = 1, end = 4), "ell")
        val editor = HighlightRequest(listOf(provisional), original, 0, false, range)
        val custom = provisional.mark.copy(color = 0xFF8EE8DD.toInt(), opacity = 68, label = "Mint")
        val result = editor.saved(listOf(custom))
        assertTrue(result.containsAll(listOf(first.copy(end = 1), first.copy(start = 4), blue, second, custom)))
        val edit = HighlightRequest(listOf(HighlightEntry(first, "Hello")), original, 0, false)
        assertEquals(original.drop(1), edit.saved(listOf(first.copy(opacity = 27))).drop(1))
    }

    @Test fun bulkEditsIncludeUnloadedSectionsAndRepeatedBlocksStaySeparate() {
        val left = first.copy(block = 1)
        val right = first.copy(block = 4)
        val state = ResponseHighlights(false)
        state.marks = listOf(left, right)
        state.pages.add(HighlightPage("Hello", listOf(left)))
        state.open(left)
        val request = checkNotNull(state.sheet)
        val draft = HighlightDraft(request.entries.map { it.mark }, request.index)
        draft.group = true
        draft.opacity(73)
        assertEquals(listOf(left.copy(opacity = 73), right.copy(opacity = 73)), request.saved(draft.result()))
        assertEquals(listOf(left, right), draft.targets)
        val selection = HighlightSelection("prose", "legacy", "Hello", 0, 5, block = 1)
        assertEquals(listOf(right), selection.replace(state.marks, null))
    }

    @Test fun erasingByOriginalColourPersistsOtherEditsInFileOrderAndCanBeUndone() {
        val page = sharedHighlightPageKey("body", "One Two Three Four")
        val one = ResponseMark(page, 0, 3)
        val two = one.copy(start = 4, end = 7)
        val three = blue.copy(page = page, start = 8, end = 13)
        val four = blue.copy(page = page, start = 14, end = 18)
        val before = listOf(four, two, three, one)
        val store = ResponseHighlightStore.forResponse(files.root, 5, "answer")
        store.save(emptyList(), before)
        val entries = listOf(one, three, two).map { HighlightEntry(it, "passage") }
        val request = HighlightRequest(entries, before, 1, false)
        val draft = HighlightDraft(entries.map { it.mark }, 1)
        draft.colour(one.color, one.label)
        draft.opacity(72)
        draft.moveTo(0)
        draft.group = true
        val next = request.saved(draft.result(), draft.targets)
        store.save(before, next)
        val reopened = ResponseHighlightStore.forResponse(files.root, 5, "answer")
        assertEquals(listOf(four, three.copy(color = one.color, label = one.label, opacity = 72)), reopened.load())
        reopened.save(next, before)
        assertEquals(before, store.load())
    }

    @Test fun aLaterJumpKeepsItsSectionAndDeadlineWhenTheFirstRequestIsCancelled() = runTest {
        val state = ResponseHighlights(false)
        val firstTarget = first.copy(block = 1)
        val nextTarget = blue.copy(block = 4)
        val old = async { state.jump(listOf(firstTarget, first.copy(block = 2))) }
        delay(1_000)
        assertEquals(1, state.requestedBlock)
        val current = async { state.jump(listOf(nextTarget)) }
        // The first jump would have advanced to section 2 and then cleared the second request.
        delay(4_100)
        assertTrue(old.isCancelled)
        assertTrue(current.isActive)
        assertEquals(4, state.requestedBlock)
        assertEquals(listOf(nextTarget), state.requestedMarks)
        assertFalse(current.await())
        assertNull(state.requestedBlock)
        assertTrue(state.requestedMarks.isEmpty())
    }

    @Test fun editingOrOpeningTheListCancelsOnlyThisReplysPendingJump() = runTest {
        val state = ResponseHighlights(false).apply { marks = original }
        val other = ResponseHighlights(false)
        val independent = async { other.jump(listOf(second)) }
        val opening = async { state.jump(listOf(first)) }
        delay(1)
        state.editing = true
        opening.join()
        assertTrue(opening.isCancelled)
        assertTrue(state.requestedMarks.isEmpty())
        state.editing = false
        val pending = async { state.jump(listOf(blue)) }
        delay(1)
        state.open(showList = true)
        pending.join()
        assertTrue(pending.isCancelled)
        assertTrue(checkNotNull(state.sheet).list)
        assertTrue(state.requestedMarks.isEmpty())
        assertTrue(independent.isActive)
        assertEquals(listOf(second), other.requestedMarks)
        independent.cancel()
        independent.join()
        assertTrue(other.requestedMarks.isEmpty())
    }

    @Test fun delayedSheetCallbacksCannotConsumeANewerRequest() {
        val state = ResponseHighlights(false).apply { marks = original }
        state.open(first, showList = true)
        val previous = checkNotNull(state.sheet)
        state.open(blue)
        val current = checkNotNull(state.sheet)
        assertFalse(state.dismiss(previous))
        assertTrue(state.sheet === current)
        assertTrue(state.dismiss(current))
        assertNull(state.sheet)
        assertFalse(state.dismiss(current))
    }

    @Test fun jumpingToAColourChecksLaterSectionsBeforeTheOverallDeadline() = runTest {
        val state = ResponseHighlights(false)
        val passages = List(6) { first.copy(block = it) }
        val jump = async { state.jump(passages) }
        // No layout for the earlier marks. The last block must still get a
        // chance to mount and the reader must release its request on timeout.
        delay(4_100)
        assertEquals(passages.last().block, state.requestedBlock)
        assertFalse(jump.await())
        assertTrue(state.requestedMarks.isEmpty())
        assertNull(state.requestedBlock)
    }

    @Test fun inkKeepsContrastOnLightAndDarkSurfacesAtAllStrengths() {
        for (base in listOf(Color.White, Color(0xFF040A0E))) {
            for (ink in listOf(0xFFFFD600, 0xFF66BB6A, 0xFFF48FB1, 0xFF64B5F6, 0xFFB29AFF, 0xFF112233)) {
                for (opacity in 15..100) {
                    val fill = highlightFill(first.copy(color = ink.toInt(), opacity = opacity), base)
                    val a = fill.luminance() + .05f
                    val b = highlightInk(fill).luminance() + .05f
                    assertTrue(maxOf(a, b) / minOf(a, b) >= 4.5f)
                }
            }
        }
    }

    @Test fun replacingOlderSharedInkDoesNotEraseASeparateTextPart() {
        val page = "prose:0:0"
        val text = "Same sentence"
        val old = first.copy(page = sharedHighlightPageKey(page, text))
        val separate = old.copy(page = textPartPageKey(0, page, text))
        val target = textPartPageKey(1, page, text)
        val selection = HighlightSelection(target, "legacy", text, 0, 5, previousKey = old.page)
        val revised = old.copy(page = target, color = blue.color, label = blue.label)
        assertEquals(listOf(separate, revised), selection.replace(listOf(old, separate), revised))
        assertEquals(listOf(separate), selection.replace(listOf(old, separate), null))
    }
}
