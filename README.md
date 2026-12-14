# Retro Launcher

A minimalist Android launcher with a Nokia-inspired 8-bit monochrome look.
All text is rendered with a built-in 5x7 pixel font — no external assets or
font files required.

## Features

- **Home** — date chip, battery, a strip with time / next alarm / battery,
  a TODAY + YEAR box and a 4-column grid of apps.
- **Pixel glyphs, not app icons** — every app gets a hand-drawn 12x12 glyph
  picked from its name (phone, messages, camera, maps, mail, calendar, clock,
  photos, browser, music, video, contacts, files, notes, settings,
  calculator, store; anything else gets a generic glyph).
- **Apps** — full list; long-press an app to pin it to Home (max 16),
  long-press a Home app to unpin. Without pins Home shows the first 16.
- **Mini apps** (built in, offline, listed with your apps):
  Notes, Checklist, Habits (up to 14, last 7 days), Calculator,
  Converter (length, weight, volume, speed, temperature), Timer
  (countdown + stopwatch), Days (days to / since a date, optionally yearly).
- **Settings** — 11 palettes (Light, Dark, Pea green, Mint, Amber, Backlight,
  Ice, Paper, Terminal, Crash, Pocket), pins, change default launcher.
- Everything uses the bundled VT323 pixel font.
- Registers as a **HOME** launcher: press the home button and pick
  "Retro Launcher" → "Always".

## Build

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
`adb shell cmd role add-role-holder android.app.role.home com.vibe.retralauncher`.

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

## Credits

- Forked from [ersanmartini/cool-launcher](https://github.com/ersanmartini/cool-launcher).
- `app/src/main/assets/vt323.ttf`: VT323 by Peter Hull, SIL Open Font License 1.1.
