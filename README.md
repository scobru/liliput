# Liliput

A minimalist Android launcher with a Nokia-inspired 8-bit monochrome look.
All text is rendered with a built-in 5x7 pixel font — no external assets or
font files required.

## Features

- **Home** — date chip, temperature and battery; TIME / STEPS / ALARM strip;
  TODAY box (calendar events, habits done, next Days entry) and 4-day
  WEATHER (Open-Meteo, city set in Settings); up to 20 apps; SETTINGS / APPS.
- **Pixel glyphs, not app icons** — hand-drawn 12x12 glyphs matched by name.
- **Apps** — search; long-press an app (list or Home) for Add to Home,
  Focus code, App info and Uninstall; "Add all Liliput apps" in Settings; reorder/remove in
  Settings → Apps.
- **Focus** — chosen apps ask you to type a random 4-digit code before they
  open (only when opened from this launcher).
- **Mini apps** (listed with your apps): Music (songs on the phone, search,
  shuffle, repeat, lock-screen controls), Notifications (inbox, mute apps, Do not
  disturb; count on Home), Torch (plus quick links to Wi-Fi, data, Bluetooth,
  volume), Phone (keypad, recent calls),
  Contacts (search, call, text), Clock (Liliput alarms with repeat days,
  snooze and a lock-screen ringing screen, or set in the system clock app;
  world clocks), Notes, Checklist, Habits,
  Calculator, Converter, Timer (rings via a system alarm), Days, Currency
  (daily rates, offline), Gallery (your photos as dithered pixel art, tap
  for full size, Colors, Share), Radio (radio-browser.info, SporeFM channels
  in sync for every listener, 6 presets, sleep timer,
  plays with the screen off), Freenet (dApps such as Radica, Orto, Viso, FreeTunes, FreePolls, River
  and Freenet Mail from a Freenet node, opened inside Liliput; the node runs
  in [Freenet Android Node](https://github.com/HostFat/freenet-android-node)), Insights (screen time, top apps, unlocks).
- **Settings** — 11 palettes, colors Normal / Inverted / Follow sun,
  contrast, hide the notification bar, pixel lock-screen wallpapers
  (Plain, Grid, Skyline, Moon, Globe), weather city and unit.
- **Browser shortcuts**: links and web apps added "to Home screen" from Brave,
  Chrome or Firefox appear among your apps and on Home (Liliput must be the
  default home app).
- **Backup**: Settings, Backup exports everything Liliput keeps (settings,
  Home, mini-app data, alarms, presets) to one JSON file you choose, and
  imports it back. The file is not encrypted.
- VT323 pixel font everywhere; TalkBack reads all text.

## Permissions

All optional, asked when you use the feature: calendar (TODAY events),
physical activity (steps), usage access (Insights, granted in system
settings), photos (Gallery), music (Music), notification access (Notifications), contacts, call log and
phone calls (Contacts, Phone), notifications (Timer, Radio), internet (weather, currency, radio).

## Signed releases

CI builds a signed release APK when these repository secrets exist
(Settings → Secrets and variables → Actions), otherwise a debug APK:
`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.

d

Requires JDK 17 and Android SDK (compileSdk 34).

```bash
# generate the wrapper jar if missing, then build
gradle wrapper        # one time, if gradle-wrapper.jar is absent
./gradlew assembleDebug
```

Or simply open the project in Android Studio and press Run.

Install on a device/emulator:

```bash
adb install app/build/outputs/apk/debug/app-debug.apk
```

Then set it as default launcher from Settings → `SET AS DEFAULT`, or via
`adb shell cmd role add-role-holder android.app.role.home com.scobru.liliput`.

## Structure

```
app/src/main/java/com/vibe/retralauncher/
├── MainActivity.kt      home screen (HOME intent), clock tick
├── LcdHome.kt           home layout: header, info strip, today box, grid
├── Glyphs.kt            12x12 pixel glyphs + app-name matching, GlyphView
├── Lcd.kt               shared builders: text, box, row, header
├── LcdTextView.kt       text drawn with the VT323 font
├── ThemeManager.kt      palettes, pins, SharedPreferences
├── AppLoader.kt         queries launchable apps via PackageManager
├── LcdScreen.kt         base screen for the mini apps (+ JSON storage)
├── MiniApps.kt          Notes, Checklist, Habits, Calculator, Converter, Timer, Days
├── MiniLogic.kt         pure logic (calculator, units, days), unit-tested
├── AppListActivity.kt   full application list, pin/unpin
└── SettingsActivity.kt  palette, pins, default launcher
```

## Support

Liliput is free. If it is useful to you, [buy me a coffee](https://buymeacoffee.com/scobru). More about me: [scobru.github.io](https://scobru.github.io/).

## Credits

- Forked from [ersanmartini/cool-launcher](https://github.com/ersanmartini/cool-launcher).
- `app/src/main/assets/vt323.ttf`: VT323 by Peter Hull, SIL Open Font License 1.1.
