package dev.chungjungsoo.gptmobile.data.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One supplied card took 27 model calls across eight profiles, and two of the replies changed it. */
class SuppliedPreviewTest {
    private val card = "<div class=\"card\" style=\"border-radius:24px;background:linear-gradient(#7c4dff,#b388ff)\">\n\t<h2>✦ Ultra mode</h2>\n  <button onmouseover=\"this.style.scale=1.05\">Get started</button>\n</div>"

    @Test fun theSuppliedSourceIsShownExactly() {
        for (words in listOf("Render this HTML:", "Can you please render the following HTML?", "Show me a preview of this card", "Preview this html please", "Display this")) {
            assertEquals(words, "Here is your HTML, unchanged.\n\n```html\n$card\n```", SuppliedPreview.localAnswer("$words\n\n$card"))
            assertEquals(words, "Here is your HTML, unchanged.\n\n```html\n$card\n```", SuppliedPreview.localAnswer("$words\n\n```html\n$card\n```"))
        }
        assertTrue(SuppliedPreview.localAnswer("Render this\n<!DOCTYPE html>\n<html><body>Hi</body></html>").orEmpty().contains("```html\n<!DOCTYPE html>"))
        assertTrue(SuppliedPreview.localAnswer("Show this svg <svg viewBox=\"0 0 1 1\"><path d=\"M0 0\"/></svg>").orEmpty().startsWith("Here is your SVG, unchanged.\n\n```svg\n<svg"))
    }

    @Test fun sourceWithItsOwnFenceCannotCloseTheBlock() {
        val source = "<pre>```js\nx\n```</pre>"
        val answer = requireNotNull(SuppliedPreview.localAnswer("Render this HTML\n$source"))
        assertTrue(answer, answer.endsWith("````html\n$source\n````"))
    }

    @Test fun everyRequestThatNeedsWritingGoesToAModel() {
        for (words in listOf(
            "Render this HTML and make the button blue", "Create a menu like this", "Explain this HTML", "Review this card", "Why does this not render?",
            "Render this with a dark theme", "Fix this", "Do not render this", "Show me how this works", "Render this HTML in our repository", ""
        )) {
            assertNull(words, SuppliedPreview.localAnswer("$words\n$card"))
        }
        assertNull(SuppliedPreview.localAnswer("Render this HTML"))
        assertNull(SuppliedPreview.localAnswer("Render this HTML: 3 < 4 and 5 > 2"))
        assertNull(SuppliedPreview.localAnswer("Render this\n```html\n$card\n```\n```css\n.a{}\n```"))
        assertNull("Android layout markup has no HTML preview", SuppliedPreview.localAnswer("Show this\n<LinearLayout android:id=\"@+id/a\"></LinearLayout>"))
        assertNull("Cut-off source is not complete", SuppliedPreview.localAnswer("Render this\n```html\n<div><p>One\n```"))
        assertNotNull(SuppliedPreview.localAnswer("Hey, could you render this html for me please?\n$card"))
    }
}
