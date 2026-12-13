// The floating scoreboard widget. Mirrors FantasyOverlay/ScoreboardView.swift and the alert
// animation timeline in PiPController.swift. Everything is laid out at 960x240 (the Apple TV's
// PiP video size) and scaled to the widget's size on screen.

var W = 960, H = 240;
var GROUND = 'rgb(11,13,18)';            // AlertCard.ground
var GREEN = 'rgb(51,184,77)', RED = 'rgb(219,56,56)';
var UP_GREEN = 'rgb(115,235,102)', DOWN_RED = 'rgb(255,107,107)';
var LEAD_TEXT = 'rgb(255,179,71)', GOLD = [0.96, 0.72, 0.24];

function el(tag, cls, text) {
  var e = document.createElement(tag);
  if (cls) e.className = cls;
  if (text !== undefined && text !== null) e.textContent = text;
  return e;
}

/// Shrinks a single-line element's font until it fits its box (SwiftUI's minimumScaleFactor).
function fitText(e, minScale) {
  var base = parseFloat(e.getAttribute('data-size') || window.getComputedStyle(e).fontSize);
  e.setAttribute('data-size', base);
  e.style.fontSize = base + 'px';
  var min = base * (minScale || 0.5), size = base;
  while (e.scrollWidth > e.clientWidth + 0.5 && size > min) {
    size = Math.max(min, size * 0.94);
    e.style.fontSize = size + 'px';
  }
}
function fitAll(root) {
  var list = root.querySelectorAll('[data-fit]');
  for (var i = 0; i < list.length; i++) fitText(list[i], parseFloat(list[i].getAttribute('data-fit')));
}

function percentInt(p) { return Math.round(clamp01(p) * 100); }
function easeOutBack(x) {
  var t = clamp01(x), c1 = 1.70158, c3 = c1 + 1;
  return 1 + c3 * Math.pow(t - 1, 3) + c1 * Math.pow(t - 1, 2);
}
function easeInOut(x) {
  var t = clamp01(x);
  return t < 0.5 ? 4 * t * t * t : 1 - Math.pow(-2 * t + 2, 3) / 2;
}
function lerp(a, b, t) { return a + (b - a) * t; }

function Widget(root, tracker) {
  this.root = root;
  this.tracker = tracker;
  this.stage = el('div', 'stage');
  this.idleLayer = el('div', 'layer idle');
  this.alertLayer = el('div', 'layer alert');
  this.stage.appendChild(this.idleLayer);
  this.stage.appendChild(this.alertLayer);
  root.appendChild(this.stage);
  this.idleKey = '';
  this.alert = null;      // { event, start, parts }
  this.visible = true;
  this.position = Store.get('widgetPosition', 'top-right');
  this.size = Store.get('widgetSize', 'medium');
  this.layout();

  var self = this;
  tracker.onChange(function () { self.sync(); });
  setInterval(function () { self.renderIdle(); }, 1000);   // idle page rotation
  (function frame() {
    self.animate();
    window.requestAnimationFrame(frame);
  })();
}

Widget.positions = ['top-right', 'top-left', 'bottom-right', 'bottom-left'];
Widget.positionNames = { 'top-right': 'Top right', 'top-left': 'Top left', 'bottom-right': 'Bottom right', 'bottom-left': 'Bottom left' };
Widget.sizes = ['small', 'medium', 'large'];
Widget.sizeNames = { small: 'Small', medium: 'Medium', large: 'Large' };

Widget.prototype.layout = function () {
  var w = Config.widgetWidths[this.size] || Config.widgetWidths.medium;
  var scale = w / W, m = Config.widgetMargin;
  var s = this.root.style;
  s.width = w + 'px';
  s.height = Math.round(H * scale) + 'px';
  s.borderRadius = Math.round(22 * scale / (680 / 960)) + 'px';
  s.top = s.bottom = s.left = s.right = 'auto';
  if (this.position.indexOf('top') === 0) s.top = m + 'px'; else s.bottom = m + 'px';
  if (this.position.indexOf('right') > 0) s.right = m + 'px'; else s.left = m + 'px';
  this.stage.style.transform = 'scale(' + scale + ')';
  s.display = this.visible ? 'block' : 'none';
};
Widget.prototype.setPosition = function (p) { this.position = p; Store.set('widgetPosition', p); this.layout(); };
Widget.prototype.setSize = function (z) { this.size = z; Store.set('widgetSize', z); this.layout(); };
Widget.prototype.setVisible = function (v) { this.visible = v; this.layout(); };

