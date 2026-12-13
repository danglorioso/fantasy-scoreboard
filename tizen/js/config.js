// App settings for the Samsung (Tizen) version. Mirrors FantasyOverlay/Config.swift.
// Your league ID and ESPN cookies (or your server's address) live in js/secrets.js,
// which is git-ignored. See js/secrets.example.js and tizen/README.md.
var Secrets = window.Secrets || {};

var Config = {
  leagueID: Secrets.leagueID || 'YOUR_LEAGUE_ID',
  season: 2026,
  espnS2: Secrets.espnS2 || 'YOUR_ESPN_S2_COOKIE',
  swid: Secrets.swid || '{YOUR-SWID-INCLUDING-CURLY-BRACES}',
  /// Optional: your own server that adds the ESPN cookies (see tizen/server/). When set,
  /// the TV never holds your cookies and talks only to this server.
  apiBase: (Secrets.apiBase || '').replace(/\/+$/, ''),
  apiToken: Secrets.apiToken || '',

  // Polling
  pollSeconds: 10,
  demoPollSeconds: 6,
  metaRefreshSeconds: 300,
  clockRefreshSeconds: 30,
  backoffSeconds: [30, 60],

  /// Default short names for fantasy teams. Key = the full ESPN team name.
  teamNicknames: Secrets.teamNicknames || {},

  // Alerts
  minimumPointChange: 0.5,
  pointChangeOptions: [0.01, 0.05, 0.1, 0.2, 0.3, 0.4, 0.5, 0.6, 0.7, 0.8, 0.9,
                       1, 1.5, 2, 2.5, 3, 4, 5, 6],
  alertOnLeadChange: true,
  defaultSoundVolume: 0.6,
  alertDelayOptions: [0, 5, 10, 15, 20, 25, 30, 35, 40, 45, 50, 55, 60, 75, 90, 105, 120],
  idleColumns: 4,
  idlePageSeconds: 8,
  burstSeconds: 2.5,
  leadBurstSeconds: 4.0,
  slideSeconds: 0.45,
  detailSeconds: 8.0,
  fadeOutSeconds: 0.3,
  alertSeconds: function (isLeadChange) {
    return (isLeadChange ? Config.leadBurstSeconds : Config.burstSeconds) +
      Config.slideSeconds + Config.detailSeconds + Config.fadeOutSeconds;
  },

  /// The widget is laid out at 960x240 (like the Apple TV's PiP video) and scaled to fit.
  designWidth: 960,
  designHeight: 240,
  /// Widget width on a 1920x1080 screen, per size setting.
  widgetWidths: { small: 560, medium: 680, large: 820 },
  /// Gap between the widget and the screen edge.
  widgetMargin: 48,

  isConfigured: function () {
    if (Config.leagueID.indexOf('YOUR') === 0) return false;
    if (Config.apiBase) return true;
    return Config.espnS2.indexOf('YOUR') !== 0 && Config.swid.indexOf('{YOUR') !== 0;
  }
};
