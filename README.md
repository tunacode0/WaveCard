# WaveCard

**A music-reactive player card for the macOS menu bar.**
Live waves react to the bass, vocals, treble and rhythm of whatever you're playing, take their colors from the album artwork, and sit on a progress line you can scrub.

![WaveCard and One UI themes](docs/images/hero.png)

Built natively for Apple Silicon with SwiftUI, Core Audio and Accelerate — no Electron, no web views.

## Features

- **Four bands, four waves** — Bass, Vocals, Treble and Rhythm are analyzed separately (FFT via vDSP) and each drives its own wave. Waves flow to the right and speed up with the music.
- **Waves move to the beat** — WaveCard measures each song's tempo (BPM) from the audio itself, so fast songs flow fast and slow songs drift slowly. Without a clear beat it uses the default speed. Turn it off in **Settings › Sound** to set your own speed.
- **Colors from the artwork** — the palette is extracted from the current cover (k-means) and updates with every song. Songs without artwork get their own stable palette.
- **Two layouts, seven built-in themes** — the WaveCard layout and a One UI–inspired media player layout; Neon, Minimal (glass), Sunset, Ocean and Retro presets.
- **Theme Studio** — design your own themes with a live preview: wave style (line / filled / both), colors that follow the artwork or fixed colors, color harmonies (analogous, complementary, triadic, monochrome), backgrounds (fluid mesh, artwork, blurred, glass, solid, gradient), card size, corners, thumb and glow, fonts and buttons. Undo/redo, hold-to-compare, “Surprise me”, and share themes as a code or `.wavetheme` file.
- **Scrub, preview, control** — drag the thumb to seek, hover the line for a time preview, scroll on the card to change volume.
- **Spotify playlist panel** — opens under the card and shows the playlist, album or Liked Songs that's playing; click a track to play it in context.
- **Menu bar first** — opens from the menu bar with a spring animation, briefly appears when the song changes, live menu bar icon.
- **Keyboard** — customizable global shortcuts (show/hide, play/pause, next, previous; default ⌃⌥W to toggle). While the card is open: Space, ←/→, ↑/↓, ⎋.
- **Efficient** — animations sleep when nothing is playing; ~30 MB of memory while the card is closed.
- **Updates itself** — checks GitHub every few hours and installs new versions while the card is closed (Settings › Updates). Android does the same.
- **English and Turkish** — English by default; switch in **Settings › General › Language**.

![Built-in themes](docs/images/themes.png)

## More themes

Eight extra themes made with the Theme Studio. Each one is a ready-to-import file in [`themes/`](themes).

![Creative themes made with the Theme Studio](docs/images/creative-themes.png)

| Theme | Idea |
|---|---|
| **Vaporwave** | Pink-to-violet gradient, neon cyan and pink waves (line + filled), rounded type, film grain |
| **Noir** | Black and white, serif type, thin grey lines and a ringless thumb — a movie-poster feel |
| **Aurora** | One UI layout, northern-lights greens and violet as filled waves flowing to the left |
| **Lava** | Deep red to black, thick glowing orange-red waves that flow fast |
| **Blueprint** | Technical drawing: navy paper, hairline white strokes, monospaced type, sharp corners |
| **Candy** | One UI layout with pastel candy colors and rounded type |
| **Forest** | Forest greens, serif type, waves that sway in place instead of flowing |
| **Prism** | Colors are a *triadic harmony* generated from each song's artwork — a new palette for every track |

**Use one:** download a `.wavetheme` file, then in **Theme Studio** click the import button (⤓) › **Import from File…**. Themes can also be shared as a short code via **Share › Copy Theme Code**.

## Supported sources

| Source | Title & artwork | Time & seeking | Controls |
|---|---|---|---|
| Spotify | ✅ | ✅ | ✅ (+ shuffle, playlist panel) |
| Apple Music | ✅ | ✅ | ✅ (+ shuffle, favorite) |
| VLC | ✅ (from file tags) | ✅ | ✅ |
| YouTube / YouTube Music in Chrome, Brave, Edge, Vivaldi, Safari | ✅ | ✅ ¹ | ✅ ¹ |
| Any other app | waves react to all system audio | — | — |

¹ Requires enabling *Allow JavaScript from Apple Events* once in the browser (Chrome: **View › Developer › Allow JavaScript from Apple Events**, per profile). WaveCard shows a hint with the exact steps.

## Download

