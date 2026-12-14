package com.danglorioso.fantasyscoreboard

import kotlin.math.abs
import kotlin.math.roundToInt

/** Data shapes and helpers. Mirrors FantasyOverlay/Models.swift. */

data class Player(
    val id: Int,
    val name: String,
    val position: String,
    val points: Double,
    val projected: Double,
    val proTeamId: Int,
    val headshotURL: String?,
    val stats: Map<String, Double>
) {
    val shortName: String
        get() {
            if (position == "D/ST") return name
            val parts = name.split(" ").filter { it.isNotEmpty() }
            if (parts.size < 2) return name
            return "${parts[0].first()}. ${parts.drop(1).joinToString(" ")}"
        }
}

data class TeamScore(
    val id: Int,
    val name: String,
    val abbrev: String,
    val points: Double,
    val starters: List<Player>,
    var projectedTotal: Double? = null
)

data class MatchupScore(
    val id: Int,
    val home: TeamScore,
    val away: TeamScore?,
    var homeWinProbability: Double? = null
) {
    val teams: List<TeamScore> get() = listOfNotNull(home, away)
    fun team(id: Int) = teams.firstOrNull { it.id == id }
    fun opponent(id: Int): TeamScore? = if (home.id == id) away else home
    fun winProbability(teamId: Int): Double? = homeWinProbability?.let { if (teamId == home.id) it else 1 - it }
    val leaderId: Int?
        get() {
            val a = away ?: return null
            if (home.points > a.points + 0.001) return home.id
            if (a.points > home.points + 0.001) return a.id
            return null
        }
    /** The team ESPN gives better than 50% to win (null if unknown or exactly even). */
    val favorite: Int?
        get() {
            val p = homeWinProbability ?: return null
            val a = away ?: return null
            return when {
                p > 0.5 -> home.id
                p < 0.5 -> a.id
                else -> null
            }
        }
}

data class Game(val id: String, val name: String, val teamIds: List<Int>, val remaining: Double, val detail: String)

data class LeagueSnapshot(val week: Int, val matchups: List<MatchupScore>, val games: List<Game>) {
    val allTeams: List<TeamScore>
        get() = matchups.flatMap { it.teams }.sortedBy { it.name.lowercase() }
}

data class PointChange(val player: Player, val delta: Double, val play: String?)

enum class EventKind { SCORING, LEAD_CHANGE }

class ScoreEvent(
    val kind: EventKind,
    val changes: List<PointChange>,
    val team: TeamScore,
    val opponent: TeamScore?,
    val winProbability: Double?,
    val previousWinProbability: Double?
) {
    val id = nextId++
    var readyAt = 0L
    val totalDelta: Double get() = if (kind == EventKind.SCORING) changes.sumOf { it.delta } else 0.0

    fun tickerText(): String = if (kind == EventKind.SCORING) {
        val top = changes.firstOrNull()?.let { " · ${it.player.shortName} ${signedString(it.delta)}" } ?: ""
        "${Nicknames.label(team)} ${signedString(totalDelta)}$top"
    } else {
        "${Nicknames.label(team)} takes the lead" + (opponent?.let { " vs ${Nicknames.label(it)}" } ?: "")
    }

    companion object { private var nextId = 1L }
}

/** Which alerts to show. Empty teamIds = everything; proTeamIds null = all games. */
class AlertFilter(val teamIds: Set<Int>, val proTeamIds: Set<Int>?) {
    fun allowsTeam(id: Int) = teamIds.isEmpty() || id in teamIds
    fun allowsPlayer(p: Player) = proTeamIds == null || p.proTeamId in proTeamIds
}

fun roundTo(x: Double, places: Int): Double {
    var m = 1.0
    repeat(places) { m *= 10 }
    return (x * m).roundToInt() / m
}
fun clamp01(x: Double) = x.coerceIn(0.0, 1.0)
fun fmt1(x: Double) = String.format(java.util.Locale.US, "%.1f", x)
/** "+6.0", "-2.0", "+0.40" (two decimals for tiny yardage ticks) */
fun signedString(x: Double): String {
    val s = if (abs(x) < 1 && x != 0.0) String.format(java.util.Locale.US, "%.2f", x)
            else String.format(java.util.Locale.US, "%.1f", x)
    return (if (x >= 0) "+" else "") + s
}
/** Like signedString, with a real minus sign for big display text. */
fun displaySigned(x: Double) = signedString(x).replace("-", "−")
fun percentInt(p: Double) = (clamp01(p) * 100).roundToInt()

/** Short team names, saved on this TV. */
object Nicknames {
    const val maxLength = 8
    var prefs: Prefs? = null
    fun nickname(teamName: String): String? = prefs?.nickname(teamName)?.trim()?.ifEmpty { null }
    fun label(t: TeamScore) = nickname(t.name) ?: t.abbrev
}

