// Live TV behind the app, the lead-change sound, and the remote's keys.
//
// Samsung doesn't let an app float over other apps. Instead, this app shows the TV's own
// tuner (or an HDMI input) full screen *behind* the page with the TVWindow API, and draws
// the widget on top. The page background stays transparent so the picture shows through.

var Sound = {
  audio: null,
  play: function (volume) {
    if (!(volume > 0)) return;
    try {
      if (!Sound.audio) Sound.audio = new Audio('sounds/LeadChangeAirHorn.m4a');
      Sound.audio.volume = Math.min(1, volume);
      Sound.audio.currentTime = 0;
      var p = Sound.audio.play();
      if (p && p.catch) p.catch(function () {});
    } catch (e) { /* no sound */ }
  }
};

var LiveTV = {
  available: function () { return !!(window.tizen && tizen.tvwindow); },
  status: 'Live TV: starting…',
  sources: [],
  sourceIndex: 0,

  start: function (done) {
    if (!LiveTV.available()) {
      LiveTV.status = 'Live TV: not available here (browser preview)';
      document.body.classList.add('no-tv');
      if (done) done();
      return;
    }
    LiveTV.loadSources(function () {
      var saved = Store.get('videoSource', null);
      LiveTV.sourceIndex = 0;
      LiveTV.sources.forEach(function (s, i) {
        if (saved && s.type === saved.type && s.number === saved.number) LiveTV.sourceIndex = i;
      });
      LiveTV.show(done);
    });
  },

  /// Connected video inputs, TV tuner first (from the TV's system info).
  loadSources: function (done) {
    try {
      tizen.systeminfo.getPropertyValue('VIDEOSOURCE', function (info) {
        var list = (info.connected || []).map(function (s) { return { type: s.type, number: s.number }; });
        list.sort(function (a, b) { return (a.type === 'TV' ? 0 : 1) - (b.type === 'TV' ? 0 : 1); });
        LiveTV.sources = list.length ? list : [{ type: 'TV', number: 1 }];
        done();
      }, function () { LiveTV.sources = [{ type: 'TV', number: 1 }]; done(); });
    } catch (e) { LiveTV.sources = [{ type: 'TV', number: 1 }]; done(); }
  },

  currentSource: function () { return LiveTV.sources[LiveTV.sourceIndex] || { type: 'TV', number: 1 }; },
  sourceName: function (s) {
    s = s || LiveTV.currentSource();
    return s.type === 'TV' ? 'TV (antenna)' : s.type + ' ' + s.number;
  },

  show: function (done) {
    var src = LiveTV.currentSource();
    function shown() {
      LiveTV.status = 'Live TV: ' + LiveTV.sourceName(src);
      if (done) done();
    }
    function showWindow() {
      try {
        tizen.tvwindow.show(shown, function (err) {
          LiveTV.status = 'Live TV error: ' + (err && err.message ? err.message : err);
          if (done) done();
        }, ['0px', '0px', '1920px', '1080px'], 'MAIN', 'BEHIND');
      } catch (e) { LiveTV.status = 'Live TV error: ' + e.message; if (done) done(); }
    }
    try {
      tizen.tvwindow.setSource(src, showWindow, function () { showWindow(); }, 'MAIN');
    } catch (e) { showWindow(); }
  },

  nextSource: function (done) {
    if (!LiveTV.sources.length) return;
    LiveTV.sourceIndex = (LiveTV.sourceIndex + 1) % LiveTV.sources.length;
    Store.set('videoSource', LiveTV.currentSource());
    LiveTV.show(done);
  },

  tuneCallbacks: function () {
    return { onsuccess: function () {}, onnosignal: function () {}, onprograminforeceived: function () {} };
  },
  channelUp: function () {
    try { tizen.tvchannel.tuneUp(LiveTV.tuneCallbacks(), function () {}, 'ALL', 'MAIN'); } catch (e) {}
  },
  channelDown: function () {
    try { tizen.tvchannel.tuneDown(LiveTV.tuneCallbacks(), function () {}, 'ALL', 'MAIN'); } catch (e) {}
  },
  /// "7" or "7-1" (major-minor, for digital subchannels).
  tune: function (text) {
    var parts = text.split('-'), major = parseInt(parts[0], 10);
    if (isNaN(major)) return;
    var ch = { major: major };
    if (parts.length > 1 && parts[1] !== '') ch.minor = parseInt(parts[1], 10);
    try { tizen.tvchannel.tune(ch, LiveTV.tuneCallbacks(), function () {}, 'MAIN'); } catch (e) {}
  }
};

/// Remote keys. Volume and mute are left to the TV so they keep working as usual.
var Keys = {
  codes: { left: 37, up: 38, right: 39, down: 40, enter: 13, back: 10009, backspace: 8, escape: 27 },
  extra: ['ChannelUp', 'ChannelDown', 'Minus', 'ColorF0Red', 'ColorF1Green', 'ColorF2Yellow', 'ColorF3Blue',
          '0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'Info'],
  map: {},

  register: function () {
    if (!(window.tizen && tizen.tvinputdevice)) {
      // Browser preview: keyboard stand-ins.
      Keys.map = { 33: 'ChannelUp', 34: 'ChannelDown', 189: 'Minus', 82: 'ColorF0Red', 71: 'ColorF1Green',
                   89: 'ColorF2Yellow', 66: 'ColorF3Blue', 73: 'Info' };
      for (var d = 0; d <= 9; d++) Keys.map[48 + d] = String(d);
      return;
    }
    Keys.extra.forEach(function (name) {
      try {
        tizen.tvinputdevice.registerKey(name);
        var k = tizen.tvinputdevice.getKey(name);
        if (k) Keys.map[k.code] = name;
      } catch (e) { /* key not on this TV */ }
    });
  },

  name: function (ev) {
    var c = ev.keyCode;
    for (var n in Keys.codes) if (Keys.codes[n] === c) return n;
    return Keys.map[c] || null;
  }
};

/// Typing a channel number: digits (and "-" for subchannels), tuned 2 s after the last key.
var ChannelEntry = {
  text: '',
  timer: null,
  onChange: null,
  add: function (ch) {
    ChannelEntry.text += ch;
    clearTimeout(ChannelEntry.timer);
    ChannelEntry.timer = setTimeout(ChannelEntry.commit, 2000);
    if (ChannelEntry.onChange) ChannelEntry.onChange(ChannelEntry.text);
  },
  commit: function () {
    if (ChannelEntry.text) LiveTV.tune(ChannelEntry.text);
    ChannelEntry.text = '';
    if (ChannelEntry.onChange) ChannelEntry.onChange('');
  }
};
