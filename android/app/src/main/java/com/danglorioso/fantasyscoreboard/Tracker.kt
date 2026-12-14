package com.danglorioso.fantasyscoreboard

import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Polls the league, diffs each poll against the last one, and feeds a queue of alerts.
 * Mirrors FantasyOverlay/ScoreTracker.swift (including the lead-change-through-50/50 and
 * new-week fixes). Network calls run on a background thread; everything else on the main thread.
 */
class ScoreTracker(private val prefs: Prefs) {
    var snapshot: LeagueSnapshot? = null
        private set
    var displaySnapshot: LeagueSnapshot? = null
        private set
    var currentEvent: ScoreEvent? = null
        private set
    var currentEventStartedAt = 0L
        private set
    var recent: List<String> = emptyList()
        private set
    var lastUpdated: Long? = null
        private set
    var errorMessage: String? = null
        private set
    val queuedCount: Int get() = queue.size

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val listeners = ArrayList<() -> Unit>()
    private val queue = ArrayList<ScoreEvent>()
    private class Stamped(val at: Long, val snapshot: LeagueSnapshot)
    private val history = ArrayList<Stamped>()
    private class Baseline(val points: Double, val stats: Map<String, Double>)
    private var alertedPoints = HashMap<String, Baseline>()
    private var lastFavorites = HashMap<Int, Int>()
    private var consecutiveFailures = 0
    private var generation = 0
    private var source: ScoreSource = makeSource()
    private var running = false

    private fun makeSource(): ScoreSource = if (prefs.demoMode) DemoSource(prefs) else ESPNSource(prefs)

    fun onChange(f: () -> Unit) { listeners.add(f) }
    fun removeListener(f: () -> Unit) { listeners.remove(f) }
    private fun changed() { listeners.toList().forEach { it() } }

