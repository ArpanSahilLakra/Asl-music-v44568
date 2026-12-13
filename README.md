
<div align="center">

# 🎵 ASL Beats

**Next-Generation Online & Local Android Music Player powered by AI Discovery and a 7-Stage Custom Media3 Audio Engine.**

[![GitHub Stars](https://img.shields.io/github/stars/ArpanSahilLakra/Asl-music-v44568?style=for-the-badge&color=gold)](https://github.com/ArpanSahilLakra/Asl-music-v44568/stargazers)
[![Latest Release](https://img.shields.io/github/v/release/ArpanSahilLakra/Asl-music-v44568?style=for-the-badge&color=brightgreen)](https://github.com/ArpanSahilLakra/Asl-music-v44568/releases/latest)
[![License](https://img.shields.io/github/license/ArpanSahilLakra/Asl-music-v44568?style=for-the-badge&color=blue)](LICENSE)
[![Android](https://img.shields.io/badge/Android-8.0%2B%20%28API%2026%2B%29-3DDC84?style=for-the-badge&logo=android&logoColor=white)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)](https://kotlinlang.org)

<br/>

[![Download Latest APK](https://img.shields.io/badge/⬇️_Download_Latest_APK-000000?style=for-the-badge&logo=android&logoColor=3DDC84)](https://github.com/ArpanSahilLakra/Asl-music-v44568/releases/latest)

</div>

---

## 📱 App Preview

> *Add 3–4 app screenshots inside a `screenshots/` folder in your repository to display them below.*

<p align="center">
  <img src="screenshots/home.png" width="22%" alt="Home & Discovery" />
  <img src="screenshots/player.png" width="22%" alt="Now Playing UI" />
  <img src="screenshots/visualizer.png" width="22%" alt="Visualizer Studio" />
  <img src="screenshots/ai_dj.png" width="22%" alt="AI DJ & Search" />
</p>

---

## ✨ Core Features

### 🎧 Seamless Online & Offline Playback
- **Hybrid Streaming Engine:** Stream online tracks or play downloaded and local audio files offline via `ExoDownloadService` and `WorkManager`.
- **Cloud Backup & Sync:** Keep playlists, preferences, and listening history synchronized across devices with Google account integration.
- **Lite Mode & Performance Tuning:** Built-in resource optimization for smooth playback on both flagship and entry-level devices.

### 🤖 AI-Powered Music Discovery
- **AI DJ:** Intelligent automated track transitions paired with dynamic voice commentary.
- **Hum Search & Screenshot-to-Song:** Identify songs simply by humming a melody or sharing a screenshot from any app.
- **AI Playlists & Smart Search:** Curate personalized mood- and vibe-based playlists using natural language (supports **Bring Your Own API Key** secured via Android Keystore).

### 🎛️ 7-Stage Custom Audio Pipeline (`Media3`)
Engineered directly on top of AndroidX Media3 for studio-grade sound shaping:
1. **Crossmix Transitions & Gapless Autoplay** — Beat-matched, zero-gap playback between tracks.
2. **Parametric Equalizer** — Fine-grained frequency control with custom presets.
3. **Loudness Enhancer** — Dynamic gain normalization without clipping.
4. **Spatial Audio** — Immersive soundstage widening.
5. **Custom Reverb** — Configurable acoustic room simulation.
6. **Silence Detector** — Automatic trimming of dead air at track intros and outros.
7. **Haptic Audio Sync** — Real-time tactile feedback synchronized to low-frequency bass beats.

### 🎨 VisualizerStudio & Living Wallpaper
- **Zero-Permission Visualizer:** Real-time waveform and spectrum animations driven directly by `AudioProcessor` PCM buffers—no `RECORD_AUDIO` permission required.
- **Living Wallpaper:** Dynamic, album-art-reactive backgrounds that adapt to playback state.

### 🛡️ Modern Android Architecture & Delivery
- **In-App Updater & Deep Links:** Automatic release checks via GitHub Releases alongside verified Android App Links.
- **Android 15+ Compliant:** Lifecycle-safe foreground `mediaPlayback` service with strict, just-in-time runtime permissions.

---

## 🛠️ Tech Stack

| Layer | Technologies |
| :--- | :--- |
| **Language & UI** | Kotlin, Jetpack Compose, Material 3, Custom Compose Compiler Config |
| **Architecture & DI** | MVVM, Clean Architecture, Hilt (Dagger), Coroutines & StateFlow |
| **Audio Engine** | AndroidX Media3 (ExoPlayer), Custom `AudioProcessor` & `AudioSink` |
| **Backend & Sync** | Supabase (Remote Config, Edge Functions, RPCs), Firebase (Firestore Sync & Backup) |
| **CI/CD & Automation** | GitHub Actions (Automated Debug/Release APK Builds & Semantic Version Bumping) |

---

## 🚀 Getting Started

### Prerequisites
- Android Studio Ladybug (or newer)
- JDK 17+
- Android SDK targeting API 35 (Min SDK 26)

### Setup & Build

1. **Clone the repository:**
   ```bash
   git clone [https://github.com/ArpanSahilLakra/Asl-music-v44568.git](https://github.com/ArpanSahilLakra/Asl-music-v44568.git)
   cd Asl-music-v44568
