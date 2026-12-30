package com.opencode.multilensipcam

object WebDashboardPage {
    fun render(@Suppress("UNUSED_PARAMETER") versionLabel: String): String {
        return """
            <!doctype html>
            <html lang="zh-CN">
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width, initial-scale=1">
              <title>全镜直播Pro · LensCast Pro</title>
              <style>
                :root {
                  color-scheme: dark;
                  --canvas: #09090B;
                  --sidebar: #0C0C0E;
                  --surface: #141417;
                  --surface-hover: #1C1C21;
                  --border: #222226;
                  --border-btn: #2B2B30;
                  --divider: #1C1C20;
                  --amber: #FF8A1F;
                  --amber-soft: rgba(255, 138, 31, 0.12);
                  --crimson: #FF3B30;
                  --crimson-soft: rgba(255, 59, 48, 0.12);
                  --text: #F5F5F7;
                  --silver: #9898A0;
                  --muted: #63636B;
                }
                *, *::before, *::after {
                  box-sizing: border-box;
                  border-radius: 0 !important;
                }
                html, body {
                  margin: 0;
                  padding: 0;
                  height: 100%;
                  background: var(--canvas);
                  color: var(--text);
                  font-family: -apple-system, BlinkMacSystemFont, "SF Pro Text", "PingFang SC", "Inter", "Segoe UI", sans-serif;
                  font-size: 12px;
                  line-height: 1.3;
                  -webkit-font-smoothing: antialiased;
                }
                .tabular { font-variant-numeric: tabular-nums; }

                /* Full-Viewport 2-Column Flat Workspace */
                .workspace {
                  display: grid;
                  grid-template-columns: minmax(0, 1fr) 264px;
                  min-height: 100vh;
                  height: 100vh;
                  width: 100%;
                  background: var(--canvas);
                  overflow: hidden;
                }

                /* Left Main Preview Column */
                .stage-col {
                  display: flex;
                  flex-direction: column;
                  justify-content: flex-start;
                  align-items: stretch;
                  padding: 14px 16px;
                  min-width: 0;
                  overflow-y: auto;
                  background: var(--canvas);
                }
                .preview-wrap {
                  width: 100%;
                  max-width: calc((100vh - 76px) * 16 / 9);
                  display: flex;
                  flex-direction: column;
                }
                .preview-viewport {
                  position: relative;
                  width: 100%;
                  aspect-ratio: 16 / 9;
                  background: #000000;
                  border: 1px solid var(--border);
                  border-radius: 0;
                  overflow: hidden;
                  cursor: pointer;
                }
                .preview-viewport:fullscreen {
                  border: 0;
                  width: 100%;
                  height: 100%;
                }
                .preview-viewport img {
                  width: 100%;
                  height: 100%;
                  object-fit: contain;
                  display: block;
                  background: #000000;
                  opacity: 0;
                }
                .preview-viewport.has-frame img {
                  opacity: 1;
                }
                .standby-overlay {
                  position: absolute;
                  inset: 0;
                  display: flex;
                  align-items: center;
                  justify-content: center;
                  background: #000000;
                  color: var(--muted);
                  font-size: 12px;
                  letter-spacing: 0.08em;
                  pointer-events: none;
                }
                .preview-viewport.has-frame .standby-overlay {
                  display: none;
                }

                /* Compact Left-Aligned Equal-Size Action Bar */
                .action-row {
                  display: flex;
                  flex-direction: row;
                  justify-content: flex-start;
                  align-items: center;
                  gap: 6px;
                  flex-wrap: wrap;
                  margin-top: 8px;
                }
                .act-btn {
                  width: 92px;
                  height: 30px;
                  padding: 0 8px;
                  border: 1px solid var(--border-btn);
                  border-radius: 0;
                  background: var(--surface);
                  color: var(--text);
                  font: 500 12px/1 inherit;
                  display: inline-flex;
                  align-items: center;
                  justify-content: center;
                  text-decoration: none;
                  cursor: pointer;
                  white-space: nowrap;
                  overflow: hidden;
                  text-overflow: ellipsis;
                }
                .act-btn:hover:not(:disabled) {
                  background: var(--surface-hover);
                  border-color: #3E3E46;
                }
                .act-btn:disabled {
                  opacity: 0.35;
                  cursor: not-allowed;
                }
                .act-btn.stream-idle {
                  border-color: var(--amber);
                  color: var(--amber);
                  background: var(--amber-soft);
                }
                .act-btn.stream-idle:hover:not(:disabled) {
                  background: rgba(255, 138, 31, 0.2);
                  border-color: var(--amber);
                }
                .act-btn.stream-live {
                  border-color: var(--crimson);
                  color: var(--crimson);
                  background: var(--crimson-soft);
                }
                .act-btn.stream-live:hover:not(:disabled) {
                  background: rgba(255, 59, 48, 0.2);
                  border-color: var(--crimson);
                }
                .act-btn.copied {
                  border-color: var(--amber);
                  color: var(--amber);
                  background: var(--amber-soft);
                }

                /* Right Compact Broadcast Sidebar */
                .sidebar {
                  width: 264px;
                  height: 100vh;
                  overflow-y: auto;
                  background: var(--sidebar);
                  border-left: 1px solid var(--border);
                  padding: 10px 12px 18px;
                  display: flex;
                  flex-direction: column;
                  gap: 0;
                }
                .section {
                  padding: 9px 0;
                  border-bottom: 1px solid var(--divider);
                  display: flex;
                  flex-direction: column;
                  gap: 6px;
                }
                .section:first-child {
                  padding-top: 2px;
                }
                .section:last-child {
                  border-bottom: 0;
                }
                .section[hidden],
                .sub-panel[hidden] {
                  display: none;
                }
                .sec-head {
                  display: flex;
                  align-items: center;
                  justify-content: space-between;
                  gap: 8px;
                }
                .sec-label {
                  font-size: 11px;
                  font-weight: 600;
                  color: var(--silver);
                  letter-spacing: 0.02em;
                }
                .sec-val {
                  font-size: 11px;
                  font-weight: 600;
                  color: var(--amber);
                }
                .sec-val.resettable {
                  cursor: pointer;
                  text-decoration: underline;
                  text-underline-offset: 2px;
                }
                .sec-val.muted {
                  color: var(--muted);
                  text-decoration: none;
                  cursor: default;
                }
                .sec-note {
                  font-size: 10px;
                  color: var(--muted);
                  margin-top: 1px;
                }
                .sec-note.warn {
                  color: var(--amber);
                }

                /* Flat Multi-Cell Bar (Zero Radius) */
                .cell-bar {
                  display: grid;
                  border: 1px solid var(--border-btn);
                  border-radius: 0;
                  background: var(--surface);
                  width: 100%;
                }
                .cell-bar.cols-2 { grid-template-columns: repeat(2, minmax(0, 1fr)); }
                .cell-bar.cols-3 { grid-template-columns: repeat(3, minmax(0, 1fr)); }
                .cell-bar.cols-5 { grid-template-columns: repeat(5, minmax(0, 1fr)); }
                .cell-bar.cols-5 .cell-btn { padding: 0 2px; }
                .cell-bar.auto-cols { grid-auto-flow: column; grid-auto-columns: minmax(0, 1fr); }
                .cell-btn {
                  height: 26px;
                  padding: 0 6px;
                  border: 0;
                  border-right: 1px solid var(--border-btn);
                  border-radius: 0;
                  background: transparent;
                  color: var(--silver);
                  font: 500 11px/1 inherit;
                  cursor: pointer;
                  white-space: nowrap;
                  overflow: hidden;
                  text-overflow: ellipsis;
                }
                .cell-btn:last-child {
                  border-right: 0;
                }
                .cell-btn:hover:not(:disabled):not(.active) {
                  background: var(--surface-hover);
                  color: var(--text);
                }
                .cell-btn.active {
                  background: var(--amber);
                  color: #09090B;
                  font-weight: 700;
                }
                .cell-btn:disabled {
                  opacity: 0.28;
                  cursor: not-allowed;
                }

                /* Flat Zoom Stops */
                .zoom-stops {
                  display: flex;
                  flex-wrap: wrap;
                  gap: 4px;
                }
                .zoom-stops:empty {
                  display: none;
                }
                .zoom-stop-btn {
                  height: 24px;
                  min-width: 40px;
                  flex: 1 1 0;
                  padding: 0 6px;
                  border: 1px solid var(--border-btn);
                  border-radius: 0;
                  background: var(--surface);
                  color: var(--silver);
                  font: 500 11px/1 inherit;
                  cursor: pointer;
                }
                .zoom-stop-btn:hover:not(:disabled):not(.active) {
                  background: var(--surface-hover);
                  color: var(--text);
                }
                .zoom-stop-btn.active {
                  border-color: var(--amber);
                  background: var(--amber-soft);
                  color: var(--amber);
                  font-weight: 700;
                }

                /* Flat Select */
                .select-wrap {
                  position: relative;
                  width: 100%;
                }
                .flat-select {
                  width: 100%;
                  height: 28px;
                  padding: 0 24px 0 8px;
                  border: 1px solid var(--border-btn);
                  border-radius: 0;
                  background: var(--surface);
                  color: var(--text);
                  font: 500 12px/1 inherit;
                  appearance: none;
                  -webkit-appearance: none;
                  cursor: pointer;
                  outline: none;
                }
                .flat-select:hover:not(:disabled) {
                  border-color: #3E3E46;
                }
                .flat-select:focus {
                  border-color: var(--amber);
                }
                .flat-select option {
                  background: #141417;
                  color: var(--text);
                }
                .select-caret {
                  position: absolute;
                  right: 8px;
                  top: 50%;
                  transform: translateY(-50%);
                  color: var(--silver);
                  font-size: 9px;
                  pointer-events: none;
                }

                /* Thin Sharp Flat Range Slider */
                .flat-slider {
                  -webkit-appearance: none;
                  appearance: none;
                  width: 100%;
                  height: 4px;
                  margin: 5px 0 2px;
                  border-radius: 0;
                  background: linear-gradient(
                    to right,
                    var(--amber) 0%,
                    var(--amber) var(--pct, 0%),
                    #26262C var(--pct, 0%),
                    #26262C 100%
                  );
                  outline: none;
                  cursor: pointer;
                }
                .flat-slider:disabled {
                  opacity: 0.3;
                  cursor: not-allowed;
                }
                .flat-slider::-webkit-slider-thumb {
                  -webkit-appearance: none;
                  appearance: none;
                  width: 10px;
                  height: 14px;
                  border-radius: 0;
                  background: var(--text);
                  border: 1px solid var(--amber);
                  cursor: pointer;
                }
                .flat-slider::-moz-range-thumb {
                  width: 10px;
                  height: 14px;
                  border-radius: 0;
                  background: var(--text);
                  border: 1px solid var(--amber);
                  cursor: pointer;
                }

                /* Flat Square Toggle Rows */
                .toggle-row {
                  display: flex;
                  align-items: center;
                  justify-content: space-between;
                  gap: 8px;
                }
                .toggle-row + .toggle-row {
                  margin-top: 4px;
                }
                .toggle-btn {
                  min-width: 44px;
                  height: 24px;
                  padding: 0 8px;
                  border: 1px solid var(--border-btn);
                  border-radius: 0;
                  background: var(--surface);
                  color: var(--silver);
                  font: 600 11px/1 inherit;
                  cursor: pointer;
                  flex-shrink: 0;
                }
                .toggle-btn:hover:not(:disabled) {
                  border-color: #3E3E46;
                  color: var(--text);
                }
                .toggle-btn.on {
                  border-color: var(--amber);
                  background: var(--amber);
                  color: #09090B;
                }
                .toggle-btn:disabled {
                  opacity: 0.3;
                  cursor: not-allowed;
                }

                .sub-panel {
                  display: flex;
                  flex-direction: column;
                  gap: 6px;
                  padding-top: 4px;
                }

                @media (max-width: 760px) {
                  .workspace {
                    grid-template-columns: 1fr;
                    height: auto;
                    overflow: visible;
                  }
                  .preview-wrap {
                    max-width: 100%;
                  }
                  .sidebar {
                    width: 100%;
                    height: auto;
                    overflow: visible;
                    border-left: 0;
                    border-top: 1px solid var(--border);
                  }
                }
              </style>
            </head>
            <body>
              <div class="workspace">
                <!-- Left Main Preview Column -->
                <main class="stage-col">
                  <div class="preview-wrap">
                    <div id="previewViewport" class="preview-viewport">
                      <img id="previewImg" alt="" draggable="false">
                      <div id="standbyOverlay" class="standby-overlay" data-i18n="standby">待机中</div>
                    </div>

                    <div class="action-row">
                      <button id="streamToggleBtn" class="act-btn stream-idle" type="button" disabled data-i18n="startLive">开始直播</button>
                      <button id="fullscreenBtn" class="act-btn" type="button" data-i18n="fullscreen">全屏</button>
                      <a class="act-btn" href="/snapshot.jpg" target="_blank" rel="noreferrer" data-i18n="snapshot">抓拍</a>
                      <button id="copyCleanBtn" class="act-btn" type="button" data-i18n="copyClean">纯净画面</button>
                      <button id="copyRtspBtn" class="act-btn" type="button" disabled data-i18n="copyRtsp">RTSP地址</button>
                    </div>
                  </div>
                </main>

                <!-- Right Compact Broadcast Configuration Sidebar -->
                <aside class="sidebar">
                  <!-- 镜头 -->
                  <div class="section">
                    <div class="sec-head">
                      <span class="sec-label" data-i18n="camera">镜头</span>
                    </div>
                    <div id="cameraSegment" class="cell-bar cols-2"></div>
                  </div>

                  <!-- 变焦 -->
                  <div id="zoomSection" class="section" hidden>
                    <div class="sec-head">
                      <span class="sec-label" data-i18n="zoom">变焦</span>
                      <span id="zoomReadout" class="sec-val tabular">1.0×</span>
                    </div>
                    <div id="zoomStopsGroup" class="zoom-stops tabular"></div>
                    <input id="zoomSlider" class="flat-slider" type="range" min="0" max="1000" step="1" value="0">
                  </div>

                  <!-- 分辨率 -->
                  <div class="section">
                    <div class="sec-head">
                      <label class="sec-label" for="resolutionSelect" data-i18n="resolution">分辨率</label>
                    </div>
                    <div class="select-wrap">
                      <select id="resolutionSelect" class="flat-select tabular"></select>
                      <span class="select-caret" aria-hidden="true">▼</span>
                    </div>
                  </div>

                  <!-- 帧率 -->
                  <div class="section">
                    <div class="sec-head">
                      <span class="sec-label" data-i18n="frameRate">帧率</span>
                    </div>
                    <div id="fpsSegment" class="cell-bar cols-3 tabular"></div>
                  </div>

                  <!-- 画质 -->
                  <div class="section">
                    <div class="sec-head">
                      <span class="sec-label" data-i18n="quality">画质</span>
                    </div>
                    <div id="qualitySegment" class="cell-bar cols-3">
                      <button class="cell-btn" type="button" data-quality-tier="low" data-i18n="qualityLow">低</button>
                      <button class="cell-btn" type="button" data-quality-tier="medium" data-i18n="qualityMedium">中</button>
                      <button class="cell-btn" type="button" data-quality-tier="high" data-i18n="qualityHigh">高</button>
                    </div>
                  </div>

                  <!-- 闪光灯 & 麦克风 -->
                  <div class="section">
                    <div class="toggle-row">
                      <div>
                        <div class="sec-label" data-i18n="torch">闪光灯</div>
                        <div id="torchNote" class="sec-note" hidden></div>
                      </div>
                      <button id="torchToggleBtn" class="toggle-btn" type="button" disabled data-i18n="stateOff">关</button>
                    </div>
                    <div class="toggle-row">
                      <div>
                        <div class="sec-label" data-i18n="micAudio">麦克风</div>
                        <div id="audioNote" class="sec-note" hidden></div>
                      </div>
                      <button id="audioToggleBtn" class="toggle-btn" type="button" disabled data-i18n="stateOff">关</button>
                    </div>
                  </div>

                  <!-- 曝光 -->
                  <div class="section">
                    <div class="sec-head">
                      <label class="sec-label" for="exposureSlider" data-i18n="exposure">曝光</label>
                      <span id="exposureReadout" class="sec-val tabular muted">0.0 EV</span>
                    </div>
                    <input id="exposureSlider" class="flat-slider" type="range" min="-6" max="6" step="1" value="0" disabled>
                  </div>

                  <!-- 对焦 -->
                  <div class="section">
                    <div class="sec-head">
                      <span class="sec-label" data-i18n="focus">对焦</span>
                    </div>
                    <div id="focusSegment" class="cell-bar cols-2">
                      <button class="cell-btn" type="button" data-focus-mode="auto" data-i18n="focusAuto">自动</button>
                      <button class="cell-btn" type="button" data-focus-mode="manual" data-i18n="focusManual">手动</button>
                    </div>
                    <div id="focusDistancePanel" class="sub-panel" hidden>
                      <div class="sec-head">
                        <label class="sec-label" for="focusDistanceSlider" data-i18n="focusDistance">对焦距离</label>
                        <span id="focusDistanceReadout" class="sec-val tabular" data-i18n="infinity">无限远</span>
                      </div>
                      <input id="focusDistanceSlider" class="flat-slider" type="range" min="0" max="1" step="0.001" value="0">
                    </div>
                  </div>

                  <!-- 信息水印 -->
                  <div class="section">
                    <div class="toggle-row">
                      <span class="sec-label" data-i18n="watermark">信息水印</span>
                      <button id="overlayToggleBtn" class="toggle-btn" type="button" data-i18n="stateOff">关</button>
                    </div>
                    <div id="overlayOptionsPanel" class="sub-panel" hidden>
                      <div class="sec-head">
                        <span class="sec-label" data-i18n="watermarkSize">水印尺寸</span>
                      </div>
                      <div id="overlaySizeSegment" class="cell-bar cols-5">
                        <button class="cell-btn" type="button" data-overlay-size="15" data-i18n="sizeXs">极小</button>
                        <button class="cell-btn" type="button" data-overlay-size="30" data-i18n="sizeS">小</button>
                        <button class="cell-btn" type="button" data-overlay-size="50" data-i18n="sizeStd">标准</button>
                        <button class="cell-btn" type="button" data-overlay-size="75" data-i18n="sizeL">大</button>
                        <button class="cell-btn" type="button" data-overlay-size="100" data-i18n="sizeXl">极大</button>
                      </div>
                      <div class="sec-head" style="margin-top:2px;">
                        <span class="sec-label" data-i18n="watermarkStyle">水印样式</span>
                      </div>
                      <div id="overlayThemeSegment" class="cell-bar cols-3">
                        <button class="cell-btn" type="button" data-overlay-theme="capsule" data-i18n="themeCapsule">胶囊</button>
                        <button class="cell-btn" type="button" data-overlay-theme="monitor_hud" data-i18n="themeHud">监视器</button>
                        <button class="cell-btn" type="button" data-overlay-theme="film_line" data-i18n="themeFilm">细线</button>
                      </div>
                    </div>
                  </div>
                </aside>
              </div>

              <script>
                (function () {
                  const isZh = (navigator.language || '').toLowerCase().startsWith('zh');
                  document.documentElement.lang = isZh ? 'zh-CN' : 'en';

                  const dict = isZh ? {
                    standby: '待机中',
                    offline: '连接断开',
                    startLive: '开始直播',
                    stopLive: '停止直播',
                    starting: '开启中...',
                    stopping: '停止中...',
                    fullscreen: '全屏',
                    snapshot: '抓拍',
                    copyClean: '纯净画面',
                    copyRtsp: 'RTSP地址',
                    copied: '已复制',
                    copyFailed: '复制失败',
                    camera: '镜头',
                    cameraFallback: '摄像头',
                    zoom: '变焦',
                    resolution: '分辨率',
                    frameRate: '帧率',
                    fpsUnsupported: '当前分辨率不支持 {fps} fps',
                    quality: '画质',
                    qualityLow: '低',
                    qualityMedium: '中',
                    qualityHigh: '高',
                    torch: '闪光灯',
                    torchUnsupported: '不支持',
                    micAudio: '麦克风',
                    audioUnsupported: '不支持',
                    audioNeedPerm: '需授权麦克风权限',
                    audioLive: '伴音推流中',
                    exposure: '曝光',
                    exposureResetTip: '点击重置为 0.0 EV',
                    focus: '对焦',
                    focusAuto: '自动',
                    focusManual: '手动',
                    focusDistance: '对焦距离',
                    infinity: '无限远',
                    macro: '最近',
                    watermark: '信息水印',
                    watermarkSize: '水印尺寸',
                    watermarkStyle: '水印样式',
                    sizeXs: '极小',
                    sizeS: '小',
                    sizeStd: '标准',
                    sizeL: '大',
                    sizeXl: '极大',
                    themeCapsule: '胶囊',
                    themeHud: '监视器',
                    themeFilm: '细线',
                    stateOn: '开',
                    stateOff: '关'
                  } : {
                    standby: 'STANDBY',
                    offline: 'OFFLINE',
                    startLive: 'Start Live',
                    stopLive: 'Stop Live',
                    starting: 'Starting...',
                    stopping: 'Stopping...',
                    fullscreen: 'Fullscreen',
                    snapshot: 'Snapshot',
                    copyClean: 'Clean URL',
                    copyRtsp: 'RTSP URL',
                    copied: 'Copied',
                    copyFailed: 'Failed',
                    camera: 'Camera',
                    cameraFallback: 'Camera',
                    zoom: 'Zoom',
                    resolution: 'Resolution',
                    frameRate: 'FPS',
                    fpsUnsupported: '{fps} fps unsupported at this resolution',
                    quality: 'Quality',
                    qualityLow: 'Low',
                    qualityMedium: 'Med',
                    qualityHigh: 'High',
                    torch: 'Flash',
                    torchUnsupported: 'Unsupported',
                    micAudio: 'Mic',
                    audioUnsupported: 'Unsupported',
                    audioNeedPerm: 'Permission needed',
                    audioLive: 'Streaming',
                    exposure: 'Exposure',
                    exposureResetTip: 'Click to reset to 0.0 EV',
                    focus: 'Focus',
                    focusAuto: 'Auto',
                    focusManual: 'Manual',
                    focusDistance: 'Distance',
                    infinity: 'Infinity',
                    macro: 'Macro',
                    watermark: 'Info Watermark',
                    watermarkSize: 'Watermark Size',
                    watermarkStyle: 'Watermark Style',
                    sizeXs: 'XS',
                    sizeS: 'S',
                    sizeStd: 'Std',
                    sizeL: 'L',
                    sizeXl: 'XL',
                    themeCapsule: 'Capsule',
                    themeHud: 'HUD',
                    themeFilm: 'Line',
                    stateOn: 'ON',
                    stateOff: 'OFF'
                  };

                  function t(key) {
                    return dict[key] || key;
                  }

                  document.querySelectorAll('[data-i18n]').forEach(function (node) {
                    node.textContent = t(node.dataset.i18n);
                  });

                  const el = {
                    previewViewport: document.getElementById('previewViewport'),
                    previewImg: document.getElementById('previewImg'),
                    standbyOverlay: document.getElementById('standbyOverlay'),
                    streamToggleBtn: document.getElementById('streamToggleBtn'),
                    fullscreenBtn: document.getElementById('fullscreenBtn'),
                    copyCleanBtn: document.getElementById('copyCleanBtn'),
                    copyRtspBtn: document.getElementById('copyRtspBtn'),
                    cameraSegment: document.getElementById('cameraSegment'),
                    zoomSection: document.getElementById('zoomSection'),
                    zoomReadout: document.getElementById('zoomReadout'),
                    zoomStopsGroup: document.getElementById('zoomStopsGroup'),
                    zoomSlider: document.getElementById('zoomSlider'),
                    resolutionSelect: document.getElementById('resolutionSelect'),
                    fpsSegment: document.getElementById('fpsSegment'),
                    qualityButtons: Array.from(document.querySelectorAll('[data-quality-tier]')),
                    torchToggleBtn: document.getElementById('torchToggleBtn'),
                    torchNote: document.getElementById('torchNote'),
                    audioToggleBtn: document.getElementById('audioToggleBtn'),
                    audioNote: document.getElementById('audioNote'),
                    exposureSlider: document.getElementById('exposureSlider'),
                    exposureReadout: document.getElementById('exposureReadout'),
                    focusButtons: Array.from(document.querySelectorAll('[data-focus-mode]')),
                    focusDistancePanel: document.getElementById('focusDistancePanel'),
                    focusDistanceSlider: document.getElementById('focusDistanceSlider'),
                    focusDistanceReadout: document.getElementById('focusDistanceReadout'),
                    overlayToggleBtn: document.getElementById('overlayToggleBtn'),
                    overlayOptionsPanel: document.getElementById('overlayOptionsPanel'),
                    overlaySizeButtons: Array.from(document.querySelectorAll('[data-overlay-size]')),
                    overlayThemeButtons: Array.from(document.querySelectorAll('[data-overlay-theme]'))
                  };

                  const OVERLAY_SIZE_TIERS = [15, 30, 50, 75, 100];

                  function nearestOverlaySizeTier(value) {
                    const num = typeof value === 'number' && !Number.isNaN(value) ? value : 50;
                    let best = OVERLAY_SIZE_TIERS[0];
                    let bestDiff = Math.abs(num - best);
                    for (let i = 1; i < OVERLAY_SIZE_TIERS.length; i += 1) {
                      const diff = Math.abs(num - OVERLAY_SIZE_TIERS[i]);
                      if (diff < bestDiff) {
                        best = OVERLAY_SIZE_TIERS[i];
                        bestDiff = diff;
                      }
                    }
                    return best;
                  }

                  const ui = {
                    state: null,
                    previewSession: null,
                    busyStreaming: false,
                    dragging: null,
                    timers: {},
                    copyTimers: {},
                    cameraRenderKey: '',
                    zoomStopsKey: '',
                    resolutionsKey: '',
                    fpsKey: '',
                    actionSeq: 0
                  };

                  function updateSliderFill(slider) {
                    const min = Number(slider.min);
                    const max = Number(slider.max);
                    const val = Number(slider.value);
                    const pct = max > min ? ((val - min) / (max - min)) * 100 : 0;
                    slider.style.setProperty('--pct', Math.max(0, Math.min(100, pct)).toFixed(2) + '%');
                  }

                  function setToggleBtn(btn, isOn, disabled) {
                    btn.disabled = !!disabled;
                    btn.classList.toggle('on', !!isOn);
                    btn.textContent = isOn ? t('stateOn') : t('stateOff');
                  }

                  function formatZoomStop(value) {
                    const rounded = Math.round(value * 100) / 100;
                    return String(rounded) + '×';
                  }

                  function formatZoomReadout(value) {
                    if (typeof value !== 'number' || Number.isNaN(value)) return '1.0×';
                    const rounded = Math.round(value * 10) / 10;
                    return rounded.toFixed(1) + '×';
                  }

                  function zoomSliderToRatio(progress) {
                    const s = ui.state;
                    const min = s && s.zoomMin > 0 ? s.zoomMin : 1;
                    const max = s && s.zoomMax > min ? s.zoomMax : min;
                    if (max <= min) return min;
                    const ratio = min * Math.pow(max / min, progress / 1000);
                    return Math.max(min, Math.min(max, ratio));
                  }

                  function zoomRatioToSlider(ratio) {
                    const s = ui.state;
                    const min = s && s.zoomMin > 0 ? s.zoomMin : 1;
                    const max = s && s.zoomMax > min ? s.zoomMax : min;
                    if (max <= min) return 0;
                    const clamped = Math.max(min, Math.min(max, ratio));
                    const tVal = Math.log(clamped / min) / Math.log(max / min);
                    return Math.round(Math.max(0, Math.min(1, tVal)) * 1000);
                  }

                  function shortResolution(raw) {
                    if (typeof raw !== 'string') return '--';
                    const m = raw.match(/^(\d+)x(\d+)$/i);
                    if (!m) return raw || '--';
                    const shortEdge = Math.min(Number(m[1]), Number(m[2]));
                    if (shortEdge >= 2160) return '4K';
                    if (shortEdge >= 1440) return '1440P';
                    if (shortEdge >= 1080) return '1080P';
                    if (shortEdge >= 720) return '720P';
                    if (shortEdge >= 480) return '480P';
                    return raw;
                  }

                  function formatResolutionOption(raw) {
                    const shortLabel = shortResolution(raw);
                    if (shortLabel === raw || shortLabel === '--') return raw;
                    return shortLabel + ' (' + raw.replace('x', '×') + ')';
                  }

                  function formatEv(index, step) {
                    if (index == null || Number.isNaN(Number(index))) return '0.0 EV';
                    const n = Math.round(Number(index));
                    if (typeof step === 'number' && step > 0 && step < 1) {
                      const ev = n * step;
                      const absEv = Math.abs(ev) < 0.05 ? 0 : ev;
                      const sign = absEv > 0 ? '+' : '';
                      return sign + absEv.toFixed(1) + ' EV';
                    }
                    const sign = n > 0 ? '+' : '';
                    return sign + n + ' EV';
                  }

                  function formatFocusDistance(value, min, max) {
                    if (typeof value !== 'number' || Number.isNaN(value) || value <= min + 0.0005) {
                      return t('infinity');
                    }
                    if (value >= max - 0.0005) {
                      return t('macro');
                    }
                    const span = Math.max(max - min, 0.0001);
                    const pct = Math.round(((value - min) / span) * 100);
                    return Math.max(1, Math.min(99, pct)) + '%';
                  }

                  function sendControl(params, refreshAfter) {
                    ui.actionSeq += 1;
                    const qs = new URLSearchParams();
                    Object.keys(params).forEach(function (k) {
                      if (params[k] !== undefined && params[k] !== null) {
                        qs.set(k, String(params[k]));
                      }
                    });
                    return fetch('/api/control?' + qs.toString(), { cache: 'no-store' })
                      .then(function () {
                        if (refreshAfter !== false) return refreshState();
                      })
                      .catch(function () {});
                  }

                  function scheduleControl(key, params, delayMs) {
                    clearTimeout(ui.timers[key]);
                    ui.timers[key] = setTimeout(function () {
                      sendControl(params, false);
                    }, delayMs);
                  }

                  async function copyText(text) {
                    if (!text) return false;
                    try {
                      if (navigator.clipboard && navigator.clipboard.writeText) {
                        await navigator.clipboard.writeText(text);
                        return true;
                      }
                    } catch (_) {}
                    const input = document.createElement('input');
                    input.value = text;
                    input.style.position = 'fixed';
                    input.style.opacity = '0';
                    document.body.appendChild(input);
                    input.select();
                    let ok = false;
                    try { ok = document.execCommand('copy'); } catch (_) {}
                    document.body.removeChild(input);
                    return ok;
                  }

                  function flashCopyButton(button, idleKey, ok) {
                    clearTimeout(ui.copyTimers[idleKey]);
                    button.textContent = ok ? t('copied') : t('copyFailed');
                    button.classList.toggle('copied', ok);
                    ui.copyTimers[idleKey] = setTimeout(function () {
                      button.textContent = t(idleKey);
                      button.classList.remove('copied');
                    }, 1400);
                  }

                  function toggleFullscreen() {
                    if (document.fullscreenElement) {
                      document.exitFullscreen().catch(function () {});
                    } else if (document.fullscreenEnabled) {
                      el.previewViewport.requestFullscreen().catch(function () {
                        window.open('/clean', '_blank', 'noopener');
                      });
                    } else {
                      window.open('/clean', '_blank', 'noopener');
                    }
                  }

                  function renderCameraSegment(options, selectedKey) {
                    const list = Array.isArray(options) ? options : [];
                    const key = list.map(function (o) { return o.value + ':' + o.label; }).join('|') + '::' + (selectedKey || '');
                    if (key === ui.cameraRenderKey) return;
                    ui.cameraRenderKey = key;
                    el.cameraSegment.innerHTML = '';
                    el.cameraSegment.className = 'cell-bar ' + (list.length === 2 ? 'cols-2' : 'auto-cols');
                    if (list.length === 0) {
                      const btn = document.createElement('button');
                      btn.className = 'cell-btn';
                      btn.type = 'button';
                      btn.disabled = true;
                      btn.textContent = t('cameraFallback');
                      el.cameraSegment.appendChild(btn);
                      return;
                    }
                    list.forEach(function (opt) {
                      const btn = document.createElement('button');
                      btn.className = 'cell-btn' + (opt.value === selectedKey ? ' active' : '');
                      btn.type = 'button';
                      btn.textContent = opt.label || opt.value;
                      btn.addEventListener('click', function () {
                        if (ui.state && ui.state.selectedCameraKey === opt.value) return;
                        sendControl({ camera: opt.value });
                      });
                      el.cameraSegment.appendChild(btn);
                    });
                  }

                  function highlightActiveZoomStop(currentZoom) {
                    const buttons = el.zoomStopsGroup.querySelectorAll('.zoom-stop-btn');
                    buttons.forEach(function (btn) {
                      const stopVal = Number(btn.dataset.stop);
                      const active = typeof currentZoom === 'number' && Math.abs(stopVal - currentZoom) < 0.06;
                      btn.classList.toggle('active', active);
                    });
                  }

                  function renderZoomStops(stops, currentZoom) {
                    const list = Array.isArray(stops) ? stops : [];
                    const stopsKey = list.join(',');
                    if (stopsKey !== ui.zoomStopsKey) {
                      ui.zoomStopsKey = stopsKey;
                      el.zoomStopsGroup.innerHTML = '';
                      list.forEach(function (stopVal) {
                        const btn = document.createElement('button');
                        btn.className = 'zoom-stop-btn';
                        btn.type = 'button';
                        btn.dataset.stop = String(stopVal);
                        btn.textContent = formatZoomStop(stopVal);
                        btn.addEventListener('click', function () {
                          el.zoomSlider.value = String(zoomRatioToSlider(stopVal));
                          updateSliderFill(el.zoomSlider);
                          el.zoomReadout.textContent = formatZoomReadout(stopVal);
                          highlightActiveZoomStop(stopVal);
                          sendControl({ zoom: Number(stopVal).toFixed(3) });
                        });
                        el.zoomStopsGroup.appendChild(btn);
                      });
                    }
                    highlightActiveZoomStop(currentZoom);
                  }

                  function renderResolutions(options, selected) {
                    const list = Array.isArray(options) ? options : [];
                    const key = list.join('|');
                    if (key !== ui.resolutionsKey) {
                      ui.resolutionsKey = key;
                      el.resolutionSelect.innerHTML = '';
                      list.forEach(function (res) {
                        const opt = document.createElement('option');
                        opt.value = res;
                        opt.textContent = formatResolutionOption(res);
                        el.resolutionSelect.appendChild(opt);
                      });
                    }
                    if (selected && el.resolutionSelect.value !== selected) {
                      el.resolutionSelect.value = selected;
                    }
                    el.resolutionSelect.disabled = list.length === 0;
                  }

                  function renderFpsSegment(tiers, supported, selectedFps) {
                    const allTiers = Array.isArray(tiers) && tiers.length > 0 ? tiers : [30, 60, 120];
                    const supportedSet = new Set(Array.isArray(supported) ? supported : []);
                    const key = allTiers.join(',') + '|' + Array.from(supportedSet).join(',') + '|' + String(selectedFps);
                    if (key === ui.fpsKey) return;
                    ui.fpsKey = key;
                    el.fpsSegment.innerHTML = '';
                    el.fpsSegment.className = 'cell-bar cols-' + Math.min(3, Math.max(2, allTiers.length)) + ' tabular';
                    allTiers.forEach(function (fps) {
                      const isSupported = supportedSet.has(fps);
                      const isActive = Number(selectedFps) === Number(fps);
                      const btn = document.createElement('button');
                      btn.className = 'cell-btn' + (isActive ? ' active' : '');
                      btn.type = 'button';
                      btn.textContent = String(fps);
                      btn.disabled = !isSupported;
                      if (!isSupported) {
                        btn.title = t('fpsUnsupported').replace('{fps}', String(fps));
                      }
                      btn.addEventListener('click', function () {
                        if (!isSupported || (ui.state && Number(ui.state.selectedFps) === Number(fps))) return;
                        sendControl({ fps: fps });
                      });
                      el.fpsSegment.appendChild(btn);
                    });
                  }

                  function updatePreviewFeed(state) {
                    const nextSession = state.streaming ? state.previewSession : null;
                    if (nextSession != null) {
                      if (nextSession !== ui.previewSession || (el.previewImg.complete && !el.previewImg.naturalWidth)) {
                        el.previewImg.src = '/video?preview=' + Date.now();
                      }
                    } else {
                      if (ui.previewSession != null || el.previewImg.getAttribute('src')) {
                        el.previewImg.removeAttribute('src');
                      }
                      el.previewViewport.classList.remove('has-frame');
                    }
                    ui.previewSession = nextSession;
                  }

                  function renderState(state) {
                    ui.state = state;
                    el.standbyOverlay.textContent = t('standby');

                    // Start / Stop Live button
                    el.streamToggleBtn.disabled = ui.busyStreaming;
                    if (!ui.busyStreaming) {
                      el.streamToggleBtn.classList.toggle('stream-idle', !state.streaming);
                      el.streamToggleBtn.classList.toggle('stream-live', !!state.streaming);
                      el.streamToggleBtn.textContent = state.streaming ? t('stopLive') : t('startLive');
                    }

                    // Copy RTSP button
                    el.copyRtspBtn.disabled = !(state.rtspAvailable && state.rtspUrl);

                    // Video stream
                    updatePreviewFeed(state);

                    // 镜头
                    renderCameraSegment(state.cameraOptions, state.selectedCameraKey);

                    // 变焦
                    const canZoom = !!state.zoomSupported && typeof state.zoomMin === 'number' && typeof state.zoomMax === 'number' && state.zoomMax > state.zoomMin;
                    el.zoomSection.hidden = !canZoom;
                    if (canZoom) {
                      const zVal = typeof state.zoomValue === 'number' ? state.zoomValue : state.zoomMin;
                      if (ui.dragging !== 'zoom') {
                        el.zoomSlider.value = String(zoomRatioToSlider(zVal));
                        updateSliderFill(el.zoomSlider);
                        el.zoomReadout.textContent = formatZoomReadout(zVal);
                        renderZoomStops(state.zoomStops, zVal);
                      }
                    }

                    // 分辨率 / 帧率 / 画质
                    renderResolutions(state.resolutionOptions, state.selectedResolution);
                    renderFpsSegment(state.fpsTiers, state.fpsOptions, state.selectedFps);
                    const activeQuality = state.qualityTier || 'medium';
                    el.qualityButtons.forEach(function (btn) {
                      btn.classList.toggle('active', btn.dataset.qualityTier === activeQuality);
                    });

                    // 闪光灯
                    setToggleBtn(el.torchToggleBtn, !!state.torchEnabled, !state.torchSupported);
                    el.torchNote.hidden = !!state.torchSupported;
                    if (!state.torchSupported) {
                      el.torchNote.textContent = t('torchUnsupported');
                      el.torchNote.className = 'sec-note';
                    }

                    // 麦克风
                    setToggleBtn(el.audioToggleBtn, !!state.audioEnabled, !state.audioSupported);
                    if (!state.audioSupported) {
                      el.audioNote.hidden = false;
                      el.audioNote.textContent = t('audioUnsupported');
                      el.audioNote.className = 'sec-note';
                    } else if (!state.audioPermissionGranted) {
                      el.audioNote.hidden = false;
                      el.audioNote.textContent = t('audioNeedPerm');
                      el.audioNote.className = 'sec-note warn';
                    } else if (state.audioEnabled && (state.audioRunning || state.audioStreaming)) {
                      el.audioNote.hidden = false;
                      el.audioNote.textContent = t('audioLive');
                      el.audioNote.className = 'sec-note';
                    } else {
                      el.audioNote.hidden = true;
                    }

                    // 曝光
                    const canExp = !!state.exposureSupported && typeof state.exposureMin === 'number' && typeof state.exposureMax === 'number';
                    el.exposureSlider.disabled = !canExp;
                    if (canExp) {
                      el.exposureSlider.min = String(state.exposureMin);
                      el.exposureSlider.max = String(state.exposureMax);
                      if (ui.dragging !== 'exposure') {
                        const evVal = typeof state.exposureValue === 'number' ? state.exposureValue : 0;
                        el.exposureSlider.value = String(evVal);
                        updateSliderFill(el.exposureSlider);
                        el.exposureReadout.textContent = formatEv(evVal, state.exposureStep);
                        const isNonZero = evVal !== 0;
                        el.exposureReadout.className = 'sec-val tabular' + (isNonZero ? ' resettable' : ' muted');
                        el.exposureReadout.title = isNonZero ? t('exposureResetTip') : '';
                      }
                    } else {
                      el.exposureSlider.value = '0';
                      updateSliderFill(el.exposureSlider);
                      el.exposureReadout.textContent = '--';
                      el.exposureReadout.className = 'sec-val tabular muted';
                    }

                    // 对焦
                    const focusMode = state.focusMode === 'manual' ? 'manual' : 'auto';
                    el.focusButtons.forEach(function (btn) {
                      btn.disabled = !state.focusSupported;
                      btn.classList.toggle('active', btn.dataset.focusMode === focusMode);
                    });
                    const showManualFocus = focusMode === 'manual' && !!state.focusSupported && !!state.focusDistanceSupported;
                    el.focusDistancePanel.hidden = !showManualFocus;
                    if (showManualFocus) {
                      const fMin = typeof state.focusDistanceMin === 'number' ? state.focusDistanceMin : 0;
                      const fMax = typeof state.focusDistanceMax === 'number' ? state.focusDistanceMax : 1;
                      el.focusDistanceSlider.min = String(fMin);
                      el.focusDistanceSlider.max = String(fMax);
                      if (ui.dragging !== 'focus') {
                        const fVal = typeof state.focusDistanceValue === 'number' ? state.focusDistanceValue : fMin;
                        el.focusDistanceSlider.value = String(fVal);
                        updateSliderFill(el.focusDistanceSlider);
                        el.focusDistanceReadout.textContent = formatFocusDistance(fVal, fMin, fMax);
                      }
                    }

                    // 信息水印
                    const overlayOn = !!state.videoOverlayEnabled;
                    setToggleBtn(el.overlayToggleBtn, overlayOn, false);
                    el.overlayOptionsPanel.hidden = !overlayOn;
                    const activeSize = nearestOverlaySizeTier(state.videoOverlaySizeValue);
                    el.overlaySizeButtons.forEach(function (btn) {
                      btn.classList.toggle('active', Number(btn.dataset.overlaySize) === activeSize);
                    });
                    const activeTheme = state.videoOverlayTheme || 'capsule';
                    el.overlayThemeButtons.forEach(function (btn) {
                      btn.classList.toggle('active', btn.dataset.overlayTheme === activeTheme);
                    });
                  }

                  async function refreshState() {
                    const seqBefore = ui.actionSeq;
                    try {
                      const response = await fetch('/api/state', { cache: 'no-store' });
                      if (!response.ok) throw new Error('HTTP ' + response.status);
                      const state = await response.json();
                      if (seqBefore !== ui.actionSeq) return;
                      renderState(state);
                    } catch (_) {
                      el.standbyOverlay.textContent = t('offline');
                    }
                  }

                  function bindDragTracking(slider, key) {
                    const start = function () { ui.dragging = key; };
                    const end = function () {
                      if (ui.dragging === key) {
                        setTimeout(function () {
                          if (ui.dragging === key) ui.dragging = null;
                        }, 180);
                      }
                    };
                    slider.addEventListener('pointerdown', start);
                    slider.addEventListener('touchstart', start, { passive: true });
                    slider.addEventListener('pointerup', end);
                    slider.addEventListener('pointercancel', end);
                    slider.addEventListener('touchend', end);
                    slider.addEventListener('change', end);
                  }

                  el.previewImg.addEventListener('load', function () {
                    if (el.previewImg.naturalWidth > 0) {
                      el.previewViewport.classList.add('has-frame');
                    }
                  });
                  el.previewImg.addEventListener('error', function () {
                    el.previewViewport.classList.remove('has-frame');
                  });

                  el.streamToggleBtn.addEventListener('click', async function () {
                    if (ui.busyStreaming || !ui.state) return;
                    const wantStart = !ui.state.streaming;
                    ui.busyStreaming = true;
                    el.streamToggleBtn.disabled = true;
                    el.streamToggleBtn.textContent = wantStart ? t('starting') : t('stopping');
                    try {
                      if (wantStart) {
                        await sendControl({ streaming: 'true' }, false);
                      } else {
                        await sendControl({ stopStreaming: 'true', streaming: 'false' }, false);
                      }
                    } finally {
                      ui.busyStreaming = false;
                      await refreshState();
                    }
                  });

                  el.fullscreenBtn.addEventListener('click', toggleFullscreen);
                  el.previewViewport.addEventListener('dblclick', toggleFullscreen);

                  el.copyCleanBtn.addEventListener('click', async function () {
                    const ok = await copyText(window.location.origin + '/clean');
                    flashCopyButton(el.copyCleanBtn, 'copyClean', ok);
                  });

                  el.copyRtspBtn.addEventListener('click', async function () {
                    const url = ui.state && ui.state.rtspAvailable ? ui.state.rtspUrl : '';
                    const ok = await copyText(url);
                    flashCopyButton(el.copyRtspBtn, 'copyRtsp', ok);
                  });

                  bindDragTracking(el.zoomSlider, 'zoom');
                  el.zoomSlider.addEventListener('input', function () {
                    updateSliderFill(el.zoomSlider);
                    const ratio = zoomSliderToRatio(Number(el.zoomSlider.value));
                    el.zoomReadout.textContent = formatZoomReadout(ratio);
                    highlightActiveZoomStop(ratio);
                    scheduleControl('zoom', { zoom: ratio.toFixed(3) }, 75);
                  });

                  el.resolutionSelect.addEventListener('change', function () {
                    if (!el.resolutionSelect.value) return;
                    sendControl({ resolution: el.resolutionSelect.value });
                  });

                  el.qualityButtons.forEach(function (btn) {
                    btn.addEventListener('click', function () {
                      const tier = btn.dataset.qualityTier;
                      if (!tier || (ui.state && ui.state.qualityTier === tier)) return;
                      el.qualityButtons.forEach(function (b) {
                        b.classList.toggle('active', b === btn);
                      });
                      sendControl({ qualityTier: tier });
                    });
                  });

                  el.torchToggleBtn.addEventListener('click', function () {
                    if (el.torchToggleBtn.disabled || !ui.state) return;
                    const next = !ui.state.torchEnabled;
                    setToggleBtn(el.torchToggleBtn, next, false);
                    sendControl({ torch: next ? 'true' : 'false' });
                  });

                  el.audioToggleBtn.addEventListener('click', function () {
                    if (el.audioToggleBtn.disabled || !ui.state) return;
                    const next = !ui.state.audioEnabled;
                    setToggleBtn(el.audioToggleBtn, next, false);
                    sendControl({ audio: next ? 'true' : 'false' });
                  });

                  bindDragTracking(el.exposureSlider, 'exposure');
                  el.exposureSlider.addEventListener('input', function () {
                    updateSliderFill(el.exposureSlider);
                    const val = Math.round(Number(el.exposureSlider.value));
                    const step = ui.state ? ui.state.exposureStep : null;
                    el.exposureReadout.textContent = formatEv(val, step);
                    el.exposureReadout.className = 'sec-val tabular' + (val !== 0 ? ' resettable' : ' muted');
                    scheduleControl('exposure', { exposure: val }, 80);
                  });
                  el.exposureReadout.addEventListener('click', function () {
                    if (el.exposureSlider.disabled) return;
                    if (Number(el.exposureSlider.value) === 0) return;
                    el.exposureSlider.value = '0';
                    updateSliderFill(el.exposureSlider);
                    el.exposureReadout.textContent = formatEv(0, ui.state ? ui.state.exposureStep : null);
                    el.exposureReadout.className = 'sec-val tabular muted';
                    sendControl({ exposure: 0 });
                  });

                  el.focusButtons.forEach(function (btn) {
                    btn.addEventListener('click', function () {
                      const mode = btn.dataset.focusMode;
                      if (!mode || btn.disabled) return;
                      el.focusButtons.forEach(function (b) {
                        b.classList.toggle('active', b === btn);
                      });
                      sendControl({ focus: mode });
                    });
                  });

                  bindDragTracking(el.focusDistanceSlider, 'focus');
                  el.focusDistanceSlider.addEventListener('input', function () {
                    updateSliderFill(el.focusDistanceSlider);
                    const val = Number(el.focusDistanceSlider.value);
                    const min = Number(el.focusDistanceSlider.min);
                    const max = Number(el.focusDistanceSlider.max);
                    el.focusDistanceReadout.textContent = formatFocusDistance(val, min, max);
                    scheduleControl('focus', { focus: 'manual', focusDistance: val.toFixed(3) }, 80);
                  });

                  el.overlayToggleBtn.addEventListener('click', function () {
                    if (!ui.state) return;
                    const next = !ui.state.videoOverlayEnabled;
                    setToggleBtn(el.overlayToggleBtn, next, false);
                    el.overlayOptionsPanel.hidden = !next;
                    sendControl({ videoOverlay: next ? 'true' : 'false' });
                  });

                  el.overlaySizeButtons.forEach(function (btn) {
                    btn.addEventListener('click', function () {
                      const size = Number(btn.dataset.overlaySize);
                      if (!size) return;
                      el.overlaySizeButtons.forEach(function (b) {
                        b.classList.toggle('active', b === btn);
                      });
                      sendControl({ videoOverlaySize: size });
                    });
                  });

                  el.overlayThemeButtons.forEach(function (btn) {
                    btn.addEventListener('click', function () {
                      const theme = btn.dataset.overlayTheme;
                      if (!theme) return;
                      el.overlayThemeButtons.forEach(function (b) {
                        b.classList.toggle('active', b === btn);
                      });
                      sendControl({ videoOverlayTheme: theme });
                    });
                  });

                  refreshState();
                  setInterval(refreshState, 1000);
                })();
              </script>
            </body>
            </html>
        """.trimIndent()
    }

