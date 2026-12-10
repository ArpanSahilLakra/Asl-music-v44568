# ASL Beats — Performance & Lite Mode

ASL Beats targets Android 9+ (`minSdk = 28`) and includes an adaptive **Lite Mode** so devices with **2 GB RAM or less**, weaker CPUs, or Android 9–10 stay smooth without removing features or changing stream resolution, AdMob, or remote config behavior.

## Low-End Detection (`isLowEndDevice`)

Implemented in `com.mochyy.mochymusic.core.device.PerformanceMode.kt`. A device is automatically detected as low-end when **any** of the following is true:

- `ActivityManager.isLowRamDevice == true`
- `ActivityManager.memoryClass <= 128` MB
- Total physical RAM (`ActivityManager.MemoryInfo.totalMem`) `<= 3 GB`
- `Build.VERSION.SDK_INT <= 29` (Android 9–10) with `<= 4` CPU cores

The check is evaluated once per process using `applicationContext` and cached.

## User Setting: Performance Mode

Open **Settings → App behaviour → Performance mode** (or search *"Performance mode"* in Settings):

- **Auto** *(default)* — Enables Lite Mode automatically when `isLowEndDevice(context)` is true.
- **On (Lite mode)** — Forces Lite Mode on any device.
- **Off** — Keeps standard visuals and caches on any device.

The preference is stored in DataStore (`PerformanceModeKey`).

## What Changes When Lite Mode Is Active

1. **Animations**
   - Honors system **Remove animations** (`ANIMATOR_DURATION_SCALE == 0`).
   - Shortens standard Compose animation durations (`2x` speed via `AppMotion.durationScale`).
   - Skips heavy decorative animations: shared element / container transform transitions, Home card reveal cascades, shimmer & loading-bone offscreen wave layers, and animated Canvas video covers.
   - Replaces the animated Pac-Man Canvas loader with a lightweight static dots indicator.
2. **Visual Effects & Overdraw**
   - Disables `RenderEffect` / live glass blur on API < 31 and in Lite Mode, rendering a lightweight solid or gradient fallback with no offscreen FBO capture layers.
   - Removes redundant full-screen `Scaffold` background overdraw in `MainActivity`.
3. **Images (Coil)**
   - Caps Coil memory cache to **15%** of app memory (12% under low-memory pressure) and defaults image disk cache to 128 MB unless configured by the user.
   - Enables `RGB_565`, `Precision.INEXACT`, and shorter `80 ms` crossfades.
   - Downsamples list thumbnails to `224×224`, Home video cards to `mqdefault.jpg` (`360×280`), Hero images to `640×640`, and notification artwork (`CoilBitmapLoader`) to `256×256` (512 px in normal mode).
4. **Lists**
   - Limits Home horizontal card rows and track grids to **12 items** per section and reduces nested prefetch counts (`2` for rows, `3` for grids) while keeping stable keys and `contentType`.
5. **Playback & Networking**
   - Uses smaller ExoPlayer buffers (`min = 10 s`, `max = 30 s` on Wi-Fi / `20 s` metered, `backBuffer = 5 s`).
   - Prefetches **only the next 1 track** and **only on Wi-Fi** (unmetered network), warming 256 KB.
   - Defaults Media3 `SimpleCache` to **256 MB** (unless the user chose a size in Settings).
   - Caps OkHttp parallel requests (`maxRequests = 16`, `maxRequestsPerHost = 3`) and connection pool size (`4`).
6. **Ads**
   - Never autoplays custom video ads in Lite Mode (shows the image/gradient fallback immediately).
   - Doubles custom interstitial cooldown (minimum 60 min) and skips interstitials under memory pressure. AdMob logic is unchanged.
7. **Startup, Memory & Debug StrictMode**
   - Defers non-critical initialization (remote config refresh, MobileAds SDK, DB cleanups, local cover repair, PhoneLink) until after the first frame / launch intro, and moves `NotRecommended`, `StoragePlaces`, `TransferRestore` note check, `AppIcons.syncSplash`, and `RemoteConfigRepository` fast prefs reads off the main thread.
   - Clears Coil, `BlurEffectCache`, and palette caches aggressively in `App.onTrimMemory()` / `onLowMemory()`.
   - Enables `StrictMode` (disk/network on main thread + VM leak checks, `penaltyLog`) in **debug builds only**.

## How to Test

1. **Toggle Lite Mode on any device**:
   - Go to **Settings → App behaviour → Performance mode → On (Lite mode)**.
   - Scroll Home, open Search, and play a track. Verify Pac-Man shows static dots, glass surfaces use solid/gradient fallbacks, Home sections cap at 12 items, and video ads show their image fallback.
   - Switch back to **Off** (or **Auto** on a high-RAM phone) to confirm normal visuals are unchanged.
2. **Test Android 9–10 / low-RAM auto-detection**:
   - Run on an Android 9 or 10 device (or 2 GB RAM AVD) with **Performance mode = Auto**.
   - Verify the subtitle in Settings shows **Auto (Lite mode active)**.
3. **Inspect GPU overdraw & frame timing**:
   - Enable **Developer options → Debug GPU overdraw** and **Profile HWUI rendering** (On screen as bars).
   - Confirm minimal red overdraw and steady green bars while scrolling Home and Search.
4. **Check StrictMode in Debug builds**:
   - Install a debug build and filter logcat with `adb logcat -s StrictMode` while launching the app and running searches to verify zero main-thread disk/network violations on startup and search.
5. **Test memory trim handling**:
   - Simulate memory pressure via `adb shell am send-trim-memory com.mochyy.mochymusic RUNNING_CRITICAL` (or `UI_HIDDEN`) and confirm the app stays responsive without OOMs.
