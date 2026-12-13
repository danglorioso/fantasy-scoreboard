// Starts everything: live TV behind the page, the tracker, the widget and the menu.

var App = {
  toastTimer: null,
  backArmedUntil: 0,

  start: function () {
    Keys.register();
    var tracker = new ScoreTracker();
    var widget = new Widget(document.getElementById('widget'), tracker);
    var menu = new Menu(document.getElementById('menu'), tracker, widget);
    App.tracker = tracker; App.widget = widget; App.menu = menu;

    ChannelEntry.onChange = function (text) { App.toast(text ? 'Channel ' + text : '', 2500); };
    LiveTV.start(function () { if (menu.open) menu.render(); });
    tracker.start();

    document.addEventListener('keydown', App.onKey);
    // Coming back to the app (e.g. after Home): put the live picture back.
    document.addEventListener('visibilitychange', function () {
      if (!document.hidden && LiveTV.available()) LiveTV.show();
    });
    App.toast('OK: settings · Red: hide or show the scoreboard', 6000);
  },

  onKey: function (ev) {
    var name = Keys.name(ev);
    if (App.menu.handleKey(name, ev)) { ev.preventDefault(); return; }
    if (App.menu.editing) return;
    switch (name) {
      case 'enter': case 'Info': App.menu.show(); break;
      case 'ChannelUp': LiveTV.channelUp(); break;
      case 'ChannelDown': LiveTV.channelDown(); break;
      case 'Minus': ChannelEntry.add('-'); break;
      case 'ColorF0Red': App.widget.setVisible(!App.widget.visible); break;
      case 'back': case 'escape':
        if (Date.now() < App.backArmedUntil) App.exit();
        else { App.backArmedUntil = Date.now() + 2500; App.toast('Press Back again to exit', 2500); }
        break;
      default:
        if (name && /^[0-9]$/.test(name)) ChannelEntry.add(name);
        else return;
    }
    ev.preventDefault();
  },

  toast: function (text, ms) {
    var t = document.getElementById('toast');
    clearTimeout(App.toastTimer);
    if (!text) { t.style.opacity = 0; return; }
    t.textContent = text;
    t.style.opacity = 1;
    App.toastTimer = setTimeout(function () { t.style.opacity = 0; }, ms || 3000);
  },

  exit: function () {
    try { tizen.application.getCurrentApplication().exit(); } catch (e) { /* browser preview */ }
  }
};

window.addEventListener('load', App.start);
