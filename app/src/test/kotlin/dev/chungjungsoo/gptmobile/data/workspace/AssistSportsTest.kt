package dev.chungjungsoo.gptmobile.data.workspace

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeout
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistSportsTest {
    private val team = requireNotNull(AssistSports.byName("Toronto Maple Leafs"))
    private val start = Instant.parse("2026-02-01T01:30:00Z").toEpochMilli()
    private val now = Instant.parse("2026-02-02T09:00:00Z").toEpochMilli()

    @Test fun onlyClearSingleTeamRequestsCreateAutomaticFollows() {
        for (query in listOf("Leafs", "When do the Leafs play next?", "Maple Leafs score", "Did the Leafs win?", "Leafs game tonight", "Any Toronto Maple Leafs news?")) {
            assertEquals(query, team, AssistSports.detect(query))
        }
        assertEquals(team, AssistSports.find(team.id))
        assertEquals("Toronto Raptors", AssistSports.detect("What's new with the Raptors?")?.name)
        assertEquals("Toronto Blue Jays", AssistSports.detect("Who did the Jays play?")?.name)
        assertEquals("Toronto FC", AssistSports.detect("Toronto FC results")?.name)
        assertEquals("Benfica", AssistSports.detect("Quando joga o Benfica?")?.name)
        assertEquals("Montreal Canadiens", AssistSports.byName("MONTRÉAL CANADIENS")?.name)
        assertEquals("Portugal national football team", AssistSports.byName("Seleção Portuguesa")?.name)
        assertNull(AssistSports.byName("Giants"))
        for (query in listOf(
            "Giants score", "Leafs and Raptors news", "Leafs vs Boston", "Leafs painted on a poster",
            "Don't follow the Leafs", "No more Raptors news", "Forget the Jays schedule", "Arsenal location",
            "I was reading \"Leafs news\"", "Source\nLeafs win", "Translate Leafs news", "https://example.org/leafs/news",
            "I saw ‘Leafs news’", "Write a Leafs highlights script", "I won tickets wearing a Raptors jersey", "MyLeafs scores", "Barcelona news", "never show Blue Jays results", "What's new with the Leafs?".repeat(15)
        )) {
            assertNull(query, AssistSports.detect(query))
        }
    }

    private fun event(
        id: String = "404",
        date: String = "2026-02-01T01:30Z",
        status: String = "STATUS_FINAL",
        state: String = "post",
        completed: Boolean = true,
        club: String = "Toronto Maple Leafs",
        opponent: String = "Montréal Canadiens",
        points: String = "\"4\""
    ) = """{"id":"$id","date":"$date","competitions":[{
            "status":{"type":{"state":"$state","completed":$completed,"name":"$status"}},
            "competitors":[{"team":{"displayName":"$opponent"},"score":"2"},{"team":{"displayName":"$club"},"score":$points}]
        }],"links":[{"href":"https://untrusted.example/"}]}"""

    private fun body(vararg events: String) = """{"events":[${events.joinToString()}]}"""

    @Test fun onlyFinishedUniqueGamesWithinFollowWindowAreEligibleInTimeOrder() {
        val results = AssistSports.parse(
            team,
            start,
            now,
            body(
                event("505", date = "2026-02-02T01:30Z"), event(), event(), event("401", date = "2026-01-31T18:00Z"),
                event("402", date = "2026-02-03T06:00Z"), event("403", club = "Ottawa Senators"),
                event("406", status = "STATUS_POSTPONED"), event("407", state = "in"),
                event("408", completed = false), event("409", status = "STATUS_CANCELED"),
                event("410", date = "unknown"), event("411", opponent = "Toronto Maple Leafs"),
                event("412", opponent = "A <script>"), event("413", points = "null"), event("../bad"),
                event("415", points = "-5"), event("416", points = "2.1"), event("417", points = "true"),
                event("418"), event("418", points = "5")
            )
        )
        assertEquals(listOf("404", "505"), results.map { it.id })
        assertEquals("Toronto Maple Leafs 4 – 2 Montréal Canadiens", results.first().title)
        assertEquals("https://www.espn.com/nhl/game/_/gameId/404", results.first().url)
        assertEquals(start, results.first().at)
        val corrected = AssistSports.parse(team, start, now, body(event(points = "5"))).single()
        assertEquals(results.first().id, corrected.id)
        assertTrue(corrected.title.contains("5 – 2"))
    }

    @Test fun soccerScheduleCanUseNestedScoresAndRejectsTheWrongNationalSide() {
        val portugal = requireNotNull(AssistSports.byName("Portugal soccer"))
        val results = AssistSports.parse(
            portugal,
            start,
            now,
            body(
                event("123", status = "STATUS_FULL_TIME", club = "Portugal", opponent = "Canada", points = """{"value":3.0}"""),
                event("456", status = "STATUS_FULL_TIME", club = "Spain", opponent = "Canada", points = "3")
            )
        )
        assertEquals("Portugal 3 – 2 Canada", results.single().title)
        assertEquals("https://www.espn.com/soccer/match/_/gameId/123", results.single().url)
    }

    @Test fun onlyFixedLeagueAndDateParametersLeaveTheDevice() = runTest {
        val http = HttpClient(
            MockEngine { request ->
                assertEquals("https://site.api.espn.com/apis/site/v2/sports/hockey/nhl/scoreboard?dates=20260131-20260202&limit=150", request.url.toString())
                assertNull(request.headers[HttpHeaders.Authorization])
                respond(body(event()), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            }
        ) { install(HttpTimeout) }
        try {
            val detected = requireNotNull(AssistSports.detect("Leafs scores for my family"))
            assertEquals(start, AssistSports.fetch(detected, start, now, http).single().at)
            val unregistered = detected.copy(name = "Fake club")
            assertTrue(runCatching { AssistSports.fetch(unregistered, start, now, http) }.exceptionOrNull() is IllegalArgumentException)
        } finally {
            http.close()
        }
    }

    @Test fun failuresDoNotMasqueradeAsAnEmptyScoreboardAndCancellationPropagates() = runTest {
        for (variant in 0..3) {
            val http = HttpClient(
                MockEngine {
                    when (variant) {
                        0 -> respond("{}", HttpStatusCode.ServiceUnavailable)
                        1 -> respond("{}", HttpStatusCode.OK)
                        2 -> respond(body(event()), HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, "8000000"))
                        else -> throw CancellationException("cancel score refresh")
                    }
                }
            ) { install(HttpTimeout) }
            try {
                val failure = runCatching { AssistSports.fetch(team, start, now, http) }.exceptionOrNull()
                if (variant == 3) assertTrue(failure is CancellationException) else assertTrue(failure is IllegalStateException)
            } finally {
                http.close()
            }
        }
    }
}
