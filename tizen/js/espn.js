// ESPN data. Mirrors FantasyOverlay/ESPNSource.swift and Winprobability.swift.

function httpGetJSON(url, headers, timeoutMs) {
  return new Promise(function (resolve, reject) {
    var xhr = new XMLHttpRequest();
    xhr.open('GET', url, true);
    xhr.timeout = timeoutMs || 15000;
    Object.keys(headers || {}).forEach(function (k) {
      try { xhr.setRequestHeader(k, headers[k]); } catch (e) { /* refused header: see ESPNSource */ }
    });
    xhr.onload = function () {
      if (xhr.status < 200 || xhr.status >= 300) {
        var err = new Error(ESPNSource.httpMessage(xhr.status));
        err.status = xhr.status;
        return reject(err);
      }
      try { resolve(JSON.parse(xhr.responseText)); } catch (e) {
        reject(new Error("Couldn't read ESPN response (not JSON). If this is your league, the cookies may be wrong."));
      }
    };
    xhr.onerror = function () { reject(new Error("Couldn't reach " + url.split('/')[2] + '. Check the TV’s internet connection.')); };
    xhr.ontimeout = function () { reject(new Error('Timed out reaching ' + url.split('/')[2] + '.')); };
    xhr.send();
  });
}

/// Talks to ESPN's (unofficial) fantasy v3 API, either directly (with your cookies) or
/// through your own server (Config.apiBase), which adds the cookies for you.
function ESPNSource() {
  this.meta = null;
  this.games = [];
  this.gamesFetchedAt = 0;
}

ESPNSource.httpMessage = function (code) {
  if (code === 401 || code === 403) {
    return Config.apiBase
      ? 'Your server or ESPN rejected the request (HTTP ' + code + '). Check apiToken on the TV and the cookies on the server.'
      : 'ESPN rejected the cookies (HTTP ' + code + '). Re-copy espn_s2 and SWID. If they work in curl, this TV may not send cookies itself: use your own server instead (tizen/server).';
  }
  if (code === 404) return 'League not found (HTTP 404). Check leagueID and season.';
  return 'ESPN returned HTTP ' + code + '.';
};

ESPNSource.prototype.get = function (views, scoringPeriod) {
  var q = views.map(function (v) { return 'view=' + encodeURIComponent(v); });
  if (scoringPeriod) q.push('scoringPeriodId=' + scoringPeriod);
  q.push('_=' + Date.now());   // never use a cached copy
  var path = 'seasons/' + Config.season + '/segments/0/leagues/' + Config.leagueID + '?' + q.join('&');
  if (Config.apiBase) {
    return httpGetJSON(Config.apiBase + '/espn/' + path,
      { 'Accept': 'application/json', 'Authorization': 'Bearer ' + Config.apiToken });
  }
  return httpGetJSON('https://lm-api-reads.fantasy.espn.com/apis/v3/games/ffl/' + path, {
    'Accept': 'application/json',
    'Cookie': 'espn_s2=' + Config.espnS2 + '; SWID=' + Config.swid
  });
};

ESPNSource.normalized = function (p) {
  if (p === null || p === undefined || p < 0) return null;
  return p > 1 ? Math.min(1, p / 100) : p;
};

ESPNSource.prototype.fetchSnapshot = async function () {
  if (!Config.isConfigured()) throw new Error('Fill in js/secrets.js (league ID + cookies or your server), or turn on Demo mode.');
  var now = Date.now();

  // 1) Which week is it + team names (cached; refreshed every few minutes)
  if (!this.meta || now - this.meta.fetchedAt > Config.metaRefreshSeconds * 1000) {
    try {
      var m = await this.get(['mStatus', 'mTeam'], null);
      var week = m.scoringPeriodId || 1;
      var teamsById = {};
      (m.teams || []).forEach(function (t) { teamsById[t.id] = t; });
      this.meta = {
        week: week,
        matchupPeriod: (m.status && m.status.currentMatchupPeriod) || week,
        teams: teamsById,
        fetchedAt: now
      };
    } catch (e) {
      if (!this.meta) throw e;   // keep using the cached copy otherwise
    }
  }
  var meta = this.meta;

  // 2) NFL game clocks for the win-probability estimate (cached; refreshed every 30 s)
  if (now - this.gamesFetchedAt > Config.clockRefreshSeconds * 1000) {
    try {
      this.games = await NFLGameClock.fetchGames();
      this.gamesFetchedAt = now;
    } catch (e) { /* keep the old list */ }
  }
  var clock = null;
  if (this.games.length) {
    clock = {};
    this.games.forEach(function (g) { g.teamIds.forEach(function (t) { clock[t] = g.remaining; }); });
  }

  // 3) Live box scores for this week (starters' fantasy points + projections)
  var live = await this.get(['mMatchupScore', 'mBoxscore', 'mScoreboard', 'mLiveScoring'], meta.week);
  var matchups = (live.schedule || [])
    .filter(function (m) { return m.matchupPeriodId === meta.matchupPeriod && m.home; })
    .map(function (m) {
      var matchup = {
        id: m.id,
        home: ESPNSource.teamScore(m.home, meta.teams, meta.week),
        away: m.away ? ESPNSource.teamScore(m.away, meta.teams, meta.week) : null,
        homeWinProbability: null
      };
      if (clock) {
        // Teams not on the scoreboard (bye) have nothing left to play.
        WinProbability.annotate(matchup, function (t) { return clock[t] === undefined ? 0 : clock[t]; });
      }
      // Prefer ESPN's own win probability; our estimate is only a fallback.
      var espn = ESPNSource.normalized(m.home.winProbability);
      if (espn === null && m.away) {
        var a = ESPNSource.normalized(m.away.winProbability);
        if (a !== null) espn = 1 - a;
      }
      if (espn !== null) matchup.homeWinProbability = espn;
      return matchup;
    });

  return { week: meta.week, matchups: matchups, games: this.games };
};

