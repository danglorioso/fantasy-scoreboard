// Demo mode: fake scoring every few seconds. Mirrors FantasyOverlay/DemoSource.swift.
// If your league is set up, the demo plays on your REAL teams and starters; only the
// scoring is made up. Otherwise it falls back to an invented league.

function DemoSource() {
  this.matchups = [];
  this.realGames = [];
  this.week = 11;
  this.loaded = false;
  this.ticks = 0;
}

function randInt(lo, hi) { return lo + Math.floor(Math.random() * (hi - lo + 1)); }
function randItem(a) { return a[Math.floor(Math.random() * a.length)]; }

DemoSource.prototype.loadIfNeeded = async function () {
  if (this.loaded) return;
  this.loaded = true;
  if (Config.isConfigured()) {
    try {
      var real = await new ESPNSource().fetchSnapshot();
      if (real.matchups.some(function (m) { return m.home.starters.length > 0; })) {
        this.matchups = real.matchups;
        this.realGames = real.games;
        this.week = real.week;
        return;
      }
    } catch (e) { /* fall back to the invented league */ }
  }
  this.matchups = DemoSource.inventedLeague();
};

/// A made-up play for this position: [fantasy points, stat changes], using PPR scoring.
DemoSource.randomPlay = function (position) {
  var y = randInt(4, 38), r = Math.floor(y / 3);
  switch (position) {
    case 'QB':
      return randItem([[4 + y * 0.04, { 4: 1, 3: y }], [y * 0.04, { 3: y }], [-2, { 20: 1 }], [r * 0.1, { 24: r }]]);
    case 'K':
      return randItem([[3, { 83: 1, 80: 1 }], [4, { 83: 1, 77: 1 }], [5, { 83: 1, 74: 1 }], [1, { 86: 1 }]]);
    case 'D/ST':
      return randItem([[1, { 99: 1 }], [2, { 95: 1 }], [6, { 104: 1, 95: 1 }], [2, { 96: 1 }]]);
    default:
      var q = Math.floor(y / 4);
      return randItem([[1 + y * 0.1, { 53: 1, 42: y }], [7 + y * 0.1, { 43: 1, 53: 1, 42: y }],
        [r * 0.1, { 24: r }], [6 + q * 0.1, { 25: 1, 24: q }], [-2, { 72: 1 }]]);
  }
};

DemoSource.inventedLeague = function () {
  var teamNames = [
    ['Gridiron Gurus', 'GURU'], ['Blitz Brigade', 'BLTZ'], ['End Zone Elite', 'EZE'],
    ['Pigskin Pirates', 'PIRT'], ['Hail Mary Heroes', 'HAIL'], ['Fourth & Long', '4TH'],
    ['Red Zone Rebels', 'RZR'], ['Sack Masters', 'SACK'], ['Two-Point Titans', '2PT'],
    ['Waiver Warriors', 'WAIV'], ['Bye Week Bandits', 'BYE'], ['Fumble Factory', 'FUMB']
  ];
  var surnames = ['Rivers', 'Bishop', 'Calloway', 'Dunmore', 'Ellison', 'Fairbanks', 'Garrity',
    'Holloway', 'Ingram', 'Jessup', 'Kincaid', 'Lockhart', 'Mercer', 'Navarro',
    'Oakes', 'Prescott', 'Quill', 'Ramsey', 'Sutter', 'Thibault', 'Upton', 'Vance'];
  var slots = ['QB', 'RB', 'RB', 'WR', 'WR', 'TE', 'RB', 'K', 'D/ST'];
  var nextId = 1;
  var teams = teamNames.map(function (t, i) {
    var starters = slots.map(function (pos) {
      var words = t[0].split(' ');
      var name = pos === 'D/ST' ? words[words.length - 1] + ' D/ST'
        : randItem('ABCDEFGHJKLMNPRST'.split('')) + '. ' + randItem(surnames);
      return {
        id: nextId++, name: name, position: pos,
        points: randInt(0, 60) / 10, projected: randInt(50, 200) / 10,
        proTeamId: randInt(1, 32), headshotURL: null, stats: {}
      };
    });
    return {
      id: i + 1, name: t[0], abbrev: t[1], starters: starters, projectedTotal: null,
      points: roundTo(starters.reduce(function (s, p) { return s + p.points; }, 0), 2)
    };
  });
  var out = [];
  for (var i = 0; i < teams.length; i += 2) {
    out.push({ id: i / 2 + 1, home: teams[i], away: teams[i + 1], homeWinProbability: null });
  }
  return out;
};

function cloneDeep(x) { return JSON.parse(JSON.stringify(x)); }

DemoSource.prototype.fetchSnapshot = async function () {
  await this.loadIfNeeded();
  if (!this.matchups.length) return { week: this.week, matchups: [], games: [] };
  // Work on fresh copies so the tracker's previous snapshot is never changed underneath it.
  this.matchups = cloneDeep(this.matchups);
  var plays = randInt(1, 3);
  for (var k = 0; k < plays; k++) {
    var m = randItem(this.matchups);
    var team = (Math.random() < 0.5 || !m.away) ? m.home : m.away;
    if (!team.starters.length) continue;
    var p = randItem(team.starters);
    var play = DemoSource.randomPlay(p.position);
    p.points = roundTo(p.points + play[0], 2);
    Object.keys(play[1]).forEach(function (id) { p.stats[id] = (p.stats[id] || 0) + play[1][id]; });
    team.points = roundTo(team.starters.reduce(function (s, x) { return s + x.points; }, 0), 2);
  }

  // Pretend the games run down over ~20 minutes of demo time.
  this.ticks += 1;
  var left = Math.max(0, 1 - this.ticks / 200);
  this.matchups.forEach(function (mm) { WinProbability.annotate(mm, function () { return left; }); });

  if (this.realGames.length) return { week: this.week, matchups: cloneDeep(this.matchups), games: this.realGames };

  // 16 fake NFL games: teams 1&2, 3&4, ... (players have random proTeamIds 1-32).
  var abbrevs = ['ARI', 'ATL', 'BAL', 'BUF', 'CAR', 'CHI', 'CIN', 'CLE', 'DAL', 'DEN', 'DET', 'GB',
    'HOU', 'IND', 'JAX', 'KC', 'LV', 'LAC', 'LAR', 'MIA', 'MIN', 'NE', 'NO', 'NYG',
    'NYJ', 'PHI', 'PIT', 'SF', 'SEA', 'TB', 'TEN', 'WSH'];
  var quarter = Math.min(4, 1 + Math.floor((1 - left) * 4));
  var games = [];
  for (var a = 1; a <= 31; a += 2) {
    games.push({ id: 'demo-' + a, name: abbrevs[a - 1] + ' @ ' + abbrevs[a], teamIds: [a, a + 1],
      remaining: left, detail: left > 0 ? 'Q' + quarter + ' (demo)' : 'Final (demo)' });
  }
  return { week: this.week, matchups: cloneDeep(this.matchups), games: games };
};
