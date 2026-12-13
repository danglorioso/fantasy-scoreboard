// Polls the league, diffs each poll against the last one, and feeds a queue of alerts.
// Mirrors FantasyOverlay/ScoreTracker.swift (including the lead-change-through-50/50 and
// new-week fixes).

function sleep(ms) { return new Promise(function (r) { setTimeout(r, ms); }); }

var HeadshotCache = {
  images: {},
  prefetch: function (urls) {
    urls.forEach(function (u) {
      if (!u || HeadshotCache.images[u]) return;
      var img = new Image();
      img.onload = function () { img.loaded = true; };
      img.src = u;
      HeadshotCache.images[u] = img;
    });
  },
  ready: function (u) { var i = u && HeadshotCache.images[u]; return !!(i && (i.loaded || i.complete && i.naturalWidth)); }
};

function ScoreTracker() {
  this.listeners = [];
  this.snapshot = null;
  this.displaySnapshot = null;
  this.currentEvent = null;
  this.recent = [];
  this.lastUpdated = null;
  this.errorMessage = null;

  this.queue = [];
  this.consecutiveFailures = 0;
  this.history = [];
  this.alertedPoints = {};
  this.lastFavorites = {};
  this.generation = 0;

  this.minimumPointChange = Store.get('minimumPointChange', 0) > 0 ? Store.get('minimumPointChange') : Config.minimumPointChange;
  this.soundVolume = Store.get('soundVolume', Config.defaultSoundVolume);
  this.alertDelaySeconds = Store.get('alertDelaySeconds', 0);
  this.demoMode = Config.isConfigured() ? Store.get('demoMode', false) : true;
  this.source = ScoreTracker.makeSource(this.demoMode);
  this.loadSelections();
}

ScoreTracker.makeSource = function (demo) { return demo ? new DemoSource() : new ESPNSource(); };

ScoreTracker.prototype.onChange = function (fn) { this.listeners.push(fn); };
ScoreTracker.prototype.changed = function () {
  var self = this;
  this.listeners.forEach(function (fn) { fn(self); });
};

// MARK: Settings

ScoreTracker.prototype.setMinimumPointChange = function (v) {
  this.minimumPointChange = v; Store.set('minimumPointChange', v); this.changed();
};
ScoreTracker.prototype.setSoundVolume = function (v) {
  this.soundVolume = v; Store.set('soundVolume', v); this.changed();
};
ScoreTracker.prototype.setAlertDelaySeconds = function (v) {
  this.alertDelaySeconds = v; Store.set('alertDelaySeconds', v); this.updateDisplaySnapshot(); this.changed();
};
ScoreTracker.prototype.setDemoMode = function (on) {
  if (on === this.demoMode) return;
  if (!on && !Config.isConfigured()) { this.errorMessage = 'Fill in js/secrets.js to leave Demo mode.'; this.changed(); return; }
  this.demoMode = on; Store.set('demoMode', on);
  this.loadSelections(); this.restart();
};

ScoreTracker.prototype.storagePrefix = function () { return this.demoMode ? 'demo.' : 'live.'; };
ScoreTracker.prototype.loadSelections = function () {
  this.selectedTeamIds = Store.get(this.storagePrefix() + 'teams', []);
  this.selectedGameIds = Store.get(this.storagePrefix() + 'games', []);
};
ScoreTracker.prototype.saveSelections = function () {
  Store.set(this.storagePrefix() + 'teams', this.selectedTeamIds);
  Store.set(this.storagePrefix() + 'games', this.selectedGameIds);
  this.changed();
};
ScoreTracker.prototype.toggleTeam = function (id) {
  var i = this.selectedTeamIds.indexOf(id);
  if (i >= 0) this.selectedTeamIds.splice(i, 1); else this.selectedTeamIds.push(id);
  this.saveSelections();
};
ScoreTracker.prototype.toggleGame = function (id) {
  var i = this.selectedGameIds.indexOf(id);
  if (i >= 0) this.selectedGameIds.splice(i, 1); else this.selectedGameIds.push(id);
  this.saveSelections();
};
ScoreTracker.prototype.clearTeams = function () { this.selectedTeamIds = []; this.saveSelections(); };
ScoreTracker.prototype.clearGames = function () { this.selectedGameIds = []; this.saveSelections(); };

ScoreTracker.prototype.selectionSummary = function () {
  var self = this;
  var teams = this.selectedTeamIds.length === 0 ? 'All teams'
    : this.selectedTeamIds.length + ' team' + (this.selectedTeamIds.length === 1 ? '' : 's');
  var live = ((this.snapshot && this.snapshot.games) || []).filter(function (g) { return self.selectedGameIds.indexOf(g.id) >= 0; }).length;
  return teams + ' · ' + (live === 0 ? 'all games' : live + ' game' + (live === 1 ? '' : 's'));
};

