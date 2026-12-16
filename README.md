# Liliput

A minimalist Android launcher with a Nokia-inspired 8-bit monochrome look.
All text is rendered with a built-in 5x7 pixel font — no external assets or
font files required.

## Install

Download from [Releases](https://github.com/scobru/liliput/releases), install
it, then make Liliput the default home app (Liliput Settings, Your phone,
Home app). Android 7.0 or newer.

- `liliput-<version>.apk`: everything except the Notifications mini app.
  Installs normally.
- `liliput-full-<version>.apk`: adds Notifications (notification access).
  Google Play Protect blocks sideloaded apps that ask for notification
  access: install it with `adb install`, or turn off "Scan apps with Play
  Protect" in the Play Store while you install it.

Both are the same app, so one installs over the other and keeps your data.

## Features

- **Home**: date, temperature and battery; TIME / STEPS / ALARM strip;
  TODAY box (calendar events, habits done, next Days entry, unread
  notifications) and 4-day WEATHER (Open-Meteo, city set in Settings);
  up to 20 apps; SETTINGS / APPS.
- **Pixel glyphs, not app icons**: hand-drawn 12x12 glyphs matched by name.
- **Apps**: search; long-press an app (list or Home) for Add to Home, Focus
  code, App info and Uninstall; reorder or remove Home apps in Settings.
- **Focus**: chosen apps ask for a random 4-digit code before they open
  (only when opened from Liliput).
- **Browser shortcuts**: links and web apps (PWAs) added "to Home screen" from
  Brave, Chrome or Firefox show up among your apps and on Home.
- VT323 pixel font everywhere; TalkBack reads all text.

### Mini apps

Listed with your apps; "Add all Liliput apps" in Settings pins them to Home.

| App | What it does |
| --- | --- |
| Phone | keypad, recent calls |
| Contacts | search, call, text |
| Clock | Liliput alarms (repeat days, snooze, lock-screen ringing screen) or system alarms; world clocks |
| Timer | countdown that rings through a system alarm |
| Music | songs on the phone, search, shuffle, repeat, lock-screen controls |
| Radio | radio-browser.info stations, SporeFM channels, 6 presets, sleep timer, plays with the screen off |
| Gallery | your photos as dithered pixel art; tap for full size, Colors, Share |
| Notifications | inbox, mute apps, Do not disturb (full APK only) |
| Torch | flashlight, quick links to Wi-Fi, data, Bluetooth, volume |
| Notes, Checklist, Habits | simple lists kept on the phone |
| Calculator, Converter, Currency | math, units, daily exchange rates (work offline) |
| Days | countdowns and anniversaries |
| Insights | screen time, top apps, unlocks |
| Freenet | dApps from a Freenet node, opened inside Liliput |
| Radica | read Radica profiles, posts and who they follow, as plain text; save people to come back to (read only) |
| Web | save any site as an app (name + address): it shows up in Apps and on Home and opens inside Liliput |

**Freenet** lists Radica, Orto, Viso, FreeTunes, FreePolls, FreeNames,
FreeHole, Freetree, Fisherman's Horizon, Folio, Aula, FreeSwap, Mecenate,
Distant Worlds, River, Freenet Mail, Delta and more; you can add your own.
The node runs in
[Freenet Android Node](https://github.com/HostFat/freenet-android-node)
(default `127.0.0.1:7509`). If you saved a list before, press "Restore list"
to get the new defaults.

### Settings

- 11 palettes; colors Normal / Inverted / Follow sun; contrast.
- Hide the notification bar; pixel wallpapers (Plain, Grid, Skyline, Moon,
  Globe) on Home and lock screen.
- Weather city and unit.
- **Backup**: export everything Liliput keeps (settings, Home, mini-app data,
  alarms, presets) to one JSON file, and import it back. The file is not
  encrypted.
- **About**: source code, about me, donation link.

## Permissions

All optional, asked when you use the feature: calendar (TODAY events),
physical activity (steps), usage access (Insights, granted in system
settings), photos (Gallery), music (Music), notification access
(Notifications), contacts, call log and phone calls (Contacts, Phone),
notifications and exact alarms (Clock, Timer, Radio, Music), internet
(weather, currency, radio, Freenet, Radica).

## Build

No local setup needed: GitHub Actions builds the APK and runs the unit tests
on every push and pull request. Publishing a release attaches
`liliput-<tag>.apk` (lite flavor) and `liliput-full-<tag>.apk` (full flavor)
to it.

The release APK is signed when these repository secrets exist (Settings,
Secrets and variables, Actions), otherwise CI builds a debug APK:
`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.

Local build: JDK 17 and the Android SDK (compileSdk 34).

```bash
gradle wrapper        # once, if gradle-wrapper.jar is missing
./gradlew testLiteDebugUnitTest assembleLiteDebug assembleFullDebug
adb install app/build/outputs/apk/full/debug/app-full-debug.apk
```

Or open the project in Android Studio and press Run.

`engine/` holds the JavaScript the native Radica screen runs in a hidden
WebView to talk to the Freenet node (`engine/radica.js`, Freenet's own client
library). Its bundle, `app/src/main/assets/radica-engine.js`, is committed, so
the APK build needs no Node. After changing the engine:

```bash
cd engine && npm install && npm test && npm run build
```

## Structure

```
app/src/main/java/com/vibe/retralauncher/
├── MainActivity.kt      home screen (HOME intent), clock tick
├── LcdHome.kt           home layout: header, info strip, today box, grid
├── Lcd.kt, LcdTextView.kt, Glyphs.kt   UI builders, VT323 text, 12x12 glyphs
├── ThemeManager.kt      palettes, pins, SharedPreferences
├── AppLoader.kt         system apps + mini apps + browser shortcuts
├── AppListActivity.kt   app list and search
├── Focus.kt             launch, long-press menu, Focus code
├── LcdScreen.kt         base screen for mini apps (+ JSON storage)
├── MiniApps.kt          mini app registry and the small ones
├── MiniLogic.kt         pure logic, unit-tested
├── Phone.kt, Alarms.kt, TimerAlarm.kt, Music.kt, RadioService.kt,
│   Gallery.kt, Notify.kt, Torch.kt, Freenet.kt, Insights.kt, Online.kt
├── Radica.kt            Radica reader + the hidden WebView engine bridge
├── Shortcuts.kt         pinned browser shortcuts and PWAs
├── Backup.kt            JSON export / import of all data
├── Wallpapers.kt, Weather.kt, Net.kt
└── SettingsActivity.kt  palette, wallpapers, backup, about
```

## Support

Liliput is free. If it is useful to you, [buy me a coffee](https://buymeacoffee.com/scobru). More about me: [scobru.github.io](https://scobru.github.io/).

## Credits

- Forked from [ersanmartini/cool-launcher](https://github.com/ersanmartini/cool-launcher).
- `app/src/main/assets/vt323.ttf`: VT323 by Peter Hull, SIL Open Font License 1.1.
