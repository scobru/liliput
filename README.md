<p align="center">
  <img src="docs/logo.svg" alt="Liliput logo" width="84" />
</p>

<h1 align="center">Liliput</h1>

<p align="center">
  A minimalist Android launcher with a <strong>Blloc Ratio–inspired Modern UI</strong> (Inter typography, rounded cards, 7 clock styles, categorized Tiles drawer, and digital wellbeing tools) plus an optional <strong>Retro terminal mode</strong> (VT323 pixel font, 12x12 pixel glyphs, and Terminal palette).
</p>

## Install

Download from [Releases](https://github.com/scobru/liliput/releases), install
it, then make Liliput the default home app (Liliput Settings, Your phone,
Home app). Android 7.0 or newer.

- `liliput-<version>.apk`: everything except Tree (notifications) and the Chats mini app.
  Installs normally.
- `liliput-full-<version>.apk`: adds Tree and Chats (notification access).
  Google Play Protect blocks sideloaded apps that ask for notification
  access: install it with `adb install`, or turn off "Scan apps with Play
  Protect" in the Play Store while you install it (turn it back on after).
  If Android then greys out notification access as a restricted setting:
  Settings, Apps, Liliput, menu, **Allow restricted settings**.

Both are the same app, so one installs over the other and keeps your data.

**Updates in the app**: Settings, About, **Check for updates** reads the latest
release here, downloads the APK of the edition you have (lite or full) and
hands it to Android's installer, which asks you to confirm (the first time,
allow Liliput to install apps). Android only accepts it over a build signed the
same way, so it works from the release APKs, not from a debug build. Liliput asks
GitHub once a day whether there is a newer release and, if so, shows it on Home.

## Features