    fun renderShell(versionLabel: String): String {
        val currentAssets = assets(versionLabel)
        return """
            <!doctype html>
            <html lang="zh-CN">
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width, initial-scale=1">
              <title>全镜直播Pro · LensCast Pro</title>
              <style>
                * { border-radius: 0 !important; }
                html, body {
                  margin: 0;
                  min-height: 100%;
                  background: #09090B;
                  color: #63636B;
                  font-family: -apple-system, BlinkMacSystemFont, "PingFang SC", "Segoe UI", sans-serif;
                }
                .shell-loading {
                  min-height: 100vh;
                  display: flex;
                  align-items: center;
                  justify-content: center;
                  font-size: 12px;
                }
              </style>
            </head>
            <body>
              <div id="app"><div class="shell-loading">Loading…</div></div>
              <script>
                (async function () {
                  const versionLabel = ${quoteJs(versionLabel)};
                  const bodyChunkCount = ${currentAssets.bodyChunks.size};
                  const cssChunkCount = ${currentAssets.cssChunks.size};
                  const jsChunkCount = ${currentAssets.jsChunks.size};
                  const retryTimeoutsMs = [1500, 3000, 6000];
                  const app = document.getElementById('app');

                  const fetchChunkWithRetry = async (basePath, index) => {
                    let lastError = null;
                    for (let attempt = 0; attempt < retryTimeoutsMs.length; attempt++) {
                      const timeoutMs = retryTimeoutsMs[attempt];
                      const supportsAbortController = typeof AbortController === 'function';
                      const controller = supportsAbortController ? new AbortController() : null;
                      const timer = supportsAbortController ? setTimeout(() => controller.abort(), timeoutMs) : null;
                      try {
                        const cacheBust = 'v=' + encodeURIComponent(versionLabel) + '&i=' + index + '&a=' + attempt + '&t=' + Date.now();
                        const requestPath = basePath + '/' + index + '?' + cacheBust;
                        const response = supportsAbortController
                          ? await fetch(requestPath, { cache: 'no-store', signal: controller.signal })
                          : await fetch(requestPath, { cache: 'no-store' });
                        if (!response.ok) {
                          throw new Error('HTTP ' + response.status + ' ' + basePath + '/' + index);
                        }
                        return await response.text();
                      } catch (error) {
                        lastError = error;
                      } finally {
                        if (timer != null) clearTimeout(timer);
                      }
                    }
                    throw lastError || new Error('Failed to load ' + basePath + '/' + index);
                  };

                  const loadChunks = async (basePath, count) => {
                    if (count <= 0) throw new Error('No chunks for ' + basePath);
                    const requests = Array.from({ length: count }, (_, index) => fetchChunkWithRetry(basePath, index));
                    const parts = await Promise.all(requests);
                    return parts.join('');
                  };

                  try {
                    const cssText = await loadChunks('/assets/dashboard.css', cssChunkCount);
                    const style = document.createElement('style');
                    style.textContent = cssText;
                    document.head.appendChild(style);
                    const body = await loadChunks('/assets/dashboard.body', bodyChunkCount);
                    app.innerHTML = body;
                    const scriptText = await loadChunks('/assets/dashboard.js', jsChunkCount);
                    (0, eval)(scriptText);
                  } catch (error) {
                    app.textContent = 'Web UI load failed: ' + (error && error.message ? error.message : String(error));
                  }
                })();
              </script>
            </body>
            </html>
        """.trimIndent()
    }