    fun statusLine(): String {
        val parts = ArrayList<String>()
        if (prefs.demoMode) parts.add("DEMO")
        val t = lastUpdated
        parts.add(if (t != null) "Updated " + java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(t)) else "Connecting…")
        if (queue.isNotEmpty()) parts.add("${queue.size} queued")
        return parts.joinToString(" · ")
    }

    // MARK: Lifecycle

    fun start() {
        if (running) return
        running = true
        val gen = ++generation
        main.post { pollLoop(gen) }
        main.post(alertTick)
    }

    fun stop() {
        running = false
        generation++
        main.removeCallbacks(alertTick)
        main.removeCallbacksAndMessages(null)
    }

    fun shutdown() { stop(); worker.shutdownNow() }

    fun restart() {
        stop()
        source = makeSource()
        snapshot = null; displaySnapshot = null; currentEvent = null; lastUpdated = null; errorMessage = null
        queue.clear(); history.clear(); recent = emptyList()
        alertedPoints = HashMap(); lastFavorites = HashMap(); consecutiveFailures = 0
        changed()
        start()
    }

    private fun pollLoop(gen: Int) {
        if (gen != generation) return
        val src = source
        worker.execute {
            val result = try { Result.success(src.fetchSnapshot()) } catch (e: Exception) { Result.failure(e) }
            main.post {
                if (gen != generation || src !== source) return@post   // Demo mode was switched mid-request
                result.onSuccess { handle(it) }.onFailure {
                    errorMessage = it.message ?: it.toString()
                    consecutiveFailures++
                }
                changed()
                var wait = if (prefs.demoMode) Config.demoPollSeconds else Config.pollSeconds
                // Back off when ESPN is erroring (or throttling us); recover once it works again.
                if (consecutiveFailures > 0) {
                    val i = min(consecutiveFailures, Config.backoffSeconds.size) - 1
                    wait = max(wait, Config.backoffSeconds[i])
                }
                main.postDelayed({ pollLoop(gen) }, (wait * 1000).toLong())
            }
        }
    }

    fun refreshNow() {
        val gen = generation
        val src = source
        worker.execute {
            val r = try { src.fetchSnapshot() } catch (e: Exception) { null }
            main.post { if (gen == generation && src === source && r != null) { handle(r); changed() } }
        }
    }

    private fun filterFor(snap: LeagueSnapshot): AlertFilter {
        val selected = prefs.selectedGameIds
        val games = snap.games.filter { it.id in selected }
        val pro = if (games.isEmpty()) null else games.flatMap { it.teamIds }.toSet()
        return AlertFilter(prefs.selectedTeamIds, pro)
    }

    private fun handle(snap: LeagueSnapshot) {
        val old = snapshot
        if (old != null && old.week == snap.week) {
            enqueue(diff(old, snap, filterFor(snap), prefs.minimumPointChange))
        } else {
            // New week (or first poll): start fresh. Without this, the next poll measures
            // every player against last week's points and fires a big negative alert for each.
            alertedPoints = HashMap(); lastFavorites = HashMap()
        }
        snapshot = snap
        history.add(Stamped(System.currentTimeMillis(), snap))
        updateDisplaySnapshot()
        lastUpdated = System.currentTimeMillis()
        errorMessage = null
        consecutiveFailures = 0
        Headshots.prefetch(snap.matchups.flatMap { m -> m.teams.flatMap { t -> t.starters.mapNotNull { it.headshotURL } } })
    }

    fun sendTestAlert() {
        val m = snapshot?.matchups?.firstOrNull() ?: return
        val p0 = m.home.starters.firstOrNull() ?: return
        val p = p0.copy(points = p0.points + 6)
        val team = m.home.copy(points = m.home.points + 6)
        val before = m.winProbability(team.id)
        val e = ScoreEvent(EventKind.SCORING, listOf(PointChange(p, 6.0, "TOUCHDOWN · 22 YDS")), team, m.away,
            before?.let { min(0.99, it + 0.06) }, before)
        queue.add(0, e)   // test alerts skip the delay
        changed()
    }

    /** Picks the newest snapshot that is at least alertDelaySeconds old. */
    fun updateDisplaySnapshot() {
        val cutoff = System.currentTimeMillis() - prefs.alertDelaySeconds * 1000L
        history.removeAll { it.at < cutoff - 120_000 }
        var chosen = history.lastOrNull { it.at <= cutoff }?.snapshot
        if (chosen == null && displaySnapshot == null) chosen = history.firstOrNull()?.snapshot
        if (chosen != null && chosen !== displaySnapshot) {
            displaySnapshot = chosen
            changed()
        }
    }

    // MARK: Diffing

    /**
     * alertedPoints holds each player's points (and stats) as of their last alert; a player alerts
     * once their points have moved by at least `threshold` from it, and the baseline then moves up.
     * lastFavorites holds each matchup's last real favorite, so A -> 50/50 -> B is a lead change.
     */
    private fun diff(old: LeagueSnapshot, new: LeagueSnapshot, filter: AlertFilter, rawThreshold: Double): List<ScoreEvent> {
        val oldById = old.matchups.associateBy { it.id }
        val threshold = max(rawThreshold, 0.01)
        val events = ArrayList<ScoreEvent>()

        for (m in new.matchups) {
            val om = oldById[m.id] ?: continue
            var matchupHadAlert = false

            for (team in m.teams) {
                val oldTeam = om.team(team.id)
                if (!filter.allowsTeam(team.id) || oldTeam == null) continue
                val before = oldTeam.starters.associateBy { it.id }
                val changes = ArrayList<PointChange>()
                for (p in team.starters) {
                    val key = "${team.id}-${p.id}"
                    val now = Baseline(p.points, p.stats)
                    val prev = before[p.id]
                    if (prev == null) { alertedPoints[key] = now; continue }        // lineup swap: no alert
                    val from = alertedPoints[key] ?: Baseline(prev.points, prev.stats)
                    if (!filter.allowsPlayer(p)) { alertedPoints[key] = now; continue }  // filtered out: don't save up
                    val d = roundTo(p.points - from.points, 2)
                    if (abs(d) >= threshold) {
                        changes.add(PointChange(p, d, PlayType.label(from.stats, p.stats, p.position)))
                        alertedPoints[key] = now
                    } else if (alertedPoints[key] == null) {
                        alertedPoints[key] = from
                    }
                }
                // One alert per player, biggest change first.
                changes.sortByDescending { abs(it.delta) }
                for (c in changes) {
                    matchupHadAlert = true
                    events.add(ScoreEvent(EventKind.SCORING, listOf(c), team, m.opponent(team.id),
                        m.winProbability(team.id), om.winProbability(team.id)))
                }
            }

            // Lead change = the favorite flips: ESPN's win probability crosses 50%.
            // Compared with the last real favorite, not just the last poll, so A -> 50/50 -> B
            // counts; A -> 50/50 -> A and a first lean away from 50/50 don't.
            val was = lastFavorites[m.id] ?: om.favorite
            val now = m.favorite
            if (now != null) lastFavorites[m.id] = now
            val leader = now?.let { m.team(it) }
            if (Config.alertOnLeadChange && was != null && now != null && was != now && leader != null &&
                m.teams.any { filter.allowsTeam(it.id) } && (filter.proTeamIds == null || matchupHadAlert)) {
                events.add(ScoreEvent(EventKind.LEAD_CHANGE, emptyList(), leader, m.opponent(now),
                    m.winProbability(now), om.winProbability(now)))
            }
        }
        return events
    }

    private fun enqueue(events: List<ScoreEvent>) {
        val ready = System.currentTimeMillis() + prefs.alertDelaySeconds * 1000L
        events.forEach { it.readyAt = ready; queue.add(it) }
    }

    // MARK: Alert queue (one card at a time, chained when more are waiting)

    private val alertTick = object : Runnable { override fun run() { showNextAlert() } }

    private fun showNextAlert() {
        if (!running) return
        updateDisplaySnapshot()
        val next = queue.firstOrNull()
        if (next == null || next.readyAt > System.currentTimeMillis()) {
            // Nothing ready yet (empty, or still being held back by the alert delay).
            main.postDelayed(alertTick, 300)
            return
        }
        queue.removeAt(0)
        currentEvent = next
        currentEventStartedAt = System.currentTimeMillis()
        recent = (listOf(next.tickerText()) + recent).take(5)
        changed()

        // Hold the alert until just before its fade-out. If another alert is already waiting,
        // go straight to it (no fade, no idle tile in between); otherwise fade out and rest.
        val full = Config.alertSeconds(next.kind == EventKind.LEAD_CHANGE)
        main.postDelayed({
            if (!running) return@postDelayed
            val waiting = queue.firstOrNull()
            if (waiting != null && waiting.readyAt <= System.currentTimeMillis() + (Config.fadeOutSeconds * 1000).toLong()) {
                showNextAlert()
            } else {
                main.postDelayed({
                    currentEvent = null
                    changed()
                    main.postDelayed(alertTick, 400)
                }, (Config.fadeOutSeconds * 1000).toLong())
            }
        }, ((full - Config.fadeOutSeconds) * 1000).toLong())
    }
}
