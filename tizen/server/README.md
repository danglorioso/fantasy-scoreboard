# Fantasy Scoreboard relay server

A small server that holds your ESPN cookies and passes the TV app's requests on to ESPN. Use it if the Samsung TV won't send the cookies itself, or if you'd rather not have the cookies on every TV. The TV only knows your server's address and a token.

There are three versions that do the same thing: relay only your league, and only for requests carrying your token.

- `worker.js`: a **Cloudflare Worker**. No hardware; free plan is plenty.
- `vercel/`: a **Vercel Function**. No hardware; free Hobby plan is plenty.
- `server.js`: plain Node 18+, for a server or Raspberry Pi you run yourself.

## Option A: Cloudflare Worker (no hardware)

You need a free Cloudflare account and Node on your Mac (`brew install node`).

```sh
cd tizen/server
npx wrangler login                   # opens the browser to sign in to Cloudflare
```

1. In `wrangler.toml`, set `ESPN_LEAGUE_ID` to your league ID.
2. Add the secrets. Each command asks you to paste the value:
   ```sh
   openssl rand -hex 24              # copy this; it's your token
   npx wrangler secret put TOKEN
   npx wrangler secret put ESPN_S2
   npx wrangler secret put ESPN_SWID   # include the curly braces
   ```
3. Deploy:
   ```sh
   npx wrangler deploy
   ```
   It prints the address, like `https://fantasy-relay.<your-subdomain>.workers.dev`.
4. **Optional, your own domain:** if the domain's DNS is on Cloudflare, uncomment the `routes` line in `wrangler.toml`, set your subdomain, and run `npx wrangler deploy` again. The `workers.dev` address works fine without this.
5. Test it (see "Check it works" below, using the Worker's address), then set `apiBase` and `apiToken` in `tizen/js/secrets.js`.

To update the cookies later: `npx wrangler secret put ESPN_S2` (and `ESPN_SWID`). It takes effect right away; the TVs don't need rebuilding.

## Option A2: Vercel (no hardware)

The `vercel/` folder is the same relay as a Vercel Function. You need Node on your Mac.

```sh
cd tizen/server/vercel
npx vercel link                      # sign in, then create a new project (e.g. fantasy-relay)
openssl rand -hex 24                 # copy this; it's your token
npx vercel env add TOKEN production
npx vercel env add ESPN_LEAGUE_ID production
npx vercel env add ESPN_S2 production
npx vercel env add ESPN_SWID production    # include the curly braces
npx vercel --prod
```

The last command prints the address, like `https://fantasy-relay.vercel.app`. To use your own domain, add it under the project's **Settings → Domains** in the Vercel dashboard. Test it (see "Check it works" below), then set `apiBase` and `apiToken` in `tizen/js/secrets.js`.

To update the cookies later, change `ESPN_S2`/`ESPN_SWID` under **Settings → Environment Variables** and redeploy (`npx vercel --prod`). The TVs don't need rebuilding.

## Option B: run server.js yourself

It has no dependencies (Node 18 or newer) and caches each answer for 4 seconds, so several TVs polling at once still make only one call to ESPN.

```sh
cd tizen/server
export ESPN_LEAGUE_ID=1234567
export ESPN_S2='paste espn_s2'
export ESPN_SWID='{PASTE-SWID}'
export TOKEN="$(openssl rand -hex 24)"   # keep this; the TV needs it
node server.js                          # listens on port 8787 (set PORT to change)
```

### Check it works

Replace the address, token, league and season:

```sh
curl -H "Authorization: Bearer $TOKEN" \
  "http://localhost:8787/espn/seasons/2026/segments/0/leagues/$ESPN_LEAGUE_ID?view=mTeam" | head -c 300
```

You should see JSON with your team names.

### Put it on your domain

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
