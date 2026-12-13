// Copy this file to secrets.js (same folder) and fill in your values.
// secrets.js is git-ignored, so your ESPN login never ends up on GitHub.
//
//   cp tizen/js/secrets.example.js tizen/js/secrets.js
//
// Leave the placeholders as-is to run in Demo mode.

window.Secrets = {
  // From your league URL: https://fantasy.espn.com/football/league?leagueId=XXXXXXX
  leagueID: 'YOUR_LEAGUE_ID',

  // EITHER: cookies from fantasy.espn.com while logged in (same as Secrets.swift).
  espnS2: 'YOUR_ESPN_S2_COOKIE',
  swid: '{YOUR-SWID-INCLUDING-CURLY-BRACES}',

  // OR: your own server that holds the cookies (see tizen/server/README.md).
  // When apiBase is set, the cookies above are ignored and can stay as placeholders.
  apiBase: '',          // e.g. 'https://fantasy.example.com'
  apiToken: '',         // the TOKEN you set on the server

  // Optional default nicknames: { 'Full ESPN Team Name': 'SHORT' }
  teamNicknames: {}
};
