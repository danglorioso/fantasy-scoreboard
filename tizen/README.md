# Fantasy Scoreboard for Samsung TVs (Tizen)

The Samsung version of the scoreboard, with the same floating widget, alerts, lead changes, air horn and settings as the Apple TV app. It lives entirely in this `tizen/` folder and shares no files with the Apple TV app.

**How it differs:** Samsung doesn't let one app float over another, so this app shows the TV's **antenna tuner** (or an HDMI input) full screen behind itself and draws the widget on top. You watch the game *inside* this app. Built-in streaming apps (YouTube TV, Peacock, and so on) can't be used with it.

## 1. Pick how the TV gets your league

Fill in `js/secrets.js` one of two ways:

```sh
cp tizen/js/secrets.example.js tizen/js/secrets.js
```

- **Straight to ESPN:** paste `leagueID`, `espnS2` and `SWID` (same values as `Secrets.swift`). This is simplest, but Samsung's web engine may refuse to send cookies. If the app's settings show *"ESPN rejected the cookies (HTTP 401)"* while the same cookies work in `curl`, use the server instead.
- **Through your own relay:** deploy `tizen/server` to Vercel or as a Cloudflare Worker (both free, no hardware), or run it on a server or Raspberry Pi (see [server/README.md](server/README.md)). Then set `leagueID`, `apiBase` and `apiToken`. The cookies stay on the relay.

With no `secrets.js`, the app runs in Demo mode.

## 2. One-time setup on your Mac

1. Install **Tizen Studio** from developer.samsung.com. In its **Package Manager**, install **Samsung TV Extensions** and, under Extension SDK, the **Samsung Certificate Extension**.
2. Put the CLI on your PATH:
   ```sh
   export PATH="$HOME/tizen-studio/tools/ide/bin:$HOME/tizen-studio/tools:$PATH"
   ```

## 3. One-time setup on each TV

1. Put the Mac and the TV on the same network. Note the Mac's IP address.
2. On the TV, open **Apps**, then on the remote type **1 2 3 4 5**. Turn **Developer mode** on, enter the Mac's IP, and restart the TV.
3. In Tizen Studio, open **Tools → Device Manager**, use **Remote Device Manager** to add the TV's IP, and connect.
4. Open **Tools → Certificate Manager** and create a **Samsung** certificate profile (TV), signing in with a Samsung account. With the TV connected, it adds that TV's ID to the certificate. Each TV you install on needs to be in the profile.

## 4. Build and install

```sh
cd tizen
./build.sh <certificate-profile-name> <tv-ip>
```

Then open **Fantasy Scoreboard** from Apps on the TV.

## Using it

- It opens on live TV with the scoreboard in the top-right corner.
- **Channel up/down** and the **number keys** change channels. Use **–** for subchannels, as in 7–1. Volume works as usual.
- **OK** opens settings: show/hide, position (any corner), size, video input, minimum point change, alert delay, lead change sound, fantasy teams, team nicknames, NFL games, demo mode and a test alert. **Back** closes it.
- **Red** hides or shows the scoreboard. Press **Back** twice to exit.
- Over the air, broadcasts run close to live, so **Alert delay** can usually stay **Off**. ESPN's updates trail the play by 30–60 seconds anyway.

## Requirements and limits

- Samsung Tizen TVs from about 2019 on, with a built-in tuner for antenna viewing.
- The TV must stay in Developer mode for installs. Samsung may stop a developer-signed app after its certificate expires; rebuild and reinstall if that happens.
- The look matches the Apple TV widget, but the font is Nunito, a free rounded font, since Apple's SF Rounded can't be used on other platforms.

## Files

| Path | What it is |
|---|---|
| `config.xml` | App ID, name and Samsung permissions (live TV, channels, internet) |
| `index.html`, `css/` | The page: transparent so live TV shows through, plus the widget and menu styles |
| `js/config.js` | Settings (same values as `Config.swift`) |
| `js/models.js`, `js/espn.js`, `js/demo.js`, `js/tracker.js` | Ports of the Apple TV app's data and alert logic |
| `js/widget.js` | The floating widget: matchup columns and the two-stage alert animation |
| `js/tv.js` | Live TV behind the app, channel keys, the air horn |
| `js/menu.js` | Settings, driven by the remote |
| `server/` | Optional relay server that holds the ESPN cookies |
