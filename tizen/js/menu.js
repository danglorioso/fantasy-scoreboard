// Settings, driven by the remote. Mirrors FantasyOverlay/Selectionview.swift and the Apple
// TV app's main screen, plus Samsung-only options (widget position/size, video input).
//
// OK opens it. Up/down move, left/right (or OK) change a value, Back goes back/closes.

function pointLabel(value) {
  var r = Math.round(value * 100) / 100;
  var num = String(parseFloat(r.toFixed(2)));
  var unit = r === 1 ? 'point' : 'points';
  if (r < 0.015) return num + ' ' + unit + ' (any change)';
  if (r === 6) return num + ' ' + unit + ' (touchdowns)';
  return num + ' ' + unit;
}

function withValue(options, v) {
  var out = options.slice();
  if (!out.some(function (o) { return Math.abs(o - v) < 0.0001; })) { out.push(v); out.sort(function (a, b) { return a - b; }); }
  return out;
}

function Menu(root, tracker, widget) {
  this.root = root;
  this.tracker = tracker;
  this.widget = widget;
  this.open = false;
  this.stack = [];       // [{ screen, focus, scroll }]
  this.editing = null;
  var self = this;
  tracker.onChange(function () { if (self.open && !self.editing) self.render(); });
}

Menu.prototype.show = function () {
  this.open = true;
  this.stack = [{ screen: 'main', focus: 0 }];
  this.root.style.display = 'block';
  this.render();
};
Menu.prototype.hide = function () {
  this.open = false;
  this.editing = null;
  this.root.style.display = 'none';
  this.root.innerHTML = '';
};

Menu.prototype.top = function () { return this.stack[this.stack.length - 1]; };

/// Items for a screen. Each: { type: 'header'|'note'|'action'|'choice'|'toggle'|'link'|'input', ... }
Menu.prototype.items = function (screen) {
  var t = this.tracker, w = this.widget, self = this, snap = t.snapshot;
  var vol = { 0: 'Off', 0.3: 'Low', 0.6: 'Medium', 1: 'High' };
  if (screen === 'main') {
    var items = [
      { type: 'status' },
      { type: 'header', text: 'Scoreboard' },
      { type: 'toggle', label: 'Show scoreboard', value: w.visible, set: function (v) { w.setVisible(v); } },
      { type: 'choice', label: 'Position', options: Widget.positions, value: w.position,
        text: function (v) { return Widget.positionNames[v]; }, set: function (v) { w.setPosition(v); } },
      { type: 'choice', label: 'Size', options: Widget.sizes, value: w.size,
        text: function (v) { return Widget.sizeNames[v]; }, set: function (v) { w.setSize(v); } }
    ];
    if (LiveTV.available() && LiveTV.sources.length > 1) {
      items.push({ type: 'action', label: 'Video input', value: LiveTV.sourceName(),
        run: function () { LiveTV.nextSource(function () { self.render(); }); } });
    }
    items = items.concat([
      { type: 'header', text: 'Alerts' },
      { type: 'choice', label: 'Minimum point change', options: withValue(Config.pointChangeOptions, t.minimumPointChange),
        value: t.minimumPointChange, text: pointLabel, set: function (v) { t.setMinimumPointChange(v); } },
      { type: 'input', label: 'Exact minimum', placeholder: 'e.g. 0.25', value: '', inputmode: 'decimal',
        commit: function (text) {
          var v = parseFloat(String(text).replace(',', '.').trim());
          if (v > 0) t.setMinimumPointChange(Math.max(0.01, Math.round(v * 100) / 100));
        } },
      { type: 'choice', label: 'Alert delay', options: withValue(Config.alertDelayOptions, t.alertDelaySeconds),
        value: t.alertDelaySeconds, text: function (v) { return v === 0 ? 'Off' : v + ' seconds'; },
        set: function (v) { t.setAlertDelaySeconds(v); } },
      { type: 'note', text: 'Minimum point change: players alert once their points move by at least this much; smaller gains add up until they reach it. Alert delay: holds alerts and the between-alerts scores back so they don’t get ahead of the game on TV.' },
      { type: 'header', text: 'Sound' },
      { type: 'choice', label: 'Lead change sound', options: [0, 0.3, 0.6, 1], value: t.soundVolume,
        text: function (v) { return vol[v] || Math.round(v * 100) + '%'; }, set: function (v) { t.setSoundVolume(v); } },
      { type: 'action', label: 'Preview sound', run: function () { Sound.play(t.soundVolume); } },
      { type: 'header', text: 'Teams & games' },
      { type: 'link', label: 'Fantasy teams', value: t.selectedTeamIds.length ? t.selectedTeamIds.length + ' selected' : 'All', screen: 'teams' },
      { type: 'link', label: 'Team nicknames', value: this.nicknameSummary(), screen: 'nicknames' },
      { type: 'link', label: 'NFL games', value: this.gameSummary(), screen: 'games' },
      { type: 'header', text: 'Testing' },
      { type: 'toggle', label: 'Demo mode (fake scores)', value: t.demoMode, set: function (v) { t.setDemoMode(v); } },
      { type: 'action', label: 'Send test alert', run: function () { t.sendTestAlert(); self.hide(); } },
      { type: 'action', label: 'Refresh now', run: function () { t.pollOnce(); } },
      { type: 'note', text: 'OK opens this menu. Channel up/down and the number keys change channels (use – for subchannels, like 7–1). Red hides or shows the scoreboard.' },
      { type: 'action', label: 'Exit app', run: function () { App.exit(); } }
    ]);
    return items;
  }
  if (screen === 'teams') {
    var teams = snap ? snapshotAllTeams(snap) : [];
    return [{ type: 'header', text: 'Fantasy teams' },
      { type: 'action', label: (t.selectedTeamIds.length ? '' : '✓ ') + 'All teams', run: function () { t.clearTeams(); } }]
      .concat(teams.map(function (team) {
        return { type: 'toggle', label: team.name, detail: teamLabel(team), value: t.selectedTeamIds.indexOf(team.id) >= 0,
          set: function () { t.toggleTeam(team.id); } };
      }))
      .concat([{ type: 'note', text: 'Only alert for these teams. Nothing selected = all teams.' }]);
  }
  if (screen === 'nicknames') {
    var all = snap ? snapshotAllTeams(snap) : [];
    return [{ type: 'header', text: 'Team nicknames' }]
      .concat(all.map(function (team) {
        return { type: 'input', label: team.name, placeholder: 'ESPN: ' + team.abbrev, value: Nicknames.saved(team.name),
          maxLength: Nicknames.maxLength, commit: function (text) { Nicknames.set(text, team.name); t.changed(); } };
      }))
      .concat([{ type: 'note', text: 'Up to ' + Nicknames.maxLength + ' characters. Leave blank to use ESPN’s abbreviation.' }]);
  }
  if (screen === 'games') {
    var games = (snap && snap.games) || [];
    return [{ type: 'header', text: 'NFL games this week' },
      { type: 'action', label: (t.selectedGameIds.length ? '' : '✓ ') + 'All games', run: function () { t.clearGames(); } }]
      .concat(games.map(function (g) {
        return { type: 'toggle', label: g.name, detail: g.detail, value: t.selectedGameIds.indexOf(g.id) >= 0,
          set: function () { t.toggleGame(g.id); } };
      }))
      .concat([{ type: 'note', text: 'Only alert for players in these games. Nothing selected = all games.' }]);
  }
  return [];
};

