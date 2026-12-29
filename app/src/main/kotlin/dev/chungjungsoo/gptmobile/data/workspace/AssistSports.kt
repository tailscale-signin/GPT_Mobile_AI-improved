package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.readAvailable
import java.io.ByteArrayOutputStream
import java.text.Normalizer
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

internal data class AssistTeam(val id: String, val name: String, val league: String)

internal data class AssistFinal(val id: String, val title: String, val detail: String, val url: String, val at: Long)

/** No free-form text becomes a team identity, network path, query parameter or result link. */
internal object AssistSports {
    private const val MAX_BYTES = 3 * 1024 * 1024
    private val eastern = ZoneId.of("America/New_York")
    private val marks = Regex("\\p{M}+")
    private val gaps = Regex("[^a-z0-9]+")
    private val intent = Regex(
        "\\b(scores?|scored|schedules?|news|updates?|fixtures?|results?|standings|next game|next match|game today|game tonight|game yesterday|follow|playoffs?|highlights?|matchday|matchups?|box score|noticias|proximo jogo|resultado|joga|joue|matchs?|calendrier)\\b|" +
            "\\b(when|who|what|where|did|do|will|are|is|what time)\\b.*\\b(play|played|playing|win|won|lose|lost|beat|face|game|match)\\b|\\bwhat s new (with|for)\\b"
    )
    private val excluded = Regex(
        "\\b(no|not|never|stop|don t|dont|do not|avoid|hate|ignore|unfollow|mute|forget|disable|private|quote|quoted|translate|example|sample|summarize|pasted|fictional|imagine|draft|write|nao|pas|vs|versus|against)\\b"
    )
    private val singleQuote = Regex("""(?:^|\s)['‘].+['’](?:$|[.!?,\s])""")
    private val paths = mapOf(
        "NHL" to "hockey/nhl",
        "NBA" to "basketball/nba",
        "MLB" to "baseball/mlb",
        "NFL" to "football/nfl",
        "MLS" to "soccer/usa.1",
        "Primeira Liga" to "soccer/por.1",
        "Premier League" to "soccer/eng.1",
        "La Liga" to "soccer/esp.1",
        "Serie A" to "soccer/ita.1",
        "Bundesliga" to "soccer/ger.1",
        "Ligue 1" to "soccer/fra.1",
        "International soccer" to "soccer/all"
    )
    private val finished = setOf(
        "STATUS_FINAL", "STATUS_FULL_TIME", "STATUS_FINAL_OVERTIME", "STATUS_FINAL_SHOOTOUT",
        "STATUS_FINAL_OT", "STATUS_FINAL_SO", "STATUS_FINAL_AET", "STATUS_FINAL_PEN", "STATUS_END_OF_PENALTIES"
    )
    private val eventId = Regex("[1-9][0-9]{0,14}")
    private val displayName = Regex("[\\p{L}\\p{M}0-9 .&'’\\-]{1,70}")
    private val score = Regex("[0-9]{1,3}(?:\\.0+)?")

    private fun normalized(text: String) = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(marks, "").replace(gaps, " ").trim()