    fun bodyChunk(index: Int, versionLabel: String): String? {
        return assets(versionLabel).bodyChunks.getOrNull(index)
    }

    fun cssChunk(index: Int, versionLabel: String): String? {
        return assets(versionLabel).cssChunks.getOrNull(index)
    }

    fun jsChunk(index: Int, versionLabel: String): String? {
        return assets(versionLabel).jsChunks.getOrNull(index)
    }

    private data class DashboardAssets(
        val bodyChunks: List<String>,
        val cssChunks: List<String>,
        val jsChunks: List<String>
    )

    @Volatile
    private var cachedVersionLabel: String? = null

    @Volatile
    private var cachedAssets: DashboardAssets? = null

    private fun assets(versionLabel: String): DashboardAssets {
        val cached = cachedAssets
        if (cached != null && cachedVersionLabel == versionLabel) return cached
        return synchronized(this) {
            val insideLockCached = cachedAssets
            if (insideLockCached != null && cachedVersionLabel == versionLabel) {
                insideLockCached
            } else {
                val rebuilt = extractAssets(versionLabel)
                cachedVersionLabel = versionLabel
                cachedAssets = rebuilt
                rebuilt
            }
        }
    }

    private fun extractAssets(versionLabel: String): DashboardAssets {
        val html = render(versionLabel)
        val style = between(html, "<style>", "</style>").trim()
        val script = between(html, "<script>", "</script>").trim()
        val body = between(html, "<body>", "<script>").trim()
        return DashboardAssets(
            bodyChunks = splitChunks(body, ASSET_CHUNK_BYTES),
            cssChunks = splitChunks(style, ASSET_CHUNK_BYTES),
            jsChunks = splitChunks(script, ASSET_CHUNK_BYTES)
        )
    }

    private fun between(source: String, startToken: String, endToken: String): String {
        val start = source.indexOf(startToken)
        if (start < 0) return ""
        val from = start + startToken.length
        val end = source.indexOf(endToken, from)
        if (end < 0 || end < from) return ""
        return source.substring(from, end)
    }

    private fun splitChunks(text: String, chunkSize: Int): List<String> {
        if (text.isEmpty()) return emptyList()
        val chunks = ArrayList<String>((text.length + chunkSize - 1) / chunkSize)
        var offset = 0
        while (offset < text.length) {
            val end = minOf(offset + chunkSize, text.length)
            chunks += text.substring(offset, end)
            offset = end
        }
        return chunks
    }

    private fun quoteJs(value: String): String {
        return buildString(value.length + 2) {
            append('"')
            value.forEach { ch ->
                when (ch) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\r' -> append("\\r")
                    '\n' -> append("\\n")
                    else -> append(ch)
                }
            }
            append('"')
        }
    }

    private const val ASSET_CHUNK_BYTES = 4 * 1024
}
