package dev.chungjungsoo.gptmobile.data.photos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoLinksTest {
    @Test
    fun picturesAreNamedByTheirDescriptionThenByTheirFile() {
        val answer = """
            Here they are:
            ![Eiffel Tower at night](https://images.example/a/Tour_Eiffel_night.jpg)
            ![Image 2](<https://images.example/b/Mont_Saint-Michel_2020.jpg> "title")
            ![](https://images.example/c/Lavender%20field.png)
        """.trimIndent()
        assertTrue(PhotoLinks.containsImage(answer))
        assertEquals(listOf("Eiffel Tower at night", "Mont Saint-Michel 2020", "Lavender field"), PhotoLinks.subjects(answer))
    }

    @Test
    fun galleryLinksNameTheSubjectTheyOffer() {
        val answer = "- [Photos of Lisbon on Unsplash](https://photos.example/lisbon)\n- [Porto photo gallery](https://photos.example/porto)\n- [Opening hours](https://museum.example/hours)"
        assertFalse(PhotoLinks.containsImage(answer))
        assertEquals(listOf("Lisbon", "Porto"), PhotoLinks.subjects(answer))
    }

    @Test
    fun codeOrdinaryLinksAndPrivateNamesAreNeverSubjects() {
        for (answer in listOf(
            "Use `![alt](https://images.example/a.jpg)` in Markdown.",
            "```markdown\n![Eiffel Tower](https://images.example/a.jpg)\n```",
            "Read [the museum guide](https://museum.example/guide).",
            "![photo](https://images.example/12345.jpg)",
            "![joe@example.com](https://images.example/1.jpg)",
            "No links here."
        )) {
            assertEquals(answer, emptyList<String>(), PhotoLinks.subjects(answer))
        }
    }

    @Test
    fun repeatedPicturesAreAskedForOnce() {
        val answer = (1..9).joinToString("\n") { "![Place ${if (it % 2 == 0) "Lisbon" else "lisbon"} view](https://images.example/$it.jpg)" }
        assertEquals(1, PhotoLinks.subjects(answer).size)
        val many = ('a'..'k').joinToString("\n") { "![Castle ${it.toString().repeat(4)}](https://images.example/$it.jpg)" }
        assertEquals(6, PhotoLinks.subjects(many).size)
    }
}
