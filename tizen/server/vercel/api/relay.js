// Vercel version of the relay (same behavior as ../server.js and ../worker.js).
// It holds your ESPN cookies so the TV doesn't have to.
//
// Environment variables (Vercel project settings, or `npx vercel env add NAME`):
//   ESPN_LEAGUE_ID, ESPN_S2, ESPN_SWID, TOKEN
//
// The TV calls:  GET /espn/seasons/<season>/segments/0/leagues/<league>?view=...
// with           Authorization: Bearer <TOKEN>     (vercel.json routes /espn/* here)

const CORS = {
  'Access-Control-Allow-Origin': '*',
  'Access-Control-Allow-Headers': 'Authorization, Accept',
  'Access-Control-Allow-Methods': 'GET, OPTIONS'
};

function send(status, body) {
  return new Response(body, {
    status,
    headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store', ...CORS }
  });
}

/// Compares the token without leaking how much of it matched.
function tokenOK(header, token) {
  const given = String(header || '').replace(/^Bearer\s+/i, '');
  if (!token || given.length !== token.length) return false;
  let diff = 0;
  for (let i = 0; i < token.length; i++) diff |= given.charCodeAt(i) ^ token.charCodeAt(i);
  return diff === 0;
}

export default {
  async fetch(request) {
    const env = process.env;
    if (request.method === 'OPTIONS') return new Response(null, { status: 204, headers: CORS });
    const url = new URL(request.url);
    if (request.method !== 'GET') return send(405, '{"error":"GET only"}');
    if (url.pathname === '/health' || url.searchParams.get('path') === 'health') return send(200, '{"ok":true}');
    if (!env.TOKEN || env.TOKEN.length < 24) return send(500, '{"error":"TOKEN missing or too short"}');
    if (!tokenOK(request.headers.get('authorization'), env.TOKEN)) return send(401, '{"error":"bad token"}');

    // The rewrite passes the part after /espn/ as ?path=; fall back to the original path.
    const path = url.pathname.startsWith('/espn/')
      ? url.pathname.slice('/espn/'.length)
      : decodeURIComponent(url.searchParams.get('path') || '');
    const m = path.match(/^seasons\/(\d{4})\/segments\/0\/leagues\/(\d+)$/);
    if (!m) return send(404, '{"error":"not found"}');
    if (m[2] !== String(env.ESPN_LEAGUE_ID)) return send(403, '{"error":"only the configured league is relayed"}');

    // Only pass on the query parameters the app uses.
    const q = new URLSearchParams();
    for (const v of url.searchParams.getAll('view')) q.append('view', v);
    const period = url.searchParams.get('scoringPeriodId');
    if (period && /^\d+$/.test(period)) q.set('scoringPeriodId', period);
    const target = `https://lm-api-reads.fantasy.espn.com/apis/v3/games/ffl/seasons/${m[1]}/segments/0/leagues/${m[2]}?${q}`;

    try {
      const r = await fetch(target, {
        headers: { Cookie: `espn_s2=${env.ESPN_S2}; SWID=${env.ESPN_SWID}`, Accept: 'application/json' }
      });
      return send(r.status, await r.text());
    } catch (e) {
      return send(502, JSON.stringify({ error: 'ESPN unreachable: ' + e.message }));
    }
  }
};
