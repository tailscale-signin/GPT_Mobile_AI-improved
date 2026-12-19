package dev.chungjungsoo.gptmobile.presentation.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerGeometryTest {
    private fun geometry(
        progress: Float,
        width: Int = 360,
        lineHeight: Int = 24,
        textHeight: Int = lineHeight,
        compactLeading: Int = 64
    ): ComposerGeometry = composerGeometry(
        width = width,
        progress = progress,
        lineHeight = lineHeight,
        expandedTextHeight = textHeight,
        controlsHeight = 48,
        inset = 16,
        compactLeading = compactLeading,
        compactTrailing = 64,
        textTop = 12,
        textGap = 8
    )

    @Test fun deselectionKeepsOneLineAndReservesBothInlineActionSlots() {
        val expected = ComposerGeometry(height = 48, editorLeft = 64, editorWidth = 232, editorTop = 12, editorHeight = 24, controlsTop = 0)
        assertEquals(expected, geometry(0f))
        // Collapsing a long unsent draft changes its viewport, not the control positions.
        assertEquals(expected, geometry(0f, textHeight = 240))
        assertEquals(64, 360 - expected.editorLeft - expected.editorWidth)
        assertEquals(expected.editorTop + expected.editorHeight / 2, expected.controlsTop + 24)
    }

    @Test fun focusedEmptyAndSingleLineTextKeepAnExpandedControlRow() {
        val selected = geometry(1f)
        assertEquals(92, selected.height)
        assertEquals(16, selected.editorLeft)
        assertEquals(328, selected.editorWidth)
        assertEquals(12, selected.editorTop)
        assertEquals(24, selected.editorHeight)
        assertEquals(44, selected.controlsTop)
        assertEquals(selected.editorTop + selected.editorHeight + 8, selected.controlsTop)
        assertEquals(selected.height, selected.controlsTop + 48)
        assertTrue(selected.height > geometry(0f).height)
    }

    @Test fun multipleTextRowsGrowOnlyTheTextAreaAboveTheSameActions() {
        val one = geometry(1f)
        val many = geometry(1f, textHeight = 120)
        assertEquals(one.editorLeft, many.editorLeft)
        assertEquals(one.editorWidth, many.editorWidth)
        assertEquals(one.editorTop, many.editorTop)
        assertEquals(96, many.height - one.height)
        assertEquals(96, many.controlsTop - one.controlsTop)
        assertEquals(many.editorTop + many.editorHeight + 8, many.controlsTop)
        assertEquals(many.height, many.controlsTop + 48)
    }

    @Test fun sharedActionsStaySynchronizedWithTheOneSecondTransformation() {
        assertEquals(1_000, COMPOSER_TRANSFORM_MILLIS)
        val frames = (0..10).map { geometry(it / 10f, textHeight = 120) }
        frames.forEach { frame ->
            // Plus and Send/Stop are placed in this same row, retaining one shared Y.
            assertEquals(frame.height, frame.controlsTop + 48)
        }
        frames.zipWithNext().forEach { (before, after) ->
            assertTrue(after.height > before.height)
            assertTrue(after.controlsTop > before.controlsTop)
            assertTrue(after.editorHeight >= before.editorHeight)
            assertTrue(after.editorLeft <= before.editorLeft)
            assertTrue(after.editorWidth >= before.editorWidth)
        }
        val half = geometry(0.5f, textHeight = 120)
        assertTrue(half.controlsTop in (frames.first().controlsTop + 1) until frames.last().controlsTop)
    }

    @Test fun narrowScreensAndLargeFontsKeepContentInsideTheComposer() {
        for (width in listOf(192, 240, 360, 840)) {
            for (lineHeight in listOf(24, 40, 64, 96)) {
                for (step in 0..10) {
                    val frame = geometry(step / 10f, width, lineHeight, textHeight = lineHeight * 3)
                    assertTrue(frame.editorWidth > 0)
                    assertTrue(frame.editorHeight >= lineHeight)
                    assertTrue(frame.editorLeft >= 0)
                    assertTrue(frame.editorLeft + frame.editorWidth <= width)
                    assertTrue(frame.editorTop >= 0)
                    assertTrue(frame.editorTop + frame.editorHeight <= frame.height)
                    assertTrue(frame.controlsTop >= 0)
                    assertTrue(frame.controlsTop + 48 <= frame.height)
                }
                val compact = geometry(0f, width, lineHeight)
                assertEquals(compact.editorTop + lineHeight / 2, compact.controlsTop + 24)
                val expanded = geometry(1f, width, lineHeight)
                assertEquals(expanded.editorTop + expanded.editorHeight + 8, expanded.controlsTop)
            }
        }
    }

    @Test fun absentAttachmentActionDoesNotLeaveAnUnusedInlineSlot() {
        val compact = geometry(0f, compactLeading = 16)
        assertEquals(16, compact.editorLeft)
        assertEquals(280, compact.editorWidth)
        assertEquals(64, 360 - compact.editorLeft - compact.editorWidth)
        assertEquals(geometry(1f), geometry(1f, compactLeading = 16))
    }

    @Test fun textNeverIntersectsEitherActionSlotDuringExpansionOrCollapse() {
        for (width in listOf(144, 192, 360, 840)) {
            for (lineHeight in listOf(16, 23, 40, 65, 96)) {
                for (lines in listOf(1, 3, 10)) {
                    for (leading in listOf(16, 64)) {
                        for (step in 0..1_000) {
                            val frame = geometry(step / 1_000f, width, lineHeight, textHeight = lineHeight * lines, compactLeading = leading)
                            val verticalOverlap = frame.editorTop < frame.controlsTop + 48 &&
                                frame.editorTop + frame.editorHeight > frame.controlsTop
                            val leftSlotOverlap = frame.editorLeft < leading
                            val rightSlotOverlap = frame.editorLeft + frame.editorWidth > width - 64
                            assertTrue(
                                "Text intersects an action: width=$width, line=$lineHeight, rows=$lines, leading=$leading, progress=$step, frame=$frame",
                                !verticalOverlap || !leftSlotOverlap && !rightSlotOverlap
                            )
                        }
                    }
                }
            }
        }
    }

    @Test fun interruptedOrOutOfRangeAnimationProgressKeepsValidEndpoints() {
        assertEquals(geometry(0f, textHeight = 120), geometry(-0.2f, textHeight = 120))
        assertEquals(geometry(1f, textHeight = 120), geometry(1.2f, textHeight = 120))
        val expanding = (0..10).map { geometry(it / 10f, textHeight = 120) }
        val collapsing = (10 downTo 0).map { geometry(it / 10f, textHeight = 120) }
        assertEquals(expanding, collapsing.reversed())
    }
}
