# Fantasy Scoreboard relay server

A small server that holds your ESPN cookies and passes the TV app's requests on to ESPN. Use it if the Samsung TV won't send the cookies itself, or if you'd rather not have the cookies on every TV. The TV only knows your server's address and a token.

It has no dependencies (Node 18 or newer), relays only your league, and caches each answer for 4 seconds, so several TVs polling at once still make only one call to ESPN.

## Run it

```sh
cd tizen/server
export ESPN_LEAGUE_ID=1234567
export ESPN_S2='paste espn_s2'
export ESPN_SWID='{PASTE-SWID}'
export TOKEN="$(openssl rand -hex 24)"   # keep this; the TV needs it
node server.js                          # listens on port 8787 (set PORT to change)
```

Check it works (replace the token, league and season):

```sh
curl -H "Authorization: Bearer $TOKEN" \
  "http://localhost:8787/espn/seasons/2026/segments/0/leagues/$ESPN_LEAGUE_ID?view=mTeam" | head -c 300
```

You should see JSON with your team names.

## Put it on your domain

Run it behind HTTPS (for example a reverse proxy such as Caddy or nginx, or any host that runs Node), then fill in `tizen/js/secrets.js` on the TV app:

```js
apiBase: 'https://fantasy.example.com',
apiToken: 'the TOKEN from above',
```

A Raspberry Pi on your home network works too. Use its address (e.g. `http://192.168.1.50:8787`), but that only works for TVs on the same network.

## Notes

- Keep the token secret: anyone with it can read your league through the server. To change it, set a new `TOKEN`, restart, and rebuild the TV app with the new one.
- `/health` answers without the token, for uptime checks.
- When ESPN cookies expire (roughly yearly, or if you log out everywhere), update `ESPN_S2`/`ESPN_SWID` on the server and restart. The TVs don't need rebuilding.
