<p align="center">
  <img src="./docs/assets/hero-banner.svg" width="100%" alt="LensCast Pro v1.0.3 — Free, open-source wireless Android camera for OBS and local network">
</p>

<p align="center">
  <a href="./README.md">简体中文</a> ·
  <strong>English</strong> ·
  <a href="https://achidilyar.github.io/LensCast-Pro/">Website</a> ·
  <a href="https://github.com/AchiDilyar/LensCast-Pro/releases/download/v1.0.3/LensCast-Pro-v1.0.3.apk">Download v1.0.3 APK</a> ·
  <a href="./CHANGELOG.md">Changelog</a>
</p>

<p align="center">
  <a href="https://github.com/AchiDilyar/LensCast-Pro/releases/tag/v1.0.3"><img src="https://img.shields.io/badge/Release-v1.0.3-FF8A1F?style=flat-square&amp;labelColor=141418" alt="Release v1.0.3"></a>
  <img src="https://img.shields.io/badge/APK-~5%20MB-26262E?style=flat-square&amp;labelColor=141418" alt="APK ~5 MB">
  <img src="https://img.shields.io/badge/Android-7.1%2B-26262E?style=flat-square&amp;labelColor=141418" alt="Android 7.1+">
  <a href="./LICENSE"><img src="https://img.shields.io/badge/License-Apache--2.0-26262E?style=flat-square&amp;labelColor=141418" alt="Apache-2.0 License"></a>
</p>

<p align="center">
  <img src="./docs/assets/showcase-mobile.png" width="100%" alt="LensCast Pro mobile portrait camera, landscape zoom wheel, optional watermark styles, and clean settings showcase">
</p>

<p align="center">
  <img src="./docs/assets/showcase-webui.png" width="100%" alt="LensCast Pro browser Web Console preview with live 16:9 stream and remote camera controls">
</p>

---

**LensCast Pro (全镜直播Pro)** turns your Android phone into a clean, high-definition wireless camera. It is free, open-source, ad-free, and watermark-free—ready to connect straight to **OBS Studio**, **VLC**, or any desktop browser on your local Wi-Fi.

## Highlights

- **OBS Ready · Zero Forced Watermark**: Clean video feed and RTSP output with no forced branding—plug straight into OBS for streaming or recording.
- **Free, Open-Source & Lightweight**: 100% free with no ads or subscriptions. The APK is only **~5 MB** and installs cleanly alongside the original app.
- **Low-Latency RTSP & A/V Sync**: Direct phone-to-PC streaming over local Wi-Fi with a zero-B-frame low-latency RTSP pipeline and RTCP A/V sync—no cloud relay, fast response, and locked audio/video.
- **High Resolution & High Frame Rate**: Supports up to **4K / 120fps** (device dependent) with Low, Medium, and High quality presets.
- **Feels Like a Native Camera**: Real-time frosted glass HUD, smooth multi-lens rear zoom transitions with haptic detents, front/rear switching, tap-to-focus & long-press exposure lock, flashlight, microphone, screen blackout mode, and optional info watermarks.
- **Browser Remote Control**: Open the local URL on your computer to preview live, adjust camera settings remotely, and take snapshots.

## Quick Start

- **Direct APK Download**: [LensCast-Pro-v1.0.3.apk](https://github.com/AchiDilyar/LensCast-Pro/releases/download/v1.0.3/LensCast-Pro-v1.0.3.apk) (~5 MB · Android 7.1+)
- **Releases**: [GitHub Releases](https://github.com/AchiDilyar/LensCast-Pro/releases/tag/v1.0.3) · **Website**: [achidilyar.github.io/LensCast-Pro](https://achidilyar.github.io/LensCast-Pro/)

1. Install the APK on your Android phone and grant Camera permission (plus Microphone permission if you want audio).
2. Pick your resolution, frame rate, and quality from the top bar, then tap the shutter button to go live.
3. Open **Settings** to copy your local URL and paste it into OBS Studio or your computer's browser.

## Stream URLs & OBS Setup

Keep your phone and computer on the same Wi-Fi network, and replace `<phone-ip>` with the address shown in the app's **Settings** screen:

| Purpose | Local URL | Description |
| --- | --- | --- |
| **OBS Stream (Recommended)** | `rtsp://<phone-ip>:8554/live` | Low-latency HD video & audio with RTCP A/V sync for OBS, VLC, and NVR |
| **OBS Clean Feed** | `http://<phone-ip>:41737/clean` | Borderless, control-free video for OBS Browser Source |
| **Web Remote Console** | `http://<phone-ip>:41737/` | Live preview, remote zoom, and camera controls in browser |
| **Snapshot** | `http://<phone-ip>:41737/snapshot.jpg` | Save a full-resolution still photo anytime |

**Recommended OBS Studio Setup:**
- **Media Source (Recommended)**: Uncheck **Local File** → set **Input** to `rtsp://<phone-ip>:8554/live` → set **FFmpeg Options** to `rtsp_transport=tcp`.
- **Browser Source (Zero-Config)**: Set **URL** to `http://<phone-ip>:41737/clean` and match width/height to your chosen resolution (e.g., `1920 × 1080`).

> [!TIP]
> When using 60fps or 120fps, match the FPS setting in OBS **Settings → Video**.

## Build from Source

Requires JDK 17, Android SDK 34, and Gradle 8.7+:

```bash
gradle assembleRelease
```

## Notice & Credits

- **Local Network Only**: Designed for trusted local Wi-Fi networks—do not expose streaming ports directly to the public internet without protection.
- **Credits**: Built upon [AlexTOOT/LensCast](https://github.com/AlexTOOT/LensCast) and licensed under the [Apache License 2.0](./LICENSE).