    // The first form is the public name. Omit shared nicknames such as Giants, Rangers and Kings.
    private val aliases: Map<String, AssistTeam> = buildMap {
        fun register(league: String, vararg teams: String) {
            require(league in paths)
            for (labels in teams) {
                val names = labels.split('|')
                val team = AssistTeam(normalized("$league ${names.first()}").replace(' ', '-'), names.first(), league)
                for (name in names) {
                    val alias = normalized(name)
                    require(put(alias, team) == null)
                }
            }
        }

        register(
            "NHL",
            "Toronto Maple Leafs|Maple Leafs|Leafs", "Montreal Canadiens|Canadiens|Habs", "Ottawa Senators|Sens",
            "Edmonton Oilers|Oilers", "Vancouver Canucks|Canucks", "Calgary Flames", "Winnipeg Jets",
            "Anaheim Ducks", "Boston Bruins|Bruins", "Buffalo Sabres|Sabres", "Carolina Hurricanes", "Chicago Blackhawks|Blackhawks",
            "Colorado Avalanche", "Columbus Blue Jackets|Blue Jackets", "Dallas Stars", "Detroit Red Wings|Red Wings",
            "Florida Panthers", "Los Angeles Kings|LA Kings", "Minnesota Wild", "Nashville Predators", "New Jersey Devils",
            "New York Islanders|Islanders", "New York Rangers|NY Rangers", "Philadelphia Flyers|Flyers", "Pittsburgh Penguins|Penguins",
            "San Jose Sharks", "Seattle Kraken", "St. Louis Blues", "Tampa Bay Lightning", "Utah Mammoth",
            "Vegas Golden Knights|Golden Knights", "Washington Capitals"
        )
        register(
            "NBA",
            "Toronto Raptors|Raptors", "Atlanta Hawks", "Boston Celtics|Celtics", "Brooklyn Nets", "Charlotte Hornets",
            "Chicago Bulls", "Cleveland Cavaliers|Cavs", "Dallas Mavericks|Mavs", "Denver Nuggets|Nuggets",
            "Detroit Pistons|Pistons", "Golden State Warriors|Warriors", "Houston Rockets", "Indiana Pacers|Pacers",
            "LA Clippers|Los Angeles Clippers|Clippers", "Los Angeles Lakers|LA Lakers|Lakers", "Memphis Grizzlies",
            "Miami Heat", "Milwaukee Bucks|Bucks", "Minnesota Timberwolves|Timberwolves", "New Orleans Pelicans",
            "New York Knicks|Knicks", "Oklahoma City Thunder|OKC Thunder", "Orlando Magic", "Philadelphia 76ers|76ers|Sixers",
            "Phoenix Suns", "Portland Trail Blazers|Trail Blazers", "Sacramento Kings", "San Antonio Spurs",
            "Utah Jazz", "Washington Wizards"
        )
        register(
            "MLB",
            "Toronto Blue Jays|Blue Jays|Jays", "Arizona Diamondbacks|Diamondbacks", "Athletics", "Atlanta Braves|Braves",
            "Baltimore Orioles|Orioles", "Boston Red Sox|Red Sox", "Chicago Cubs|Cubs", "Chicago White Sox|White Sox",
            "Cincinnati Reds", "Cleveland Guardians", "Colorado Rockies", "Detroit Tigers", "Houston Astros|Astros",
            "Kansas City Royals", "Los Angeles Angels|LA Angels", "Los Angeles Dodgers|LA Dodgers|Dodgers", "Miami Marlins",
            "Milwaukee Brewers|Brewers", "Minnesota Twins", "New York Mets|Mets", "New York Yankees|Yankees",
            "Philadelphia Phillies|Phillies", "Pittsburgh Pirates", "San Diego Padres|Padres", "San Francisco Giants|SF Giants",
            "Seattle Mariners|Mariners", "St. Louis Cardinals", "Tampa Bay Rays", "Texas Rangers", "Washington Nationals"
        )
        register(
            "NFL",
            "Arizona Cardinals", "Atlanta Falcons", "Baltimore Ravens", "Buffalo Bills", "Carolina Panthers",
            "Chicago Bears", "Cincinnati Bengals|Bengals", "Cleveland Browns", "Dallas Cowboys|Cowboys", "Denver Broncos",
            "Detroit Lions", "Green Bay Packers|Packers", "Houston Texans", "Indianapolis Colts", "Jacksonville Jaguars",
            "Kansas City Chiefs|Chiefs", "Las Vegas Raiders|Raiders", "Los Angeles Chargers|LA Chargers", "Los Angeles Rams|LA Rams",
            "Miami Dolphins", "Minnesota Vikings", "New England Patriots|Patriots", "New Orleans Saints", "New York Giants|NY Giants",
            "New York Jets|NY Jets", "Philadelphia Eagles", "Pittsburgh Steelers|Steelers", "San Francisco 49ers|49ers",
            "Seattle Seahawks|Seahawks", "Tampa Bay Buccaneers", "Tennessee Titans", "Washington Commanders"
        )
        register("MLS", "Toronto FC", "CF Montreal|Montreal Impact", "Vancouver Whitecaps|Vancouver Whitecaps FC", "Inter Miami CF|Inter Miami", "LA Galaxy", "Los Angeles FC|LAFC")
        register("Primeira Liga", "Benfica|SL Benfica", "FC Porto", "Sporting CP|Sporting Lisbon|Sporting Clube de Portugal", "Braga|SC Braga", "Santa Clara|CD Santa Clara")
        register("Premier League", "Manchester United|Man United|Man Utd", "Manchester City|Man City", "Liverpool|Liverpool FC", "Arsenal|Arsenal FC", "Chelsea|Chelsea FC", "Tottenham Hotspur|Tottenham", "Newcastle United", "Aston Villa")
        register("La Liga", "Real Madrid", "Barcelona|FC Barcelona|Barça", "Atlético Madrid|Atlético de Madrid")
        register("Serie A", "Juventus", "AC Milan", "Internazionale|Inter Milan")
        register("Bundesliga", "Bayern Munich|Bayern München", "Borussia Dortmund")
        register("Ligue 1", "Paris Saint-Germain|PSG")
        register("International soccer", "Portugal national football team|Portugal national soccer team|Portugal football|Portugal soccer|Seleção portuguesa")
    }
    private val teams = aliases.values.associateBy(AssistTeam::id)
    private val ambiguous = setOf("athletics", "braga", "santa clara", "liverpool", "arsenal", "chelsea", "tottenham", "barcelona")
    private val sportContext = Regex("\\b(football|soccer|futebol|fc|cf|cd|sc|baseball|mlb|liga|premier league|fixtures?|matches|match|joga|game|playing|play|played)\\b")

