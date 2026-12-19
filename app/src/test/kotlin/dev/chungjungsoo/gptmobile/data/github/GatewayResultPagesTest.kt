package dev.chungjungsoo.gptmobile.data.github

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class GatewayResultPagesTest {
    private val pages = GatewayResultPages()
    private val key = pages.key("account", "file?offset=0")
    private val tag = "\"ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad\""

    @Test fun reuseRequiresTheExactAccountPathSentTagAndFreshAcknowledgement() {
        assertEquals("abc", pages.resolve(key, null, 200, tag, "abc"))
        assertEquals(tag, pages.validator(key))
        assertEquals("abc", pages.resolve(key, tag, 304, tag, ""))
        for (other in listOf(pages.key("another", "file?offset=0"), pages.key("account", "file?offset=1"))) {
            assertNull(pages.validator(other))
            assertThrows(IllegalStateException::class.java) { pages.resolve(other, tag, 304, tag, "") }
        }
        assertNotEquals(pages.key("a", "bc"), pages.key("ab", "c"))
        assertThrows(IllegalStateException::class.java) { pages.resolve(key, null, 304, tag, "") }
        assertThrows(IllegalStateException::class.java) { pages.resolve(key, tag, 304, null, "") }
        assertThrows(IllegalStateException::class.java) { pages.resolve(key, tag, 304, tag, "wrong") }
    }

    @Test fun changedOrRevokedResultsInvalidateInflightOldReplies() {
        pages.resolve(key, null, 200, tag, "abc")
        val next = GatewayResultPages.entityTag("móvel")
        assertEquals("móvel", pages.resolve(key, tag, 200, next, "móvel"))
        assertThrows(IllegalStateException::class.java) { pages.resolve(key, tag, 304, tag, "") }
        assertEquals("móvel", pages.resolve(key, next, 304, next, ""))
        assertEquals("denied", pages.resolve(key, next, 403, next, "denied"))
        assertNull(pages.validator(key))
        assertThrows(IllegalStateException::class.java) { pages.resolve(key, next, 304, next, "") }
    }

    @Test fun legacyWeakMismatchedAndOversizedBodiesAreNeverReplayed() {
        val limited = GatewayResultPages(maxCharacters = 3)
        for (invalid in listOf(null, "W/$tag", GatewayResultPages.entityTag("other"))) {
            assertEquals("abc", limited.resolve(key, null, 200, invalid, "abc"))
            assertNull(limited.validator(key))
        }
        limited.resolve(key, null, 200, GatewayResultPages.entityTag("long"), "long")
        assertNull(limited.validator(key))
    }

    @Test fun boundedPageSetEvictsLeastRecentAndDoesNotExtendLifetimeOnRead() {
        var clock = 0L
        val limited = GatewayResultPages({ clock }, maxCharacters = 6, maxEntries = 2)
        limited.resolve("one", null, 200, tag, "abc")
        limited.resolve("two", null, 200, tag, "abc")
        assertEquals(tag, limited.validator("one"))
        limited.resolve("three", null, 200, tag, "abc")
        assertNull(limited.validator("two"))
        clock = 59_999
        assertEquals("abc", limited.resolve("one", tag, 304, tag, ""))
        clock++
        assertNull(limited.validator("one"))
        assertThrows(IllegalStateException::class.java) { limited.resolve("one", tag, 304, tag, "") }
        limited.resolve("small", null, 200, tag, "abc")
        limited.resolve("large", null, 200, GatewayResultPages.entityTag("long"), "long")
        assertNull(limited.validator("small"))
    }
}
