package com.danglorioso.fantasyscoreboard

import kotlin.math.max
import kotlin.random.Random

/**
 * Demo mode: fake scoring every few seconds. Mirrors FantasyOverlay/DemoSource.swift.
 * If your league is set up, the demo plays on your REAL teams and starters; only the
 * scoring is made up. Otherwise it falls back to an invented league.
 */
class DemoSource(private val prefs: Prefs) : ScoreSource {
    private var matchups: List<MatchupScore> = emptyList()
    private var realGames: List<Game> = emptyList()
    private var week = 11
    private var loaded = false
    private var ticks = 0

    private fun loadIfNeeded() {
        if (loaded) return
        loaded = true
        if (prefs.isConfigured) {
            try {
                val real = ESPNSource(prefs).fetchSnapshot()
                if (real.matchups.any { it.home.starters.isNotEmpty() }) {
                    matchups = real.matchups; realGames = real.games; week = real.week
                    return
                }
            } catch (_: Exception) { }
        }
        matchups = inventedLeague()
    }

    override fun fetchSnapshot(): LeagueSnapshot {
        loadIfNeeded()
        if (matchups.isEmpty()) return LeagueSnapshot(week, emptyList(), emptyList())
        val list = matchups.map { it.copy() }.toMutableList()
        repeat(Random.nextInt(1, 4)) {
            val i = Random.nextInt(list.size)
            val m = list[i]
            val homeSide = Random.nextBoolean() || m.away == null
            val team = if (homeSide) m.home else m.away!!
            if (team.starters.isEmpty()) return@repeat
            val pi = Random.nextInt(team.starters.size)
            val p = team.starters[pi]
            val (pts, stats) = randomPlay(p.position)
            val newStats = HashMap(p.stats)
            stats.forEach { (k, v) -> newStats[k] = (newStats[k] ?: 0.0) + v }
            val np = p.copy(points = roundTo(p.points + pts, 2), stats = newStats)
            val starters = team.starters.toMutableList().also { it[pi] = np }
            val nt = team.copy(starters = starters, points = roundTo(starters.sumOf { it.points }, 2))
            list[i] = if (homeSide) m.copy(home = nt) else m.copy(away = nt)
        }
        // Pretend the games run down over ~20 minutes of demo time.
        ticks += 1
        val left = max(0.0, 1 - ticks / 200.0)
        list.forEach { WinProbability.annotate(it) { left } }
        matchups = list

        if (realGames.isNotEmpty()) return LeagueSnapshot(week, list, realGames)
        val abbrevs = listOf("ARI", "ATL", "BAL", "BUF", "CAR", "CHI", "CIN", "CLE", "DAL", "DEN", "DET", "GB",
            "HOU", "IND", "JAX", "KC", "LV", "LAC", "LAR", "MIA", "MIN", "NE", "NO", "NYG",
            "NYJ", "PHI", "PIT", "SF", "SEA", "TB", "TEN", "WSH")
        val quarter = minOf(4, 1 + ((1 - left) * 4).toInt())
        val games = (1..31 step 2).map { a ->
            Game("demo-$a", "${abbrevs[a - 1]} @ ${abbrevs[a]}", listOf(a, a + 1), left,
                if (left > 0) "Q$quarter (demo)" else "Final (demo)")
        }
        return LeagueSnapshot(week, list, games)
    }

    /** A made-up play for this position: fantasy points + stat changes, using PPR scoring. */
    private fun randomPlay(position: String): Pair<Double, Map<String, Double>> {
        val y = Random.nextInt(4, 39).toDouble()
        val r = (y / 3).toInt().toDouble()
        val q = (y / 4).toInt().toDouble()
        val options: List<Pair<Double, Map<String, Double>>> = when (position) {
            "QB" -> listOf(4 + y * 0.04 to mapOf("4" to 1.0, "3" to y), y * 0.04 to mapOf("3" to y),
                -2.0 to mapOf("20" to 1.0), r * 0.1 to mapOf("24" to r))
            "K" -> listOf(3.0 to mapOf("83" to 1.0, "80" to 1.0), 4.0 to mapOf("83" to 1.0, "77" to 1.0),
                5.0 to mapOf("83" to 1.0, "74" to 1.0), 1.0 to mapOf("86" to 1.0))
            "D/ST" -> listOf(1.0 to mapOf("99" to 1.0), 2.0 to mapOf("95" to 1.0),
                6.0 to mapOf("104" to 1.0, "95" to 1.0), 2.0 to mapOf("96" to 1.0))
            else -> listOf(1 + y * 0.1 to mapOf("53" to 1.0, "42" to y), 7 + y * 0.1 to mapOf("43" to 1.0, "53" to 1.0, "42" to y),
                r * 0.1 to mapOf("24" to r), 6 + q * 0.1 to mapOf("25" to 1.0, "24" to q), -2.0 to mapOf("72" to 1.0))
        }
        return options.random()
    }

    private fun inventedLeague(): List<MatchupScore> {
        val teamNames = listOf("Gridiron Gurus" to "GURU", "Blitz Brigade" to "BLTZ", "End Zone Elite" to "EZE",
            "Pigskin Pirates" to "PIRT", "Hail Mary Heroes" to "HAIL", "Fourth & Long" to "4TH",
            "Red Zone Rebels" to "RZR", "Sack Masters" to "SACK", "Two-Point Titans" to "2PT",
            "Waiver Warriors" to "WAIV", "Bye Week Bandits" to "BYE", "Fumble Factory" to "FUMB")
        val surnames = listOf("Rivers", "Bishop", "Calloway", "Dunmore", "Ellison", "Fairbanks", "Garrity",
            "Holloway", "Ingram", "Jessup", "Kincaid", "Lockhart", "Mercer", "Navarro", "Oakes", "Prescott",
            "Quill", "Ramsey", "Sutter", "Thibault", "Upton", "Vance")
        val slots = listOf("QB", "RB", "RB", "WR", "WR", "TE", "RB", "K", "D/ST")
        var nextId = 1
        val teams = teamNames.mapIndexed { i, (name, abbrev) ->
            val starters = slots.map { pos ->
                val pname = if (pos == "D/ST") name.split(" ").last() + " D/ST"
                            else "${"ABCDEFGHJKLMNPRST".random()}. ${surnames.random()}"
                Player(nextId++, pname, pos, Random.nextInt(0, 61) / 10.0, Random.nextInt(50, 201) / 10.0,
                    Random.nextInt(1, 33), null, emptyMap())
            }
            TeamScore(i + 1, name, abbrev, roundTo(starters.sumOf { it.points }, 2), starters)
        }
        return (teams.indices step 2).map { MatchupScore(it / 2 + 1, teams[it], teams[it + 1]) }
    }
}