/** Works out what kind of play produced a point change. Same rules as PlayType in Models.swift. */
object PlayType {
    fun label(before: Map<String, Double>?, after: Map<String, Double>?, position: String): String? {
        if (after.isNullOrEmpty()) return null
        val b = before ?: emptyMap()
        fun d(id: String) = (after[id] ?: 0.0) - (b[id] ?: 0.0)
        fun n(id: String) = d(id).roundToInt()
        fun yds(id: String) = "${d(id).roundToInt()} YDS"
        fun times(count: Int, one: String, many: String) = if (count > 1) "$count $many" else one

        if (position == "D/ST") {
            return when {
                n("104") > 0 -> "PICK SIX"
                n("103") > 0 -> "FUMBLE RETURN TD"
                n("101") > 0 || n("102") > 0 -> "RETURN TD"
                n("93") > 0 -> "BLOCKED KICK TD"
                n("98") > 0 -> "SAFETY"
                n("95") > 0 -> times(n("95"), "INTERCEPTION", "INTERCEPTIONS")
                n("96") > 0 -> "FUMBLE RECOVERY"
                n("99") > 0 -> times(n("99"), "SACK", "SACKS")
                else -> null
            }
        }
        if (position == "K") {
            return when {
                n("74") > 0 -> "FIELD GOAL · 50+ YDS"
                n("77") > 0 -> "FIELD GOAL · 40–49 YDS"
                n("83") > 0 || n("80") > 0 -> times(maxOf(n("83"), n("80")), "FIELD GOAL", "FIELD GOALS")
                n("86") > 0 -> times(n("86"), "EXTRA POINT", "EXTRA POINTS")
                else -> null
            }
        }
        return when {
            n("43") > 0 -> if (d("42") > 0) "TOUCHDOWN · ${yds("42")}" else "TOUCHDOWN"
            n("25") > 0 -> if (d("24") > 0) "TOUCHDOWN · ${yds("24")}" else "TOUCHDOWN"
            n("4") > 0 -> {
                val label = times(n("4"), "TD PASS", "TD PASSES")
                if (d("3") > 0) "$label · ${yds("3")}" else label
            }
            n("20") > 0 -> times(n("20"), "INTERCEPTION", "INTERCEPTIONS")
            n("72") > 0 -> "FUMBLE LOST"
            n("19") + n("26") + n("44") > 0 -> "2-PT CONVERSION"
            n("53") > 0 -> times(n("53"), "RECEPTION", "CATCHES") + " · " + yds("42")
            abs(d("24")) >= 1 -> "RUSH · ${yds("24")}"
            abs(d("3")) >= 1 -> "PASSING · ${yds("3")}"
            abs(d("42")) >= 1 -> "RECEIVING · ${yds("42")}"
            else -> null
        }
    }
}

/** ESPN's NFL team ids, for D/ST logos. */
object NFLTeams {
    private val abbrev = mapOf(
        1 to "atl", 2 to "buf", 3 to "chi", 4 to "cin", 5 to "cle", 6 to "dal", 7 to "den", 8 to "det",
        9 to "gb", 10 to "ten", 11 to "ind", 12 to "kc", 13 to "lv", 14 to "lar", 15 to "mia", 16 to "min",
        17 to "ne", 18 to "no", 19 to "nyg", 20 to "nyj", 21 to "phi", 22 to "ari", 23 to "pit", 24 to "lac",
        25 to "sf", 26 to "sea", 27 to "tb", 28 to "wsh", 29 to "car", 30 to "jax", 33 to "bal", 34 to "hou"
    )
    fun logoURL(proTeamId: Int) = abbrev[proTeamId]?.let { "https://a.espncdn.com/i/teamlogos/nfl/500/$it.png" }
}

object ESPNPosition {
    fun name(id: Int) = mapOf(1 to "QB", 2 to "RB", 3 to "WR", 4 to "TE", 5 to "K", 16 to "D/ST")[id] ?: ""
}

/** A stable, distinct color per fantasy team (same palette as the Apple TV app). */
object TeamColors {
    private val palette = listOf(
        floatArrayOf(0.16f, 0.45f, 0.88f), floatArrayOf(0.82f, 0.24f, 0.24f), floatArrayOf(0.56f, 0.30f, 0.82f),
        floatArrayOf(0.93f, 0.52f, 0.10f), floatArrayOf(0.08f, 0.60f, 0.56f), floatArrayOf(0.86f, 0.30f, 0.62f),
        floatArrayOf(0.32f, 0.58f, 0.20f), floatArrayOf(0.74f, 0.58f, 0.08f), floatArrayOf(0.36f, 0.42f, 0.54f),
        floatArrayOf(0.62f, 0.36f, 0.20f), floatArrayOf(0.20f, 0.32f, 0.70f), floatArrayOf(0.66f, 0.18f, 0.40f)
    )
    private fun rgb(teamId: Int): FloatArray {
        val n = palette.size
        return palette[((teamId % n) + n) % n]
    }
    fun color(teamId: Int, alpha: Float = 1f): Int {
        val c = rgb(teamId)
        return argb(alpha, c[0], c[1], c[2])
    }
    /** A pale tint of the team color, readable as text on a dark background. */
    fun light(teamId: Int): Int {
        val c = rgb(teamId); val w = 0.55f
        return argb(1f, c[0] + (1 - c[0]) * w, c[1] + (1 - c[1]) * w, c[2] + (1 - c[2]) * w)
    }
    fun argb(a: Float, r: Float, g: Float, b: Float): Int =
        ((a * 255).roundToInt().coerceIn(0, 255) shl 24) or ((r * 255).roundToInt().coerceIn(0, 255) shl 16) or
            ((g * 255).roundToInt().coerceIn(0, 255) shl 8) or (b * 255).roundToInt().coerceIn(0, 255)
}
