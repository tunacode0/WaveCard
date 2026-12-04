# WaveCard

**A music-reactive player card — in the Mac menu bar, and on Android out of your phone's camera hole and lock screen.**

Live waves react to the bass, vocals, treble and rhythm of whatever you're playing, take their colors from the album artwork, and sit on a progress line you can scrub.

![WaveCard and One UI themes](docs/images/hero.png)

**[Download for Mac](https://github.com/tunacode0/WaveCard/releases/latest)** · **[Download for Android (beta)](https://github.com/tunacode0/WaveCard/releases?q=android&expanded=true)**

- [Download & install](#download--install)
- [Mac app](#mac-app)
- [Android: WaveCard Island](#android-wavecard-island)
- [Themes](#themes)
- [Build from source](#build-from-source)
- [Roadmap](#roadmap) · [Project layout](#project-layout) · [License](#license)

## Download & install

### Mac

1. Download **WaveCard-x.y.z.dmg** from the [latest release](https://github.com/tunacode0/WaveCard/releases/latest).
2. Open it and drag **WaveCard** onto **Applications**.
3. Open WaveCard. The first time, macOS may say it can't verify the app — WaveCard is free and isn't signed with a paid Apple developer certificate. Go to **System Settings › Privacy & Security**, scroll down and click **Open Anyway**.
4. WaveCard appears in the menu bar. On first launch it asks once whether it should open when your Mac starts.

Requires macOS 14.2 or later on an Apple Silicon Mac. From then on WaveCard **updates itself** from GitHub.

### Android (beta)

1. Download **WaveCard-Android-x.y.z.apk** from the [Android releases](https://github.com/tunacode0/WaveCard/releases?q=android&expanded=true) and open it (allow installing from your browser or file manager when asked).
2. Grant the permissions on the app's first screen:
   - **Notification access** — to know what's playing (notification contents aren't read).
   - **Accessibility › WaveCard Island** — to draw the island and the lock screen bar above the status bar. It only draws; it doesn't read the screen or perform actions — it only notices which app is in front, to hide the bar when e.g. the camera opens over the lock screen. On Android 13+ first open *App info › ⋮ › Allow restricted settings*.
   - **Microphone** (optional) — real waves from the playing audio. Nothing is recorded; without it the waves follow a synced rhythm.
   - **Battery: no restrictions** (and **Autostart** on Xiaomi), so the system doesn't stop the island.
3. Briefly hold your phone's **camera hole**.

Android 10 or later. After the first install WaveCard **updates itself** from GitHub, with the download progress in a notification.

<details>
<summary><b>Google Play Protect blocks the install?</b></summary>

Play Protect's fraud protection stops apps installed from a browser, messaging app or file manager when they ask for notification access or accessibility — WaveCard needs both. Options: tap *More details › Install anyway* if it's offered; install from a computer with `adb install WaveCard-Android-x.y.z.apk`; or, at your own discretion, pause *Scan apps with Play Protect* in Play Store › Play Protect › ⚙ just for the install and turn it back on afterwards. Updates are installed by WaveCard itself.
</details>

## Mac app

Built natively for Apple Silicon with SwiftUI, Core Audio and Accelerate — no Electron, no web views.

- **Four bands, four waves** — Bass, Vocals, Treble and Rhythm are analyzed separately (FFT via vDSP) and each drives its own wave.
- **Waves move to the beat** — the tempo (BPM) is measured from the audio itself: fast songs flow fast, slow songs drift. Without a clear beat the default speed is used; turn it off in **Settings › Sound** to set your own speed.
- **Colors from the artwork** — the palette is extracted from each cover; songs without artwork get their own stable palette.
- **Two layouts, many themes** — the WaveCard layout and a One UI–inspired media player layout, 7 built-in themes plus 8 more in [`themes/`](themes).
- **Theme Studio** — design your own themes with a live preview: wave style, colors that follow the artwork or fixed colors, color harmonies, backgrounds (fluid mesh, artwork, blurred, glass, solid, gradient), size, corners, thumb, glow, fonts and buttons. Undo/redo, hold-to-compare, "Surprise me", and share themes as a code or `.wavetheme` file.
- **Scrub, preview, control** — drag the thumb to seek, hover the line for a time preview, scroll on the card to change volume.
- **Spotify playlist panel** — opens under the card with the playlist, album or Liked Songs that's playing; pick a track to play it in context.
- **Menu bar first** — opens with a spring animation, briefly appears when the song changes, live menu bar icon.
- **Keyboard** — customizable global shortcuts (default ⌃⌥W to show/hide). While the card is open: Space, ←/→, ↑/↓, ⎋.
- **Light on resources** — animations sleep when nothing is playing; about 30 MB of memory while the card is closed.
- **English and Turkish** — English by default; switch in **Settings › General › Language**.

### Supported sources

| Source | Title & artwork | Time & seeking | Controls |
|---|---|---|---|
| Spotify | ✅ | ✅ | ✅ (+ shuffle, playlist panel) |
| Apple Music | ✅ | ✅ | ✅ (+ shuffle, favorite) |
| VLC | ✅ (from file tags) | ✅ | ✅ |
| YouTube / YouTube Music in Chrome, Brave, Edge, Vivaldi, Safari | ✅ | ✅ ¹ | ✅ ¹ |
| Any other app | waves react to all system audio | — | — |

¹ Requires enabling *Allow JavaScript from Apple Events* once in the browser (Chrome: **View › Developer › Allow JavaScript from Apple Events**, per profile). WaveCard shows a hint with the exact steps.

On first use macOS asks for **audio capture** (to analyze system audio — nothing is recorded or stored) and **automation** (to read the current song from Spotify, Music, VLC or your browser and to control playback).

<details>
<summary><b>Setting up the Spotify playlist panel (optional)</b></summary>

1. Open the [Spotify Developer Dashboard](https://developer.spotify.com/dashboard), choose **Create app** and select **Web API**.
2. Add the redirect URI `http://127.0.0.1:43821/callback`.
3. Paste the Client ID in **Settings › Spotify** and press **Connect**.

Spotify requires the owner of a developer app to have Premium. Under Spotify's 2026 API rules full track lists are only available for playlists you own or collaborate on; for others WaveCard shows what's up next. Tokens are stored in the macOS Keychain.
</details>

## Android: WaveCard Island

The same card on Android — it grows out of your phone's camera hole like a dynamic island, and lives on the lock screen as a small music bar.

![WaveCard Island on Android — WaveCard and One UI layouts](docs/images/android-island.png)

- **Camera island** — briefly hold the camera hole and the card springs out of it, with haptics. Tap the camera to close it; hold it to open the music app. The card's header moves out of the camera's way, wherever the camera is; its position is detected automatically or can be set by hand.
- **Lock screen bar** — while the phone is locked, a bar at the bottom shows the cover, the song and ⏮ ⏯ ⏭, styled by your theme with its waves along the bottom edge. Hold the cover: it sinks under your finger, then lifts out of the bar and flies into the card as the card grows out of the bar in front of it, while the lock screen dims and blurs behind; tap outside and everything goes back in. The bar rises from the bottom edge and sinks back into it, keeping its shape, when the camera or another app opens over the lock screen or when you unlock; on the lock screen it replaces the camera island.

![Lock screen bar in three themes, and the card it grows into](docs/images/android-lockscreen.png)

- **Same card as on the Mac** — the WaveCard and One UI layouts, the same wave math and colors, all 15 themes; `.wavetheme` files and theme codes open on both.
- **Works with any music app** that shows media controls — Spotify, YouTube Music, YouTube and more. Play/pause, skip and drag the line to seek.
- **Smooth on slower phones** — a phone that can't keep up with 60 fps gets a steady 30 fps with a lighter glow.

The app's main screen is still a test screen during the beta (permissions, theme picker, camera position, updates).

## Themes

![Built-in themes](docs/images/themes.png)

Eight more themes made with the Theme Studio, each a ready-to-import file in [`themes/`](themes):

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

**Import a theme** — Mac: **Theme Studio** › import (⤓) › **Import from File…**, or paste a theme code. Android: the 8 themes are built in; for others use the import buttons in the theme section of the main screen (file or pasted code), or open a `.wavetheme` file with WaveCard. Long-press a theme on Android, or use **Share › Copy Theme Code** on the Mac, to share it.

## Build from source

**Mac** — needs macOS 14.2+, Apple Silicon and the Command Line Tools (Xcode isn't required).

```bash
git clone https://github.com/tunacode0/WaveCard.git
cd WaveCard/WaveCard
./build.sh install      # builds a release, installs to /Applications and launches it
./make-dmg.sh           # makes the drag-and-drop installer WaveCard/build/WaveCard-<version>.dmg
```

The app is ad-hoc signed, so macOS may ask for permissions again after each rebuild.

**Android** — needs JDK 17 and the Android SDK (platform 37.2, build-tools 36).

```bash
cd WaveCard/android
./gradlew assembleDebug  # → app/build/outputs/apk/debug/app-debug.apk
```

Release builds are signed with the key named by `WAVECARD_STORE_FILE`, `WAVECARD_STORE_PASSWORD`, `WAVECARD_KEY_ALIAS` and `WAVECARD_KEY_PASSWORD` in `~/.gradle/gradle.properties` (never in the repo); without them the debug key is used.

## Roadmap

WaveCard is developed for three platforms in parallel; the Mac app is the reference.

- **Android** — beta now (WaveCard Island). Next: **WaveCard Player**, a local music player whose now-playing screen uses the WaveCard design and feeds the island with real audio.
- **Windows** — the same card from the system tray (C# / WinUI 3), with a game mode that never triggers the exclusive-fullscreen black screen.

Feature parity is tracked in [PARITY.md](PARITY.md) (Turkish); the Android plan is in [android/PLAN.md](android/PLAN.md) (Turkish).

## Project layout

```
WaveCard/                Mac app — Swift package, build.sh, make-dmg.sh, Resources/ (Info.plist, localizations)
  Sources/WaveCard/      app sources
android/                 Android app (Kotlin, Jetpack Compose) — core/ (waves, palette, themes, updater), island/ (card, lock screen bar)
themes/                  extra themes as importable .wavetheme files
docs/images/             README images
PARITY.md                cross-platform feature checklist
```

Code comments are written in Turkish.

## Notes

The "One UI" theme is an original re-creation inspired by Samsung's One UI 9 media player. WaveCard is not affiliated with or endorsed by Samsung, Spotify, Apple, Google, Xiaomi or VideoLAN; all trademarks belong to their owners. README screenshots use generated artwork and fictional song titles.

## License

Copyright © 2026 Tuna Büyükpınar

WaveCard is free software: you can redistribute it and/or modify it under the terms of the [GNU General Public License, version 3](LICENSE) (GPL-3.0-only) as published by the Free Software Foundation. You may use, study, change and share it; if you distribute a modified version, you must release its source code under the same license.

WaveCard is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the [license](LICENSE) for details.

Versions up to and including 1.1.0 were released under the MIT License.

Created by **Tuna Büyükpınar**.