Widget.prototype.sync = function () {
  var e = this.tracker.currentEvent;
  if (e && (!this.alert || this.alert.event.id !== e.id)) {
    this.startAlert(e);
  } else if (!e && this.alert && this.alert.done) {
    this.alert = null;
    this.alertLayer.innerHTML = '';
  }
  this.renderIdle();
};

// MARK: Idle: one column per matchup

Widget.prototype.renderIdle = function () {
  var t = this.tracker;
  var shown = t.displaySnapshot || t.snapshot;
  var matchups = (shown && shown.matchups) || [];
  var per = Math.max(1, Config.idleColumns);
  var pages = Math.max(1, Math.ceil(matchups.length / per));
  var page = pages > 1 ? Math.floor(Date.now() / 1000 / Config.idlePageSeconds) % pages : 0;
  var pageItems = matchups.slice(page * per, page * per + per);
  var key = pageItems.map(function (m) {
    return teamLabel(m.home) + m.home.points + '-' + (m.away ? teamLabel(m.away) + m.away.points : '') + '@' +
      (m.homeWinProbability === null ? -1 : percentInt(m.homeWinProbability));
  }).join(',') + '|' + (matchups.length ? '' : (t.recent[0] || t.statusLine()));
  if (key === this.idleKey) return;
  this.idleKey = key;

  var layer = this.idleLayer;
  layer.innerHTML = '';
  if (!matchups.length) {
    var q = el('div', 'quiet');
    q.appendChild(el('span', 'quiet-ball', '🏈'));
    var txt = el('span', 'quiet-text', t.recent[0] || t.statusLine());
    txt.setAttribute('data-fit', '0.6');
    q.appendChild(txt);
    layer.appendChild(q);
    fitAll(layer);
    return;
  }
  var row = el('div', 'columns');
  pageItems.forEach(function (m, i) {
    row.appendChild(Widget.column(m));
    if (i < pageItems.length - 1) row.appendChild(el('div', 'divider'));
  });
  layer.appendChild(row);
  fitAll(layer);
};

Widget.column = function (m) {
  var a = m.home, b = m.away, pa = m.homeWinProbability;
  var col = el('div', 'column');
  var winner = null;
  if (b && pa !== null && pa !== undefined) {
    var pc = percentInt(pa);
    if (pc === 100) winner = a; else if (pc === 0) winner = b;
  }
  // Bright = the team ESPN favors; before a probability (or at exactly 50%) fall back to
  // points; a tie leaves both bright.
  var fav = matchupFavorite(m);
  if (fav === null) fav = matchupLeaderId(m);
  function leading(t, o) {
    if (winner) return winner.id === t.id;
    if (!o || fav === null) return true;
    return fav === t.id;
  }
  col.appendChild(Widget.row(a, leading(a, b), !!winner));
  if (b && winner) {
    var mid = el('div', 'col-mid');
    var badge = el('div', 'win-badge');
    badge.style.background = TeamColors.color(winner.id);
    badge.appendChild(el('span', 'check', '✓'));
    var bt = el('span', 'win-badge-text', teamLabel(winner) + ' WINS');
    bt.setAttribute('data-fit', '0.6');
    badge.appendChild(bt);
    mid.appendChild(badge);
    col.appendChild(mid);
    col.appendChild(Widget.row(b, leading(b, a), true));
  } else if (b) {
    var mid2 = el('div', 'col-mid');
    var has = pa !== null && pa !== undefined;
    mid2.appendChild(el('div', 'pct', has ? percentInt(pa) + '%' : '–'));
    var bar = el('div', 'prob-bar');
    if (has) {
      var left = el('div', 'prob-a'); left.style.width = (clamp01(pa) * 100) + '%';
      left.style.background = TeamColors.color(a.id);
      bar.style.background = TeamColors.color(b.id);
      bar.appendChild(left);
    }
    mid2.appendChild(bar);
    mid2.appendChild(el('div', 'pct', has ? (100 - percentInt(pa)) + '%' : '–'));   // always adds to 100
    col.appendChild(mid2);
    col.appendChild(Widget.row(b, leading(b, a), false));
  } else {
    col.appendChild(el('div', 'bye', 'BYE'));
  }
  return col;
};