1. Download **WaveCard-x.y.z.dmg** from the [latest release](https://github.com/tunacode0/WaveCard/releases/latest).
2. Open it and drag **WaveCard** onto **Applications**.
3. Open WaveCard. The first time, macOS may say it can't verify the app — WaveCard is free and isn't signed with a paid Apple developer certificate. Go to **System Settings › Privacy & Security**, scroll down and click **Open Anyway**.
4. WaveCard appears in the menu bar. On first launch it asks once whether it should open when your Mac starts.

### Android (beta): WaveCard Island

The same card on Android, growing out of your phone's camera hole like a dynamic island.

![WaveCard Island on Android — WaveCard and One UI layouts](docs/images/android-island.png)

- **Briefly hold the camera hole** → the card springs out (with haptics). Tap the camera again to close it; long-press it to open the music app.
- **Lock screen bar** — while the phone is locked, a small bar at the bottom shows the cover, the song and ⏮ ⏯ ⏭, with the theme's waves along its edge. Hold the cover and the bar grows into the full WaveCard card.
- Works with Spotify, YouTube Music, YouTube and any app that shows media controls. Same themes as the Mac app, and `.wavetheme` files and theme codes open on both.
- The card's header avoids the camera wherever it is; the camera position is detected automatically or can be set by hand.

Download **WaveCard-Android-x.y.z.apk** from the [Android releases](https://github.com/tunacode0/WaveCard/releases?q=android&expanded=true), install it (allow installing from your browser/file manager), then grant the permissions on the first screen: notification access (what's playing), accessibility › WaveCard Island (to draw over the status bar; it only draws, it doesn't read the screen) and optionally the microphone (real waves from the playing audio; nothing is recorded). Android 10 or later.

**If Google Play Protect blocks the install:** Play Protect's fraud protection stops apps installed from a browser, messaging app or file manager when they ask for notification access or accessibility — WaveCard needs both for the island. Options: tap *More details › Install anyway* if it's offered; install from a computer with `adb install`; or, at your own discretion, pause *Scan apps with Play Protect* in Play Store › Play Protect › ⚙ just for the install and turn it back on afterwards. After the first install WaveCard updates itself, with download progress shown in a notification.

## Requirements

- macOS 14.2 or later (uses Core Audio process taps)
- Apple Silicon Mac
- Xcode **not** required — Command Line Tools are enough

## Build & install

```bash
git clone https://github.com/tunacode0/WaveCard.git
cd WaveCard/WaveCard
./build.sh install      # builds a release, installs to /Applications and launches it
```

`./build.sh` alone builds `WaveCard/build/WaveCard.app` without installing; `./make-dmg.sh` makes the drag-and-drop installer `WaveCard/build/WaveCard-<version>.dmg`. The app is ad-hoc signed, so macOS may ask for permissions again after each rebuild.

### Permissions

On first use macOS asks for:

- **Audio capture** — to analyze system audio for the waves. Nothing is recorded or stored.
- **Automation** — to read the current song from Spotify, Music, VLC or your browser and to control playback.

### Spotify playlist panel (optional)

1. Open the [Spotify Developer Dashboard](https://developer.spotify.com/dashboard), choose **Create app** and select **Web API**.
2. Add the redirect URI `http://127.0.0.1:43821/callback`.
3. Paste the Client ID in **Settings › Spotify** and press **Connect**.

Spotify requires the owner of a developer app to have Premium. Due to Spotify's 2026 API rules, full track lists are only available for playlists you own or collaborate on; for others WaveCard shows what's up next. Tokens are stored in the macOS Keychain.

## Roadmap

WaveCard is developed for three platforms in parallel; the Mac app is the reference implementation.

- **Windows** — the same card from the system tray (C# / WinUI 3), with a game mode that never triggers the exclusive-fullscreen black screen.
- **Android** — a local music player whose now-playing screen uses the WaveCard design (Kotlin / Jetpack Compose / Media3).

Feature parity is tracked in [PARITY.md](PARITY.md) (Turkish).

## Project layout

```
WaveCard/
  Package.swift, build.sh, Resources/   # Swift package, build script, Info.plist & localizations
  Sources/WaveCard/                      # app sources
docs/images/                             # README images
themes/                                  # extra themes as importable .wavetheme files
android/                                 # Android app (Kotlin, Jetpack Compose) — plan in android/PLAN.md
PARITY.md                                # cross-platform feature checklist
```

Code comments are written in Turkish.

## Notes

The “One UI” theme is an original re-creation inspired by Samsung's One UI 9 media player. WaveCard is not affiliated with or endorsed by Samsung, Spotify, Apple, Google or VideoLAN; all trademarks belong to their owners. README screenshots use generated artwork and fictional song titles.

## License

Copyright © 2026 Tuna Büyükpınar

WaveCard is free software: you can redistribute it and/or modify it under the terms of the [GNU General Public License, version 3](LICENSE) (GPL-3.0-only) as published by the Free Software Foundation. You may use, study, change and share it; if you distribute a modified version, you must release its source code under the same license.

WaveCard is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the [license](LICENSE) for details.

Versions up to and including 1.1.0 were released under the MIT License.

Created by **Tuna Büyükpınar**.
