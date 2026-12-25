# Tarango - Ultra-Lightweight IPTV for Android TV and Desktop

তরঙ্গ (Tarango) is a lightweight IPTV player for Android TV boxes and Android phones. The Bangla interface puts Bangla channels first and supports touch and D-pad navigation.

## Downloads

- [Android TV and phone APK](https://github.com/shahriar-ahmed-seam/IPTV-lite/releases/latest/download/tarango-android-tv.apk) · Android 5.0+ (API 21)
- [Desktop downloads for Linux (.deb, .AppImage) and Windows (.exe)](https://github.com/shahriar-ahmed-seam/IPTV-lite/releases/latest)

## Screenshots

| Channel guide | Live playback |
|---|---|
| ![Bangla channel guide with search and all categories visible](docs/screenshots/android-guide.png) | ![Fullscreen live channel on Android](docs/screenshots/android-playback.png) |

## Android features

- **Easy browsing** — All ten categories fit in the sidebar. Search by Bangla or English channel name, and save favorites with the star or a long press on OK.
- **One channel guide** — Built-in and custom playlists are merged, with Bangla stations shown first. Verified channels are persisted permanently across restarts and reboots (stale-while-revalidate), refreshed incrementally in the background with false-negative and mass-failure protection, and automatically fall back to verified backups on playback failure.
- **TV remote controls** — Use OK to open a channel, Up or Down to switch during playback, number keys to jump, and Back to return.
- **Lightweight playback** — Hardware decoding through Media3, on-demand logos, and screen-awake while watching.
- **Wi-Fi and mobile data** — Both connections work. Individual channels depend on the carrier’s access to the stream, and video counts toward the mobile data plan.

Under **আরও**, you can refresh verification, try unverified links, or manage custom playlists.

### Desktop Application (Rust + Tauri v2 — Linux & Windows)
- **Exact Android Parity**: Same Bangla interface, categories, search (Bengali & Latin numerals), favorites, custom playlists, and persistent stale-while-revalidate caching engine written in Rust (`tarango-core`).
- **Global IPTV Mode (Earth Globe Icon / `G`)**: Click the globe icon in the top bar to switch to a separate Global channel guide powered by [`iptv-org/iptv`](https://github.com/iptv-org/iptv) with its own persistent cache; click again to return to your previous local state.
- **High-Speed Parallel Verification**: Multi-worker parallel Rust async stream probing (24 local / 32 global workers) plus a built-in localhost HLS & logo caching proxy.
- **Picture-in-Picture Pop-Up Viewer (`P`)**:
  - Detach playback into a separate, resizable floating window.
  - Pin on top of all windows (Always on Top toggle) to keep watching streams while working or browsing.
  - One-click minimize for the main application window.
  - One-key restore (`R`) back into the main application.
- **Dedicated Fullscreen Controls**: Instant toggle via interface buttons, video double-click, or `F` / `F11` hotkeys.
- **Integrated Playback Controls**: Full volume control with slider, mute toggle, play/pause, number-key channel jump, and channel cycling.
- **Cross-Platform Packaging**: Native Linux AppImage, DEB package, and Windows NSIS installer.

---

## Desktop Keyboard Shortcuts

| Shortcut | Context | Action |
|---|---|---|
| `Space` | Player & PiP | Play / Pause stream |
| `F` or `F11` | Main Player | Toggle Fullscreen mode |
| `P` | Main Player | Open in Resizable Picture-in-Picture Pop-up Viewer |
| `R` | PiP Window | Restore stream to Main Player window |
| `M` | Player & PiP | Toggle Mute / Unmute audio |
| `Arrow Up` or `[` | Player & PiP | Switch to previous channel |
| `Arrow Down` or `]` | Player & PiP | Switch to next channel |
| `Arrow Left` | Player & PiP | Decrease volume |
| `Arrow Right` | Player & PiP | Increase volume |
| `Escape` | Main Player | Exit fullscreen (or close player if not fullscreen) |
| `Escape` | PiP Window | Close Picture-in-Picture window |
| `Double Click` | Video Area | Toggle Fullscreen (Main) / Toggle Aspect Ratio (PiP) |

---

## Installation Guide

### Sideloading on Android TV Boxes

1. Download `tarango-android-tv.apk` from the latest GitHub Release.
2. Copy the APK file to a USB flash drive.
3. Insert the USB drive into your Android TV box.
4. Open the TV box file manager, locate `tarango-android-tv.apk`, and select it.
5. If prompted, grant permission to install from Unknown Sources.
6. Launch Tarango from your TV box app drawer.

### Linux Desktop Installation

- **Using the DEB package (Debian / Ubuntu / Mint)**:
  ```bash
  sudo dpkg -i tarango-desktop_*_amd64.deb
  sudo apt-get install -f  # Resolves any missing system dependencies
  ```

- **Using the portable AppImage**:
  ```bash
  chmod +x Tarango-*.AppImage
  ./Tarango-*.AppImage
  ```

### Windows Desktop Installation

1. Download and run `Tarango Setup *.exe`.
2. Follow the standard installation wizard.
3. Launch "Tarango IPTV" from your Start Menu or Desktop shortcut.

---

## Managing Custom Playlists

The application supports standard M3U and M3U8 playlists. To customize the built-in "My List" source:

1. Open `playlist.m3u` in this repository.
2. Add your channels in standard extended M3U format:
   ```text
   #EXTINF:-1 tvg-logo="https://example.com/logo.png" group-title="News",Channel Name
   https://stream.example.com/live/stream.m3u8
   ```
3. Commit and push your changes to GitHub.
4. The next time the application opens, it automatically pulls the latest playlist.

---

## Building from Source

### Prerequisites
- Android Build: JDK 17, Android SDK with API 35 build tools.
- Desktop Build: Rust stable toolchain (`rustup`), `tauri-cli` v2 (`cargo install tauri-cli --version "^2"`), and on Linux `libwebkit2gtk-4.1-dev` + GTK3 dev libraries.

### Building the Android APK
Run Gradle from the root repository directory:
```bash
./gradlew assembleRelease
```
The compiled, signed release APK is output to:
`app/build/outputs/apk/release/app-release.apk`

### Building Desktop Binaries

Navigate to the `tarango-desktop/` directory:
```bash
cd tarango-desktop
cargo test -p tarango-core
cd src-tauri
cargo tauri build
```

Output binaries are generated in `tarango-desktop/target/release/bundle/` (`deb/`, `appimage/`, `nsis/`).

---

## CI/CD Pipeline

The repository includes a GitHub Actions automated release pipeline (`.github/workflows/release.yml`). 

Whenever a release tag is pushed (e.g. `v1.3.0`) or triggered manually via workflow dispatch:
1. `build-android` compiles the optimized Android TV release APK via Gradle and JDK 17.
2. `build-desktop-linux` builds the Linux AppImage and DEB package.
3. `build-desktop-windows` runs on a Windows runner to produce the native Windows installer.
4. `release` publishes all binaries to GitHub Releases, placing the low-spec Android TV APK at the top of the release assets.

---

## Project Structure

```text
app/                      Android application module (lean, no WebView)
  src/main/java/com/lean/iptv/
    SplashActivity.java    Branded splash, routes to grid
    GridActivity.java      Bangla category sidebar and channel grid
    PlayerActivity.java    Fullscreen ExoPlayer with zapping and number-jump
    ChannelRepository.java Combined guide, verification queue and cache
    StreamProbe.java       Manifest parsing and media sampling
    Guide.java             Bangla station names and categories
    PlaylistSource.java    Combined playlist inputs
    M3UParser.java         M3U/M3U8 parser
    GridAdapter.java       Channel tile adapter
    LogoLoader.java        On-demand logo loading and disk cache
    Prefs.java             Persistent preferences
    App.java               Application-level exception net
  src/main/assets/         Bundled fallback playlists
tarango-desktop/          Desktop Electron application
  main.js                  Main process, window management, and PiP IPC
  index.html               Main interface markup
  styles.css               Desktop styling, glassmorphism, responsive grid
  app.js                   Renderer logic, Hls.js stream player, hotkeys
  pip.html                 Picture-in-Picture floating window markup
  pip.js                   PiP stream engine and window synchronization
  pip.css                  Compact borderless PiP styling
.github/workflows/
  release.yml              Multi-platform automated build and release pipeline
playlist.m3u              Repository-controlled custom M3U playlist
```

---

## License & Disclaimer

This project is licensed under the MIT License.

This software does not host, broadcast, or distribute any media streams. It functions solely as a lightweight playback interface for publicly available M3U playlist streams configured by the user. Stream availability and quality depend entirely on third-party sources.