Widget.row = function (t, isLeading, decided) {
  var r = el('div', 'team-row');
  r.style.opacity = isLeading ? 1 : (decided ? 0.45 : 0.72);
  var bar = el('div', 'team-bar'); bar.style.background = TeamColors.color(t.id);
  r.appendChild(bar);
  var name = el('div', 'team-label', teamLabel(t));
  name.setAttribute('data-fit', '0.5');
  r.appendChild(name);
  r.appendChild(el('div', 'team-score', fmt1(t.points)));   // never shrinks; the nickname does
  return r;
};

// MARK: Alerts

Widget.prototype.startAlert = function (e) {
  var layer = this.alertLayer;
  layer.innerHTML = '';
  var card = el('div', 'card');
  var content = el('div', 'card-content');
  var details = Widget.details(e);
  var burst = Widget.burst(e);
  content.appendChild(details.root);
  content.appendChild(burst.root);
  card.appendChild(content);
  layer.appendChild(card);
  fitAll(card);
  this.alert = { event: e, start: performance.now(), content: content, burst: burst, details: details, done: false };
  if (e.kind === 'leadChange') Sound.play(this.tracker.soundVolume);
  this.animate();
};

/// Works out intro/pulse/morph/settle/exit at `t` seconds into the alert, like
/// buildAlertTimeline in PiPController.swift.
Widget.timeline = function (e, t) {
  var lead = e.kind === 'leadChange';
  var intro = 7 / 30;
  var burstEnd = lead ? Math.max(intro + 0.3, Config.leadBurstSeconds) : Math.max(intro + 0.3, Config.burstSeconds);
  var slideEnd = burstEnd + Config.slideSeconds;
  var settleEnd = slideEnd + 0.6;
  var full = Config.alertSeconds(lead);
  var fadeStart = full - Config.fadeOutSeconds;
  var s = { intro: 1, morph: 1, settle: 1, exit: 0, pulse: 0 };
  if (t < intro) { s.intro = t / intro; s.morph = 0; s.settle = 0; }
  else if (t < burstEnd) {
    s.morph = 0; s.settle = 0;
    // Pulse ~1.6 times a second while it holds.
    if (lead) s.pulse = Math.sin((t - intro) * 2 * Math.PI * 1.6);
  } else if (t < slideEnd) { s.morph = (t - burstEnd) / Config.slideSeconds; s.settle = 0; }
  else if (t < settleEnd) s.settle = (t - slideEnd) / 0.6;
  else if (t >= fadeStart) s.exit = clamp01((t - fadeStart) / Config.fadeOutSeconds);
  s.finished = t >= full;
  return s;
};