    fun find(id: String): AssistTeam? = teams[id]

    fun byName(name: String): AssistTeam? = if (name.length <= 96) aliases[normalized(name)] else null

    /** Use the same vetted aliases as follows, without interpreting a headline as a user request. */
    fun mentions(team: AssistTeam, text: String): Boolean {
        val words = " ${normalized(text)} "
        return aliases.any { (alias, owner) ->
            owner == team && " $alias " in words && (alias !in ambiguous || sportContext.containsMatchIn(words))
        }
    }

    /** Only examine short, direct questions or a standalone, unambiguous named-team search. */
    fun detect(query: String): AssistTeam? {
        if (query.length !in 2..200 || query.any { it in "\n\r\t<>[]{}\u0060\"“”«»:/@" }) return null
        if (singleQuote.containsMatchIn(query)) return null
        val words = normalized(query)
        if (excluded.containsMatchIn(words)) return null
        val exact = aliases[words]
        if (exact != null && words !in ambiguous) return exact
        if (!intent.containsMatchIn(words)) return null
        val phrase = " $words "
        val context = sportContext.containsMatchIn(words)
        return aliases.asSequence()
            .filter { (alias, _) -> (context || alias !in ambiguous) && " $alias " in phrase }
            .map { it.value }.distinct().singleOrNull()
    }

    suspend fun finals(team: AssistTeam, since: Long, network: NetworkClient): List<AssistFinal> =
        fetch(team, since, System.currentTimeMillis(), network.searchClient())

