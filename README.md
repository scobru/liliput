# Retro Launcher

A minimalist Android launcher with a Nokia-inspired 8-bit monochrome look.
All text is rendered with a built-in 5x7 pixel font — no external assets or
font files required.

## Features

- **Home screen** — pixel clock, date, a grid of your first apps and an
  `ALL APPS` tile.
- **Nokia-style controls** — left/right soft keys (`APPS` / `OPT`) on every
  screen, plus hardware D-pad navigation (arrows move a `>` cursor, center
  selects) for devices with keypads or TV remotes.
- **Application list** — every launchable app with its icon, alphabetical,
  tap to launch.
- **Settings** — 6 themes (LCD Green, LCD Dark, Amber, Ice Blue, Mono,
  Sunset) and a custom accent color override, applied instantly and
  persisted.
- **Home style** — Settings → `HOME STYLE` switches between `CLASSIC`
  (the Nokia look above) and `LCD`: date chip, info strip (time, next alarm,
  battery), a TODAY/YEAR box and a 4-column grid of 1-bit pixel icons, in the
  VT323 font. Extra palettes: LIGHT, DARK, PEA GREEN, MINT. In LCD mode
  long-press an app in `APPS` to pin it to home (max 16), long-press a home
  icon to unpin.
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
├── PixelFont.kt         5x7 bitmap font (A-Z, 0-9, punctuation)
├── PixelTextView.kt     custom View rendering text as chunky pixels
├── ThemeManager.kt      theme palettes, accent colors, SharedPreferences
├── AppLoader.kt         queries launchable apps via PackageManager
├── MainActivity.kt      home screen (HOME intent), clock, app grid, softkeys
├── AppListActivity.kt   full application list
└── SettingsActivity.kt  theme + accent color settings
```

## Credits

- Forked from [ersanmartini/cool-launcher](https://github.com/ersanmartini/cool-launcher).
- `app/src/main/assets/vt323.ttf`: VT323 by Peter Hull, SIL Open Font License 1.1.
