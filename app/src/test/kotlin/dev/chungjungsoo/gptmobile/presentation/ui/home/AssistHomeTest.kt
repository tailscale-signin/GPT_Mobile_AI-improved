package dev.chungjungsoo.gptmobile.presentation.ui.home

import dev.chungjungsoo.gptmobile.data.workspace.AssistFeedState
import dev.chungjungsoo.gptmobile.data.workspace.AssistFollow
import dev.chungjungsoo.gptmobile.data.workspace.AssistHighlight
import dev.chungjungsoo.gptmobile.data.workspace.AssistInterest
import dev.chungjungsoo.gptmobile.data.workspace.AssistItem
import dev.chungjungsoo.gptmobile.data.workspace.AssistPreferences
import dev.chungjungsoo.gptmobile.data.workspace.AssistTask
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistHomeTest {
    private val zone = ZoneId.of("America/Toronto")
    private val now = LocalDate.of(2026, 7, 1).atStartOfDay(zone)
    private val epoch = now.toInstant().toEpochMilli()
    private val team = AssistFollow("nhl:tor", "Toronto", 1)
    private val result = AssistHighlight(
        id = "result",
        kind = "score",
        title = "Toronto win",
        detail = "4–2",
        source = "Favourite comeback",
        url = "https://example.com/score",
        at = epoch - 60_000,
        expires = epoch + 1,
        why = "Following Toronto",
        followId = team.id,
        news = "Champions at last",
        newsUrl = "https://example.com/win"
    )

    @Test fun changesAtTheLocalHourEvenWithoutANameOrLocation() {
        val p = AssistPreferences()
        fun greeting(hour: Int) = AssistCalendar.greeting(p, now.withHour(hour).toLocalDateTime())
        assertEquals("Good evening", greeting(4))
        assertEquals("Good morning", greeting(5))
        assertEquals("Good morning", greeting(11))
        assertEquals("Good afternoon", greeting(12))
        assertEquals("Good afternoon", greeting(16))
        assertEquals("Good evening", greeting(17))
        assertEquals("Good evening", greeting(23))
    }

    @Test fun optedInGreetingUsesSelectedRegionAndIndividualMute() {
        val p = AssistPreferences(name = "Melo", holidays = true, regional = true, region = "CA")
        val july = now.withHour(7).toLocalDateTime()
        assertEquals("Happy Canada Day, Melo", AssistCalendar.greeting(p, july))
        assertEquals("Good morning, Melo", AssistCalendar.greeting(p.copy(mutedDates = listOf("07-01")), july))
        assertEquals("Good morning, Melo", AssistCalendar.greeting(p.copy(region = "PT"), july))
        assertEquals("Good morning, Melo", AssistCalendar.greeting(p.copy(region = "XX"), july))
        assertEquals("Happy Portugal Day, Melo", AssistCalendar.greeting(p.copy(region = "PT"), LocalDateTime.parse("2026-06-10T16:10")))
        assertEquals("Merry Christmas, Melo", AssistCalendar.greeting(p, LocalDateTime.parse("2026-12-25T20:01")))
        assertEquals("Happy New Year, Melo", AssistCalendar.greeting(p, LocalDateTime.parse("2027-01-01T01:02")))
        assertEquals("Good evening, Melo", AssistCalendar.greeting(p.copy(holidays = false), LocalDateTime.parse("2026-12-25T20:01")))
    }

    @Test fun calendarHonoursDismissalAndLocalMidnightAcrossYearBoundary() {
        val today = LocalDate.parse("2026-12-25")
        val p = AssistPreferences(holidays = true)
        val next = requireNotNull(AssistCalendar.next(p, today, zone, listOf("calendar:2026-12-25")))
        assertEquals("calendar:2027-01-01", next.id)
        assertEquals(LocalDate.parse("2027-01-02").atStartOfDay(zone).toInstant().toEpochMilli(), next.expires)
        assertNull(AssistCalendar.next(p.copy(holidays = false), today, zone, emptyList()))
        assertNull(AssistCalendar.next(p.copy(mutedDates = listOf("01-01")), today, zone, listOf("calendar:2026-12-25")))
        assertNull(AssistCalendar.next(p, now.toLocalDate(), zone, emptyList()))
    }

    @Test fun hiddenScoreHasNoVisibleOrSpokenSpoilersAndRevealIsPerCard() {
        for (kind in listOf("news", "score")) {
            val card = AssistHomeCard(result.copy(kind = kind), team)
            val hidden = card.display(true)
            assertEquals("Toronto", hidden.title)
            assertTrue(hidden.url.isEmpty() && hidden.news.isEmpty() && hidden.newsUrl.isEmpty())
            assertFalse(hidden.source.contains("comeback"))
            assertFalse(hidden.detail.contains("4"))
            assertEquals(result.title, card.display(false).title)
            assertEquals(hidden, card.display(true))
        }
    }

    @Test fun headlinesKeepTheirPublicationDayAndLabelUnknownDatesAsChecks() {
        val checked = now.withHour(23).withMinute(35)
        val day = now.toLocalDate()
        for (kind in listOf("news", "topic")) {
            val item = result.copy(
                kind = kind,
                source = "www.example.org",
                at = checked.toInstant().toEpochMilli(),
                publishedDate = day.toString()
            )
            val label = "example.org · " + day.format(DateTimeFormatter.ofPattern("MMM d"))
            assertEquals(label, assistSourceLabel(item, checked))
            assertEquals(label, assistSourceLabel(item, checked.withZoneSameInstant(ZoneId.of("Asia/Tokyo"))))
            val undated = item.copy(publishedDate = "")
            assertEquals("example.org · Checked 23:35", assistSourceLabel(undated, checked))
            assertEquals("example.org · Checked " + day.format(DateTimeFormatter.ofPattern("MMM d")), assistSourceLabel(undated, checked.plusDays(1)))
            assertEquals("example.org · Checked 23:35", assistSourceLabel(item.copy(publishedDate = "2026-02-31"), checked))
        }
        assertEquals("ESPN · 23:35", assistSourceLabel(result.copy(source = "ESPN", at = checked.toInstant().toEpochMilli()), checked))
    }

    @Test fun removeExpiredPausedOrStaleItemsAndCollapseStoriesPerTeam() {
        val state = AssistFeedState(
            follows = listOf(team),
            highlights = listOf(
                result.copy(id = "prior", kind = "news", at = epoch - 100_000),
                result,
                result.copy(id = "stale", expires = epoch),
                result.copy(id = "orphan", followId = "gone")
            )
        )
        assertEquals(listOf(result), assistHomeCards(state, emptyList(), now).map { it.item })
        assertTrue(assistHomeCards(state, emptyList(), now.plusSeconds(1)).isEmpty())
        assertTrue(assistHomeCards(state.copy(follows = listOf(team.copy(paused = true))), emptyList(), now).isEmpty())
        assertTrue(assistHomeCards(state.copy(dismissed = listOf("prior", result.id)), emptyList(), now).isEmpty())
        assertTrue(assistHomeCards(state.copy(preferences = AssistPreferences(showHighlights = false)), emptyList(), now).isEmpty())
    }

    @Test fun manualRemindersStayAccessibleAndOnlyOneOfferFitsTheShelf() {
        val item = AssistItem("reminder", AssistTask("profile", epoch, chat = 42, unread = true), "Review notes")
        val state = AssistFeedState(
            preferences = AssistPreferences(nearby = true, deals = true),
            follows = listOf(team),
            highlights = listOf(result) + (1..6).map { result.copy(kind = if (it < 4) "deal" else "opening", id = "local$it", followId = "") }
        )
        val all = assistHomeCards(state, listOf(item, item.copy(task = item.task.copy(unread = false))), now)
        assertEquals(8, all.size)
        val shelf = assistShelfCards(all)
        assertEquals(4, shelf.size)
        assertEquals(item, shelf.first().reminder)
        assertEquals("score", shelf[1].item.kind)
        assertEquals(1, shelf.count { it.item.kind == "deal" })
        val optedOut = state.copy(preferences = state.preferences.copy(nearby = false))
        assertEquals(listOf(result), assistHomeCards(optedOut, emptyList(), now).map { it.item })
    }

    @Test fun catchUpKeepsDeliveryOrderAcrossReorderingAndDropsReplacementsAndRemovedItems() {
        val score = AssistHomeCard(result.copy(deliveryId = "score", previousTitle = "The team lost", previousDetail = "1–0", previousUrl = result.url), team)
        val local = AssistHomeCard(result.copy(id = "store", kind = "opening", deliveryId = "nearby", followId = ""))
        val old = AssistHomeCard(result.copy(id = "old", kind = "topic", deliveryId = "old", savedOnly = true))
        val reminder = AssistItem("reminder", AssistTask("profile", epoch, chat = 42, unread = true), "Review notes")
        val action = AssistHomeCard(result.copy(kind = "reminder", deliveryId = "task"), reminder = reminder)
        val project = AssistHomeCard(result.copy(deliveryId = "project"), project = dev.chungjungsoo.gptmobile.data.workspace.AssistProject(result, 42))
        val cards = listOf(action, score, project, local, old, local)
        val keys = assistCatchUp(cards, emptyList())
        assertEquals(listOf("score", "nearby"), keys)
        assertEquals(listOf(score, local), assistReadingList(keys, cards.reversed()))
        val replacement = score.copy(item = score.item.copy(deliveryId = "replacement"))
        assertEquals(listOf(local), assistReadingList(keys, listOf(replacement, local)))
        assertTrue(assistReadingList(keys, listOf(replacement)).isEmpty())
        assertEquals(listOf("score"), assistCatchUp(cards, listOf("nearby")))
        assertTrue(assistCatchUp(cards, keys).isEmpty())
        val hidden = score.display(true)
        assertTrue(hidden.previousTitle.isEmpty() && hidden.previousDetail.isEmpty() && hidden.previousUrl.isEmpty())
    }

    @Test fun aSavedCopyCannotCrowdOutTheCurrentReportOrReturnOnItsOwn() {
        val current = result.copy(kind = "topic", deliveryId = "current")
        val older = current.copy(id = "earlier", deliveryId = "saved", savedOnly = true)
        val state = AssistFeedState(follows = listOf(team), highlights = listOf(older, current), bookmarks = listOf("saved"))
        assertEquals(current, assistHomeCards(state, emptyList(), now).single().item)
        assertTrue(assistHomeCards(state.copy(dismissed = listOf(current.id)), emptyList(), now).isEmpty())
    }

    @Test fun bubbleUsesLatestUnreadDeliveryAndNeverExposesSpoilers() {
        val update = result.copy(deliveryId = "delivery", briefing = "Toronto wins")
        val card = AssistHomeCard(update, team)
        val prefs = AssistPreferences(hideScores = true)
        val older = AssistHomeCard(result.copy(deliveryId = "prior", at = update.at - 1), team)
        assertEquals(card, assistBubble(listOf(older, card), prefs, emptyList()))
        assertEquals(older, assistBubble(listOf(older, card), prefs, listOf("delivery")))
        assertNull(assistBubble(listOf(card), prefs.copy(showBubbles = false), emptyList()))
        assertNull(assistBubble(listOf(card), prefs.copy(showHighlights = false), emptyList()))
        assertNull(assistBubble(listOf(AssistHomeCard(result)), prefs, emptyList()))
        assertTrue(card.display(prefs.hideScores).briefing.isEmpty())
    }

    @Test fun bubbleAndCardsAgreeOnExplicitInterestsAndShowMore() {
        val boosted = team.copy(id = "boost", name = "Basketball", boosted = true)
        val other = team.copy(id = "second", name = "Blender")
        val a = result.copy(id = "a", followId = boosted.id, deliveryId = "one", at = epoch - 10)
        val b = result.copy(id = "b", followId = other.id, deliveryId = "two", at = epoch - 5)
        val state = AssistFeedState(preferences = AssistPreferences(learning = true), follows = listOf(boosted, other), highlights = listOf(a, b))
        for (preferred in listOf("", other.name)) {
            val cards = assistHomeCards(state.copy(preferredInterest = preferred), emptyList(), now)
            val expected = if (preferred.isBlank()) a else b
            assertEquals(expected, cards.first().item)
            assertEquals(expected, assistBubble(cards, state.preferences, emptyList(), epoch, preferred)?.item)
        }
    }

    @Test fun repeatedVoiceTopicsRiseAboveNewerStoriesButNeverAboveReminders() {
        val followed = team.copy(started = epoch - 5000, interest = listOf(AssistInterest(epoch - 2000, 8, 3), AssistInterest(epoch - 1000, 8, 4)))
        val other = team.copy(id = "other", started = epoch - 5000, interest = listOf(AssistInterest(epoch - 500, 9, 1)))
        val recent = result.copy(kind = "news", id = "new", followId = other.id, at = epoch - 400, deliveryId = "new")
        val priority = result.copy(kind = "news", id = "earlier", at = epoch - 500, deliveryId = "earlier")
        val state = AssistFeedState(
            preferences = AssistPreferences(learning = true),
            follows = listOf(other, followed),
            highlights = listOf(recent, priority)
        )
        val cards = assistHomeCards(state, emptyList(), now)
        assertEquals(priority, cards.first().item)
        assertEquals(priority, assistBubble(cards, state.preferences, emptyList(), epoch)?.item)
        assertEquals(recent, assistBubble(cards, state.preferences, listOf(priority.deliveryKey), epoch)?.item)
        val reminder = AssistItem("task", AssistTask("profile", epoch - 3000, chat = 42, unread = true), "Check the oven")
        val combined = assistHomeCards(state, listOf(reminder), now)
        assertEquals(reminder, combined.first().reminder)
        assertEquals(reminder, assistBubble(combined, state.preferences, emptyList(), epoch)?.reminder)
    }
}
