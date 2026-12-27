# তরঙ্গ (Tarango) — Fast, Lightweight Bangla & Global IPTV

**তরঙ্গ (Tarango)** is a multi-platform IPTV suite built around a Bangla-first interface, instant stale-while-revalidate caching, and bulletproof live streaming across **Android Phones**, **Low-Spec Android TV Boxes**, and **Linux / Windows Desktops**.

---

## Downloads

Grab the latest release from [**GitHub Releases**](https://github.com/shahriar-ahmed-seam/IPTV-lite/releases/latest):

| App | File | Target Platform | Package / Format |
|---|---|---|---|
| **Tarango Phone** | [`tarango-android-phone.apk`](https://github.com/shahriar-ahmed-seam/IPTV-lite/releases/latest/download/tarango-android-phone.apk) | Android Phone & Tablet (Android 7.0+) | `com.lean.tarango.mobile` |
| **Tarango TV Box** | [`tarango-android-tv.apk`](https://github.com/shahriar-ahmed-seam/IPTV-lite/releases/latest/download/tarango-android-tv.apk) | Android TV & Low-Spec TV Box (Android 5.0+, 1 GB RAM) | `com.lean.iptv` |
| **Tarango Desktop (Linux)** | `Tarango_*_amd64.deb` / `Tarango_*_amd64.AppImage` | Debian, Ubuntu, Mint, Fedora, Arch | Native Rust + Tauri v2 |
| **Tarango Desktop (Windows)** | `Tarango_*_x64-setup.exe` | Windows 10 / 11 (64-bit) | NSIS Installer |

> **Side-by-side Android apps:** Tarango Phone (`com.lean.tarango.mobile`) and Tarango TV Box (`com.lean.iptv`) use separate package IDs so the dedicated TV Box app remains untouched and ultra-lightweight for 1 GB RAM boxes while phones get the full touch experience.

---

## Core Streaming & Caching Engine

All three apps share the same **Stale-While-Revalidate** architecture:

- **Instant Startup**: Previously verified channels appear immediately across app restarts, reboots, and days of inactivity — cache expiry only triggers background revalidation, never hiding channels.
- **False-Negative & Mass-Failure Protection**: Offline/DNS/timeout hiccups never wipe your list. Removals require multiple spaced failures with proven live connectivity, and unavailable channels retry automatically and restore when back online.
- **Zero-Drop Playback Proxy** *(Phone & Desktop)*: Built-in localhost proxy handles `#EXTVLCOPT` `User-Agent`/`Referer` headers, automatic Chrome UA fallback, cookies, DASH `<BaseURL>` rewriting, infinite live `.ts`/HTTP streaming (no total timeout), neighbor pre-warming, and **seamless HLS short-session token auto-renewal** (`?nimblesessionid=`, `?token=`, etc.).
- **Gallery-Invisible Logo Cache** *(Phone & Desktop)*: Channel logos are stored as XOR-obfuscated `.tlg` binaries inside `.logo_bin/` with `.nomedia` so OS galleries and Android Photos never index them.

---

## Platform Highlights

### 1. Android Phone App (`tarango-android-phone.apk`)
- **Dark-Glass Touch UI**: Responsive 2-column portrait / 4-column landscape grid with quality badges (`4K`, `1080p`, `720p`), Bangla/English dual-script search, **Continue Watching** pill, **Recently Watched (`সাম্প্রতিক`)**, Custom M3U playlists, and Recovery view.
- **Local & Global Modes**: Separate persistent caches and independent live checking bars — Local Bangla/BD channels plus **11,000+ Global channels** from [`iptv-org/iptv`](https://github.com/iptv-org/iptv) with a dedicated **Anime (`অ্যানিমে`)** category, 17 Global categories, 8 region filter pills, and a searchable Country Picker.
- **Persistent Smooth (`~২০s`) vs Live (`● LIVE`) Mode**: One-tap toggle in the player controller (saved across channel switches & restarts). Smooth mode keeps a RAM-only ~20s buffer (`0 MB` phone storage, ~8–12 MB RAM) to eliminate Wi-Fi/mobile-data buffering for normal watching; tap **`● LIVE`** anytime for real-time sports.
- **Premium Touch Player**: Hardware Media3 ExoPlayer, 1.5s auto-hiding compact controls, in-player Favorite (`★`), **Native Android PiP** with Prev/Play-Pause/Next remote actions, brightness & volume gestures + **200% audio boost**, `-10s` timeshift, Last-Channel Flip, Slide-over Channel Drawer, Quality / Aspect / Sleep Timer / Live Stats HUD, Screen Lock, Zero-CPU `.ts` Live Recorder (`Movies/Tarango/`), and PNG Snapshots (`Pictures/Tarango/`).
- **Multi-View Split Screen**: Watch **2 or 4 live channels simultaneously** — tap to switch audio focus, double-tap to expand fullscreen.

### 2. Android TV Box App (`tarango-android-tv.apk`)
- **Built for 1 GB RAM / Android 5.0+ Boxes**: Lean native Java implementation with zero WebView overhead, limited probe concurrency, and smooth `DiffUtil` updates that preserve D-pad focus and scroll position.
- **TV Remote Ergonomics**: `OK` to play, `Up`/`Down` to zap, `0–9` number jump, long-press `OK` to favorite, and automatic verified-backup failover.

| Android TV Channel Guide | Live Playback |
|---|---|
| ![Bangla channel guide with search and all categories visible](docs/screenshots/android-guide.png) | ![Fullscreen live channel on Android](docs/screenshots/android-playback.png) |

### 3. Desktop App — Rust + Tauri v2 (Linux & Windows)
- **High-Speed Parallel Rust Engine (`tarango-core`)**: 24 Local / 32 Global async verification workers, atomic thread-safe cache snapshots, and flicker-free playback.
- **Global Mode (`G`)**: Dedicated **Anime (`অ্যানিমে`)** category + 17 Global categories, 8 region pills, searchable Country Picker, and independent checking activity logs.
- **Persistent Smooth (`~২০s`) vs Live (`● LIVE`) Mode (`D`)**: Same buffer-free RAM delay mode as the Phone app across Main Player, PiP, and Multi-View — persists across channel switches and restarts.
- **Multi-View & Picture-in-Picture (`P`)**: Detached Always-on-Top resizable PiP window (`R` to restore), Multi-View split screen, live recording, in-player Favorite (`★` / `H`), and full keyboard shortcuts.

#### Desktop Keyboard Shortcuts

| Shortcut | Context | Action |
|---|---|---|
| `Space` | Player & PiP | Play / Pause |
| `F` or `F11` | Main Player | Toggle Fullscreen |
| `P` | Main Player | Open Picture-in-Picture Pop-Up Viewer |
| `R` | PiP Window | Restore back to Main Player |
| `H` or `*` | Player & PiP | Toggle Favorite (`★`) |
| `D` | Player & PiP | Toggle Smooth (`~২০s` buffer-free) / `LIVE` mode |
| `M` | Player & PiP | Toggle Mute |
| `G` | Guide | Toggle Local / Global Mode |
| `↑` / `↓` or `[` / `]` | Player & PiP | Previous / Next channel |
| `←` / `→` | Player & PiP | Decrease / Increase volume |
| `0–9` | Player | Jump to channel number |
| `Esc` | Player / PiP | Exit fullscreen or close viewer |

---

## Installation

### Android Phone (`tarango-android-phone.apk`)
1. Download `tarango-android-phone.apk` from the latest GitHub Release.
2. Open the APK on your phone and allow installation from your browser/file manager if prompted.

### Android TV Box (`tarango-android-tv.apk`)
1. Download `tarango-android-tv.apk` and copy it to a USB drive (or send via ADB/network).
2. Open your TV box file manager, select `tarango-android-tv.apk`, and install.

### Linux Desktop
```bash
# Debian / Ubuntu / Mint
sudo dpkg -i Tarango_*_amd64.deb
sudo apt-get install -f

# Portable AppImage
chmod +x Tarango_*_amd64.AppImage
./Tarango_*_amd64.AppImage
```

### Windows Desktop
Download and run `Tarango_*_x64-setup.exe`, then launch **Tarango** from the Start Menu.

---

## Custom Playlists

Add any M3U/M3U8 URL directly inside the app under **আরও → কাস্টম প্লেলিস্ট (M3U)**, or edit [`playlist.m3u`](playlist.m3u) in this repository (built-in "My List" source). Extended `#EXTINF`, `tvg-id`, `tvg-logo`, `group-title`, `#EXTVLCOPT` (`http-user-agent`, `http-referrer`), and pipe headers (`|User-Agent=...&Referer=...`) are all supported.

---

## Building from Source

### Prerequisites
- **Android (`:app` & `:mobile`)**: JDK 17+, Android SDK (API 35).
- **Desktop (`tarango-desktop/`)**: Rust stable toolchain (`rustup`), `tauri-cli` v2 (`cargo install tauri-cli --version "^2"`), and on Linux `libwebkit2gtk-4.1-dev` + GTK3 dev packages.

### Build Commands
```bash
# Run Android unit tests & build both signed release APKs
./gradlew :app:testDebugUnitTest :mobile:testDebugUnitTest :app:assembleRelease :mobile:assembleRelease
# Outputs:
#   mobile/build/outputs/apk/release/mobile-release.apk   (Android Phone)
#   app/build/outputs/apk/release/app-release.apk         (Android TV Box)

# Run Rust core tests & build Desktop installers
cd tarango-desktop
cargo test -p tarango-core
cd src-tauri
cargo tauri build
# Outputs in tarango-desktop/target/release/bundle/ (deb/, appimage/, nsis/)
```

---

## Project Structure

```text
mobile/                   Dedicated Android Phone app (com.lean.tarango.mobile)
  src/main/java/com/lean/tarango/mobile/
    MainActivity.java     Dark-glass touch hub (Local/Global, Anime, Country Picker)
    PlayerActivity.java   Media3 player (Smooth ~20s / Live toggle, PiP, gestures, REC)
    MultiViewActivity.java 2x / 4x simultaneous live split-screen player
    ChannelAdapter.java   DiffUtil responsive dark-glass card grid
    core/                 ChannelRepository, LocalStreamProxy, StreamProbe,
                          ChannelCache, VerificationPolicy, Guide, LogoCache,
                          StreamRecorder, Favorites, RecentHistory, CustomSources
app/                      Ultra-lightweight Android TV Box app (com.lean.iptv)
  src/main/java/com/lean/iptv/
    GridActivity.java, PlayerActivity.java, ChannelRepository.java, ...
tarango-desktop/          Rust + Tauri v2 Desktop app (Linux & Windows)
  tarango-core/           Shared Rust engine (probe, proxy, cache, policy, guide, repo)
  src-tauri/              Tauri v2 shell, commands, window & PiP lifecycle
  ui/                     Dark-glass frontend (index.html, app.js, styles.css, pip.*)
.github/workflows/
  release.yml             Multi-platform CI/CD publishing all 5 release artifacts
playlist.m3u              Repository-controlled custom M3U playlist
```

---

## License & Disclaimer

Licensed under the MIT License.

Tarango does not host, broadcast, or distribute any media streams. It is strictly a lightweight player for publicly available or user-configured M3U playlists; stream availability depends on third-party sources.
