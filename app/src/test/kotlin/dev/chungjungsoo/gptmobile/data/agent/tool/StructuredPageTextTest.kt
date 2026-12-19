package dev.chungjungsoo.gptmobile.data.agent.tool

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StructuredPageTextTest {
    @Test fun visibleTableHeadersAndUnitsStayInOrderWithoutNavigationOrScripts() {
        val text = requireNotNull(
            StructuredPageText.extract(
                """<nav>Ignore</nav><main><h2>Trial</h2><table><tr><th>Dose</th><th>Outcome</th></tr>
                <tr><td>2 mg</td><td>19%</td></tr></table><script>Ignore</script><span hidden>Ignore</span></main>"""
            )
        )
        assertTrue(text.contains("Trial"))
        assertTrue(text.contains("Dose | Outcome"))
        assertTrue(text.contains("2 mg | 19%"))
        assertFalse(text.contains("Ignore"))
    }

    @Test fun repliesStaySeparateAndListsKeepEachStep() {
        val text = requireNotNull(StructuredPageText.extract("<article>Initial report</article><article>Correction<ul><li>Stop</li><li>Review</li></ul></article>"))
        assertTrue(text.contains("Initial report"))
        assertTrue(text.contains("Correction"))
        assertTrue(text.contains("• Stop"))
        assertTrue(text.contains("• Review"))
    }

    @Test fun unstructuredOrOversizedMarkupUsesTheExistingFallback() {
        assertNull(StructuredPageText.extract("<div>Plain text</div>"))
        assertNull(StructuredPageText.extract("<article>" + "x".repeat(256 * 1024) + "</article>"))
    }
}
