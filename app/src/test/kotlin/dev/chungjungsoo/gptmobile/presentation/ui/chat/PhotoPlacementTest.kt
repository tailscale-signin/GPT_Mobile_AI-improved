package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.photos.PhotoGroup
import dev.chungjungsoo.gptmobile.data.photos.PhotoHit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoPlacementTest {
    private fun row(title: String) = PhotoGroup(title, listOf(PhotoHit(title, page = "https://example.org/${title.hashCode()}", creator = "example.org", license = "", licenseUrl = "", provider = "Brave Images")))

    private fun place(text: String, vararg subjects: String, streaming: Boolean = false): PhotoLayout {
        val layout = PhotoPlacement.layout(text, subjects.map(::row), streaming)
        // Whatever happens to the photos, the reader, clipboard and speech keep the exact answer.
        assertEquals(text, layout.passages.joinToString("") { it.text })
        layout.passages.forEach { assertEquals(it.text, text.substring(it.start, it.start + it.text.length)) }
        assertEquals(subjects.toSet(), (layout.passages.flatMap { it.groups } + layout.rest).map { it.title }.toSet())
        return layout
    }

    private fun PhotoLayout.after(subject: String): String = passages.first { passage -> passage.groups.any { it.title == subject } }.text.trim().substringAfterLast("\n\n")

    @Test
    fun oneRowFollowsTheOpeningParagraph() {
        val answer = "# Paris\n\nParis is a low city of pale stone.\n\n**The skyline**\nHaussmann buildings dominate.\n\n- Seine\n- Louvre"
        val layout = place(answer, "Paris, France")
        assertEquals("Paris is a low city of pale stone.", layout.after("Paris, France"))
        assertEquals(2, layout.passages.size)
        assertTrue(layout.rest.isEmpty())
    }

    @Test
    fun publicFigurePortraitFollowsTheOpeningWithoutArtificialPhotoHeadings() {
        val answer = "Hulk Hogan died in July 2025.\n\nHis career included WrestleMania."
        val layout = place(answer, "Hulk Hogan portrait", "Hulk Hogan WrestleMania")
        assertEquals("Hulk Hogan died in July 2025.", layout.after("Hulk Hogan portrait"))
        assertEquals("His career included WrestleMania.", layout.after("Hulk Hogan WrestleMania"))
        assertTrue(layout.rest.isEmpty())
    }

    @Test
    fun onlyShortProseWithOnePortraitUsesCompactLead() {
        val intro = "Orion Example was a musician."
        val lead = place(intro, "Orion Example portrait").passages.single()
        assertTrue(PhotoPlacement.isCompactPortraitLead(lead))
        assertEquals(false, PhotoPlacement.isCompactPortraitLead(lead.copy(text = "Long context ".repeat(100))))
        assertEquals(false, PhotoPlacement.isCompactPortraitLead(lead.copy(text = "| Name | Date |")))
        assertEquals(false, PhotoPlacement.isCompactPortraitLead(lead.copy(start = 10)))
        assertEquals(false, PhotoPlacement.isCompactPortraitLead(place(intro, "Concert").passages.single()))
    }

    @Test
    fun eachRowGoesUnderItsOwnSection() {
        val answer = "Three places stand out: the Eiffel Tower, the Louvre and Montmartre.\n\n## The Eiffel Tower\n\nIron lattice.\n\n### 2. The Louvre\nGlass pyramid.\n\n**Montmartre**\n\nA hill with a basilica.\n\n## Tips\n\nGo early."
        val layout = place(answer, "Montmartre Paris", "Eiffel Tower Paris", "Louvre Paris")
        assertEquals("Iron lattice.", layout.after("Eiffel Tower Paris"))
        assertEquals("### 2. The Louvre\nGlass pyramid.", layout.after("Louvre Paris"))
        assertEquals("A hill with a basilica.", layout.after("Montmartre Paris"))
        assertTrue(layout.passages.filter { it.groups.isNotEmpty() }.all { it.named })
    }

    @Test
    fun accentsQualifiersAndSharedWordsDoNotConfuseRows() {
        val answer = "## Sao Miguel\n\nLakes.\n\n## Golden Gate Bridge\n\nRed.\n\n## Brooklyn Bridge\n\nStone."
        val layout = place(answer, "Brooklyn Bridge New York", "São Miguel", "Golden Gate Bridge")
        assertEquals("Stone.", layout.after("Brooklyn Bridge New York"))
        assertEquals("Lakes.", layout.after("São Miguel"))
        assertEquals("Red.", layout.after("Golden Gate Bridge"))
    }

    @Test
    fun proseWithoutHeadingsUsesTheParagraphAboutTheSubject() {
        val layout = place("Both are worth it.\n\nRome has the Colosseum.\n\nOslo has the fjord.", "Oslo", "Rome")
        assertEquals("Rome has the Colosseum.", layout.after("Rome"))
        assertEquals("Oslo has the fjord.", layout.after("Oslo"))
        assertEquals(listOf("Lima"), place("Rome is old.\n\nOslo is new.", "Rome", "Lima").rest.map { it.title })
    }

    @Test
    fun listsTablesAndCodeAreNeverCutApart() {
        val list = "Top picks:\n\n1. **Rome** – ruins\n\n2. **Oslo** – fjords\n\n   Bring a coat.\n\n3. **Lima** – food\n\nEnjoy!"
        val picks = place(list, "Rome", "Oslo")
        assertEquals(1, picks.passages.count { it.groups.isNotEmpty() })
        assertTrue(picks.passages.first { it.groups.isNotEmpty() }.text.trimEnd().endsWith("food"))
        val fenced = "Intro about cities.\n\n```\nRome\n\nOslo\n```\n\nDone."
        assertEquals(1, place(fenced, "Rome", "Oslo").passages.count { "```" in it.text })
        val table = "| City | Known for |\n|---|---|\n| Rome | ruins |\n\nAfter."
        assertTrue(place(table, "Rome").passages.first().text.trimEnd().endsWith("| Rome | ruins |"))
    }

    @Test
    fun aGrowingAnswerNeverMovesARowThatIsAlreadyPlaced() {
        val answer = "Two cities, Rome and Oslo, compared.\n\n## Rome\n\nAncient ruins and warm evenings.\n\n## Oslo\n\nFjords and museums.\n\n## Verdict\n\nRome in spring, Oslo in summer."
        val fixed = mutableMapOf<String, Int>()
        for (length in 1..answer.length) {
            val layout = place(answer.take(length), "Oslo", "Rome", streaming = true)
            for (passage in layout.passages) {
                for (group in passage.groups) {
                    val end = passage.start + passage.text.length
                    assertEquals(group.title, fixed.getOrPut(group.title) { end }, end)
                }
            }
        }
        val done = place(answer, "Oslo", "Rome")
        assertEquals("Ancient ruins and warm evenings.", done.after("Rome"))
        assertEquals("Fjords and museums.", done.after("Oslo"))
        assertEquals(fixed, done.passages.flatMap { passage -> passage.groups.map { it.title to passage.start + passage.text.length } }.toMap())
    }

    @Test
    fun singlePhotoFollowsItsOwnLaterSectionAndUnmatchedPhotoStaysSeparate() {
        val answer = "The report compares several cities.\n\n## Oslo\n\nThe fjord is a defining feature.\n\n## Rome\n\nAncient ruins."
        val fixed = mutableSetOf<Int>()
        for (length in 1..answer.length) {
            val layout = place(answer.take(length), "Oslo", streaming = true)
            layout.passages.filter { it.groups.isNotEmpty() }.forEach { fixed += it.start + it.text.length }
        }
        val done = place(answer, "Oslo")
        val passage = done.passages.first { it.groups.isNotEmpty() }
        assertEquals("The fjord is a defining feature.", done.after("Oslo"))
        assertEquals(setOf(passage.start + passage.text.length), fixed)
        assertTrue(place(answer, "Paris").passages.all { it.groups.isEmpty() })
        assertEquals(listOf("Paris"), place(answer, "Paris").rest.map { it.title })
    }

    @Test
    fun aSingleRowStaysBelowTheGrowingIntroduction() {
        val answer = "Paris is pale stone.\n\nThe Seine crosses it."
        for (length in 1..answer.length) {
            val layout = place(answer.take(length), "Paris", streaming = true)
            val placed = layout.passages.firstOrNull { it.groups.isNotEmpty() }
            if (placed == null) assertEquals(1, layout.rest.size) else assertEquals("Paris is pale stone.", placed.text.trim())
        }
        assertEquals(1, place("", "Paris").rest.size)
    }
}