Menu.prototype.nicknameSummary = function () {
  var teams = this.tracker.snapshot ? snapshotAllTeams(this.tracker.snapshot) : [];
  var set = teams.filter(function (t) { return Nicknames.nickname(t.name) !== null; }).length;
  return set === 0 ? 'None' : set + ' of ' + teams.length;
};
Menu.prototype.gameSummary = function () {
  var t = this.tracker;
  var live = ((t.snapshot && t.snapshot.games) || []).filter(function (g) { return t.selectedGameIds.indexOf(g.id) >= 0; }).length;
  return live === 0 ? 'All' : live + ' selected';
};

Menu.focusable = function (it) { return ['action', 'choice', 'toggle', 'link', 'input'].indexOf(it.type) >= 0; };

Menu.prototype.render = function () {
  var top = this.top(), items = this.items(top.screen), t = this.tracker;
  this.current = items;
  var focusables = [];
  items.forEach(function (it, i) { if (Menu.focusable(it)) focusables.push(i); });
  if (!focusables.length) top.focus = -1;
  else if (focusables.indexOf(top.focus) < 0) top.focus = focusables[Math.min(focusables.length - 1, Math.max(0, top.focusOrdinal || 0))];
  top.focusOrdinal = focusables.indexOf(top.focus);

  var panel = el('div', 'menu-panel');
  var title = el('div', 'menu-title', top.screen === 'main' ? 'Fantasy Scoreboard' : '‹ Settings');
  panel.appendChild(title);
  var list = el('div', 'menu-list');
  items.forEach(function (it, i) {
    var row;
    if (it.type === 'status') {
      row = el('div', 'menu-status');
      row.appendChild(el('div', '', t.statusLine() + ' · ' + t.selectionSummary()));
      row.appendChild(el('div', 'menu-sub', LiveTV.status));
      if (t.errorMessage) row.appendChild(el('div', 'menu-error', t.errorMessage));
    } else if (it.type === 'header') {
      row = el('div', 'menu-header', it.text);
    } else if (it.type === 'note') {
      row = el('div', 'menu-note', it.text);
    } else {
      row = el('div', 'menu-item' + (i === top.focus ? ' focused' : ''));
      var lab = el('div', 'menu-label', it.label);
      if (it.detail) lab.appendChild(el('span', 'menu-detail', ' ' + it.detail));
      row.appendChild(lab);
      var val = '';
      if (it.type === 'choice') val = '‹ ' + it.text(it.value) + ' ›';
      else if (it.type === 'toggle') val = it.value ? 'On' : 'Off';
      else if (it.type === 'link') val = (it.value || '') + '  ›';
      else if (it.type === 'input') val = it.value ? it.value : it.placeholder;
      else if (it.value) val = it.value;
      var v = el('div', 'menu-value' + (it.type === 'toggle' && it.value ? ' on' : '') + (it.type === 'input' && !it.value ? ' placeholder' : ''), val);
      row.appendChild(v);
      row.setAttribute('data-index', i);
    }
    list.appendChild(row);
  });
  panel.appendChild(list);
  this.root.innerHTML = '';
  this.root.appendChild(panel);

  // Keep the focused row in view.
  var f = list.querySelector('.focused');
  if (f) {
    var lh = list.clientHeight, ft = f.offsetTop - list.offsetTop;
    if (ft < list.scrollTop + 40) list.scrollTop = Math.max(0, ft - 120);
    else if (ft + f.offsetHeight > list.scrollTop + lh - 40) list.scrollTop = ft + f.offsetHeight - lh + 120;
  }
  this.list = list;
};

