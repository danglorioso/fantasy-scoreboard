package com.danglorioso.fantasyscoreboard

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.exp
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** ESPN data. Mirrors FantasyOverlay/ESPNSource.swift and Winprobability.swift. */

interface ScoreSource { fun fetchSnapshot(): LeagueSnapshot }

class SourceError(message: String) : Exception(message)

object Http {
    fun getJSON(url: String, headers: Map<String, String> = emptyMap()): JSONObject {
        val host = URL(url).host
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15000
            c.readTimeout = 15000
            c.useCaches = false
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            val code = try { c.responseCode } catch (e: Exception) {
                throw SourceError("Couldn't reach $host. Check the TV's internet connection.")
            }
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw SourceError(httpMessage(code, host))
            return try { JSONObject(body) } catch (e: Exception) {
                throw SourceError("Couldn't read the response from $host (not JSON). The cookies may be wrong.")
            }
        } finally { c.disconnect() }
    }

    private fun httpMessage(code: Int, host: String): String = when (code) {
        401, 403 -> if (host.contains("espn")) "ESPN rejected the cookies (HTTP $code). Re-copy espn_s2 and SWID."
                    else "Your relay rejected the request (HTTP $code). Check the token here and the cookies on the relay."
        404 -> "League not found (HTTP 404). Check the league ID."
        else -> "$host returned HTTP $code."
    }
}

class ESPNSource(private val prefs: Prefs) : ScoreSource {
    private class Meta(val week: Int, val matchupPeriod: Int, val teams: Map<Int, JSONObject>, val fetchedAt: Long)
    private var meta: Meta? = null
    private var games: List<Game> = emptyList()
    private var gamesFetchedAt = 0L

    private fun get(views: List<String>, scoringPeriod: Int?): JSONObject {
        val q = views.map { "view=" + URLEncoder.encode(it, "UTF-8") }.toMutableList()
        if (scoringPeriod != null) q.add("scoringPeriodId=$scoringPeriod")
        q.add("_=" + System.currentTimeMillis())   // never use a cached copy
        val path = "seasons/${Config.season}/segments/0/leagues/${prefs.leagueId}?" + q.joinToString("&")
        val base = prefs.apiBase
        return if (base.isNotEmpty()) {
            Http.getJSON("$base/espn/$path", mapOf("Accept" to "application/json", "Authorization" to "Bearer ${prefs.apiToken}"))
        } else {
            Http.getJSON("https://lm-api-reads.fantasy.espn.com/apis/v3/games/ffl/$path",
                mapOf("Accept" to "application/json", "Cookie" to "espn_s2=${prefs.espnS2}; SWID=${prefs.swid}"))
        }
    }

    override fun fetchSnapshot(): LeagueSnapshot {
        if (!prefs.isConfigured) throw SourceError("Set your league ID and relay (or cookies) in Settings, or turn on Demo mode.")
        val now = System.currentTimeMillis()

        // 1) Which week is it + team names (cached; refreshed every few minutes)
        val cached = meta
        if (cached == null || now - cached.fetchedAt > Config.metaRefreshSeconds * 1000) {
            try {
                val m = get(listOf("mStatus", "mTeam"), null)
                val week = m.optInt("scoringPeriodId", 1)
                val teams = HashMap<Int, JSONObject>()
                m.optJSONArray("teams")?.forEachObject { teams[it.optInt("id")] = it }
                val period = m.optJSONObject("status")?.optInt("currentMatchupPeriod", week) ?: week
                meta = Meta(week, period, teams, now)
            } catch (e: Exception) {
                if (cached == null) throw e   // keep using the cached copy otherwise
            }
        }
        val meta = this.meta!!

        // 2) NFL game clocks for the win-probability estimate (refreshed every 30 s)
        if (now - gamesFetchedAt > Config.clockRefreshSeconds * 1000) {
            try { games = NFLGameClock.fetchGames(); gamesFetchedAt = now } catch (_: Exception) { }
        }
        val clock = HashMap<Int, Double>()
        games.forEach { g -> g.teamIds.forEach { clock[it] = g.remaining } }

        // 3) Live box scores for this week (starters' fantasy points + projections)
        val live = get(listOf("mMatchupScore", "mBoxscore", "mScoreboard", "mLiveScoring"), meta.week)
        val matchups = ArrayList<MatchupScore>()
        live.optJSONArray("schedule")?.forEachObject { m ->
            if (m.optInt("matchupPeriodId") != meta.matchupPeriod) return@forEachObject
            val home = m.optJSONObject("home") ?: return@forEachObject
            val away = m.optJSONObject("away")
            val matchup = MatchupScore(m.optInt("id"), teamScore(home, meta.teams, meta.week),
                away?.let { teamScore(it, meta.teams, meta.week) })
            if (games.isNotEmpty()) WinProbability.annotate(matchup) { clock[it] ?: 0.0 }   // bye = nothing left
            // Prefer ESPN's own win probability; our estimate is only a fallback.
            var espn = normalized(home.optDoubleOrNull("winProbability"))
            if (espn == null && away != null) normalized(away.optDoubleOrNull("winProbability"))?.let { espn = 1 - it }
            if (espn != null) matchup.homeWinProbability = espn
            matchups.add(matchup)
        }
        return LeagueSnapshot(meta.week, matchups, games)
    }

    private fun normalized(p: Double?): Double? {
        if (p == null || p < 0) return null
        return if (p > 1) min(1.0, p / 100) else p
    }