Widget.prototype.animate = function () {
  var a = this.alert;
  if (!a || a.done) return;
  var e = a.event;
  var t = (performance.now() - a.start) / 1000;
  var s = Widget.timeline(e, t);
  // The tracker chains straight into the next alert at the fade; if it hasn't, hold the
  // finished card faded out until it clears currentEvent.
  if (s.finished) {
    s.exit = 1;
    a.done = true;
    if (!this.tracker.currentEvent || this.tracker.currentEvent.id !== e.id) { this.alert = null; this.alertLayer.innerHTML = ''; return; }
  }
  var m = easeInOut(s.morph);
  a.content.style.opacity = Math.min(1, s.intro * 3) * (1 - s.exit);
  a.details.root.style.transform = 'translateX(' + ((1 - m) * W) + 'px)';
  a.burst.root.style.transform = 'translateX(' + (-m * W) + 'px)';

  var grow = 0.3 + 0.7 * easeOutBack(s.intro);
  var flash = e.kind === 'leadChange' ? Math.max(0, s.pulse) : 0;
  if (e.kind === 'leadChange') {
    a.burst.root.style.background = 'rgb(' + Math.round(242 + 13 * flash) + ',' + Math.round(140 + 70 * flash) + ',' + Math.round(26 + 90 * flash) + ')';
    a.burst.glow.style.opacity = (0.34 + 0.2 * flash) / 0.34;
    a.burst.pill.style.transform = 'scale(' + grow + ')';
    a.burst.headline.style.transform = 'scale(' + (grow * (1 + 0.06 * flash)) + ')';
  } else {
    a.burst.inner.style.transform = 'scale(' + grow + ')';
  }

  // Win %: moves from its old value to the new one during the settle.
  var wp = a.details.win;
  if (wp) {
    var st = easeInOut(s.settle);
    var shown = lerp(wp.before, wp.now, st);
    wp.pct.textContent = Math.round(shown * 100) + '%';
    wp.fill.style.width = Math.max(14, wp.track.clientWidth * clamp01(shown)) + 'px';
    if (wp.delta) wp.delta.style.opacity = st;
  }
};

Widget.burst = function (e) {
  var lead = e.kind === 'leadChange';
  var root = el('div', 'burst');
  root.style.background = lead ? 'rgb(242,140,26)' : (eventTotalDelta(e) >= 0 ? GREEN : RED);
  var glow = el('div', 'glow ' + (lead ? 'glow-lead' : 'glow-score'));
  root.appendChild(glow);
  root.appendChild(el('div', 'vignette'));
  var out = { root: root, glow: glow };

  if (!lead) {
    var c = e.changes[0];
    var inner = el('div', 'burst-inner');
    var left = el('div', 'burst-left' + (c.play ? ' has-play' : ''));
    var big = el('div', 'burst-delta', displaySigned(c.delta));
    big.style.fontSize = (c.play ? 146 : 170) + 'px';
    big.setAttribute('data-fit', '0.5');
    left.appendChild(big);
    if (c.play) {
      var play = el('div', 'burst-play', c.play);
      play.style.fontSize = (c.play.length > 16 ? 24 : 28) + 'px';
      play.setAttribute('data-fit', '0.6');
      left.appendChild(play);
    }
    inner.appendChild(left);
    var right = el('div', 'burst-right');
    right.appendChild(Widget.headshot(c.player, 160));
    var nm = el('div', 'burst-name', playerShortName(c.player));
    nm.style.fontSize = Math.min(42, 180 / Math.max(1, playerShortName(c.player).length * 0.58)) + 'px';
    nm.setAttribute('data-fit', '0.5');
    right.appendChild(nm);
    inner.appendChild(right);
    root.appendChild(inner);
    out.inner = inner;
  } else {
    var stack = el('div', 'lead-stack');
    var pill = el('div', 'lead-pill', e.team.name);
    pill.setAttribute('data-fit', '0.5');
    var headline = el('div', 'lead-headline', 'LEAD CHANGE');
    headline.setAttribute('data-fit', '0.5');
    stack.appendChild(pill);
    stack.appendChild(headline);
    root.appendChild(stack);
    out.pill = pill; out.headline = headline;
  }
  return out;
};

/// The player's ESPN photo in a white ring, or a silhouette until it has loaded.
Widget.headshot = function (player, size) {
  var ring = el('div', 'headshot');
  ring.style.width = ring.style.height = size + 'px';
  if (player.headshotURL && HeadshotCache.ready(player.headshotURL)) {
    var img = el('img');
    img.src = player.headshotURL;
    ring.appendChild(img);
  } else {
    ring.appendChild(Widget.silhouette(size * 0.56));
  }
  return ring;
};
Widget.silhouette = function (size) {
  var s = el('div', 'silhouette');
  s.style.width = s.style.height = size + 'px';
  s.innerHTML = '<svg viewBox="0 0 24 24" width="100%" height="100%"><circle cx="12" cy="7" r="5" fill="rgba(255,255,255,0.75)"/>' +
    '<path d="M2 23c0-5.5 4.5-9 10-9s10 3.5 10 9z" fill="rgba(255,255,255,0.75)"/></svg>';
  return s;
};

