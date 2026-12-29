package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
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

    @Test fun toolbarPrefersAboveAndFlipsAtWindowEdge() {
        fun position(y: Int) = HighlightMenuPosition(0, 30, false, handleGap = 12, edge = 8)
            .calculatePosition(IntRect(0, y, 320, y + 30), IntSize(320, 640), LayoutDirection.Ltr, IntSize(280, 60))
        assertEquals(128, position(200).y)
        assertEquals(52, position(10).y)
    }

    private val first = ResponseMark("prose", 0, 5)
    private val second = ResponseMark("code", 9, 12, opacity = 84)
    private val blue = first.copy(start = 6, end = 12, color = 0xFF64B5F6.toInt(), label = "Blue")
    private val original = listOf(first, blue, second)

    private fun field(key: String, text: String) =
        HighlightField(HighlightSelection(key, "old-$key", text, 0, text.length), prose = true)

    @Test fun aPlatformWordSpanningAnEmojiStopsAtTheWholeSymbolOnEitherSide() {
        for (emoji in listOf("👩‍💻", "👩🏻‍🚀", "💝", "🇨🇦", "1️⃣", "↔️", "‼️", "〰️")) {
            val text = "go" + emoji + "up"
            val field = field("body", text)
            val all = TextRange(0, text.length)
            val right = 2 + emoji.length
            for (index in text.indices) {
                val expected = when {
                    index < 2 -> TextRange(0, 2)
                    index < right -> TextRange(2, right)
                    else -> TextRange(right, text.length)
                }
                assertEquals("$emoji at UTF-16 offset $index", expected, field.wordRange(index, all, text.length))
            }
            assertNull(field.wordRange(2, all, 3))
        }
        val prose = field("body", "can't")
        assertEquals(TextRange(0, 5), prose.wordRange(1, TextRange(0, 5), 5))
    }

    @Test fun draggingBackOverTheFirstWordShrinksBeforeReversingAndKeepsWholeWords() {
        val field = field("one", "One  two\nthree")
        fun drag(to: TextRange) = highlightStroke(listOf(field), field, TextRange(5, 8), field, to, true).selection(field)
        assertEquals(TextRange(5, 14), drag(TextRange(9, 14)))
        assertEquals(TextRange(5, 8), drag(TextRange(9)))
        assertEquals(TextRange(5, 8), drag(TextRange(6)))
        assertEquals(TextRange(8, 5), drag(TextRange(3)))
        assertEquals(TextRange(8, 0), drag(TextRange(0, 3)))
    }

    @Test fun repeatedExtensionCanGrowEitherEndWithoutLosingTheMiddle() {
        val body = field("text", "One two three four five.")
        val initial = HighlightStroke(mapOf(body to body.page.copy(start = 8, end = 13)), body, false, false)
        fun HighlightStroke.grow(start: Int, end: Int) =
            checkNotNull(copy(extending = true).extendTo(null, body, TextRange(start, end)))
        val back = initial.grow(4, 7)
        assertEquals(TextRange(13, 4), back.selection(body))
        val both = back.grow(19, 23)
        assertEquals(TextRange(4, 23), both.selection(body))
        assertFalse(both.extending)
        assertEquals(both, both.grow(8, 13))
        assertNull(both.extendTo(null, body, TextRange(0, 3)))
        assertNull(both.copy(extending = true).extendTo(null, field("other", "One"), TextRange(0, 3)))
    }

    @Test fun extendRejectsAnUnplacedAnchorEvenWhenItIsStillRegistered() {
        val body = field("text", "One two")
        val viewport = HighlightViewport()
        viewport.fields.add(body)
        val stroke = HighlightStroke(mapOf(body to body.page.copy(end = 3)), body, false, false, extending = true)
        assertNull(stroke.extendTo(viewport, body, TextRange(4, 7)))
        assertEquals(TextRange(0, 3), stroke.selection(body))
    }

    @Test fun paletteLeavesTheMovingEndOfATallSelectionClearInBothDirections() {
        fun position(reversed: Boolean) = HighlightMenuPosition(-10, 620, reversed, handleGap = 32, edge = 8)
            .calculatePosition(IntRect(0, 0, 320, 640), IntSize(320, 640), LayoutDirection.Ltr, IntSize(300, 140))
        assertEquals(8, position(reversed = false).y)
        assertEquals(492, position(reversed = true).y)
    }

    @Test fun reverseParagraphStrokePreviewsInReadingOrderAndSavesAndErasesOnlySelectedText() {
        val top = field("top", "Skip. Here!")
        val middle = field("middle", "Full paragraph.")
        val bottom = field("bottom", "End here. Skip.")
        val stroke = highlightStroke(listOf(top, middle, bottom), bottom, TextRange(4, 8), top, TextRange(6, 10), false)
        assertEquals(TextRange(11, 6), stroke.selection(top))
        assertEquals(TextRange(8, 0), stroke.selection(bottom))
        val before = listOf(ResponseMark("top", 0, 11), ResponseMark("bottom", 0, 15), second)
        val state = ResponseHighlights(false).apply { marks = before }
        val selection = stroke.ranges.values.toList()
        state.create(selection)
        val request = checkNotNull(state.sheet)
        assertEquals("Here!\nFull paragraph.\nEnd here", request.entries.single().text)
        val expected = listOf(second, ResponseMark("top", 0, 6), ResponseMark("bottom", 8, 15))
        val painted = request.saved(listOf(blue))
        assertEquals(
            (expected + listOf(blue.copy(page = "top", end = 11), blue.copy(page = "middle", start = 0, end = 15), blue.copy(page = "bottom", start = 0, end = 8))).toSet(),
            painted.toSet()
        )
        assertEquals(expected.toSet(), selection.replacePassage(painted, null).toSet())
    }

    @Test fun expandingTheSelectionKeepsInternalBreaksAndStopsAtTheLastTouchedSentence() {
        val text = "Before.  Exactly 3.5!\n\nNext 💝 sentence?  After."
        val page = field("body", text).page
        val start = text.indexOf("Exactly")
        val end = text.indexOf('?') + 1
        assertEquals(page.copy(start = start, end = end), page.copy(start = start + 3, end = text.indexOf("💝") + 2).sentences())
        assertEquals(page.copy(start = start, end = end), page.copy(start = start, end = end).sentences())
        assertEquals(page.copy(start = text.indexOf("After")), page.copy(start = text.length - 1).sentences())
    }

    @Test fun reopeningMatchingParagraphsKeepsCustomInkAndChangesOnlyTheRequestedOpacity() {
        val top = field("top", "Orange").page
        val bottom = field("bottom", "Spring").page
        val ranges = listOf(top, bottom)
        val mint = ResponseMark("top", 0, 6, 0xFF138C78.toInt(), "Mint", 83)
        val next = mint.copy(page = "bottom")
        val before = listOf(second, next, mint)
        val state = ResponseHighlights(false).apply { marks = before }
        state.create(ranges)
        val request = checkNotNull(state.sheet)
        val draft = request.entries.single().mark
        assertEquals(mint, draft)
        assertEquals(before, request.saved(listOf(draft)))
        val changed = request.saved(listOf(draft.copy(opacity = 52)))
        assertEquals(setOf(second, mint.copy(opacity = 52), next.copy(opacity = 52)), changed.toSet())
        assertEquals(3, changed.size)
        assertNull(ranges.sharedInk(listOf(mint)))
        assertNull(ranges.sharedInk(listOf(mint, next.copy(end = 4))))
        assertNull(ranges.sharedInk(listOf(mint, next.copy(color = blue.color))))
        assertNull(ranges.sharedInk(listOf(mint, next.copy(label = "Sea"))))
        assertNull(ranges.sharedInk(listOf(mint, next.copy(opacity = 52))))
    }

    @Test fun adjustingPartOfASavedHighlightStartsWithItsInkAndAvoidsUnnecessarySplits() {
        val mint = first.copy(page = "older", color = 0xFF138C78.toInt(), label = "Mint", opacity = 83, block = 3)
        val other = first.copy(block = 4)
        val state = ResponseHighlights(false)
        state.marks = listOf(other, mint)
        val range = HighlightSelection("prose", "legacy", "Hello world", 1, 4, block = 3, previousKey = "older")
        state.create(listOf(range))
        val request = checkNotNull(state.sheet)
        val draft = request.entries.single().mark
        assertEquals(mint.copy(page = "prose", start = 1, end = 4), draft)
        assertEquals(state.marks, request.saved(listOf(draft)))
        assertEquals(
            listOf(other, mint.copy(page = "prose", end = 1), mint.copy(page = "prose", start = 4), draft.copy(opacity = 55)),
            request.saved(listOf(draft.copy(opacity = 55)))
        )
        state.create(listOf(range.copy(end = 8)))
        assertEquals(first.copy(start = 1, end = 8, block = 3), checkNotNull(state.sheet).entries.single().mark)
    }

    @Test fun groupEditsFollowOriginalRgbDespiteOpacityAndCanBeRevertedBeforeSaving() {
        val editor = HighlightDraft(original, 0)
        editor.colour(0xFF8EE8DD.toInt(), "Mint")
        editor.opacity(70)
        assertEquals(original.drop(1), editor.result().drop(1))
        editor.group = true
        assertEquals(listOf(first, second), editor.targets)
        assertEquals(listOf(70, blue.opacity, 70), editor.result().map { it.opacity })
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
        val editor = HighlightRequest(listOf(provisional), original, 0, false, listOf(range))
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
