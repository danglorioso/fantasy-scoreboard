// Data shapes and helpers. Mirrors FantasyOverlay/Models.swift.
//
// Player:  { id, name, position, points, projected, proTeamId, headshotURL, stats }
// Team:    { id, name, abbrev, points, starters: [Player], projectedTotal }
// Matchup: { id, home: Team, away: Team|null, homeWinProbability: number|null }
// Snapshot:{ week, matchups: [Matchup], games: [Game] }
// Game:    { id, name, teamIds: [int], remaining, detail }
// Event:   { id, readyAt, kind: 'scoring'|'leadChange', changes: [{player, delta, play}],
//            team, opponent, winProbability, previousWinProbability, previousTeam, previousOpponent }

var Store = {
  get: function (key, fallback) {
    try {
      var v = window.localStorage.getItem(key);
      return v === null ? fallback : JSON.parse(v);
    } catch (e) { return fallback; }
  },
  set: function (key, value) {
    try {
      if (value === undefined || value === null) window.localStorage.removeItem(key);
      else window.localStorage.setItem(key, JSON.stringify(value));
    } catch (e) { /* storage unavailable: settings just won't persist */ }
  }
};

function roundTo(x, places) {
  var m = Math.pow(10, places);
  return Math.round(x * m) / m;
}
function clamp01(x) { return Math.min(1, Math.max(0, x)); }
function fmt1(x) { return x.toFixed(1); }
/// "+6.0", "-2.0", "+0.40" (two decimals for tiny yardage ticks)
function signedString(x) {
  var s = (Math.abs(x) < 1 && x !== 0) ? x.toFixed(2) : x.toFixed(1);
  return (x >= 0 ? '+' : '') + s;
}
/// Like signedString, with a real minus sign for big display text.
function displaySigned(x) { return signedString(x).replace('-', '−'); }

function playerShortName(p) {
  if (p.position === 'D/ST') return p.name;
  var parts = p.name.split(' ').filter(function (s) { return s.length; });
  if (parts.length < 2) return p.name;
  return parts[0].charAt(0) + '. ' + parts.slice(1).join(' ');
}

/// Short team names. Saved on this TV; Config.teamNicknames supplies defaults.
var Nicknames = {
  maxLength: 8,
  key: function (teamName) { return 'nickname.' + teamName; },
  saved: function (teamName) { return Store.get(Nicknames.key(teamName), ''); },
  nickname: function (teamName) {
    var typed = String(Nicknames.saved(teamName)).trim();
    if (typed) return typed;
    var preset = Config.teamNicknames[teamName];
    return preset ? preset : null;
  },
  set: function (value, teamName) {
    var trimmed = String(value).slice(0, Nicknames.maxLength);
    Store.set(Nicknames.key(teamName), trimmed.trim() ? trimmed : null);
  }
};

function teamLabel(t) { return Nicknames.nickname(t.name) || t.abbrev; }

function matchupTeams(m) { return m.away ? [m.home, m.away] : [m.home]; }
function matchupTeam(m, id) {
  var ts = matchupTeams(m);
  for (var i = 0; i < ts.length; i++) if (ts[i].id === id) return ts[i];
  return null;
}
function matchupOpponent(m, id) { return m.home.id === id ? m.away : m.home; }
function matchupWinProbability(m, teamId) {
  if (m.homeWinProbability === null || m.homeWinProbability === undefined) return null;
  return teamId === m.home.id ? m.homeWinProbability : 1 - m.homeWinProbability;
}
function matchupLeaderId(m) {
  if (!m.away) return null;
  if (m.home.points > m.away.points + 0.001) return m.home.id;
  if (m.away.points > m.home.points + 0.001) return m.away.id;
  return null;
}
/// The team ESPN gives better than 50% to win (null if unknown or exactly even).
function matchupFavorite(m) {
  var p = m.homeWinProbability;
  if (p === null || p === undefined || !m.away) return null;
  if (p > 0.5) return m.home.id;
  if (p < 0.5) return m.away.id;
  return null;
}
function snapshotAllTeams(s) {
  var out = [];
  s.matchups.forEach(function (m) { out = out.concat(matchupTeams(m)); });
  return out.sort(function (a, b) { return a.name.toLowerCase().localeCompare(b.name.toLowerCase()); });
}

/// Which alerts to show. Empty teamIds = everything; proTeamIds null = all games.
function makeFilter(teamIds, proTeamIds) {
  return {
    teamIds: teamIds,
    proTeamIds: proTeamIds,
    allowsTeam: function (id) { return teamIds.length === 0 || teamIds.indexOf(id) >= 0; },
    allowsPlayer: function (p) { return !proTeamIds || proTeamIds.indexOf(p.proTeamId) >= 0; }
  };
}