Widget.scoreRow = function (t, highlighted) {
  var r = el('div', 'score-row');
  r.style.background = highlighted ? TeamColors.color(t.id, 0.30) : 'rgba(255,255,255,0.05)';
  r.style.color = highlighted ? '#fff' : 'rgba(255,255,255,0.85)';
  var bar = el('div', 'score-bar'); bar.style.background = TeamColors.color(t.id);
  r.appendChild(bar);
  var lbl = el('div', 'score-label', teamLabel(t));
  lbl.setAttribute('data-fit', '0.45');
  r.appendChild(lbl);
  r.appendChild(el('div', 'score-points', fmt1(t.points)));
  return r;
};

Widget.details = function (e) {
  var lead = e.kind === 'leadChange';
  var root = el('div', 'details');
  var left = el('div', 'details-scores');
  left.appendChild(Widget.scoreRow(e.team, true));
  if (e.opponent) left.appendChild(Widget.scoreRow(e.opponent, false));
  root.appendChild(left);

  var info = el('div', 'details-info' + (lead ? ' lead' : ''));
  if (lead) {
    var g = GOLD.map(function (x) { return Math.round(x * 255); }).join(',');
    info.style.background = 'linear-gradient(to right, rgba(' + g + ',0.30), rgba(' + g + ',0.10))';
    var line = el('div', 'gold-line'); line.style.background = 'rgb(' + g + ')';
    info.appendChild(line);
  }
  var team = el('div', 'd-team', e.team.name.toUpperCase());
  team.style.color = TeamColors.light(e.team.id);
  team.setAttribute('data-fit', '0.6');
  info.appendChild(team);

  if (!lead) {
    var c = e.changes[0];
    var name = el('div', 'd-player', playerShortName(c.player));
    name.setAttribute('data-fit', '0.5');
    info.appendChild(name);
    var line2 = el('div', 'd-change');
    var dlt = el('span', 'd-delta', displaySigned(c.delta));
    dlt.style.color = c.delta >= 0 ? UP_GREEN : DOWN_RED;
    line2.appendChild(dlt);
    line2.appendChild(el('span', 'd-total', '→ ' + fmt1(c.player.points) + ' pts'));
    line2.setAttribute('data-fit', '0.6');
    info.appendChild(line2);
  } else {
    info.appendChild(el('div', 'd-leads', 'LEADS'));
    if (e.opponent) {
      var opp = el('div', 'd-opp', e.opponent.name);
      opp.setAttribute('data-fit', '0.5');
      info.appendChild(opp);
    }
  }

  var out = { root: root, win: null };
  if (e.winProbability !== null && e.winProbability !== undefined) {
    var now = e.winProbability;
    var before = (e.previousWinProbability === null || e.previousWinProbability === undefined) ? now : e.previousWinProbability;
    var delta = Math.round((now - before) * 100);
    var row = el('div', 'd-win');
    row.appendChild(el('span', 'd-win-label', 'WIN'));
    var pct = el('span', 'd-win-pct', Math.round(before * 100) + '%');
    row.appendChild(pct);
    var deltaEl = null;
    if (delta !== 0) {
      deltaEl = el('span', 'd-win-delta', (delta > 0 ? '▲' : '▼') + Math.abs(delta));
      deltaEl.style.color = delta > 0 ? UP_GREEN : DOWN_RED;
      deltaEl.style.opacity = 0;
      row.appendChild(deltaEl);
    }
    var track = el('div', 'd-win-track');
    var fill = el('div', 'd-win-fill');
    fill.style.background = TeamColors.color(e.team.id);
    track.appendChild(fill);
    row.appendChild(track);
    info.appendChild(row);
    out.win = { now: now, before: before, pct: pct, delta: deltaEl, track: track, fill: fill };
  }
  root.appendChild(info);
  return out;
};
