// A tiny relay between the Samsung TV app and ESPN. It holds your ESPN cookies so the TV
// doesn't have to (TV web apps may not be allowed to send cookies themselves).
//
// No dependencies: Node 18 or newer. Configure with environment variables:
//   ESPN_LEAGUE_ID  your league ID (only this league is relayed)
//   ESPN_S2         the espn_s2 cookie
//   ESPN_SWID       the SWID cookie, including the curly braces
//   TOKEN           a long random string; the TV sends it as apiToken
//   PORT            optional, default 8787
//
// The TV calls:  GET /espn/seasons/<season>/segments/0/leagues/<league>?view=...
// with           Authorization: Bearer <TOKEN>
// and this forwards it to lm-api-reads.fantasy.espn.com with the cookies added.

'use strict';
const http = require('http');
const crypto = require('crypto');

const LEAGUE = process.env.ESPN_LEAGUE_ID || '';
const S2 = process.env.ESPN_S2 || '';
const SWID = process.env.ESPN_SWID || '';
const TOKEN = process.env.TOKEN || '';
const PORT = parseInt(process.env.PORT || '8787', 10);

for (const [name, value] of Object.entries({ ESPN_LEAGUE_ID: LEAGUE, ESPN_S2: S2, ESPN_SWID: SWID, TOKEN })) {
  if (!value) { console.error(`Missing ${name}. See tizen/server/README.md.`); process.exit(1); }
}
if (TOKEN.length < 24) { console.error('TOKEN should be at least 24 characters (try: openssl rand -hex 24).'); process.exit(1); }

// Several TVs polling every 10 s ask for the same thing; answer repeats from a short cache.
const CACHE_MS = 4000;
const cache = new Map();

function tokenOK(header) {
  const given = Buffer.from(String(header || '').replace(/^Bearer\s+/i, ''));
  const want = Buffer.from(TOKEN);
  return given.length === want.length && crypto.timingSafeEqual(given, want);
}

function send(res, status, body, type) {
  res.writeHead(status, {
    'Content-Type': type || 'application/json',
    'Cache-Control': 'no-store',
    'Access-Control-Allow-Origin': '*',
    'Access-Control-Allow-Headers': 'Authorization, Accept',
    'Access-Control-Allow-Methods': 'GET, OPTIONS'
  });
  res.end(body);
}

const server = http.createServer(async (req, res) => {
  if (req.method === 'OPTIONS') return send(res, 204, '');
  const url = new URL(req.url, 'http://localhost');
  if (url.pathname === '/health') return send(res, 200, '{"ok":true}');
  if (req.method !== 'GET') return send(res, 405, '{"error":"GET only"}');
  if (!tokenOK(req.headers.authorization)) return send(res, 401, '{"error":"bad token"}');

  const m = url.pathname.match(/^\/espn\/seasons\/(\d{4})\/segments\/0\/leagues\/(\d+)$/);
  if (!m) return send(res, 404, '{"error":"not found"}');
  if (m[2] !== LEAGUE) return send(res, 403, '{"error":"only the configured league is relayed"}');

  // Only pass on the query parameters the app uses.
  const q = new URLSearchParams();
  for (const v of url.searchParams.getAll('view')) q.append('view', v);
  const period = url.searchParams.get('scoringPeriodId');
  if (period && /^\d+$/.test(period)) q.set('scoringPeriodId', period);
  const target = `https://lm-api-reads.fantasy.espn.com/apis/v3/games/ffl/seasons/${m[1]}/segments/0/leagues/${LEAGUE}?${q}`;

  const hit = cache.get(target);
  if (hit && Date.now() - hit.at < CACHE_MS) return send(res, hit.status, hit.body);

  try {
    const r = await fetch(target, {
      headers: { Cookie: `espn_s2=${S2}; SWID=${SWID}`, Accept: 'application/json' },
      signal: AbortSignal.timeout(15000)
    });
    const body = await r.text();
    if (r.ok) cache.set(target, { at: Date.now(), status: r.status, body });
    if (cache.size > 50) cache.delete(cache.keys().next().value);
    send(res, r.status, body);
  } catch (e) {
    send(res, 502, JSON.stringify({ error: 'ESPN unreachable: ' + e.message }));
  }
});

server.listen(PORT, () => console.log(`Fantasy Scoreboard relay on port ${PORT} for league ${LEAGUE}`));