ESPNSource.teamScore = function (side, teams, week) {
  var entries = (side.rosterForCurrentScoringPeriod && side.rosterForCurrentScoringPeriod.entries) || [];
  var starters = entries
    .filter(function (e) { return e.lineupSlotId !== 20 && e.lineupSlotId !== 21; })   // 20 = bench, 21 = IR
    .map(function (e) {
      var pool = e.playerPoolEntry || {};
      var player = pool.player || {};
      var stats = player.stats || [];
      // statSourceId 0 = actual stats, 1 = ESPN projection
      var actual = null, projection = null;
      stats.forEach(function (s) {
        if (s.scoringPeriodId === week && s.statSourceId === 0 && !actual) actual = s;
        if (s.scoringPeriodId === week && s.statSourceId === 1 && !projection) projection = s;
      });
      var pts = actual && actual.appliedTotal !== undefined && actual.appliedTotal !== null
        ? actual.appliedTotal : (pool.appliedStatTotal || 0);
      var position = ESPNPosition.name(player.defaultPositionId);
      var proTeamId = player.proTeamId || 0;
      return {
        id: e.playerId,
        name: player.fullName || 'Player ' + e.playerId,
        position: position,
        points: roundTo(pts, 2),
        projected: (projection && projection.appliedTotal) || 0,
        proTeamId: proTeamId,
        headshotURL: position === 'D/ST' ? NFLTeams.logoURL(proTeamId)
          : 'https://a.espncdn.com/i/headshots/nfl/players/full/' + e.playerId + '.png',
        stats: (actual && actual.stats) || {}
      };
    });

  var total = starters.length === 0
    ? (side.totalPointsLive !== undefined && side.totalPointsLive !== null ? side.totalPointsLive : (side.totalPoints || 0))
    : starters.reduce(function (s, p) { return s + p.points; }, 0);

  var t = teams[side.teamId] || {};
  var fullName = t.name || [t.location, t.nickname].filter(Boolean).join(' ');
  var name = fullName || 'Team ' + side.teamId;
  return {
    id: side.teamId,
    name: name,
    abbrev: t.abbrev || name.slice(0, 4).toUpperCase(),
    points: roundTo(total, 2),
    starters: starters,
    projectedTotal: null
  };
};

/// Rough live win probability, only used when ESPN doesn't send its own (e.g. in the demo).
var WinProbability = {
  outlook: function (team, remaining) {
    var mean = 0, variance = 0;
    team.starters.forEach(function (p) {
      var left = clamp01(remaining(p.proTeamId));
      var proj = Math.max(p.projected, 0);
      mean += p.points + proj * left;
      var sd = 1.1 * Math.max(proj, 3) * Math.sqrt(left);
      variance += sd * sd;
    });
    return { mean: mean, variance: variance };
  },
  home: function (home, away, remaining) {
    var h = WinProbability.outlook(home, remaining), a = WinProbability.outlook(away, remaining);
    var diff = h.mean - a.mean, sd = Math.sqrt(h.variance + a.variance);
    if (sd < 0.05) return diff > 0.001 ? 1 : (diff < -0.001 ? 0 : 0.5);
    return WinProbability.normalCDF(diff / sd);
  },
  annotate: function (m, remaining) {
    m.home.projectedTotal = WinProbability.outlook(m.home, remaining).mean;
    if (m.away) {
      m.away.projectedTotal = WinProbability.outlook(m.away, remaining).mean;
      m.homeWinProbability = WinProbability.home(m.home, m.away, remaining);
    }
  },
  normalCDF: function (z) {
    // Abramowitz & Stegun 7.1.26 (error < 1.5e-7)
    var x = Math.abs(z) / Math.SQRT2, t = 1 / (1 + 0.3275911 * x);
    var y = 1 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t * Math.exp(-x * x);
    return z >= 0 ? 0.5 * (1 + y) : 0.5 * (1 - y);
  }
};

/// This week's NFL games + live clocks from ESPN's public scoreboard (no login needed).
var NFLGameClock = {
  fetchGames: async function () {
    var board = await httpGetJSON('https://site.api.espn.com/apis/site/v2/sports/football/nfl/scoreboard?_=' + Date.now(), {});
    return (board.events || []).filter(function (e) { return e.id; }).map(function (event) {
      var st = event.status || {}, type = st.type || {}, left;
      if (type.state === 'pre') left = 1;
      else if (type.state === 'post') left = 0;
      else if (type.state === 'in') {
        var period = st.period || 1, clock = st.clock || 0;
        left = period <= 4 ? ((4 - period) * 900 + clock) / 3600 : 0.02;   // OT
      } else left = 1;
      var comp = (event.competitions && event.competitions[0]) || {};
      var teamIds = (comp.competitors || [])
        .map(function (c) { return c.team && parseInt(c.team.id, 10); })
        .filter(function (x) { return !isNaN(x) && x; });
      return {
        id: event.id,
        name: event.shortName || event.name || 'Game ' + event.id,
        teamIds: teamIds,
        remaining: clamp01(left),
        detail: type.shortDetail || ''
      };
    });
  }
};