    private fun teamScore(side: JSONObject, teams: Map<Int, JSONObject>, week: Int): TeamScore {
        val starters = ArrayList<Player>()
        side.optJSONObject("rosterForCurrentScoringPeriod")?.optJSONArray("entries")?.forEachObject { e ->
            val slot = e.optInt("lineupSlotId")
            if (slot == 20 || slot == 21) return@forEachObject   // bench, IR
            val pool = e.optJSONObject("playerPoolEntry") ?: JSONObject()
            val player = pool.optJSONObject("player") ?: JSONObject()
            var actual: JSONObject? = null
            var projection: JSONObject? = null
            player.optJSONArray("stats")?.forEachObject { s ->
                if (s.optInt("scoringPeriodId") == week && s.optInt("statSourceId", -1) == 0 && actual == null) actual = s
                if (s.optInt("scoringPeriodId") == week && s.optInt("statSourceId", -1) == 1 && projection == null) projection = s
            }
            val pts = actual?.optDoubleOrNull("appliedTotal") ?: pool.optDouble("appliedStatTotal", 0.0)
            val position = ESPNPosition.name(player.optInt("defaultPositionId"))
            val proTeamId = player.optInt("proTeamId")
            val playerId = e.optInt("playerId")
            val stats = HashMap<String, Double>()
            actual?.optJSONObject("stats")?.let { o -> o.keys().forEach { k -> stats[k] = o.optDouble(k, 0.0) } }
            starters.add(Player(
                id = playerId,
                name = player.optString("fullName", "Player $playerId"),
                position = position,
                points = roundTo(pts, 2),
                projected = projection?.optDouble("appliedTotal", 0.0) ?: 0.0,
                proTeamId = proTeamId,
                headshotURL = if (position == "D/ST") NFLTeams.logoURL(proTeamId)
                              else "https://a.espncdn.com/i/headshots/nfl/players/full/$playerId.png",
                stats = stats
            ))
        }
        val total = if (starters.isEmpty())
            side.optDoubleOrNull("totalPointsLive") ?: side.optDouble("totalPoints", 0.0)
        else starters.sumOf { it.points }

        val teamId = side.optInt("teamId")
        val t = teams[teamId]
        val full = t?.optString("name", "")?.ifEmpty { null }
            ?: listOfNotNull(t?.optString("location", "")?.ifEmpty { null }, t?.optString("nickname", "")?.ifEmpty { null })
                .joinToString(" ").ifEmpty { null }
        val name = full ?: "Team $teamId"
        return TeamScore(teamId, name, t?.optString("abbrev", "")?.ifEmpty { null } ?: name.take(4).uppercase(),
            roundTo(total, 2), starters)
    }
}

fun JSONArray.forEachObject(f: (JSONObject) -> Unit) {
    for (i in 0 until length()) optJSONObject(i)?.let(f)
}
fun JSONObject.optDoubleOrNull(key: String): Double? =
    if (has(key) && !isNull(key)) optDouble(key).takeIf { !it.isNaN() } else null

/** Rough live win probability, only used when ESPN doesn't send its own (e.g. in the demo). */
object WinProbability {
    private fun outlook(team: TeamScore, remaining: (Int) -> Double): Pair<Double, Double> {
        var mean = 0.0; var variance = 0.0
        team.starters.forEach { p ->
            val left = clamp01(remaining(p.proTeamId))
            val proj = max(p.projected, 0.0)
            mean += p.points + proj * left
            val sd = 1.1 * max(proj, 3.0) * sqrt(left)
            variance += sd * sd
        }
        return mean to variance
    }
    fun annotate(m: MatchupScore, remaining: (Int) -> Double) {
        val h = outlook(m.home, remaining)
        m.home.projectedTotal = h.first
        val away = m.away ?: return
        val a = outlook(away, remaining)
        away.projectedTotal = a.first
        val diff = h.first - a.first
        val sd = sqrt(h.second + a.second)
        m.homeWinProbability = if (sd < 0.05) (if (diff > 0.001) 1.0 else if (diff < -0.001) 0.0 else 0.5)
                               else normalCDF(diff / sd)
    }
    private fun normalCDF(z: Double): Double {
        // Abramowitz & Stegun 7.1.26
        val x = abs(z) / sqrt(2.0)
        val t = 1 / (1 + 0.3275911 * x)
        val y = 1 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t * exp(-x * x)
        return if (z >= 0) 0.5 * (1 + y) else 0.5 * (1 - y)
    }
}

/** This week's NFL games + live clocks from ESPN's public scoreboard (no login needed). */
object NFLGameClock {
    fun fetchGames(): List<Game> {
        val board = Http.getJSON("https://site.api.espn.com/apis/site/v2/sports/football/nfl/scoreboard?_=" + System.currentTimeMillis())
        val out = ArrayList<Game>()
        board.optJSONArray("events")?.forEachObject { event ->
            val id = event.optString("id", "")
            if (id.isEmpty()) return@forEachObject
            val st = event.optJSONObject("status") ?: JSONObject()
            val type = st.optJSONObject("type") ?: JSONObject()
            val left = when (type.optString("state")) {
                "pre" -> 1.0
                "post" -> 0.0
                "in" -> {
                    val period = st.optInt("period", 1)
                    val clock = st.optDouble("clock", 0.0)
                    if (period <= 4) ((4 - period) * 900 + clock) / 3600 else 0.02   // OT
                }
                else -> 1.0
            }
            val teamIds = ArrayList<Int>()
            event.optJSONArray("competitions")?.optJSONObject(0)?.optJSONArray("competitors")?.forEachObject { c ->
                c.optJSONObject("team")?.optString("id")?.toIntOrNull()?.let { teamIds.add(it) }
            }
            out.add(Game(id, event.optString("shortName", event.optString("name", "Game $id")), teamIds,
                clamp01(left), type.optString("shortDetail", "")))
        }
        return out
    }
}