    internal suspend fun fetch(team: AssistTeam, since: Long, now: Long, client: HttpClient): List<AssistFinal> {
        require(teams[team.id] == team)
        if (since !in 1..now) return emptyList()
        val path = paths.getValue(team.league)
        // Scoreboards operate on US Eastern calendar dates. Cap catch-up to a week after a long absence.
        val today = Instant.ofEpochMilli(now).atZone(eastern).toLocalDate()
        val first = Instant.ofEpochMilli(since).atZone(eastern).toLocalDate().coerceAtLeast(today.minusDays(6))
        val dates = first.format(DateTimeFormatter.BASIC_ISO_DATE) + "-" + today.format(DateTimeFormatter.BASIC_ISO_DATE)
        val endpoint = if (path == "soccer/all") "teams/482/schedule" else "scoreboard?dates=$dates&limit=150"
        return client.prepareGet("https://site.api.espn.com/apis/site/v2/sports/$path/$endpoint") {
            header(HttpHeaders.Accept, "application/json")
            timeout {
                connectTimeoutMillis = 5_000
                requestTimeoutMillis = 15_000
                socketTimeoutMillis = 10_000
            }
        }.execute { response ->
            check(response.status.value == 200) { "Sports feed unavailable" }
            check((response.headers[HttpHeaders.ContentLength]?.toLongOrNull() ?: 0) <= MAX_BYTES) { "Sports feed too large" }
            val channel = response.bodyAsChannel()
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = channel.readAvailable(buffer)
                if (n < 0) break
                if (n == 0) {
                    yield()
                    continue
                }
                check(output.size() + n <= MAX_BYTES) { "Sports feed too large" }
                output.write(buffer, 0, n)
            }
            parse(team, since, now, output.toString("UTF-8"))
        }
    }

    internal fun parse(team: AssistTeam, since: Long, now: Long, body: String): List<AssistFinal> {
        val root = Json.parseToJsonElement(body) as? JsonObject ?: error("Invalid sports feed")
        val events = root["events"] as? JsonArray ?: error("Missing sports schedule")
        check(events.size <= 200) { "Sports schedule too large" }
        return events.mapNotNull { (it as? JsonObject)?.toFinal(team, since, now) }
            .groupBy(AssistFinal::id)
            .values.mapNotNull { it.distinct().singleOrNull() }
            .sortedBy(AssistFinal::at)
    }

    private fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.toFinal(team: AssistTeam, since: Long, now: Long): AssistFinal? {
        val gameId = text("id")?.takeIf(eventId::matches) ?: return null
        val game = (get("competitions") as? JsonArray)?.singleOrNull() as? JsonObject ?: return null
        val statuses = listOfNotNull(game["status"], get("status"))
        if (statuses.isEmpty()) return null
        for (status in statuses) {
            val type = (status as? JsonObject)?.get("type") as? JsonObject ?: return null
            if (type.text("name") !in finished || type.text("state") != "post" || (type["completed"] as? JsonPrimitive)?.booleanOrNull != true) return null
        }
        val date = game.text("date") ?: text("date") ?: return null
        val at = try {
            OffsetDateTime.parse(date).toInstant().toEpochMilli()
        } catch (_: DateTimeParseException) {
            return null
        } catch (_: ArithmeticException) {
            return null
        }
        if (at !in since..now) return null
        val competitors = game["competitors"] as? JsonArray ?: return null
        if (competitors.size != 2) return null
        val result = competitors.map { side ->
            val player = side as? JsonObject ?: return null
            val entity = player["team"] as? JsonObject ?: return null
            val name = entity.text("displayName")?.takeIf(displayName::matches) ?: return null
            val raw = (player["score"] as? JsonObject)?.text("value") ?: player.text("score")
            val points = raw?.takeIf(score::matches)?.substringBefore('.')?.toIntOrNull() ?: return null
            name to points
        }
        val path = paths.getValue(team.league)
        val matched = result.singleOrNull { (name, _) ->
            if (path == "soccer/all") name == "Portugal" else byName(name) == team
        } ?: return null
        val opponent = result.single { it != matched }
        val prefix = if (path.startsWith("soccer/")) "soccer/match" else path.substringAfter('/') + "/game"
        return AssistFinal(
            id = gameId,
            title = "${matched.first} ${matched.second} – ${opponent.second} ${opponent.first}",
            detail = "${team.league} · Final",
            url = "https://www.espn.com/$prefix/_/gameId/$gameId",
            at = at
        )
    }
}
