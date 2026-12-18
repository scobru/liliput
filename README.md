# Liliput

A minimalist Android launcher with a Nokia-inspired 8-bit monochrome look.
All text is rendered with a built-in 5x7 pixel font — no external assets or
font files required.

## Install

Download from [Releases](https://github.com/scobru/liliput/releases), install
it, then make Liliput the default home app (Liliput Settings, Your phone,
Home app). Android 7.0 or newer.

- `liliput-<version>.apk`: everything except the Notifications and Chats mini apps.
  Installs normally.
- `liliput-full-<version>.apk`: adds Notifications and Chats (notification access).
  Google Play Protect blocks sideloaded apps that ask for notification
  access: install it with `adb install`, or turn off "Scan apps with Play
  Protect" in the Play Store while you install it (turn it back on after).
  If Android then greys out notification access as a restricted setting:
  Settings, Apps, Liliput, menu, **Allow restricted settings**.

Both are the same app, so one installs over the other and keeps your data.

## Features

- **Home**: date, temperature and battery; TIME / STEPS / ALARM strip;
  TODAY box (calendar events, habits done, next Days entry, unread
  notifications) and 4-day WEATHER (Open-Meteo, city set in Settings);
  apps; SETTINGS / APPS.
- **Pages**: swipe Home sideways (dots show where you are). Each page holds
  widgets (time/steps/alarm strip, TODAY, WEATHER) and apps in your order,
  up to 80 apps in all. Long-press an app or a widget, **Move to page…**
  (or a new page); Settings, Home, Pages and apps lists every page.
- **Pixel glyphs, not app icons**: hand-drawn 12x12 glyphs matched by name;
  every mini app has its own (Radica, Orto and Freenet after their logos).
- **Apps**: search; long-press an app (list or Home) for Add to Home, Focus
  code, App info and Uninstall; reorder or remove Home apps in Settings.
- **Welcome guide** on first start: what Liliput and Freenet are, and the first
  steps (home app, Freenet node, identity, Focus), each marked done; again in
  Settings, About.
- **Focus**: chosen apps ask for a random 4-digit code before they open
  (only when opened from Liliput). A Focus bar on Home fills while you keep
  them closed, in levels from 1 hour to 1 week; opening one starts it again.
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
| Radio | radio-browser.info stations, [SporeFM](https://sporefm.scobrudot.dev) channels (FreeTunes included), 6 presets, sleep timer, plays with the screen off |
| Gallery | your photos and videos as dithered pixel art; tap for full size, Colors, Play, Share |
| Notifications | inbox (tap opens the app on that notification), mute apps, Do not disturb (full APK only) |
| Chats | messages from your chat apps (WhatsApp, Telegram, Signal, SMS…) gathered from their notifications, by conversation, with reply where the app allows it (full APK only, see below) |
| Torch | flashlight, quick links to Wi-Fi, data, Bluetooth, volume |
| Notes, Checklist, Habits | simple lists kept on the phone, with optional sync to your Orto vault on Freenet |
| Calculator, Converter, Currency | math, units, daily exchange rates (work offline) |
| Calendar | month grid of the phone's calendars (Google and any account that syncs) and your Orto calendar, read from Freenet like the Orto app; add events to a phone calendar or to Orto; **Sync** copies upcoming events each side lacks (matched by day, time and title; repeating phone events are left out) |
| Days | countdowns and anniversaries |
| Insights | screen time, top apps, unlocks |
| Freenet | dApps from a Freenet node, opened inside Liliput (audio and video play, e.g. FreeTunes) |
| Messages | encrypted messages to other Liliputs and Radica users, over Freenet, with your number from Identity (see below) |
| Calls | peer-to-peer voice and video calls over libp2p with Radica and Liliput users, call history, contacts and background/relay settings |
| Orto | the notes and calendar of your Orto account, read from and written to its encrypted vault on Freenet (see below) |
| Viso | Viso on the phone: make a seed or import the one of your Viso account, keep named personas, choose the one Liliput uses (Messages, Radica, Orto); the seed is encrypted with the Android Keystore and never in a backup |
| Radica | the global feed (newest posts of people seen on Radica), profiles, posts and who they follow, as plain text; open someone by @handle or key; save people; post thoughts with your Freenet number (Identity) |
| Web | save any site as an app (name + address): it shows up in Apps and on Home and opens inside Liliput |

**Node first.** Radica, Messages and Orto (and the dApps in Freenet) need a
running Freenet node: while it does not answer they show **Freenet node** with
**Start node** and **Retry** instead of the app.

**Freenet** lists Radica, Orto, Viso, FreeTunes, FreePolls, FreeNames,
FreeHole, Freetree, Fisherman's Horizon, Folio, Aula, FreeSwap, Mecenate,
Distant Worlds, River, Freenet Mail, Delta and more; you can add your own.
If you saved a list before, press "Restore list" to get the new defaults.

**Your own node.** The node runs inside Liliput: Freenet, Node, **Start**
runs the official [freenet-core](https://github.com/freenet/freenet-core)
node (its release binary, shipped in the APK) on `127.0.0.1:7509`, with a
"Freenet node running" notification while it is on; **Stop** ends it. No other
app is needed. It needs a 64-bit ARM phone (almost every phone since 2017);
on other phones, or to use a node on another computer, set **Address**.
The first start takes a minute or so to find peers. The node keeps its data in
Liliput's private storage (not in backups).

### Chats

Chats keeps the messages your chat apps show in notifications, grouped by app
and conversation, so you can read them in one place and answer where the app
offers a reply in its notification. Kept only on the phone (not in backups),
200 messages per chat; delete a chat with a long press or **Clear all chats**.
It cannot see messages from before, media, chats muted in the app, or what
you write in the app itself.

### Identity

Settings, **Identity** holds your Freenet number for Messages, Radica posts,
the Freenet backup and Orto. Your number is an Ed25519 key made on the phone
(or the key of a Radica identity you import).

**Viso.** A Radica identity made with Viso works too, with the same number
as in Radica: **Use a Viso persona**, **Sign in with Viso** opens Viso on your node and
brings back the persona and Radica's key (the seed never leaves Viso), or
**Import Viso seed** derives one persona from the seed and keeps only its
keys.

### Messages

Share your number from Messages or Identity; write to someone with their
number. Messages use Radica's direct messages as they are: a Freenet log
per conversation, each message sealed with AES-GCM under the X25519 secret of
the two keys, so Liliput and Radica Messenger users write to each other.
Not yet: Secret Chats, copies for your other devices, read marks, background
notifications (new messages show when you open Messages or press Refresh).

**Calls.** Open **Calls** (or tap **Call** / **Video** in a Messages conversation) to ring another person on Liliput or Radica (with calls over libp2p on). Calls are announced sealed in their inbox and audio (Opus) and video (VP8, up to 640x360) go over libp2p through
[libp2p-rtc](https://github.com/free-network/libp2p-rtc)'s node, which Liliput runs on the phone ("Liliput calls on"). Calls ring from people you have written to (Radica's rule), on a call screen that shows over the lock screen; a video call can be taken as **Video** or **Voice**, and the video fills the call screen (yours in a corner). A call goes on after you leave the screen (the notification brings it back, or hangs up).
In **Calls**: **Background** on keeps calls on with Calls and Messages closed (and Liliput's own Freenet node with them, since the calls are announced on Freenet; Liliput asks to be left out of battery optimization), off rings only while Calls or Messages is open. **Relay** on (the default) lets the call node relay for other peers once it is reachable from the internet, as any libp2p-rtc node does: usually on Wi-Fi with UPnP or a public IPv6, rarely on mobile data (carrier NAT).
Not yet: switching camera, the earpiece (audio plays on the speaker), relaying on Wi-Fi only.

**Edit and delete.** Tap the line above a message: your own can be edited or
deleted for both, the other person's deleted for you. **More** clears a
conversation or takes it off the list (it comes back with a new message).

**Backup on Freenet** (Identity). **Save** puts the same data as Settings, Export data,
encrypted with your key, in a Freenet log only your number writes to;
**Restore** brings it back on any phone with the same number. The key itself
is never in it.

**Your key is your number.** Whoever has it reads your messages and writes as
you. It is not in Liliput's backup file nor in Android's backups: Identity,
**Copy key** puts it on the clipboard to keep somewhere safe; lose the phone
without it and the number is gone.

### Orto

Your Orto notes, tasks, habits and calendar events, the same here and in Orto: Liliput
opens Orto's encrypted vault on Freenet with the same keys, encryption and
signed records as Orto. Connect with your Viso persona (if Identity holds it,
from Import Viso seed), **Sign in with Viso**, or Orto's own Freenet key
(Orto, Settings, Copy secret key). Write and edit notes, add and edit events
(date, time or all day, notes); deleting moves them to Orto's trash. **Notes**,
**Checklist** (Orto tasks), **Habits** and **Calendar** each include **Sync with Orto**
when connected. The key stays on the phone and out of every backup. Changes made in
Orto show after **Refresh** or **Sync**.

### Settings

- Style: **Retro** (pixel font and glyphs) or **Modern** (system font, app icons,
  rounded cards, after Samsung's One UI). App icons in one color (Android's
  monochrome icon, else grey, on the same tile as the mini apps) or colored.
- 13 palettes (One UI Light and Dark included); colors Normal / Inverted / Follow sun; contrast.
- Hide the notification bar; key sounds (a short square-wave click, silent in vibrate mode); pixel wallpapers (Plain, Grid, Skyline, Moon,
  Globe) on Home and lock screen.
- Weather city and unit.
- **Backup**: export everything Liliput keeps (settings, Home, mini-app data,
  alarms, presets) to one JSON file, and import it back. The file is not
  encrypted. Identity can also keep an encrypted copy on Freenet.
- **Identity**: your Freenet number, its key, the Freenet backup, Orto.
- **About**: source code, about me, donation link.

## Permissions

All optional, asked when you use the feature: calendar (TODAY events, Calendar),
physical activity (steps), usage access (Insights, granted in system
settings), photos and videos (Gallery), music (Music), notification access
(Notifications), contacts, call log and phone calls (Contacts, Phone),
notifications and exact alarms (Clock, Timer, Radio, Music), internet
(weather, currency, radio, Freenet, Radica, Messages), install apps (Freenet
Node install, allowed by you in system settings).

## Build

No local setup needed: GitHub Actions builds the APK and runs the unit tests
on every push and pull request. Publishing a release attaches
`liliput-<tag>.apk` (lite flavor) and `liliput-full-<tag>.apk` (full flavor)
to it.

The release APK is signed when these repository secrets exist (Settings,
Secrets and variables, Actions), otherwise CI builds a debug APK:
`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.

**Freenet node updates.** `freenet-node.yml` checks freenet-core every 6
hours (or by hand, Actions, Run workflow). On a newer release it sets the
version and SHA-256 in `scripts/fetch-node.sh`, commits to `main`, publishes
the next patch release (v4.6.0 to v4.6.1) and runs the build that attaches
the APKs. Install over the old APK, or let Obtainium do it.

Local build: JDK 17 and the Android SDK (compileSdk 34).

```bash
gradle wrapper        # once, if gradle-wrapper.jar is missing
scripts/fetch-node.sh # once: puts the Freenet and call nodes in the APK (without them, Start and Call are hidden)
./gradlew testLiteDebugUnitTest assembleLiteDebug assembleFullDebug
adb install app/build/outputs/apk/full/debug/app-full-debug.apk
```

Or open the project in Android Studio and press Run.

`engine/` holds the JavaScript the native Radica, Messages, Identity and Orto screens run in
a hidden WebView to talk to the Freenet node (Freenet's own client library;
`messages.js` follows Radica's direct-message format and is tested against
it). Its bundle, `app/src/main/assets/liliput-engine.js`, is committed, so
the APK build needs no Node. `app/src/main/assets/log.wasm` is Radica's log
contract (`ui/src/wasm/log.wasm`), next to Radica's feed contract (`feed.wasm`)
and Orto's vault contract (`orto_vault.wasm`); the engine refuses any other build. After changing the engine:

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
│   Gallery.kt, Notify.kt, Chats.kt, Sounds.kt, Torch.kt, Freenet.kt, Insights.kt, Online.kt
├── Radica.kt, Messages.kt   Radica reader, messages (+ the key's storage)
├── Identity.kt          number, key import/export, Freenet backup
├── Orto.kt, Viso.kt     Orto notes and calendar; Sign in with Viso
├── Engine.kt            hidden WebView that runs engine/ against the node
├── NodeService.kt       Liliput's own Freenet node (freenet-core run as a child process)
├── RtcService.kt        the call node (libp2p-rtc's rtc-node, process :rtc); engine/calls.js does the calls
├── CallService.kt       calls while they are on: the engine holding the call, ringing; CallActivity is the call screen
├── Shortcuts.kt         pinned browser shortcuts and PWAs
├── Backup.kt            JSON export / import of all data
├── Wallpapers.kt, Weather.kt, Net.kt
└── SettingsActivity.kt  palette, key sounds, wallpapers, Identity, backup, about
```

## Support

Liliput is free. If it is useful to you, [buy me a coffee](https://buymeacoffee.com/scobru). More about me: [scobru.github.io](https://scobru.github.io/).

## Credits

- Forked from [ersanmartini/cool-launcher](https://github.com/ersanmartini/cool-launcher).
- Call node: libp2p-rtc's `rtc-node` Android library (MIT), the `nightly`
  release of the day, fetched by `scripts/fetch-node.sh`.
- Freenet node: the official [freenet-core](https://github.com/freenet/freenet-core)
  release binary (AGPL-3.0), unmodified, fetched by `scripts/fetch-node.sh`
  (version and SHA-256 there); its source is at that release's tag.
- `app/src/main/assets/vt323.ttf`: VT323 by Peter Hull, SIL Open Font License 1.1.
