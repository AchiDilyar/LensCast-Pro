# Changelog

All notable releases of **全镜直播Pro (LensCast Pro)** are documented here.

## [1.0.3] - 2026-12-30

Smooth log-space zoom transitions, uniform 1:1 zoom dial with `2×` haptics, and rotation preview freeze under `fullSensor` for **全镜直播Pro (LensCast Pro)**.

### Highlights

- **Smooth Zoom Transitions & Sliding Indicator**: Clicking zoom stop buttons (`0.6×`, `1×`, `3×`, `6×`) now glides smoothly in perceptual log-zoom space (`180–340 ms`) with instant gesture interruption, locks the button label cleanly to the target stop without intermediate ticking, and smoothly slides the circular amber selection ring across the zoom bar in all 4 orientations.
- **Uniform 1:1 Zoom Dial, 1-Decimal Readout & `2×` Haptics**: Restricted zoom readouts to at most 1 decimal place (`0.7×`, `1×`, `2×`) with clean clearance from the pointer line, rebuilt the zoom dial with uniform-density 1:1 piecewise ticks aligned to `0.6× / 1× / 2× / 3× / 6× / 10×`, and added haptic detent feedback at `2×` alongside `0.6× / 1× / 3× / 6×` and max `10×`.
- **Rotation Preview Freeze under `fullSensor`**: Freezes `PreviewGlRenderer` buffer swaps during 90° screen rotation transitions (continuing to drain Camera2 frames) with a 4-corner compensating transform and synchronous post-rotation reset, eliminating the 1-frame squashed/misrotated preview flash while preserving native 4-way `fullSensor` UI rotation.

## [1.0.2] - 2026-12-30

Low-latency RTSP streaming overhaul with locked RTCP A/V sync and atomic rotation preview stability for **全镜直播Pro (LensCast Pro)**.

### Highlights

- **RTSP A/V Sync Overhaul**: Unified `CLOCK_BOOTTIME` capture-time timestamps across Camera2 video (`SENSOR_INFO_TIMESTAMP_SOURCE` normalized) and 48 kHz AudioRecord (`AudioRecord.getTimestamp(TIMEBASE_BOOTTIME)` + AAC-LC priming compensation), plus RFC 3550 RTCP Sender Reports (`PT=200`) and `RTP-Info` over a shared NTP clock anchor — eliminating the ~100ms audio lag.
- **RTSP Low-Latency Pipeline**: Added zero-B-frame Constrained Baseline H.264 encoder configuration (`KEY_MAX_B_FRAMES=0`, `KEY_LATENCY=1`, `KEY_LOW_LATENCY=1`), cold `DESCRIBE` SPS/PPS warmup, immediate IDR keyframe request on `PLAY`, 21.3ms 1024-sample audio frames with same-cycle AAC drain, isolated A/V outbound queues, tightened `SO_SNDBUF`, and clean interleaved RTCP RR skipping.
- **Rotation Preview Stability Fix**: Eliminated the 1-frame squashed/misrotated preview flash during portrait↔landscape orientation switches by synchronizing preview transforms, EGL surface dimensions, and frosted glass panes atomically across rotations.

## [1.0.1] - 2026-12-30

Camera HUD polish, tactile zoom feedback, and smarter focus & exposure control for **全镜直播Pro (LensCast Pro)**.

### Highlights

- **Real-Time GPU Frosted Glass HUD**: Added real-time GPU translucent frosted glass blur (`FrostedGlassOverlayView` / `PreviewGlRenderer`) across the top parameter bar, secondary option tray, zoom controls, and manual focus dock.
- **Persistent Option Tray Across Rotations & Resolution Order**: Ordered portrait resolution choices left-to-right (`720P → 1080P → 4K`), and kept open secondary option trays (Resolution / Frame Rate / Quality) anchored to the same physical glass edge across screen rotations while smoothly rotating child controls in-place.
- **Refined Tap-to-Focus & Long-Press Exposure Lock**:
  - Updated the exposure sun indicator to a clean, borderless and backgroundless icon.
  - Added long-press on the focus box to lock exposure gain via Camera2 `CONTROL_AE_LOCK`, keeping the highlighted focus frame and sun icon semi-transparently visible until unlocked.
  - Tapping anywhere else unlocks AE lock and restores EV; unlocked EV adjustments also reset cleanly on the next tap anywhere.
- **Zoom Haptic Feedback**: Added system-level haptic feedback for zoom stop buttons (silent when tapping the already active stop) and zoom wheel detents at `0.6×`, `1×`, `3×`, `6×`, and max `10×`.
- **Redesigned Shutter & Live Indicator**: Updated the shutter button with a red radial gradient and refined the streaming timer capsule to `● 直播中` / `● LIVE`.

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

[1.0.3]: https://github.com/AchiDilyar/LensCast-Pro/compare/v1.0.2...v1.0.3
[1.0.2]: https://github.com/AchiDilyar/LensCast-Pro/compare/v1.0.1...v1.0.2
[1.0.1]: https://github.com/AchiDilyar/LensCast-Pro/compare/v1.0.0...v1.0.1
[1.0.0]: https://github.com/AchiDilyar/LensCast-Pro/releases/tag/v1.0.0