ScoreTracker.prototype.statusLine = function () {
  var parts = [];
  if (this.demoMode) parts.push('DEMO');
  if (this.lastUpdated) {
    parts.push('Updated ' + this.lastUpdated.toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' }));
  } else parts.push('Connecting…');
  if (this.queue.length) parts.push(this.queue.length + ' queued');
  return parts.join(' · ');
};

// MARK: Lifecycle

ScoreTracker.prototype.start = function () {
  var self = this, gen = ++this.generation;
  (async function pollLoop() {
    while (gen === self.generation) {
      await self.pollOnce();
      var wait = self.demoMode ? Config.demoPollSeconds : Config.pollSeconds;
      // Back off when ESPN is erroring (or throttling us); recover once it works again.
      if (self.consecutiveFailures > 0 && Config.backoffSeconds.length) {
        var i = Math.min(self.consecutiveFailures, Config.backoffSeconds.length) - 1;
        wait = Math.max(wait, Config.backoffSeconds[i]);
      }
      await sleep(wait * 1000);
    }
  })();
  if (!this.alertLoopRunning) {
    this.alertLoopRunning = true;
    (async function alertLoop() {
      for (;;) await self.showNextAlert();
    })();
  }
};

ScoreTracker.prototype.restart = function () {
  this.source = ScoreTracker.makeSource(this.demoMode);
  this.snapshot = null;
  this.queue = [];
  this.history = [];
  this.displaySnapshot = null;
  this.recent = [];
  this.alertedPoints = {};
  this.lastFavorites = {};
  this.currentEvent = null;
  this.lastUpdated = null;
  this.errorMessage = null;
  this.consecutiveFailures = 0;
  this.changed();
  this.start();
};

/// Filter using the incoming snapshot's game list (so a brand-new week works right away).
ScoreTracker.prototype.filterFor = function (snap) {
  var self = this;
  var games = (snap.games || []).filter(function (g) { return self.selectedGameIds.indexOf(g.id) >= 0; });
  var pro = null;
  if (games.length) {
    pro = [];
    games.forEach(function (g) { pro = pro.concat(g.teamIds); });
  }
  return makeFilter(this.selectedTeamIds.slice(), pro);
};

ScoreTracker.prototype.pollOnce = async function () {
  var source = this.source;
  try {
    var snap = await source.fetchSnapshot();
    if (source !== this.source) return;   // Demo mode was switched mid-request
    var old = this.snapshot;
    if (old && old.week === snap.week) {
      this.enqueue(ScoreTracker.diff(old, snap, this.filterFor(snap), this.minimumPointChange,
        this.alertedPoints, this.lastFavorites));
    } else {
      // New week (or first poll): start fresh. Without this, the next poll measures
      // every player against last week's points and fires a big negative alert for each.
      this.alertedPoints = {};
      this.lastFavorites = {};
    }
    this.snapshot = snap;
    this.history.push({ at: Date.now(), snapshot: snap });
    this.updateDisplaySnapshot();
    this.lastUpdated = new Date();
    this.errorMessage = null;
    this.consecutiveFailures = 0;

    // Get player photos ready before anyone scores.
    var urls = [];
    snap.matchups.forEach(function (m) {
      matchupTeams(m).forEach(function (t) { t.starters.forEach(function (p) { if (p.headshotURL) urls.push(p.headshotURL); }); });
    });
    HeadshotCache.prefetch(urls);
  } catch (e) {
    this.errorMessage = e.message || String(e);
    this.consecutiveFailures += 1;
  }
  this.changed();
};

ScoreTracker.prototype.sendTestAlert = function () {
  var m = this.snapshot && this.snapshot.matchups[0];
  if (!m || !m.home.starters.length) return;
  var team = cloneDeep(m.home);
  var p = cloneDeep(team.starters[0]);
  team.points += 6; p.points += 6;
  var before = matchupWinProbability(m, team.id);
  var e = makeEvent({
    kind: 'scoring', changes: [{ player: p, delta: 6, play: 'TOUCHDOWN · 22 YDS' }],
    team: team, opponent: m.away,
    winProbability: before === null ? null : Math.min(0.99, before + 0.06),
    previousWinProbability: before, previousTeam: m.home, previousOpponent: m.away
  });
  this.queue.unshift(e);   // test alerts skip the delay
  this.changed();
};

/// Picks the newest snapshot that is at least alertDelaySeconds old.
ScoreTracker.prototype.updateDisplaySnapshot = function () {
  var cutoff = Date.now() - this.alertDelaySeconds * 1000;
  this.history = this.history.filter(function (h) { return h.at >= cutoff - 120000; });
  var chosen = null;
  for (var i = this.history.length - 1; i >= 0; i--) {
    if (this.history[i].at <= cutoff) { chosen = this.history[i].snapshot; break; }
  }
  if (!chosen && !this.displaySnapshot && this.history.length) chosen = this.history[0].snapshot;
  if (chosen && chosen !== this.displaySnapshot) {
    this.displaySnapshot = chosen;
    this.changed();
  }
};

// MARK: Diffing

/// `baseline` holds each player's points (and stats) as of their last alert; a player alerts
/// once their points have moved by at least `threshold` from it, and the baseline then moves up.
/// `favorites` holds each matchup's last real favorite, so A -> 50/50 -> B is a lead change.
ScoreTracker.diff = function (old, snap, filter, rawThreshold, baseline, favorites) {
  var oldById = {};
  old.matchups.forEach(function (m) { oldById[m.id] = m; });
  var threshold = Math.max(rawThreshold, 0.01);
  var events = [];

  snap.matchups.forEach(function (m) {
    var om = oldById[m.id];
    if (!om) return;
    var matchupHadAlert = false;

    matchupTeams(m).forEach(function (team) {
      var oldTeam = matchupTeam(om, team.id);
      if (!filter.allowsTeam(team.id) || !oldTeam) return;
      var before = {}, beforeStats = {};
      oldTeam.starters.forEach(function (p) { before[p.id] = p.points; beforeStats[p.id] = p.stats; });

      var changes = [];
      team.starters.forEach(function (p) {
        var key = team.id + '-' + p.id;
        var now = { points: p.points, stats: p.stats };
        if (before[p.id] === undefined) { baseline[key] = now; return; }   // lineup swap: no alert
        var from = baseline[key] || { points: before[p.id], stats: beforeStats[p.id] || {} };
        if (!filter.allowsPlayer(p)) { baseline[key] = now; return; }     // filtered out: don't save up
        var d = roundTo(p.points - from.points, 2);
        if (Math.abs(d) >= threshold) {
          changes.push({ player: p, delta: d, play: PlayType.label(from.stats, p.stats, p.position) });
          baseline[key] = now;
        } else if (!baseline[key]) {
          baseline[key] = from;
        }
      });
      changes.sort(function (a, b) { return Math.abs(b.delta) - Math.abs(a.delta); });

      // One alert per player, biggest change first.
      changes.forEach(function (change) {
        matchupHadAlert = true;
        events.push(makeEvent({
          kind: 'scoring', changes: [change], team: team,
          opponent: matchupOpponent(m, team.id),
          winProbability: matchupWinProbability(m, team.id),
          previousWinProbability: matchupWinProbability(om, team.id),
          previousTeam: oldTeam, previousOpponent: matchupOpponent(om, team.id)
        }));
      });
    });

    // Lead change = the favorite flips: ESPN's win probability crosses 50%.
    // Compared with the last real favorite, not just the last poll, so A -> 50/50 -> B
    // counts; A -> 50/50 -> A and a first lean away from 50/50 don't.
    var was = favorites[m.id] !== undefined ? favorites[m.id] : matchupFavorite(om);
    var now = matchupFavorite(m);
    if (now !== null) favorites[m.id] = now;
    var leader = now !== null ? matchupTeam(m, now) : null;
    if (Config.alertOnLeadChange && was !== null && now !== null && was !== now && leader &&
        matchupTeams(m).some(function (t) { return filter.allowsTeam(t.id); }) &&
        (filter.proTeamIds === null || matchupHadAlert)) {
      events.push(makeEvent({
        kind: 'leadChange', changes: [], team: leader, opponent: matchupOpponent(m, now),
        winProbability: matchupWinProbability(m, now),
        previousWinProbability: matchupWinProbability(om, now),
        previousTeam: matchupTeam(om, now), previousOpponent: matchupOpponent(om, now)
      }));
    }
  });
  return events;
};

/// Every player's point change gets its own card, shown in order, one after another.
ScoreTracker.prototype.enqueue = function (events) {
  var ready = Date.now() + this.alertDelaySeconds * 1000;
  var self = this;
  events.forEach(function (e) { e.readyAt = ready; self.queue.push(e); });
};

ScoreTracker.prototype.showNextAlert = async function () {
  this.updateDisplaySnapshot();
  var next = this.queue[0];
  if (!next || next.readyAt > Date.now()) {
    // Nothing ready yet (empty, or still being held back by the alert delay).
    await sleep(300);
    return;
  }
  var event = this.queue.shift();
  this.currentEvent = event;
  this.currentEventStartedAt = Date.now();
  this.recent.unshift(eventTickerText(event));
  this.recent = this.recent.slice(0, 5);
  this.changed();

  // Hold the alert until just before its fade-out. If another alert is already waiting,
  // go straight to it (no fade, no idle tile in between); otherwise fade out and rest.
  var full = Config.alertSeconds(event.kind === 'leadChange');
  await sleep((full - Config.fadeOutSeconds) * 1000);
  next = this.queue[0];
  if (next && next.readyAt <= Date.now() + Config.fadeOutSeconds * 1000) return;
  await sleep(Config.fadeOutSeconds * 1000);
  this.currentEvent = null;
  this.changed();
  await sleep(400);
};