Menu.prototype.move = function (dir) {
  var top = this.top(), items = this.current, i = top.focus;
  for (;;) {
    i += dir;
    if (i < 0 || i >= items.length) {
      // At the ends, still scroll so notes at the very top/bottom can be read.
      if (this.list) this.list.scrollTop += dir * 120;
      return;
    }
    if (Menu.focusable(items[i])) break;
  }
  top.focus = i;
  this.render();
};

Menu.prototype.change = function (dir) {
  var it = this.current[this.top().focus];
  if (!it) return;
  if (it.type === 'choice') {
    var idx = -1;
    it.options.forEach(function (o, k) { if (o === it.value || (typeof o === 'number' && Math.abs(o - it.value) < 0.0001)) idx = k; });
    var n = (idx + dir + it.options.length) % it.options.length;
    it.set(it.options[n]);
  } else if (it.type === 'toggle') {
    it.set(!it.value);
  } else return;
  this.render();
};

Menu.prototype.activate = function () {
  var it = this.current[this.top().focus];
  if (!it) return;
  if (it.type === 'choice') return this.change(1);
  if (it.type === 'toggle') return this.change(1);
  if (it.type === 'link') { this.stack.push({ screen: it.screen, focus: 0 }); return this.render(); }
  if (it.type === 'action') { it.run(); if (this.open) this.render(); return; }
  if (it.type === 'input') return this.edit(it);
};

/// Text entry with the TV's on-screen keyboard.
Menu.prototype.edit = function (it) {
  var row = this.root.querySelector('.menu-item.focused .menu-value');
  if (!row) return;
  var input = document.createElement('input');
  input.type = 'text';
  input.className = 'menu-input';
  input.value = it.value || '';
  input.placeholder = it.placeholder || '';
  if (it.maxLength) input.maxLength = it.maxLength;
  if (it.inputmode) input.setAttribute('inputmode', it.inputmode);
  row.innerHTML = '';
  row.appendChild(input);
  this.editing = { item: it, input: input };
  input.focus();
};
Menu.prototype.finishEdit = function (save) {
  var e = this.editing;
  if (!e) return;
  this.editing = null;
  var value = e.input.value;
  e.input.blur();
  if (save) e.item.commit(value);
  this.render();
};

/// Returns true if the menu used the key.
Menu.prototype.handleKey = function (name, ev) {
  if (this.editing) {
    // 65376 = the on-screen keyboard's Done, 65385 = its Cancel.
    if (ev.keyCode === 65376 || name === 'enter') { this.finishEdit(true); return true; }
    if (ev.keyCode === 65385 || name === 'back' || name === 'escape') { this.finishEdit(false); return true; }
    return false;   // let the keyboard handle typing
  }
  if (!this.open) return false;
  switch (name) {
    case 'up': this.move(-1); return true;
    case 'down': this.move(1); return true;
    case 'left': this.change(-1); return true;
    case 'right': this.change(1); return true;
    case 'enter': this.activate(); return true;
    case 'back': case 'escape': case 'backspace':
      if (this.stack.length > 1) { this.stack.pop(); this.render(); } else this.hide();
      return true;
  }
  return false;
};