- **Modern (Blloc Ratio style) everywhere**: `Inter` typography, `#FFFC33` accent, rounded cards, geometric Canvas icons, and horizontal swipe navigation (**Tree** ↔ **Root** ↔ **Tiles**; **Root** ↔ **Tiles** in the lite APK):
  - **Root (Home)**: 7 clock styles (`Minimal`, `Bold`, `Flip Clock`, `Word Clock`, `Binary`, `Day Progress`, `Analog`, 12h/24h, optional seconds — long-press clock to pick), reorderable/toggleable cards (`Screen Time` with 24h sparkline & daily goal bar, `Now Playing` media controls (in the lite APK only for Liliput's Radio), `Weather` with 24h temperature curve, humidity, wind, rain chance & 4-day toggle, `Today`, inline quick `Notes`, `Quick Toggles` Wi-Fi/BT/Flash/DND (Android only lets Wi-Fi and Bluetooth open their system panel; so does DND in the lite APK), `Suggested` apps, `Pomodoro` (off by default), `Pinned apps` with folders), quick-action chips strip, and a floating pill dock.
  - **Tiles (App drawer)**: 3–5 column grid (default 4) with search bar, auto-categorized and custom collapsible categories, hidden apps, and long-press actions (dock, app timer, category, Focus code, pin, hide, uninstall).
  - **Tree (full APK)**: unified Chats and live Notifications view; clear all, Do not disturb, long-press a notification to dismiss it or mute its app.
- **Retro mode**: optional terminal/retro mode (`Settings, Screen, Retro mode`) that keeps the clean card layout while switching to the `vt323.ttf` pixel font, hand-drawn 12x12 pixel glyphs, and the `Terminal` palette.
- **Languages**: English and Italian built in (auto-follows system language or switch in `Settings, Screen, Language`). Adding a language only requires a JSON dictionary in `app/src/main/assets/lang/<code>.json`; run `node scripts/check-i18n.mjs` to check coverage and placeholders. Only the words of the `Word Clock` stay in English.
- **Search** (Tiles): apps, contacts, messages, notes, checklist and calendar events (from 30 days ago to a year ahead).
- **Share to Liliput**: in Android's Share menu, **Liliput Notes** keeps text and links as a note, **Upload to Orto** uploads photos and files after asking.
- **Double tap to turn the screen off** (off by default; Settings, Home): on Home's empty space, Android 9 or later. It needs "Liliput Focus" on in Accessibility, the only way Android allows it; the fingerprint still unlocks.
- **Folders on Home**: long-press a pinned app, "Move to folder…"; tap a folder to open it, long-press it to choose its apps, rename it or undo it. Order and folders are also in `Settings, Home, Pinned apps and folders`.
- **Apps**: long-press an app for Home, Dock, Category, Daily Timer, Focus code, Hide, App info, and Uninstall; reorder or remove Root widgets in Settings.
- **Welcome guide** on first start (and in `Settings, About`): Liliput brand header, everyday analogies ("In plain words": Freenet as P2P internet & personal cloud, Viso as Sign in with Google, Orto as Google Workspace, Radica as Instagram/Facebook, Messages & Calls as WhatsApp), and first steps (`Home app`, `Wellbeing`, `Freenet node`, `Identity`, `Focus`).
- **Focus & Wellbeing**:
  - **Focus code**: chosen apps ask for a random 4-digit code before opening, also from the recent apps and notifications once "Liliput Focus" is on in Android's Accessibility settings (it only sees which app is in front; coming back to the app within 30 seconds asks nothing), with a Focus streak bar from 1 hour to 1 week.
  - **Wellbeing & Detox** (`WellbeingActivity`): screen time, top apps and unlocks for today or the week, daily screen-time goal with warning notification, **Pomodoro** timer (25m focus / 5m break), **Detox Mode** (temporary lockdown allowing only essential apps), **Focus Hours** schedules (require the Focus code for non-essential apps during active windows), and per-app **Daily Timers**.
- **Native apps**: direct APK download links for the full native **Radica** and **Radica Messenger** Android apps in `Freenet`, `Settings`, `Radica`, and `Messages`.
- **Browser shortcuts**: links and web apps (PWAs) added "to Home screen" from Brave, Chrome or Firefox show up among your apps and on Home.
- TalkBack accessibility reads all text.

### Mini apps

Listed with your apps; "Add all Liliput apps" in Settings pins them to Home.
Liliput keeps only what the phone's own apps don't do: for calls, contacts,
alarms, timers, the calculator, photos and music it uses the phone's apps
(the Home clock and "Next alarm" open the phone's clock). Updating from a
version that had those mini apps swaps them on Home and in the dock for the
phone's apps; Torch, Converter, Currency, Paint and Melody just go (a wallpaper
drawn with Paint stays in Settings as "Custom"), and so does Liliput Run.
Insights is now part of Wellbeing, Notifications of Tree, and Days of Calendar,
which offers to move the dates saved in Days to a calendar of the phone.

| App | What it does |
| --- | --- |
| Radio | radio-browser.info stations, [SporeFM](https://sporefm.scobrudot.dev) channels (FreeTunes included), 6 presets, sleep timer, plays with the screen off; an Android widget shows what is playing, with **Stop**, for launchers that take widgets (Liliput's Home does not) |
| Chats | messages from your chat apps (WhatsApp, Telegram, Signal, SMS…) gathered from their notifications, by conversation, with reply where the app allows it (full APK only, see below) |
| Notes, Checklist, Habits | simple lists kept on the phone, with optional sync to your Orto vault on Freenet |
| Calendar | month grid of the phone's calendars (Google and any account that syncs) and your Orto calendar, read from Freenet like the Orto app; add (also repeating), change and delete events on the phone and in Orto (one date or a whole series; events with guests open in the phone's calendar app); choose which calendars are shown; **Sync** copies the events each side lacks (repeating phone events as single dates, up to 60 days ahead) and then carries over edits and deletions, after asking |
| Wellbeing | screen time, top apps, unlocks, daily goal, Pomodoro, Detox, Focus hours, app timers |
| Freenet | dApps from a Freenet node, opened inside Liliput (audio and video play, e.g. FreeTunes) |
| Messages | encrypted messages to other Liliputs and Radica users, over Freenet, with your number from Identity (see below) |
| Calls | peer-to-peer voice and video calls over libp2p with Radica and Liliput users, call history, contacts and background/relay settings |
| Orto | the notes and blog of your Orto account (its calendar is in Calendar), and its photos, videos and files: upload from the phone, save on the phone; read from and written to its encrypted vault on Freenet or on your Orto server (see below) |
| Secrets | the passwords, API keys and secure notes of your Orto account, on Freenet or on your Orto server: search, copy, add, edit, generate a password. Behind the phone's screen lock, hidden from screenshots, never saved on the phone (see below) |
| Viso | Viso on the phone: make a seed or import the one of your Viso account, keep named personas, choose the one Liliput uses (Messages, Radica, Orto); the seed is encrypted with the Android Keystore and never in a backup |
| Radica | the global feed (newest posts of people seen on Radica), profiles, posts with their pictures and short links, comments; like, comment and post thoughts with your Freenet number (Identity); open someone by @handle or key; save people. Videos and long articles open in Radica on your node; posts marked sensitive show on a tap, and those Radica's moderation holds are left out |
| Web | save any site as an app (name + address): it shows up in Apps and on Home and opens inside Liliput |

**Node first.** Radica, Messages and Orto on Freenet (and the dApps in Freenet) need a
running Freenet node: while it does not answer they show **Freenet node** with
**Start node** and **Retry** instead of the app.

**Freenet** lists Radica, Orto, Viso, FreeTunes, FreePolls, FreeNames,
FreeHole, Freetree, Fisherman's Horizon, Folio, Aula, FreeSwap, Mecenate,
Distant Worlds, River, Freenet Mail, Delta and more; you can add your own.
If you saved a list before, press "Restore list" to get the new defaults.
The list is `app/src/main/assets/apps.json`, a copy of
[radica-apps](https://github.com/scobru/radica-apps), shared with Radica: add or
change an app there and `sync-apps.yml` opens a pull request here.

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
A notification says who wrote (never what) while Messages or Calls is open or,
with **Background** on in Calls, always; it can take about half a minute. An open
conversation shows new messages when you press Refresh.
Not yet: Secret Chats, copies for your other devices, read marks.

**Calls.** Open **Calls** (or tap **Call** / **Video** in a Messages conversation) to ring another person on Liliput or Radica (with calls over libp2p on). Calls are announced sealed in their inbox and audio (Opus) and video (VP8, up to 640x360) go over libp2p through
[libp2p-rtc](https://github.com/free-network/libp2p-rtc)'s node, which Liliput runs on the phone ("Liliput calls on"). Calls ring from people you have written to (Radica's rule), on a call screen that shows over the lock screen; a video call can be taken as **Video** or **Voice**, and the video fills the call screen (yours in a corner). During a call: **Mute**, **Speaker** / **Earpiece** and, on video, **Camera off** and **Flip camera**. A call goes on after you leave the screen (the notification brings it back, or hangs up).
In **Calls**: **Background** on keeps calls on with Calls and Messages closed (and Liliput's own Freenet node with them, since the calls are announced on Freenet; Liliput asks to be left out of battery optimization), off rings only while Calls or Messages is open. **Relay** on (the default) lets the call node relay for other peers once it is reachable from the internet, as any libp2p-rtc node does: usually on Wi-Fi with UPnP or a public IPv6, rarely on mobile data (carrier NAT).
Not yet: relaying on Wi-Fi only.

**Edit and delete.** Tap the line above a message: your own can be edited or
deleted for both, the other person's deleted for you. **More** clears a
conversation or takes it off the list (it comes back with a new message).

**Backup on Freenet** (Identity). **Save** puts the same data as Settings, Export data,
encrypted with your key, in a Freenet log only your number writes to;
**Restore** brings it back on any phone with the same number. After the first
**Save** on a phone, Liliput saves again every week, when you are on Home and the
node answers (**Save every week** turns it off). The key itself is never in it.

**Your key is your number.** Whoever has it reads your messages and writes as
you. It is not in Liliput's backup file nor in Android's backups: Identity,
**Copy key** puts it on the clipboard to keep somewhere safe; lose the phone
without it and the number is gone.

### Orto

Your Orto notes, tasks, habits and calendar events, the same here and in Orto.
Choose where they sync:

- **Freenet**: Liliput opens Orto's encrypted vault with the same keys,
  encryption and signed records as Orto. Connect with your Viso persona (if
  Identity holds it, from Import Viso seed), **Sign in with Viso**, or Orto's
  own Freenet key (Orto, Settings, Copy secret key).
- **Orto server**: the Orto server you run (address, username, password, and
  the two-factor code if you set one up). No Freenet node needed. Liliput
  keeps the encryption key and the login secret, never the password, and the
  server only sees ciphertext, as with Orto's web app. The blog publishes to
  the server's `/blog/<username>`; reading other people's blogs by key stays
  on Freenet.

Write and edit notes, add and edit events
(date, time or all day, notes); deleting moves them to Orto's trash. **Notes**,
**Checklist** (Orto tasks), **Habits** and **Calendar** each include **Sync with Orto**
when connected. The key (or the server sign-in) stays on the phone and out of every backup. Changes made in
Orto show after **Refresh** or **Sync**.

**Photos** and **Files** upload what you pick, photos and videos or any file (no permission needed: Android's
own picker hands over only those). They are encrypted on the phone in 1 MiB
pieces, as Orto's web app does, and appear in Orto's Photos, Media and Files. A file
with the same name and size as one in Orto is skipped. Keep the screen open
while it works. Tap one in the list to save it on the phone
(Pictures/Orto, Movies/Orto or Download/Orto; Android 10 or later) and open it. An Orto server sets its own limits (by default 200 MB a file,
5 GB in all); on Freenet a file can be 50 MB at most, takes a third more in
recovery pieces, and stays only as long as the network keeps it: do not make it
your only copy.

**Sync phone contacts** (in Orto) does the same for the phone's address book and
Orto's Contacts: name, numbers, emails, organisation and notes. The first time it
joins contacts with the same name and a number or email in common, and copies the
rest; afterwards edits and deletions follow on both sides. It lists what will
change and asks before it does. New contacts go to the account that holds most of
the phone's contacts. SIM contacts and those only in a messaging app are copied
to Orto but never changed.

**Secrets** is Orto's Secrets with the same account (connect it in Orto). It
asks for the phone's screen lock each time you come back to it (if the phone
has one), needs the Freenet node or the Orto server to be reachable, and keeps
nothing on the phone. Deleting moves a secret to Orto's trash; restore it from
Orto.

### Settings

- **Language**: system, English or Italian.
- **Retro mode**: optional terminal/retro style (VT323 pixel font, 12x12 pixel glyphs, `Terminal` palette) on top of the Modern Ratio layout. With it off you can also set `Clock style`, `Root widgets`, `Tile columns` (3–5), `Hidden apps` and `App icons` (`One color` or `Colored`).
- 15 palettes (`Light`..`Pocket` plus `Ratio Dark`, `Ratio Focus`, `Ratio Light`, `Ratio Sun`); colors Normal / Inverted / Follow sun; contrast.
- Hide the notification bar; key sounds (soft taps and toggles, three levels, silent when the phone is on vibrate or silent); pixel wallpapers (Plain, Grid, Skyline, Moon, Globe) for the lock screen, or lock screen and Home.
- **Wellbeing & Detox**: daily screen time goal, Pomodoro, Detox Mode, Focus Hours, and per-app daily timers.
- **Home**: pinned apps and folders, Focus code, double tap to turn the screen off, weather city and unit.
- **Backup**: export everything Liliput keeps (settings, Home, mini-app data, presets) to one JSON file, and import it back. The file is not encrypted. Identity can also keep an encrypted copy on Freenet.
- **Identity**: your Freenet number, its key, the Freenet backup, Orto.
- **About**: Liliput logo & version, Welcome guide, source code, about me, donation link.

## Permissions

All optional, asked when you use the feature: calendar (TODAY events, Calendar),
usage access (Wellbeing, granted in system
settings), notification access (Tree, Chats), contacts and phone calls
(contact search in Tiles, contacts sync with Orto), notifications (Radio, Calls, Focus), microphone and
camera (Calls), running without battery limits (Calls in the background),
internet (weather, radio, Freenet, Radica, Messages, Orto), install apps
(in-app updates, allowed by you in system settings). Focus outside Liliput and
double tap to turn the screen off need the "Liliput Focus" accessibility
service, which you turn on in Android's settings.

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
and Orto's vault and file contracts (`orto_vault.wasm`, `chunk.wasm`); the engine refuses any other build.
`legacy.json` is the read-only copy of old comments and likes that Radica's current feed contract refuses. Make it from
Radica's, again before each release so removed records leave it: `node scripts/legacy-copy.mjs ../radica/ui/src/legacySnapshot.json`.
After changing the engine:

```bash
cd engine && npm install && npm test && npm run build
```

## Structure

```
app/src/main/java/com/vibe/retralauncher/
├── MainActivity.kt      home screen (HOME intent), clock tick, Ratio Home
├── RatioHome.kt         Modern (Ratio) home: Tree/Root/Tiles pager, cards, chips, dock
├── RatioClock.kt        7 Ratio clock styles (Analog, Flip, Word, Binary, Bar…) & picker
├── RatioGraphics.kt     Canvas vector icons, weather curve, sparkline bars, switches
├── RatioManagers.kt     dock, categories, hidden apps, media & quick toggles, icon cache
├── RatioWellbeing.kt    UsageHelper (cached/async), goals, app timers, Detox, Focus Hours, Pomodoro
├── RatioLogic.kt        pure Ratio/wellbeing logic, unit-tested (RatioLogicTest.kt)
├── Lcd.kt, LcdTextView.kt, Glyphs.kt   UI builders, VT323 & Inter fonts, 12x12 glyphs
├── ThemeManager.kt      15 palettes (LCD + Ratio), styles, pins, SharedPreferences
├── AppLoader.kt         system apps + mini apps + browser shortcuts
├── AppListActivity.kt   app list / Ratio Tiles drawer and search
├── Focus.kt             launch guards (Detox, timers, Focus Hours, 4-digit code), Home folders
├── LcdScreen.kt         base screen for mini apps (+ JSON storage)
├── MiniApps.kt          mini app registry and the small ones
├── MiniLogic.kt         pure logic, unit-tested (MiniLogicTest.kt)
├── SystemApps.kt        phone calls, texts and the phone's own apps (clock, dialer…), Home migration
├── Online.kt, RadioService.kt, RadioWidget.kt   Radio, its player and its Android widget
├── Notify.kt, Chats.kt  notification listener (full APK) and the chats read from it
├── Calendar.kt          phone and Orto calendars, their sync, dates moved from Days
├── Contacts.kt          phone contacts sync with Orto
├── Freenet.kt, WebApps.kt   dApps list and viewer, sites saved as apps, Radica APK links
├── Radica.kt, Messages.kt   Radica reader, messages (+ the key's storage)
├── Identity.kt          number, key import/export, Freenet backup
├── Orto.kt, Viso.kt     Orto account, notes, blog, photos and files; Viso seed, personas and sign-in
├── Secrets.kt           Orto passwords, API keys and secure notes
├── Engine.kt            hidden WebView that runs engine/ against the node
├── NodeService.kt       Liliput's own Freenet node (freenet-core run as a child process)
├── RtcService.kt        the call node (libp2p-rtc's rtc-node, process :rtc); engine/calls.js does the calls
├── Calls.kt             Calls mini app and call history
├── CallService.kt       calls while they are on: the engine holding the call, ringing; CallActivity is the call screen
├── Shortcuts.kt         pinned browser shortcuts and PWAs
├── Backup.kt            JSON export / import of all data
├── I18n.kt              JSON dictionary localization (assets/lang/)
├── Updater.kt           in-app updates from GitHub releases
├── Welcome.kt           first-run guide
├── Wallpapers.kt, Weather.kt, Sounds.kt, Net.kt
└── SettingsActivity.kt  palette, Ratio & Root widget settings, wallpapers, Identity, backup, about
```

## Support

Liliput is free. If it is useful to you, [buy me a coffee](https://buymeacoffee.com/scobru). More about me: [scobru.github.io](https://scobru.github.io/).

## Credits

- Forked from [ersanmartini/cool-launcher](https://github.com/ersanmartini/cool-launcher).
- Modern view design and wellbeing features inspired by [bloedboemmel/ratio-launcher](https://github.com/bloedboemmel/ratio-launcher) (Blloc Ratio).
- Call node: libp2p-rtc's `rtc-node` Android library (MIT), the `nightly`
  release of the day, fetched by `scripts/fetch-node.sh`.
- Freenet node: the official [freenet-core](https://github.com/freenet/freenet-core)
  release binary (AGPL-3.0), unmodified, fetched by `scripts/fetch-node.sh`
  (version and SHA-256 there); its source is at that release's tag.
- `app/src/main/assets/vt323.ttf`: VT323 by Peter Hull, SIL Open Font License 1.1.
- `app/src/main/assets/fonts/`: Inter, SIL Open Font License 1.1.
