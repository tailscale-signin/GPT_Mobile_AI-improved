package dev.chungjungsoo.gptmobile.data.workspace

import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistStoryTest {
    private val day = LocalDate.of(2026, 12, 26)
    private val now = day.atTime(18, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private fun team(name: String) = requireNotNull(AssistSports.byName(name)).let { AssistFollow(it.id, it.name, now) }
    private val raptors = team("Toronto Raptors")
    private val leafs = team("Toronto Maple Leafs")
    private val topic = AssistFollow("topic", "hydrogen inhalation", now, pinned = true, team = false)
    private val homepage = AssistSource(
        "Official Toronto Maple Leafs Website Toronto Maple Leafs - NHL.com",
        "https://www.nhl.com/mapleleafs/",
        "The official National Hockey League website including news, rosters, stats, schedules, teams, and video."
    )
    private val section = AssistSource(
        "Toronto Raptors News, Rumors & Analysis - Sports Illustrated",
        "https://www.si.com/nba/raptors",
        "Follow the Toronto Raptors with the latest news, live game updates, roster moves, full schedule, stats, standings, and player information."
    )
    private val sales = AssistSource(
        "Hydrogen Inhalation: Benefits, the Latest Research, and Five Ways to ...",
        "https://hydroheal.com/blog/hydrogen-inhalation",
        "What does the 2026 research say about hydrogen inhalation? The benefits, the safety facts, inhalation vs. water, and five ways to explore it."
    )

    @Test fun rejectsTeamHubsAndCommercialEvergreenPagesEvenWhenTheyRankFirst() {
        for ((follow, source) in listOf(leafs to homepage, raptors to section, topic to sales)) {
            assertNull(source.title, AssistFeedRules.story(follow, listOf(source), now))
        }
    }

    @Test fun requiresTheActualTopicAndAnUnambiguousTeam() {
        val mismatch = AssistSource("Denver study reports new results for inhalation therapy", "https://example.org/news/article", "The team published a study on inhalation therapy.")
        assertNull(AssistFeedRules.story(topic, listOf(mismatch), now))
        val giants = AssistSource("San Francisco Giants sign a pitcher", "https://www.mlb.com/news/pitcher", "The Giants announced the signing on Friday.")
        assertNull(AssistFeedRules.story(team("New York Giants"), listOf(giants), now))
    }

    private val practice = AssistSource(
        "Raptors rookie returns to practice after ankle injury - NBA.com",
        "https://www.nba.com/raptors/news/practice?utm_source=team",
        "Read more. The Raptors rookie returned for a full session on Friday. The Raptors rookie returned for a full session on Friday.",
        day.toString()
    )

    @Test fun comparesTheFullSearchPageBeforeApplyingTheBriefingLimit() {
        val payload = Json.parseToJsonElement(
            """{"results":[
                {"title":"${section.title}","url":"${section.url}","snippet":"${section.summary}"},
                {"title":"Raptors odds","url":"https://example.com/bets","snippet":"Best bets and betting odds for the Raptors tonight."},
                {"title":"Find deals","url":"https://example.com/merch","snippet":"Shop now for Toronto Raptors shirts."},
                {"title":"${practice.title}","url":"https://nba.com.evil.example/post","snippet":"${practice.summary}","publishedDate":"$day"},
                {"title":"${practice.title}","url":"${practice.url}","snippet":"${practice.summary}","publishedDate":"$day"},
                {"title":"Bad link","url":"https://user@nba.com/news/test","snippet":"Raptors sign a guard."},
                {"title":"Too long","url":"https://nba.com/${"a".repeat(1050)}","snippet":"Raptors sign a guard."}
            ]}"""
        ).jsonObject
        val all = AssistBriefing.candidates(payload)
        assertEquals(5, all.size)
        assertEquals(3, AssistBriefing.sources(payload, emptyList()).size)
        for (results in listOf(all, all.reversed())) {
            val story = requireNotNull(AssistFeedRules.story(raptors, results, now))
            assertEquals(practice.url, story.url)
            assertEquals("Raptors rookie returns to practice after ankle injury", story.title)
            assertEquals("The Raptors rookie returned for a full session on Friday.", story.detail)
            assertEquals("www.nba.com", story.source)
            assertEquals(day.toString(), story.publishedDate)
            assertTrue(story.prepareForDelivery("profile").chatBriefing().contains(practice.url))
        }
    }

    @Test fun honoursPublicationDatesAndNeverUsesAnEventMentionAsTheDate() {
        fun pick(item: AssistSource) = AssistFeedRules.story(raptors, listOf(item), now)
        for (invalid in listOf("2026-12-24", "2026-12-27", "2026-02-30", "bad date", "+999999999-12-31")) {
            assertNull(invalid, pick(practice.copy(publishedDate = invalid)))
        }
        val yesterday = day.minusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val dated = requireNotNull(pick(practice.copy(publishedDate = "", summary = "Dec 25, 2026 · ${practice.summary}")))
        assertEquals(yesterday, dated.at)
        assertEquals(yesterday + 2 * ASSIST_DAY, dated.expires)
        assertFalse(dated.detail.contains("Dec 25"))
        val undated = practice.copy(publishedDate = "", summary = "Toronto announced a return after a game on Dec 1, 2025.")
        assertEquals("", pick(undated)?.publishedDate)
        assertNull(pick(undated.copy(url = "https://www.nba.com/2025/11/30/raptors-return")))
        val timestamp = java.time.Instant.ofEpochMilli(now - 90_000L).toString()
        assertEquals(now - 90_000L, pick(practice.copy(publishedDate = timestamp))?.at)
    }

    @Test fun searchProviderMailDatesRespectOffsetsAndRejectImpossibleOrStaleReports() {
        fun story(date: String) = AssistFeedRules.story(raptors, listOf(practice.copy(publishedDate = date)), now)
        fun date(time: Long) = java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME.format(
            java.time.Instant.ofEpochMilli(time).atOffset(java.time.ZoneOffset.ofHours(-5))
        )
        val recent = now - 3_600_000L
        assertEquals(recent, story(date(recent))?.at)
        assertNull(story(date(now + 3_600_000L)))
        assertNull(story(date(now - 2 * ASSIST_DAY)))
        assertNull(story("31 Feb 2026 13:00:00 GMT"))
        assertNull(story("3 hours ago"))
    }

    @Test fun primaryProjectAnnouncementOutranksAnEqualAgeRepost() {
        val blender = topic.copy(name = "Blender")
        val release = AssistSource(
            "Blender releases new geometry tools",
            "https://www.blender.org/news/geometry-tools",
            "The release introduces three tools for mesh editing.",
            day.toString()
        )
        val repost = release.copy(url = "https://blender.org.example/repost")
        assertEquals(release.url, AssistFeedRules.story(blender, listOf(repost, release), now)?.url)
    }

    @Test fun healthTopicsNeedCurrentResearchFromAnIdentifiableSource() {
        val trial = AssistSource(
            "Researchers report results from a hydrogen inhalation trial",
            "https://pubmed.ncbi.nlm.nih.gov/12345/",
            "The study compared two groups and the authors called for further research.",
            day.minusDays(4).toString()
        )
        assertEquals(trial.title, AssistFeedRules.story(topic, listOf(sales, trial), now)?.title)
        assertNull(AssistFeedRules.story(topic, listOf(trial.copy(url = "https://nih.gov.shop.example/12345")), now))
        assertNull(AssistFeedRules.story(topic, listOf(trial.copy(publishedDate = "")), now))
        assertNull(AssistFeedRules.story(topic, listOf(trial.copy(publishedDate = day.minusDays(8).toString())), now))
    }

    @Test fun headlineReplayIsSuppressedAcrossMirrorsAndRestart() {
        val first = requireNotNull(AssistFeedRules.story(raptors, listOf(practice), now))
        val updated = AssistStories.remember(raptors, first)
        val restarted = Json.decodeFromString<AssistFollow>(Json.encodeToString(AssistFollow.serializer(), updated))
        val mirror = practice.copy(title = first.title + " - ESPN", url = "https://espn.com/nba/story/123")
        assertNull(AssistFeedRules.story(restarted, listOf(mirror), now))
        val fresh = practice.copy(title = "Raptors announce a new signing", url = "https://www.nba.com/news/raptors-signing")
        val second = requireNotNull(AssistFeedRules.story(restarted, listOf(fresh), now))
        assertEquals(second, AssistFeedRules.story(restarted, listOf(practice, fresh), now))
        assertNull(AssistFeedRules.story(restarted, listOf(practice, fresh.copy(publishedDate = day.minusDays(1).toString())), now))
        assertEquals(now, second.checkedAt)
        assertNull(AssistFeedRules.story(AssistStories.remember(restarted, second), listOf(practice), now))
        assertEquals(raptors.finals, updated.finals)
    }

    @Test fun rotatingSearchPagesCannotReplaceACurrentStoryWithAnOlderOrUndatedOne() {
        val source = practice.copy(publishedDate = java.time.Instant.ofEpochMilli(now - 5000).toString())
        val prior = requireNotNull(AssistStories.select(raptors, listOf(source), now))
        val saved = AssistStories.remember(raptors, prior)
        val other = practice.copy(title = "Raptors announce new coaching staff", url = "https://www.nba.com/raptors/news/staff")
        val older = other.copy(publishedDate = day.minusDays(1).toString())
        assertNull(AssistStories.select(saved, listOf(older), now, prior))
        assertNull(AssistStories.select(saved, listOf(other.copy(publishedDate = "")), now, prior))
        val latest = other.copy(publishedDate = java.time.Instant.ofEpochMilli(now - 1000).toString())
        assertEquals(latest.url, AssistStories.select(saved, listOf(older, latest), now, prior)?.url)
    }

    @Test fun primarySourceWithGenericTitleNeedsAConcreteNewLead() {
        val source = AssistSource("Raptors team news", "https://www.nba.com/team", "The Raptors returned to practice on Friday.")
        val initial = requireNotNull(AssistFeedRules.story(raptors, listOf(source), now))
        assertEquals(source.summary, initial.title)
        assertTrue(initial.detail.isEmpty())
        val updated = AssistStories.remember(raptors, initial)
        val later = source.copy(summary = "The Raptors signed a guard on Saturday.")
        assertEquals(later.summary, AssistFeedRules.story(updated, listOf(later), now)?.title)
        assertNull(AssistFeedRules.story(raptors, listOf(source.copy(summary = "Here are the Toronto Raptors resources.")), now))
        assertNull(
            AssistFeedRules.story(
                raptors,
                listOf(source.copy(title = "Toronto Raptors Scores, Stats and Highlights - ESPN", url = "https://espn.com/nba/team/_/name/tor/toronto-raptors")),
                now
            )
        )
    }

    @Test fun cachedHubsAndDuplicateCoverageDisappearWithoutLosingScores() {
        val item = requireNotNull(AssistFeedRules.story(raptors, listOf(practice), now))
        val score = item.copy(id = "final", kind = "score", title = "Toronto 4–2 Montreal", news = homepage.title, newsUrl = homepage.url, followId = leafs.id)
        val duplicate = item.copy(id = "other", kind = "topic", followId = "nba", url = "https://example.org/reprint")
        val feed = AssistFeedState(
            follows = listOf(raptors, leafs, topic.copy(id = "nba", name = "NBA")),
            highlights = listOf(
                item,
                score,
                duplicate,
                item.copy(id = "bad", title = section.title, detail = section.summary, url = section.url),
                item.copy(id = "bad2", title = sales.title, detail = sales.summary, url = sales.url, kind = "topic")
            )
        )
        val visible = feed.visible(now, dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot())
        assertEquals(listOf(item, score.copy(news = "", newsUrl = "")), visible.highlights)
        assertEquals(feed.follows, visible.follows)
        assertEquals(visible, visible.visible(now, dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot()))
    }

    @Test fun queriesAreLimitedToTheApprovedLabelsAndPublicTeamIdentity() {
        val learned = topic.copy(name = "large language models", sourceChat = 5, sourceMessage = 12, pinned = false)
        assertEquals("large language models latest news", AssistStories.query(learned, null, now))
        assertEquals("hydrogen inhalation latest clinical research results", AssistStories.query(topic, null, now))
        val team = AssistSports.find(raptors.id)
        assertEquals("\"Toronto Raptors\" NBA latest updates after:2026-12-24", AssistStories.query(raptors.copy(name = "Private chat"), team, now))
        val release = AssistSource(
            "New LLMs released with smaller memory requirements",
            "https://example.org/news/new-llms",
            "The authors published the new results this week.",
            day.toString()
        )
        assertEquals(release.title, AssistFeedRules.story(learned, listOf(release), now)?.title)
        assertNull(AssistFeedRules.story(learned, listOf(release.copy(title = "New models released at the fashion show")), now))
    }
}
