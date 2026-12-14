# Fantasy Scoreboard for Sony / Android TVs

The Android TV version of the scoreboard. It floats the same widget as the Apple TV app (rounded corners, matchup columns, two-stage alerts, lead changes with the air horn) **over whatever is on screen**: Live TV from the antenna, or any other app. It lives entirely in this `android/` folder and shares no files with the Apple TV or Samsung versions.

It needs Android TV 7 or later. It was written for a 2018 Sony Bravia (KD-75X780F).

## 1. Get the app

GitHub builds it whenever `android/` changes. Open the repo's **Actions** tab, choose the latest **Android TV app** run, and download **FantasyScoreboard-apk** under Artifacts. Unzip it to get `app-release.apk`.

## 2. One-time setup on the TV

1. **Developer options:** go to **Settings → Device Preferences → About** (on some Sonys, **Settings → About**), select **Build** 7 times until it says you're a developer.
2. Go to **Settings → Device Preferences → Developer options** and turn on **USB debugging**. Some models also have **Network debugging** or **ADB over network**; turn that on too if it's there.
3. Note the TV's IP address (**Settings → Network → Network status**, or your router).

## 3. Install from your Mac

Install Android's command-line tools once:

```sh
brew install --cask android-platform-tools
```

Then:

```sh
adb connect <tv-ip>                 # accept the "Allow USB debugging?" prompt on the TV
adb install -r app-release.apk
# let it float over other apps (Android TV usually hides this setting)
adb shell appops set com.danglorioso.fantasyscoreboard SYSTEM_ALERT_WINDOW allow
# fill in your league and relay (same values as tizen/js/secrets.js)
adb shell am start -n com.danglorioso.fantasyscoreboard/.SettingsActivity \
  --es leagueId 1234567 \
  --es apiBase https://your-relay.vercel.app \
  --es apiToken YOUR_TOKEN
```

If `adb connect` is refused, the TV may only allow debugging over USB: connect the Mac to the TV's USB port, or check for a network debugging option in Developer options.

To update later, download the new APK and run `adb install -r app-release.apk` again. Settings are kept.

## Using it

- Open **Fantasy Scoreboard** from Apps. The settings screen starts the widget; press **Home** and switch to Live TV as usual. The widget stays on top.
- The remote keeps controlling the TV. To change settings, open the app again from Apps.
- Settings: show/hide, position (any corner), size, minimum point change, alert delay, lead change sound, fantasy teams, team nicknames, NFL games, demo mode and a test alert. **League & relay** holds the connection details.
- The widget starts again by itself after the TV restarts, if it was on.
- Over the air, broadcasts run close to live, so **Alert delay** can usually stay **Off**.

## Notes

- **Older hardware:** 2018 Sony TVs have little memory. If Android closes the widget in the background, reopen the app; let me know if it happens often.
- **No relay?** You can enter `espn_s2` and `SWID` under League & relay instead (or pass `--es espnS2 ... --es swid ...`). Android apps can send the ESPN cookies themselves, so the relay is optional here; it just keeps the cookies off the TV.
- The font is Nunito (free, rounded) in place of Apple's SF Rounded.
- `app/sideload.keystore` signs every build the same way, so new builds install over old ones. It's only for sideloading; this app isn't on Google Play.

## Files

| Path | What it is |
|---|---|
| `app/src/main/java/.../Config.kt` | Settings (same values as `Config.swift`) and what's saved on the TV |
| `Models.kt`, `Espn.kt`, `Demo.kt`, `Tracker.kt` | Ports of the Apple TV app's data and alert logic |
| `WidgetView.kt` | The widget, drawn at 960x240 like the Apple TV's PiP and scaled to fit |
| `OverlayService.kt` | Runs in the background and floats the widget over other apps |
| `SettingsActivity.kt` | The settings screen, driven by the remote |
| `../.github/workflows/android.yml` | Builds the APK on GitHub (only when `android/` changes) |
