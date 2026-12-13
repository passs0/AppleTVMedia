# AppleTVMedia

An Apple TV-inspired Android TV WebDAV media player built on **AndroidX Media3 / ExoPlayer** (`com.appletvmedia.tv`).

## Features (v1.1.0)
- **WebDAV Library & Metadata:** Browse movies and TV series from WebDAV with automatic TMDB metadata, artwork, and progress persistence.
- **Scrubbing Previews:** Preloads a dense, low-resolution thumbnail strip (`200×112` keyframes outward from the current playback position) and refines on-demand keyframes while scrubbing (`◀` / `▶`).
- **Next Episode:** Surfaces a floating **Next Episode** pill in the last 45 seconds of an episode (plus a 5-second auto-next countdown at playback end).
- **Paused Screenshot + 10-Min QR Share:** Captures the current video frame **with rendered subtitles** via `PixelCopy`, serves it over a temporary local HTTP server (auto-purged after 10 minutes), and displays a QR code for instant phone download.
- **Subtitles & Audio:** Embedded track switching, OpenSubtitles search/download, and subtitle timing sync.
- **Trakt & Launcher Integration:** Trakt scrobbling via QR device auth and Continue Watching broadcasts to `com.appletvlauncher.tv`.

## Player Remote Controls
| Button | Action |
| :--- | :--- |
| **OK / Enter** | Play / Pause (or activate focused control / commit scrub) |
| **◀ / ▶** | Scrub timeline (`±10s`, accelerating when held) with thumbnail preview |
| **▲ (Up)** | Show timeline & bottom glass controls (`Subtitles`, `Audio`, `Screenshot`, `Next Episode`) |
| **▼ (Down)** | Hide timeline & controls |
| **Back** | Dismiss overlay / cancel scrub / exit player |

## Build
1. Configure `local.properties` with your Android SDK path and optional default WebDAV credentials (kept out of git):
   ```properties
   sdk.dir=/opt/homebrew/share/android-commandlinetools
   dav.default.host=https://your-webdav-server
   dav.default.user=your-username
   dav.default.pass=your-password
   ```
2. Build the release APK:
   ```bash
   gradle assembleRelease -x lintVitalRelease
   ```
