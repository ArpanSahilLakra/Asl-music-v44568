<div align="center">

# 🎵 ASL Beats

**A modern online & local music streaming Android app with an AI DJ, Hum Search, and a 7-stage custom audio engine.**

[[https://img.shields.io/github/stars/ArpanSahilLakra/Asl-music-v44568?style=for-the-badge&color=gold]](https://github.com/ArpanSahilLakra/Asl-music-v44568/stargazers)
[[https://img.shields.io/github/v/release/ArpanSahilLakra/Asl-music-v44568?style=for-the-badge&color=brightgreen]](https://github.com/ArpanSahilLakra/Asl-music-v44568/releases/latest)
[[https://img.shields.io/github/license/ArpanSahilLakra/Asl-music-v44568?style=for-the-badge&color=blue]](LICENSE)
[[https://img.shields.io/badge/Android-7.0%2B%20(API%2024%2B]-3DDC84?style=for-the-badge&logo=android&logoColor=white)](https://developer.android.com)
[[https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white]](https://kotlinlang.org)

<br/>

[[https://img.shields.io/badge/⬇️_Download_Latest_APK-000000?style=for-the-badge&logo=android&logoColor=3DDC84]](https://github.com/ArpanSahilLakra/Asl-music-v44568/releases/latest)

</div>

---

## 📱 Screenshots

> *Tip: Upload 3–4 app screenshots inside a `screenshots/` folder in your repo and update the filenames below.*

<p align="center">
  <img src="screenshots/home.png" width="22%" alt="Home Screen" />
  <img src="screenshots/player.png" width="22%" alt="Now Playing" />
  <img src="screenshots/visualizer.png" width="22%" alt="Visualizer Studio" />
  <img src="screenshots/ai_dj.png" width="22%" alt="AI Features" />
</p>

---

## ✨ Key Features

- **🎧 Online & Local Playback:** Stream music seamlessly or play downloaded/local tracks offline using `ExoDownloadService` and WorkManager.
- **🤖 AI-Powered Discovery:**
  - **AI DJ:** Smooth automated track mixing and voice transitions.
  - **Hum Search & Screenshot-to-Song:** Find tracks by humming or sharing a screenshot.
  - **AI Playlists & Smart Search:** Generate mood-based playlists (supports Bring Your Own API Key via Android Keystore).
- **🎛️ 7-Stage Custom Audio Pipeline (`Media3`):**
  - Crossmix Transitions & Gapless Autoplay
  - Custom Equalizer & Loudness Enhancer
  - Spatial Audio & Reverb
  - Silence Detector & Haptic Audio Sync
- **🎨 VisualizerStudio:** Real-time audio visualizer powered directly by `AudioProcessor` PCM data (no `RECORD_AUDIO` permission required).
- **🔄 In-App Updater & Deep Links:** Automatic update checks via GitHub Releases and Android App Links support.
- **🛡️ Android 15+ Ready:** Clean foreground `mediaPlayback` service with minimal, just-in-time runtime permissions.

---

## 🛠️ Tech Stack

| Layer | Technology |
| :--- | :--- |
| **Language & UI** | Kotlin, Jetpack Compose, Material 3 |
| **Architecture & DI** | MVVM, Hilt (Dagger), Coroutines & Flow |
| **Audio Engine** | AndroidX Media3 (ExoPlayer), Custom `AudioProcessor` & `AudioSink` |
| **Backend & Config** | Supabase (Remote Config, Edge Functions, RPCs) |
| **CI/CD** | GitHub Actions (Automated Debug/Release APK builds & Version Bumping) |

---

## 🚀 Build & Setup

1. **Clone the repository:**
   ```bash
   git clone [https://github.com/ArpanSahilLakra/Asl-music-v44568.git](https://github.com/ArpanSahilLakra/Asl-music-v44568.git)
   cd Asl-music-v44568
   ```

2. **Configure environment variables:**
   Copy `.env.example` to `.env` and add your Supabase credentials:
   ```env
   SUPABASE_URL=your_supabase_url
   SUPABASE_PUBLISHABLE_KEY=your_supabase_publishable_key
   ```

3. **Build via Gradle:**
   ```bash
   ./gradlew assembleDebug
   ```
   *(Or push a `v*` tag to trigger the automated GitHub Actions release build.)*

---

## 🤝 Contributing

Contributions, issues, and feature requests are welcome! Feel free to check the [issues page](https://github.com/ArpanSahilLakra/Asl-music-v44568/issues).

## 📄 License

Distributed under the MIT License. See [`LICENSE`](LICENSE) for more information.

---

<div align="center">
  Made with ❤️ by <b>Arpan Sahil Lakra (ASL)</b> • If you like this project, drop a ⭐!
</div>