/// Works out what kind of play produced a point change from a player's stat totals.
/// Same ESPN stat ids and rules as PlayType in Models.swift.
var PlayType = {
  label: function (before, after, position) {
    if (!after || Object.keys(after).length === 0) return null;
    before = before || {};
    function d(id) { return (after[id] || 0) - (before[id] || 0); }
    function n(id) { return Math.round(d(id)); }
    function yds(id) { return Math.round(d(id)) + ' YDS'; }
    function times(count, one, many) { return count > 1 ? count + ' ' + many : one; }

    if (position === 'D/ST') {
      if (n('104') > 0) return 'PICK SIX';
      if (n('103') > 0) return 'FUMBLE RETURN TD';
      if (n('101') > 0 || n('102') > 0) return 'RETURN TD';
      if (n('93') > 0) return 'BLOCKED KICK TD';
      if (n('98') > 0) return 'SAFETY';
      if (n('95') > 0) return times(n('95'), 'INTERCEPTION', 'INTERCEPTIONS');
      if (n('96') > 0) return 'FUMBLE RECOVERY';
      if (n('99') > 0) return times(n('99'), 'SACK', 'SACKS');
      return null;
    }
    if (position === 'K') {
      if (n('74') > 0) return 'FIELD GOAL · 50+ YDS';
      if (n('77') > 0) return 'FIELD GOAL · 40–49 YDS';
      if (n('83') > 0 || n('80') > 0) return times(Math.max(n('83'), n('80')), 'FIELD GOAL', 'FIELD GOALS');
      if (n('86') > 0) return times(n('86'), 'EXTRA POINT', 'EXTRA POINTS');
      return null;
    }
    if (n('43') > 0) return d('42') > 0 ? 'TOUCHDOWN · ' + yds('42') : 'TOUCHDOWN';
    if (n('25') > 0) return d('24') > 0 ? 'TOUCHDOWN · ' + yds('24') : 'TOUCHDOWN';
    if (n('4') > 0) {
      var label = times(n('4'), 'TD PASS', 'TD PASSES');
      return d('3') > 0 ? label + ' · ' + yds('3') : label;
    }
    if (n('20') > 0) return times(n('20'), 'INTERCEPTION', 'INTERCEPTIONS');
    if (n('72') > 0) return 'FUMBLE LOST';
    if (n('19') + n('26') + n('44') > 0) return '2-PT CONVERSION';
    if (n('53') > 0) return times(n('53'), 'RECEPTION', 'CATCHES') + ' · ' + yds('42');
    if (Math.abs(d('24')) >= 1) return 'RUSH · ' + yds('24');
    if (Math.abs(d('3')) >= 1) return 'PASSING · ' + yds('3');
    if (Math.abs(d('42')) >= 1) return 'RECEIVING · ' + yds('42');
    return null;
  }
};

function eventTotalDelta(e) {
  if (e.kind !== 'scoring') return 0;
  return e.changes.reduce(function (s, c) { return s + c.delta; }, 0);
}
function eventTickerText(e) {
  if (e.kind === 'scoring') {
    var top = e.changes.length ? ' · ' + playerShortName(e.changes[0].player) + ' ' + signedString(e.changes[0].delta) : '';
    return teamLabel(e.team) + ' ' + signedString(eventTotalDelta(e)) + top;
  }
  return teamLabel(e.team) + ' takes the lead' + (e.opponent ? ' vs ' + teamLabel(e.opponent) : '');
}

/// ESPN's NFL team ids, for D/ST logos.
var NFLTeams = {
  abbrev: {
    1: 'atl', 2: 'buf', 3: 'chi', 4: 'cin', 5: 'cle', 6: 'dal', 7: 'den', 8: 'det',
    9: 'gb', 10: 'ten', 11: 'ind', 12: 'kc', 13: 'lv', 14: 'lar', 15: 'mia', 16: 'min',
    17: 'ne', 18: 'no', 19: 'nyg', 20: 'nyj', 21: 'phi', 22: 'ari', 23: 'pit', 24: 'lac',
    25: 'sf', 26: 'sea', 27: 'tb', 28: 'wsh', 29: 'car', 30: 'jax', 33: 'bal', 34: 'hou'
  },
  logoURL: function (proTeamId) {
    var a = NFLTeams.abbrev[proTeamId];
    return a ? 'https://a.espncdn.com/i/teamlogos/nfl/500/' + a + '.png' : null;
  }
};

var ESPNPosition = {
  name: function (id) {
    return { 1: 'QB', 2: 'RB', 3: 'WR', 4: 'TE', 5: 'K', 16: 'D/ST' }[id] || '';
  }
};

/// A stable, distinct color per fantasy team (same palette as the Apple TV app).
var TeamColors = {
  palette: [
    [0.16, 0.45, 0.88], [0.82, 0.24, 0.24], [0.56, 0.30, 0.82], [0.93, 0.52, 0.10],
    [0.08, 0.60, 0.56], [0.86, 0.30, 0.62], [0.32, 0.58, 0.20], [0.74, 0.58, 0.08],
    [0.36, 0.42, 0.54], [0.62, 0.36, 0.20], [0.20, 0.32, 0.70], [0.66, 0.18, 0.40]
  ],
  rgb: function (teamId) {
    var n = TeamColors.palette.length;
    return TeamColors.palette[((teamId % n) + n) % n];
  },
  css: function (c, alpha) {
    var r = Math.round(c[0] * 255), g = Math.round(c[1] * 255), b = Math.round(c[2] * 255);
    return alpha === undefined ? 'rgb(' + r + ',' + g + ',' + b + ')' : 'rgba(' + r + ',' + g + ',' + b + ',' + alpha + ')';
  },
  color: function (teamId, alpha) { return TeamColors.css(TeamColors.rgb(teamId), alpha); },
  /// A pale tint of the team color, readable as text on a dark background.
  light: function (teamId) {
    var c = TeamColors.rgb(teamId), w = 0.55;
    return TeamColors.css([c[0] + (1 - c[0]) * w, c[1] + (1 - c[1]) * w, c[2] + (1 - c[2]) * w]);
  }
};

var nextEventId = 1;
function makeEvent(fields) {
  fields.id = nextEventId++;
  fields.readyAt = 0;
  return fields;
}
