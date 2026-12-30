# Changelog

All notable releases of **全镜直播Pro (LensCast Pro)** are documented here.

## [1.0.0] - 2026-12-30

First public release of **全镜直播Pro (LensCast Pro)** — a free, open-source (~5 MB) Android wireless camera for OBS Studio and local networks.

### Highlights

- **OBS-Ready, Zero Forced Watermark**: Clean video feed (`/clean`) and low-latency RTSP stream (`:8554/live`) ready for OBS Studio, VLC, and NVR with no forced branding.
- **Up to 4K / 120fps & Quality Presets**: Supports 720p, 1080p, and 4K resolutions, 30 / 60 / 120fps (device dependent), and Low / Medium / High quality tiers.
- **Native-Style Camera Experience**:
  - Multi-lens rear zoom (`0.6×`–`10×` quick stops and smooth zoom wheel) plus front/rear camera switching.
  - Natural portrait and landscape orientation switching with orientation lock while live.
  - Tap-to-focus with side exposure (EV) slider, manual focus option, video stabilization, flashlight, and microphone toggle.
  - One-tap Blackout mode to turn off the screen while continuing to stream.
- **Optional Info Watermark**: Off by default for a clean feed; optionally display time and battery level in 3 styles (`Minimal Capsule`, `Monitor HUD`, `Film Line`) and 5 sizes.
- **Browser Web Console**: Open the phone's local Wi-Fi address on any computer to preview live, adjust camera settings remotely, take snapshots, and copy stream URLs.
- **Standalone Package**: Installs cleanly alongside upstream [AlexTOOT/LensCast](https://github.com/AlexTOOT/LensCast) under `com.opencode.multilensipcam.pro`.

[1.0.0]: https://github.com/AchiDilyar/LensCast/releases/tag/v1.0.0
