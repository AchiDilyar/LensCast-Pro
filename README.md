<p align="center">
  <img src="./docs/assets/hero-banner.svg" width="100%" alt="全镜直播Pro (LensCast Pro) v1.0.3 — 免费开源的 Android 无线摄像头，零水印直连 OBS 与浏览器">
</p>

<p align="center">
  <strong>简体中文</strong> ·
  <a href="./README.en.md">English</a> ·
  <a href="https://achidilyar.github.io/LensCast-Pro/">产品官网</a> ·
  <a href="https://github.com/AchiDilyar/LensCast-Pro/releases/download/v1.0.3/LensCast-Pro-v1.0.3.apk">下载 v1.0.3 APK</a> ·
  <a href="./CHANGELOG.md">更新日志</a>
</p>

<p align="center">
  <a href="https://github.com/AchiDilyar/LensCast-Pro/releases/tag/v1.0.3"><img src="https://img.shields.io/badge/Release-v1.0.3-FF8A1F?style=flat-square&amp;labelColor=141418" alt="Release v1.0.3"></a>
  <img src="https://img.shields.io/badge/APK-~5%20MB-26262E?style=flat-square&amp;labelColor=141418" alt="APK ~5 MB">
  <img src="https://img.shields.io/badge/Android-7.1%2B-26262E?style=flat-square&amp;labelColor=141418" alt="Android 7.1+">
  <a href="./LICENSE"><img src="https://img.shields.io/badge/License-Apache--2.0-26262E?style=flat-square&amp;labelColor=141418" alt="Apache-2.0 License"></a>
</p>

<p align="center">
  <img src="./docs/assets/showcase-mobile.png" width="100%" alt="全镜直播Pro 手机端竖屏取景、横屏变焦轮盘、可选信息水印与极简设置页预览">
</p>

<p align="center">
  <img src="./docs/assets/showcase-webui.png" width="100%" alt="全镜直播Pro 网页远程控制台预览：16:9 实时预览与右侧远程调参面板">
</p>

---

**全镜直播Pro（LensCast Pro）** 可以把你的 Android 手机变成高清无线摄像头。免费开源、无广告、无强制水印，同一 Wi-Fi 下直接接入 **OBS Studio**、**VLC** 或电脑浏览器。

## 核心亮点

- **OBS 直连 · 零强制水印**：提供纯净画面源与 RTSP 推流，无任何强制水印，直接用于 OBS 直播、录屏与网课。
- **免费开源 · 轻量纯净**：100% 免费开源，无广告无订阅，安装包仅约 **5 MB**；独立包名，可与原版共存。
- **低延迟 RTSP · 音画同步**：手机与电脑同局域网直连推流，采用零 B 帧低延迟 RTSP 管线与 RTCP 音画同步，不经云端中转，响应快、延迟低、画面稳定流畅。
- **高清高帧率**：最高支持 **4K / 120fps**（视手机硬件支持），提供低 / 中 / 高画质自由切换。
- **像原生相机一样顺手**：实时毛玻璃取景交互，支持丝滑变焦过渡与多焦段震动刻度、前后摄切换、点击对焦与长按锁定曝光、补光灯、麦克风、黑屏省电与可选信息水印。
- **网页远程控制**：电脑浏览器打开手机显示的局域网地址，即可实时预览、远程调参、抓拍与复制推流链接。

## 快速上手

- **直接下载安装包**：[LensCast-Pro-v1.0.3.apk](https://github.com/AchiDilyar/LensCast-Pro/releases/download/v1.0.3/LensCast-Pro-v1.0.3.apk)（约 5 MB · Android 7.1+）
- **全部发布版本**：[GitHub Releases](https://github.com/AchiDilyar/LensCast-Pro/releases/tag/v1.0.3) · **产品官网**：[achidilyar.github.io/LensCast-Pro](https://achidilyar.github.io/LensCast-Pro/)

1. 在 Android 手机安装 APK 并授予相机权限（需要声音时同时授予麦克风权限）。
2. 在顶部栏选好分辨率、帧率和画质，点击快门按钮开始推流。
3. 打开右上角「设置」一键复制地址，在电脑 OBS 或浏览器中打开即可使用。

## 常用地址与 OBS 接入

确保手机与电脑连在同一个 Wi-Fi，将下方 `<phone-ip>` 替换为 App 设置页中显示的实际 IP：

| 用途 | 局域网地址 | 说明 |
| --- | --- | --- |
| **OBS 推流（推荐）** | `rtsp://<phone-ip>:8554/live` | 低延迟高清音视频流（支持 RTCP 音画同步），适用于 OBS / VLC / NVR |
| **OBS 纯净画面** | `http://<phone-ip>:41737/clean` | 无任何按钮与边框的纯画面，适合 OBS 浏览器源 |
| **网页远程控制台** | `http://<phone-ip>:41737/` | 电脑浏览器实时预览、远程变焦与参数调节 |
| **高清抓拍** | `http://<phone-ip>:41737/snapshot.jpg` | 一键保存当前画面原图 |

**OBS Studio 推荐设置：**
- **媒体源（推荐）**：取消勾选「本地文件」→「输入」填 `rtsp://<phone-ip>:8554/live` →「FFmpeg 选项」填 `rtsp_transport=tcp`。
- **浏览器源（免配置）**：URL 填 `http://<phone-ip>:41737/clean`，宽高设为与输出一致（如 `1920 × 1080`）。

> [!TIP]
> 使用 60fps / 120fps 时，记得同步调高 OBS「设置 → 视频」中的帧率。

## 源码构建

需要 JDK 17、Android SDK 34 与 Gradle 8.7+：

```bash
gradle assembleRelease
```

## 注意事项与致谢

- **局域网使用**：本应用面向本地可信局域网，请勿在没有安全隔离的情况下直接将端口暴露到公网。
- **开源致谢**：基于上游项目 [AlexTOOT/LensCast](https://github.com/AlexTOOT/LensCast) 开发，遵循 [Apache License 2.0](./LICENSE) 开源许可。
