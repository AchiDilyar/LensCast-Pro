package com.opencode.multilensipcam

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.hardware.camera2.CameraManager
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Range
import android.util.Size
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.opencode.multilensipcam.databinding.ActivityMainBinding
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private lateinit var previewZoom: NativePreviewZoom
    private lateinit var hud: CameraHud
    private lateinit var cameraManager: CameraManager
    private lateinit var cameraRepository: CameraLensRepository
    private lateinit var cameraScanCache: CameraScanCache
    private lateinit var cameraScanStateFactory: CameraScanStateFactory
    private lateinit var cameraScanRunner: CameraScanRunner
    private lateinit var cameraStreamValidator: CameraStreamValidator
    private lateinit var cameraScanCoordinator: CameraScanCoordinator
    private lateinit var streamer: CameraStreamer
    private lateinit var audioStreamer: AudioStreamer
    private lateinit var server: MjpegHttpServer
    private lateinit var rtspServer: RtspServer
    private lateinit var streamingSession: StreamingSessionController
    private lateinit var webControlCoordinator: WebControlCoordinator

    private lateinit var blackoutSlot: View
    private lateinit var flipSlot: View

    private var blackoutOverlay: View? = null
    private var previousScreenBrightness: Float? = null
    private val copyResetRunnables = HashMap<ImageView, Runnable>()
    private val iconSpinInterpolator = DecelerateInterpolator()

    // Safe system insets captured on previewStage; earpieceSafePx is cached as a rock-solid
    // hardware short-edge constant so rotating moves zero pixels of cameraShell/viewfinder.
    private var statusBarInsets: Insets = Insets.NONE
    private var cutoutInsets: Insets = Insets.NONE
    private var navBarInsets: Insets = Insets.NONE
    private var cachedEarpieceSafePx: Int = 0

    // Current camera/control selections mirrored by native UI and WebUI.
    private var publicCameraOptions: List<CameraLensOption> = emptyList()
    private var options: List<CameraLensOption> = emptyList()
    private var availableFocusModes: List<FocusMode> = listOf(FocusMode.AUTO)
    private var resolutionEntries: List<ResolutionEntry> = emptyList()
    private var fpsEntries: List<FpsEntry> = emptyList()
    private var currentCapabilities: CameraCapabilities? = null
    private var selectedOption: CameraLensOption? = null
    private var selectedOutputSize: Size? = null
    private var selectedTargetFps: Int? = null
    private var selectedStreamQuality: Int = StreamControlOptions.defaultQuality
    private var selectedZoomRatio: Float? = null
    private var selectedFocusMode: FocusMode = FocusMode.AUTO
    private var selectedFocusDistance: Float? = 0f
    private var selectedExposureCompensation: Int = 0
    private var selectedExposureLocked: Boolean = false
    private var selectedTorchEnabled = false
    @Volatile
    private var selectedVideoOverlayEnabled = false
    @Volatile
    private var selectedVideoOverlayTheme: VideoOverlayTheme = VideoOverlayTheme.CAPSULE
    @Volatile
    private var selectedVideoOverlaySize = VideoOverlaySizeTier.M.percent
    private var selectedMjpegPipeline = MjpegPipeline.YUV_JPEG
    private var useFullMjpegSize = true

    private var inForeground = false
    private var hasLoadedCameraOptions = false
    private var suppressUiCallbacks = false
    private var pendingMicEnableAfterPermission = false
    private var lastStatusMessage = "Idle"

    @Volatile
    private var lastKnownDisplayRotation: Int = Surface.ROTATION_0
    private var appliedLayoutRotation: Int = -1
    private val displayRotationListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            val activeDisplayId = currentDisplayId()
            if (activeDisplayId != null && displayId != activeDisplayId) return
            syncDisplayRotationLayout(animateIcons = true, allowDeferUntilWindowMatches = true)
        }
    }

    @Volatile
    private var audioEnabled = false
    @Volatile
    private var lastAudioStatus = "Audio disabled"
    @Volatile
    private var rtspAutoEnabledAudio = false
    @Volatile
    private var batteryPercent: Int? = null
    @Volatile
    private var batteryCharging = false

    private val isChineseUi: Boolean
        get() = Locale.getDefault().language.startsWith("zh")

    private val port = 41737
    private val rtspPort = 8554
    private val h264IdleHandler = Handler(Looper.getMainLooper())
    private val h264IdleStopRunnable = Runnable { stopH264IfStillIdle() }
    private val mjpegDemandSyncHandler = Handler(Looper.getMainLooper())
    private val mjpegDemandSyncRunnable = Runnable {
        if (::streamer.isInitialized) {
            streamer.onMjpegDemandStateChanged()
        }
    }
    private val cameraDeviceProfile = CameraDeviceProfileLibrary.profileForCurrentDevice()
    private val cameraScanInProgress: Boolean
        get() = ::cameraScanCoordinator.isInitialized && cameraScanCoordinator.inProgress
    private val isStreaming: Boolean
        get() = ::streamingSession.isInitialized && streamingSession.isStreaming
    private val h264EnabledForSession: Boolean
        get() = ::streamingSession.isInitialized && streamingSession.h264EnabledForSession
    private val audioRetryHandler = Handler(Looper.getMainLooper())
    private val audioStartRetryRunnable = Runnable { retryAudioStreamingAfterStop() }
    @Volatile
    private var audioStartRetryAttempts = 0

    private val batteryStatusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            updateBatteryStatus(intent)
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            loadCameraOptions()
        } else {
            updateStatus("Camera permission denied")
            updateSessionInfo()
        }
    }

    private val audioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val enableNow = pendingMicEnableAfterPermission
        pendingMicEnableAfterPermission = false
        if (granted) {
            lastAudioStatus = "Audio permission granted"
            if (enableNow || audioEnabled) {
                applyAudioControl(true)
            } else {
                updateParameterSummary()
            }
        } else {
            audioEnabled = false
            lastAudioStatus = "Microphone permission denied"
            updateStatus("Microphone permission denied")
            Toast.makeText(
                this,
                localizedText("Microphone permission denied", "麦克风权限被拒绝"),
                Toast.LENGTH_SHORT
            ).show()
            updateParameterSummary()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loadWatermarkPrefs()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            window.attributes = window.attributes.apply {
                rotationAnimation = WindowManager.LayoutParams.ROTATION_ANIMATION_SEAMLESS
            }
        }
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyImmersiveFullscreen()
        lastKnownDisplayRotation = currentDisplayRotation()

        cameraManager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        cameraRepository = CameraLensRepository(cameraManager)
        cameraScanCache = CameraScanCache(this)
        cameraScanStateFactory = CameraScanStateFactory(
            repository = cameraRepository,
            scanCache = cameraScanCache,
            deviceProfile = cameraDeviceProfile,
            packageName = packageName
        )
        cameraStreamValidator = CameraStreamValidator(cameraManager, cameraRepository)
        cameraScanRunner = CameraScanRunner(
            cameraManager = cameraManager,
            repository = cameraRepository,
            scanCache = cameraScanCache,
            deviceProfile = cameraDeviceProfile,
            streamValidator = cameraStreamValidator,
            stateFactory = cameraScanStateFactory,
            packageName = packageName
        )
        cameraScanCoordinator = CameraScanCoordinator(
            scanCache = cameraScanCache,
            stateFactory = cameraScanStateFactory,
            scanRunner = cameraScanRunner,
            optionsProvider = { options },
            isChineseUi = { isChineseUi },
            isStreaming = { isStreaming },
            selectedControlKey = { selectedOption?.let(cameraRepository::controlKeyFor) },
            refreshCameraOptionsPreservingSelection = ::refreshCameraOptionsPreservingSelection,
            refreshControls = ::refreshControls,
            stopStreaming = ::stopStreaming,
            runBlockingOnUiThread = { action ->
                UiThreadActions.runBlocking(activity = this) { action() }
            }
        )
        server = MjpegHttpServer(
            port = port,
            snapshotCacheRoot = cacheDir,
            stateProvider = ::buildWebControlState,
            controlHandler = ::applyWebControls,
            h264RequestHandler = ::handleH264StreamRequest,
            audioRequestHandler = ::handleAudioStreamRequest,
            streamDebugProvider = { if (::streamer.isInitialized) streamer.debugState() else null },
            cameraDebugProvider = { cameraRepository.buildDebugState(packageName) },
            cameraScanStateProvider = ::buildCameraScanState,
            cameraScanHandler = ::runCameraScan,
            cameraScanCacheDeleteHandler = ::deleteCameraScanCache,
            cameraOpenProbeHandler = CameraOpenProbe(cameraManager)::run,
            mjpegClientCountChanged = ::onMjpegClientCountChanged,
            h264ClientCountChanged = ::onH264ClientCountChanged
        )
        rtspServer = RtspServer(
            port = rtspPort,
            streamRequestHandler = ::handleRtspStreamRequest,
            audioAvailableProvider = ::isRtspAudioAvailable,
            clientCountChanged = ::onH264ClientCountChanged
        )
        streamer = CameraStreamer(
            cameraManager = cameraManager,
            onFrame = { if (isStreaming) server.updateFrame(it) },
            onH264AccessUnit = { accessUnit ->
                if (isStreaming) {
                    server.updateH264(accessUnit)
                    rtspServer.updateH264(accessUnit)
                }
            },
            onStatus = ::updateStatus,
            videoOverlayStatusProvider = ::currentVideoOverlayStatus,
            mjpegOutputRotationProvider = ::currentMjpegOutputRotationDegrees,
            mjpegConsumerActive = { isStreaming && server.hasRecentMjpegClients(MJPEG_IDLE_GRACE_MS) }
        )
        rtspServer.setKeyframeRequestHandler {
            if (::streamingSession.isInitialized) {
                streamingSession.requestH264SyncFrame()
            } else if (::streamer.isInitialized) {
                streamer.requestSyncFrame()
            }
        }
        audioStreamer = AudioStreamer(
            onAccessUnit = { accessUnit ->
                server.updateAudio(accessUnit)
                rtspServer.updateAudio(accessUnit)
            },
            onStatus = { status ->
                lastAudioStatus = status
                updateStatus(status)
            },
            onSampleRateChanged = { sampleRate ->
                if (::rtspServer.isInitialized) {
                    rtspServer.setAudioSampleRate(sampleRate)
                }
            }
        )
        rtspServer.setAudioSampleRate(audioStreamer.activeSampleRate)
        streamingSession = StreamingSessionController(
            repository = cameraRepository,
            server = server,
            streamer = streamer,
            startRequestProvider = ::streamingStartRequest,
            setPanelOpen = {},
            setKeepScreenOn = ::updateKeepScreenOn,
            updatePreviewPresentation = ::updatePreviewPresentation,
            updatePreviewFillMode = ::updatePreviewFillMode,
            updateStreamingUiState = ::updateStreamingUiState,
            updateUrl = {},
            updateParameterSummary = ::updateParameterSummary,
            updateStatus = ::updateStatus,
            audioEnabledProvider = { audioEnabled },
            audioPermissionGranted = ::hasAudioPermission,
            startAudio = ::startAudioStreaming,
            stopAudio = ::stopAudioStreaming,
            runOnUiThread = { action -> runOnUiThread(action) }
        )
        webControlCoordinator = WebControlCoordinator(
            isStreaming = { isStreaming },
            stopStreaming = ::stopStreaming,
            startStreaming = ::startStreaming,
            restartStreaming = ::restartStreaming,
            getMjpegPipeline = { selectedMjpegPipeline },
            setMjpegPipeline = { selectedMjpegPipeline = it },
            getMjpegFullSize = { useFullMjpegSize },
            setMjpegFullSize = { useFullMjpegSize = it },
            getVideoOverlayEnabled = { selectedVideoOverlayEnabled },
            setVideoOverlayEnabled = { enabled ->
                selectedVideoOverlayEnabled = enabled
                persistWatermarkPrefs()
                if (binding.settingsPage.visibility == View.VISIBLE) {
                    syncSettingsPageWatermarkControls()
                }
            },
            getVideoOverlayTheme = { selectedVideoOverlayTheme },
            setVideoOverlayTheme = { theme ->
                selectedVideoOverlayTheme = theme
                persistWatermarkPrefs()
                if (binding.settingsPage.visibility == View.VISIBLE) {
                    syncSettingsPageWatermarkControls()
                }
            },
            setVideoOverlaySize = { size ->
                selectedVideoOverlaySize = VideoOverlaySizeTier.fromPercent(size).percent
                persistWatermarkPrefs()
                if (binding.settingsPage.visibility == View.VISIBLE) {
                    syncSettingsPageWatermarkControls()
                }
            },
            applyAudioControl = ::applyAudioControl,
            applyWebCameraSelection = ::applyWebCameraSelection,
            selectedOption = { selectedOption },
            resolveCapabilities = { option -> currentCapabilities ?: cameraRepository.getCapabilities(option) },
            setCurrentCapabilities = { currentCapabilities = it },
            applyWebResolutionSelection = ::applyWebResolutionSelection,
            applyWebFpsSelection = ::applyWebFpsSelection,
            applyWebRuntimeControls = ::applyWebRuntimeControls,
            refreshControls = ::refreshControls,
            pushRuntimeControlsIfStreaming = ::pushRuntimeControlsIfStreaming,
            updateParameterSummary = ::updateParameterSummary
        )

        bindUi()
        installSafeAreaInsets()
        syncDisplayRotationLayout(animateIcons = false)
        updateStreamingUiState()
        updateBatteryStatus(registerReceiver(batteryStatusReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED)))
        checkPermissionAndLoad()
    }

    override fun onStart() {
        super.onStart()
        inForeground = true
        (getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.registerDisplayListener(
            displayRotationListener,
            Handler(Looper.getMainLooper())
        )
        syncDisplayRotationLayout(animateIcons = false)
        startLocalPreview()
    }

    override fun onResume() {
        super.onResume()
        applyImmersiveFullscreen()
    }

    override fun onStop() {
        runCatching {
            (getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)
                ?.unregisterDisplayListener(displayRotationListener)
        }
        inForeground = false
        streamingSession.releasePreview()
        super.onStop()
    }

    override fun onDestroy() {
        hud.dismiss()
        copyResetRunnables.forEach { (icon, runnable) -> icon.removeCallbacks(runnable) }
        copyResetRunnables.clear()
        if (blackoutOverlay != null) {
            exitBlackoutMode()
        }
        if (::streamingSession.isInitialized) {
            streamingSession.shutdown()
            if (::rtspServer.isInitialized) rtspServer.stop()
        } else {
            if (::streamer.isInitialized) streamer.stop()
            if (::server.isInitialized) server.stop()
            if (::rtspServer.isInitialized) rtspServer.stop()
            updateKeepScreenOn(false)
        }
        h264IdleHandler.removeCallbacks(h264IdleStopRunnable)
        mjpegDemandSyncHandler.removeCallbacks(mjpegDemandSyncRunnable)
        audioRetryHandler.removeCallbacks(audioStartRetryRunnable)
        runCatching { unregisterReceiver(batteryStatusReceiver) }
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyImmersiveFullscreen()
        refreshCameraOptionsPreservingSelection()
        syncDisplayRotationLayout(animateIcons = true)
        updateSessionInfo()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyImmersiveFullscreen()
            syncDisplayRotationLayout(animateIcons = false, allowDeferUntilWindowMatches = true)
        }
    }

    // True immersive fullscreen: hide BOTH status bar and navigation bar with transient swipe-in,
    // keeping transparent bar colors & shortEdges cutout mode so nothing shifts layout.
    @Suppress("DEPRECATION")
    private fun applyImmersiveFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        supportActionBar?.hide()
    }

    private fun installSafeAreaInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.previewStage) { _, insets ->
            statusBarInsets = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars())
            cutoutInsets = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            navBarInsets = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            applySafeAreaPaddingForRotation(lastKnownDisplayRotation)
            insets
        }
        ViewCompat.requestApplyInsets(binding.previewStage)
    }

    private fun applySafeAreaPaddingForRotation(rotation: Int) {
        val observedEarpieceInset = when (rotation) {
            Surface.ROTATION_90 -> maxOf(cutoutInsets.left, statusBarInsets.left)
            Surface.ROTATION_270 -> maxOf(cutoutInsets.right, statusBarInsets.right)
            Surface.ROTATION_180 -> maxOf(cutoutInsets.bottom, statusBarInsets.bottom)
            else -> maxOf(cutoutInsets.top, statusBarInsets.top)
        }
        cachedEarpieceSafePx = maxOf(cachedEarpieceSafePx, observedEarpieceInset, dpToPx(36))
        val earpieceSafePx = cachedEarpieceSafePx
        val usbCSafePx = dpToPx(32)

        // Pin padding strictly to the two hardware short edges (ZERO padding on both long edges!).
        when (rotation) {
            Surface.ROTATION_90 -> binding.cameraShell.setPadding(earpieceSafePx, 0, usbCSafePx, 0)
            Surface.ROTATION_270 -> binding.cameraShell.setPadding(usbCSafePx, 0, earpieceSafePx, 0)
            Surface.ROTATION_180 -> binding.cameraShell.setPadding(0, usbCSafePx, 0, earpieceSafePx)
            else -> binding.cameraShell.setPadding(0, earpieceSafePx, 0, usbCSafePx)
        }

        // Settings page uses native OS orientation with clean cutout padding.
        val isLandscape = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
        val headerTop = maxOf(cutoutInsets.top, if (isLandscape) 0 else statusBarInsets.top)
        binding.settingsHeader.setPadding(dpToPx(4), headerTop, dpToPx(20), 0)
        val desiredHeaderHeight = dpToPx(56) + headerTop
        if (binding.settingsHeader.layoutParams.height != desiredHeaderHeight) {
            binding.settingsHeader.layoutParams = binding.settingsHeader.layoutParams.apply {
                height = desiredHeaderHeight
            }
        }
        binding.settingsContentRoot.setPadding(
            cutoutInsets.left,
            0,
            cutoutInsets.right,
            cutoutInsets.bottom
        )
    }

    /**
     * Reposition [binding.actionBar] without ever detaching [binding.viewfinder], so
     * [AutoFitTextureView] keeps its SurfaceTexture, EGL context, and Camera2 session alive
     * across 0° ↔ 270°, 90° ↔ 270°, and 0° ↔ 180° rotations.
     */
    private fun orderCameraShellChildren(actionBarFirst: Boolean) {
        val shell = binding.cameraShell
        val desiredActionIndex = if (actionBarFirst) 0 else shell.childCount - 1
        if (shell.indexOfChild(binding.actionBar) == desiredActionIndex) return
        shell.removeView(binding.actionBar)
        if (actionBarFirst) {
            shell.addView(binding.actionBar, 0)
        } else {
            shell.addView(binding.actionBar)
        }
    }

    private fun reorderChildren(parent: ViewGroup, desired: List<View>) {
        val alreadyOrdered = parent.childCount == desired.size &&
            desired.indices.all { index -> parent.getChildAt(index) === desired[index] }
        if (alreadyOrdered) return
        parent.removeAllViews()
        desired.forEach { child -> parent.addView(child) }
    }

    // Seamless 4-edge physical-glass pinning + smooth delta in-place icon spin.
    private fun syncDisplayRotationLayout(
        animateIcons: Boolean,
        allowDeferUntilWindowMatches: Boolean = false
    ) {
        val newRotation = currentDisplayRotation()
        if (appliedLayoutRotation == newRotation) {
            lastKnownDisplayRotation = newRotation
            binding.previewView.cancelRotationFreezeIfNeeded(displayRotationDegrees(newRotation))
            return
        }
        if (appliedLayoutRotation != -1) {
            val fromDeg = displayRotationDegrees(appliedLayoutRotation)
            val toDeg = displayRotationDegrees(newRotation)
            if (PreviewRotationGeometry.isNinetyDegreeTransition(fromDeg, toDeg)) {
                binding.previewView.beginRotationFreeze(fromDeg, toDeg)
            } else {
                binding.previewView.cancelRotationFreezeIfNeeded(toDeg)
            }
        }
        if (allowDeferUntilWindowMatches &&
            PreviewRotationGeometry.shouldDeferDisplayRotationSync(
                newRotation = newRotation,
                appliedLayoutRotation = appliedLayoutRotation,
                configOrientation = resources.configuration.orientation,
                rootWidth = binding.previewStage.width,
                rootHeight = binding.previewStage.height,
                inMultiWindowMode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInMultiWindowMode
            )
        ) {
            return
        }

        val oldRotation = lastKnownDisplayRotation
        val rotationChanged = appliedLayoutRotation != -1 && newRotation != oldRotation
        lastKnownDisplayRotation = newRotation
        appliedLayoutRotation = newRotation

        val paramForward = listOf(
            binding.flashButton,
            binding.micButton,
            binding.sizeButton,
            binding.rateButton,
            binding.qualityButton,
            binding.manualFocusButton,
            binding.settingsButton
        )
        val paramReversed = paramForward.asReversed()
        val isLandscape = newRotation == Surface.ROTATION_90 || newRotation == Surface.ROTATION_270

        when (newRotation) {
            Surface.ROTATION_90 -> {
                // Earpiece = LEFT, USB-C = RIGHT
                binding.cameraShell.orientation = LinearLayout.HORIZONTAL
                orderCameraShellChildren(actionBarFirst = false)
                binding.viewfinder.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)

                binding.paramBar.orientation = LinearLayout.VERTICAL
                binding.paramBar.gravity = Gravity.CENTER_HORIZONTAL
                binding.paramBar.setPadding(dpToPx(4), dpToPx(4), dpToPx(4), dpToPx(4))
                binding.paramBar.layoutParams = FrameLayout.LayoutParams(
                    dpToPx(52),
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.START
                )
                reorderChildren(binding.paramBar, paramReversed)
                paramReversed.forEach { view ->
                    val weight = if (view === binding.sizeButton) 1.3f else 1.0f
                    view.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, weight)
                }

                binding.optionTray.layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.START
                ).apply {
                    marginStart = dpToPx(52)
                }

                binding.zoomContainer.orientation = LinearLayout.VERTICAL
                binding.zoomContainer.layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.END or Gravity.CENTER_VERTICAL
                ).apply {
                    marginEnd = dpToPx(12)
                }
                binding.manualFocusDock.layoutParams = FrameLayout.LayoutParams(
                    dpToPx(280),
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                ).apply {
                    bottomMargin = dpToPx(12)
                }

                binding.actionBar.orientation = LinearLayout.VERTICAL
                binding.actionBar.gravity = Gravity.CENTER_HORIZONTAL
                binding.actionBar.setPadding(dpToPx(4), 0, dpToPx(4), 0)
                binding.actionBar.layoutParams = LinearLayout.LayoutParams(dpToPx(84), ViewGroup.LayoutParams.MATCH_PARENT)
                reorderChildren(binding.actionBar, listOf(flipSlot, binding.shutter, blackoutSlot))
                flipSlot.layoutParams = LinearLayout.LayoutParams(dpToPx(48), 0, 1f)
                binding.shutter.layoutParams = LinearLayout.LayoutParams(dpToPx(72), dpToPx(72))
                blackoutSlot.layoutParams = LinearLayout.LayoutParams(dpToPx(48), 0, 1f)

                binding.liveTimer.layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    dpToPx(28),
                    Gravity.TOP or Gravity.CENTER_HORIZONTAL
                ).apply {
                    topMargin = dpToPx(10)
                }

                previewZoom.setEdge(DialEdge.RIGHT)
                hud.setTrayLayout(vertical = true, reversed = true)
            }

            Surface.ROTATION_270 -> {
                // Earpiece = RIGHT, USB-C = LEFT
                binding.cameraShell.orientation = LinearLayout.HORIZONTAL
                orderCameraShellChildren(actionBarFirst = true)
                binding.viewfinder.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)

                binding.paramBar.orientation = LinearLayout.VERTICAL
                binding.paramBar.gravity = Gravity.CENTER_HORIZONTAL
                binding.paramBar.setPadding(dpToPx(4), dpToPx(4), dpToPx(4), dpToPx(4))
                binding.paramBar.layoutParams = FrameLayout.LayoutParams(
                    dpToPx(52),
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.END
                )
                reorderChildren(binding.paramBar, paramForward)
                paramForward.forEach { view ->
                    val weight = if (view === binding.sizeButton) 1.3f else 1.0f
                    view.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, weight)
                }

                binding.optionTray.layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.END
                ).apply {
                    marginEnd = dpToPx(52)
                }

                binding.zoomContainer.orientation = LinearLayout.VERTICAL
                binding.zoomContainer.layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.START or Gravity.CENTER_VERTICAL
                ).apply {
                    marginStart = dpToPx(12)
                }
                binding.manualFocusDock.layoutParams = FrameLayout.LayoutParams(
                    dpToPx(280),
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                ).apply {
                    bottomMargin = dpToPx(12)
                }

                binding.actionBar.orientation = LinearLayout.VERTICAL
                binding.actionBar.gravity = Gravity.CENTER_HORIZONTAL
                binding.actionBar.setPadding(dpToPx(4), 0, dpToPx(4), 0)
                binding.actionBar.layoutParams = LinearLayout.LayoutParams(dpToPx(84), ViewGroup.LayoutParams.MATCH_PARENT)
                reorderChildren(binding.actionBar, listOf(blackoutSlot, binding.shutter, flipSlot))
                blackoutSlot.layoutParams = LinearLayout.LayoutParams(dpToPx(48), 0, 1f)
                binding.shutter.layoutParams = LinearLayout.LayoutParams(dpToPx(72), dpToPx(72))
                flipSlot.layoutParams = LinearLayout.LayoutParams(dpToPx(48), 0, 1f)

                binding.liveTimer.layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    dpToPx(28),
                    Gravity.TOP or Gravity.CENTER_HORIZONTAL
                ).apply {
                    topMargin = dpToPx(10)
                }

                previewZoom.setEdge(DialEdge.LEFT)
                hud.setTrayLayout(vertical = true, reversed = false)
            }

            Surface.ROTATION_180 -> {
                // Earpiece = BOTTOM, USB-C = TOP
                binding.cameraShell.orientation = LinearLayout.VERTICAL
                orderCameraShellChildren(actionBarFirst = true)
                binding.viewfinder.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)

                binding.paramBar.orientation = LinearLayout.HORIZONTAL
                binding.paramBar.gravity = Gravity.CENTER_VERTICAL
                binding.paramBar.setPadding(dpToPx(4), dpToPx(2), dpToPx(4), dpToPx(2))
                binding.paramBar.layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dpToPx(52),
                    Gravity.BOTTOM
                )
                reorderChildren(binding.paramBar, paramReversed)
                paramReversed.forEach { view ->
                    val weight = if (view === binding.sizeButton) 1.3f else 1.0f
                    view.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight)
                }

                binding.optionTray.layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM
                ).apply {
                    bottomMargin = dpToPx(52)
                }

                binding.zoomContainer.orientation = LinearLayout.HORIZONTAL
                binding.zoomContainer.layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.CENTER_HORIZONTAL
                ).apply {
                    topMargin = dpToPx(12)
                }
                binding.manualFocusDock.layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                ).apply {
                    marginStart = dpToPx(20)
                    marginEnd = dpToPx(20)
                    bottomMargin = dpToPx(60)
                }

                binding.actionBar.orientation = LinearLayout.HORIZONTAL
                binding.actionBar.gravity = Gravity.CENTER_VERTICAL
                binding.actionBar.setPadding(0, dpToPx(4), 0, dpToPx(4))
                binding.actionBar.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dpToPx(84))
                reorderChildren(binding.actionBar, listOf(flipSlot, binding.shutter, blackoutSlot))
                flipSlot.layoutParams = LinearLayout.LayoutParams(0, dpToPx(48), 1f)
                binding.shutter.layoutParams = LinearLayout.LayoutParams(dpToPx(72), dpToPx(72))
                blackoutSlot.layoutParams = LinearLayout.LayoutParams(0, dpToPx(48), 1f)

                binding.liveTimer.layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    dpToPx(28),
                    Gravity.TOP or Gravity.CENTER_HORIZONTAL
                ).apply {
                    topMargin = dpToPx(60)
                }

                previewZoom.setEdge(DialEdge.TOP)
                hud.setTrayLayout(vertical = false, reversed = true)
            }

            else -> {
                // Surface.ROTATION_0: Earpiece = TOP, USB-C = BOTTOM
                binding.cameraShell.orientation = LinearLayout.VERTICAL
                orderCameraShellChildren(actionBarFirst = false)
                binding.viewfinder.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)

                binding.paramBar.orientation = LinearLayout.HORIZONTAL
                binding.paramBar.gravity = Gravity.CENTER_VERTICAL
                binding.paramBar.setPadding(dpToPx(4), dpToPx(2), dpToPx(4), dpToPx(2))
                binding.paramBar.layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dpToPx(52),
                    Gravity.TOP
                )
                reorderChildren(binding.paramBar, paramForward)
                paramForward.forEach { view ->
                    val weight = if (view === binding.sizeButton) 1.3f else 1.0f
                    view.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight)
                }

                binding.optionTray.layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP
                ).apply {
                    topMargin = dpToPx(52)
                }

                binding.zoomContainer.orientation = LinearLayout.HORIZONTAL
                binding.zoomContainer.layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                ).apply {
                    bottomMargin = dpToPx(12)
                }
                binding.manualFocusDock.layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                ).apply {
                    marginStart = dpToPx(20)
                    marginEnd = dpToPx(20)
                    bottomMargin = dpToPx(60)
                }

                binding.actionBar.orientation = LinearLayout.HORIZONTAL
                binding.actionBar.gravity = Gravity.CENTER_VERTICAL
                binding.actionBar.setPadding(0, dpToPx(4), 0, dpToPx(4))
                binding.actionBar.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dpToPx(84))
                reorderChildren(binding.actionBar, listOf(blackoutSlot, binding.shutter, flipSlot))
                blackoutSlot.layoutParams = LinearLayout.LayoutParams(0, dpToPx(48), 1f)
                binding.shutter.layoutParams = LinearLayout.LayoutParams(dpToPx(72), dpToPx(72))
                flipSlot.layoutParams = LinearLayout.LayoutParams(0, dpToPx(48), 1f)

                binding.liveTimer.layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    dpToPx(28),
                    Gravity.TOP or Gravity.CENTER_HORIZONTAL
                ).apply {
                    topMargin = dpToPx(60)
                }

                previewZoom.setEdge(DialEdge.BOTTOM)
                hud.setTrayLayout(vertical = false, reversed = false)
            }
        }

        // Settings page stays native full-screen in both OS portrait & landscape.
        binding.settingsContentRoot.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        binding.settingsContentRoot.rotation = 0f
        binding.settingsContentRoot.translationX = 0f
        binding.settingsContentRoot.translationY = 0f

        applySafeAreaPaddingForRotation(newRotation)
        refreshPreviewPresentationForSelection()

        if (animateIcons && rotationChanged) {
            val delta = normalizeAngle(
                (displayRotationDegrees(oldRotation) - displayRotationDegrees(newRotation)).toFloat()
            )
            animateIconsFromDelta(delta)
        } else if (!isLandscape) {
            resetIconRotations()
        }
    }

    private fun normalizeAngle(angle: Float): Float {
        var a = angle % 360f
        if (a > 180f) a -= 360f
        if (a <= -180f) a += 360f
        return a
    }

    private fun animateIconsFromDelta(startRot: Float) {
        if (abs(startRot) < 0.5f) return
        val rotatable = listOf(
            binding.flashButton,
            binding.micButton,
            binding.sizeButton,
            binding.rateButton,
            binding.qualityButton,
            binding.manualFocusButton,
            binding.settingsButton,
            binding.blackoutButton,
            binding.flipButton,
            binding.liveTimer
        )
        rotatable.forEach { view ->
            view.animate().cancel()
            view.rotation = startRot
            view.animate()
                .rotation(0f)
                .setDuration(220L)
                .setInterpolator(iconSpinInterpolator)
                .start()
        }
        previewZoom.animateStopsFromDelta(startRot)
        hud.animateOptionTrayFromDelta(startRot)
    }

    private fun resetIconRotations() {
        val rotatable = listOf(
            binding.flashButton,
            binding.micButton,
            binding.sizeButton,
            binding.rateButton,
            binding.qualityButton,
            binding.manualFocusButton,
            binding.settingsButton,
            binding.blackoutButton,
            binding.flipButton,
            binding.liveTimer
        )
        rotatable.forEach { view ->
            view.animate().cancel()
            view.rotation = 0f
        }
        hud.resetOptionTrayRotations()
    }

    private fun bindUi() {
        blackoutSlot = (binding.blackoutButton.parent as? View) ?: binding.blackoutButton
        flipSlot = (binding.flipButton.parent as? View) ?: binding.flipButton

        hud = CameraHud(binding, ::dpToPx, ::localizedText)
        previewZoom = NativePreviewZoom(
            binding = binding,
            dp = ::dpToPx,
            select = ::selectPreviewZoom,
            onDismissOverlay = { hud.dismiss() }
        )
        with(binding) {
            frostedGlassBackdrop.attach(previewView, paramBar, optionTray, manualFocusDock, zoomContainer, zoomDial)
            previewStage.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                val newW = right - left
                val newH = bottom - top
                val oldW = oldRight - oldLeft
                val oldH = oldBottom - oldTop
                if ((newW != oldW || newH != oldH) && currentDisplayRotation() != appliedLayoutRotation) {
                    syncDisplayRotationLayout(animateIcons = true, allowDeferUntilWindowMatches = false)
                }
            }
        }

        binding.previewView.onCameraReady = ::startLocalPreview
        binding.previewView.onCameraDetached = {
            if (isStreaming) {
                streamingSession.stop("Stopped")
                rtspServer.closeActiveStreams()
            } else {
                streamingSession.releasePreview()
            }
        }

        onBackPressedDispatcher.addCallback(this) {
            when {
                blackoutOverlay != null -> exitBlackoutMode()
                binding.settingsPage.visibility == View.VISIBLE -> closeSettingsPage()
                hud.isOptionTrayOpen() -> hud.dismiss()
                binding.manualFocusDock.visibility == View.VISIBLE -> exitManualFocusMode()
                else -> finish()
            }
        }

        binding.shutter.setOnClickListener {
            hud.dismiss()
            if (isStreaming) stopStreaming("Stopped") else ensurePermissionAndStart()
        }

        binding.flipButton.setOnClickListener {
            hud.dismiss()
            val next = nextCameraOption() ?: return@setOnClickListener
            switchCamera(next)
            restartStreaming("Camera changed")
        }

        binding.flashButton.setOnClickListener {
            hud.dismiss()
            val capabilities = currentCapabilities ?: return@setOnClickListener
            if (!capabilities.flashAvailable) return@setOnClickListener
            selectedTorchEnabled = !selectedTorchEnabled
            updateSessionInfo()
            pushRuntimeControlsIfStreaming()
        }

        binding.sizeButton.setOnClickListener {
            val items = resolutionEntries.map { entry ->
                CameraHud.ChoiceItem(label = compactResolution(entry.label), subtitle = entry.label)
            }
            val activeIndex = resolutionEntries.indexOfFirst { it.size == selectedOutputSize }
            hud.toggleTray(
                key = CameraHud.TRAY_SIZE,
                items = items,
                active = activeIndex
            ) { index ->
                val chosen = resolutionEntries.getOrNull(index)?.size ?: return@toggleTray
                if (chosen != selectedOutputSize) {
                    selectedOutputSize = chosen
                    refreshControls(resetCameraSpecificValues = false)
                    restartStreaming("Resolution changed")
                }
            }
        }

        binding.rateButton.setOnClickListener {
            val unsupportedSubtitle = localizedText("Unsupported", "不支持")
            val items = fpsEntries.map { entry ->
                CameraHud.ChoiceItem(
                    label = "${entry.value}",
                    subtitle = if (entry.supported) localizedText("fps", "帧") else unsupportedSubtitle,
                    enabled = entry.supported
                )
            }
            val activeIndex = fpsEntries.indexOfFirst { it.value == selectedTargetFps }
            hud.toggleTray(
                key = CameraHud.TRAY_RATE,
                items = items,
                active = activeIndex
            ) { index ->
                val entry = fpsEntries.getOrNull(index) ?: return@toggleTray
                if (!entry.supported || entry.value == selectedTargetFps) return@toggleTray
                selectedTargetFps = entry.value
                refreshControls(resetCameraSpecificValues = false)
                restartStreaming("Frame rate changed")
            }
        }

        binding.qualityButton.setOnClickListener {
            val tiers = StreamQualityTier.entries
            val items = tiers.map { tier ->
                CameraHud.ChoiceItem(
                    label = qualityTierTitle(tier),
                    subtitle = "${tier.percent}%",
                    enabled = true
                )
            }
            val activeIndex = tiers.indexOf(StreamQualityTier.fromPercent(selectedStreamQuality))
            hud.toggleTray(
                key = CameraHud.TRAY_QUALITY,
                items = items,
                active = activeIndex
            ) { index ->
                val tier = tiers.getOrNull(index) ?: return@toggleTray
                if (tier.percent == selectedStreamQuality) return@toggleTray
                selectedStreamQuality = tier.percent
                updateParameterSummary()
                pushRuntimeControlsIfStreaming()
            }
        }

        binding.micButton.setOnClickListener {
            hud.dismiss()
            toggleMicrophone()
        }

        binding.manualFocusButton.setOnClickListener {
            hud.dismiss()
            toggleManualFocusMode()
        }

        binding.manualFocusCloseButton.setOnClickListener {
            exitManualFocusMode()
        }

        binding.manualFocusSeekBar.max = 1000
        binding.manualFocusSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (suppressUiCallbacks) return
                val maxDistance = currentCapabilities?.minimumFocusDistance ?: return
                selectedFocusDistance = NativeControlFormatters.progressToFocusDistance(maxDistance, progress)
                updateManualFocusLabel()
                pushRuntimeControlsIfStreaming()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        binding.focusExposureOverlay.onTapToFocus = { nx, ny ->
            val option = selectedOption
            val capabilities = currentCapabilities
            if (option != null && capabilities != null) {
                if (selectedFocusMode == FocusMode.MANUAL) {
                    selectedFocusMode = FocusMode.AUTO
                    syncManualFocusDock()
                    updateSessionInfo()
                    pushRuntimeControlsIfStreaming()
                }
                streamer.triggerTapToFocus(
                    normalizedX = nx,
                    normalizedY = ny,
                    sensorOrientation = capabilities.sensorOrientation,
                    isFrontFacing = option.isFrontFacing,
                    displayRotation = lastKnownDisplayRotation
                )
            }
        }

        binding.focusExposureOverlay.onExposureChanged = { evIndex ->
            val range = currentCapabilities?.exposureCompensationRange
            val clamped = range?.let { evIndex.coerceIn(it.lower, it.upper) } ?: 0
            if (selectedExposureCompensation != clamped) {
                selectedExposureCompensation = clamped
                pushRuntimeControlsIfStreaming()
            }
        }

        binding.focusExposureOverlay.onExposureLockChanged = { locked ->
            selectedExposureLocked = locked
            if (::streamer.isInitialized) {
                streamer.setExposureLocked(locked)
            }
        }

        binding.blackoutButton.setOnClickListener {
            hud.dismiss()
            enterBlackoutMode()
        }

        binding.settingsButton.setOnClickListener {
            openSettingsPage()
        }

        bindSettingsPage()
    }

    private fun bindSettingsPage() {
        binding.settingsBackButton.setOnClickListener {
            closeSettingsPage()
        }

        binding.settingsLinkCleanRow.setOnClickListener {
            val url = "${AppDisplayInfo.dashboardUrl(port)}clean"
            copyLinkWithFeedback(
                label = getString(R.string.links_clean_title),
                url = url,
                icon = binding.settingsLinkCleanIcon
            )
        }

        binding.settingsLinkRtspRow.setOnClickListener {
            val rtspRunning = ::rtspServer.isInitialized && rtspServer.isRunning
            if (!rtspRunning) {
                Toast.makeText(
                    this,
                    getString(R.string.links_rtsp_unavailable),
                    Toast.LENGTH_SHORT
                ).show()
                return@setOnClickListener
            }
            copyLinkWithFeedback(
                label = getString(R.string.links_rtsp_title),
                url = rtspUrl(),
                icon = binding.settingsLinkRtspIcon
            )
        }

        binding.settingsLinkWebRow.setOnClickListener {
            val url = AppDisplayInfo.dashboardUrl(port)
            copyLinkWithFeedback(
                label = getString(R.string.links_dashboard_title),
                url = url,
                icon = binding.settingsLinkWebIcon
            )
        }

        binding.settingsOverlaySwitch.thumbTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(COLOR_AMBER, 0xFFB8B8C0.toInt())
        )
        binding.settingsOverlaySwitch.trackTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(0x66FF8A1F, 0x38FFFFFF)
        )
        binding.settingsOverlaySwitch.setOnCheckedChangeListener { _, isChecked ->
            if (suppressUiCallbacks) return@setOnCheckedChangeListener
            selectedVideoOverlayEnabled = isChecked
            persistWatermarkPrefs()
            syncSettingsPageWatermarkControls()
        }

        val sizeTabs = listOf(
            VideoOverlaySizeTier.XS to binding.settingsSizeXs,
            VideoOverlaySizeTier.S to binding.settingsSizeS,
            VideoOverlaySizeTier.M to binding.settingsSizeM,
            VideoOverlaySizeTier.L to binding.settingsSizeL,
            VideoOverlaySizeTier.XL to binding.settingsSizeXl
        )
        sizeTabs.forEach { (tier, tabView) ->
            tabView.setOnClickListener {
                if (!selectedVideoOverlayEnabled || selectedVideoOverlaySize == tier.percent) return@setOnClickListener
                selectedVideoOverlaySize = tier.percent
                persistWatermarkPrefs()
                syncSettingsPageWatermarkControls()
            }
        }

        val themeTabs = listOf(
            VideoOverlayTheme.CAPSULE to binding.settingsThemeCapsule,
            VideoOverlayTheme.MONITOR_HUD to binding.settingsThemeHud,
            VideoOverlayTheme.FILM_LINE to binding.settingsThemeFilm
        )
        themeTabs.forEach { (theme, tabView) ->
            tabView.setOnClickListener {
                if (!selectedVideoOverlayEnabled || selectedVideoOverlayTheme == theme) return@setOnClickListener
                selectedVideoOverlayTheme = theme
                persistWatermarkPrefs()
                syncSettingsPageWatermarkControls()
            }
        }
    }

    private fun openSettingsPage() {
        hud.dismiss()
        refreshSettingsPageLinks()
        syncSettingsPageWatermarkControls()
        binding.settingsPage.visibility = View.VISIBLE
        binding.previewView.displayPaused = true
    }

    private fun closeSettingsPage() {
        binding.settingsPage.visibility = View.GONE
        binding.previewView.displayPaused = blackoutOverlay != null
    }

    private fun refreshSettingsPageLinks() {
        val dashboard = AppDisplayInfo.dashboardUrl(port)
        val rtspRunning = ::rtspServer.isInitialized && rtspServer.isRunning
        binding.settingsLinkCleanUrl.text = "${dashboard}clean"
        binding.settingsLinkRtspUrl.text = if (rtspRunning) {
            rtspUrl()
        } else {
            getString(R.string.links_rtsp_unavailable)
        }
        binding.settingsLinkRtspRow.alpha = if (rtspRunning) 1f else 0.45f
        binding.settingsLinkWebUrl.text = dashboard
    }

    private fun syncSettingsPageWatermarkControls() {
        suppressUiCallbacks = true
        try {
            binding.settingsOverlaySwitch.isChecked = selectedVideoOverlayEnabled
        } finally {
            suppressUiCallbacks = false
        }

        binding.settingsOverlayDetails.visibility = if (selectedVideoOverlayEnabled) {
            View.VISIBLE
        } else {
            View.GONE
        }

        val activeSizeTier = VideoOverlaySizeTier.fromPercent(selectedVideoOverlaySize)
        val sizeTabs = listOf(
            VideoOverlaySizeTier.XS to binding.settingsSizeXs,
            VideoOverlaySizeTier.S to binding.settingsSizeS,
            VideoOverlaySizeTier.M to binding.settingsSizeM,
            VideoOverlaySizeTier.L to binding.settingsSizeL,
            VideoOverlaySizeTier.XL to binding.settingsSizeXl
        )
        sizeTabs.forEach { (tier, tab) ->
            val selected = tier == activeSizeTier
            tab.isSelected = selected
            tab.setTextColor(if (selected) COLOR_AMBER else COLOR_TEXT_SECONDARY)
        }

        val themeTabs = listOf(
            VideoOverlayTheme.CAPSULE to binding.settingsThemeCapsule,
            VideoOverlayTheme.MONITOR_HUD to binding.settingsThemeHud,
            VideoOverlayTheme.FILM_LINE to binding.settingsThemeFilm
        )
        themeTabs.forEach { (theme, tab) ->
            val selected = theme == selectedVideoOverlayTheme
            tab.isSelected = selected
            tab.setTextColor(if (selected) COLOR_AMBER else COLOR_TEXT_SECONDARY)
        }
    }

    private fun copyLinkWithFeedback(label: String, url: String, icon: ImageView) {
        if (url.isBlank()) return
        val clipboard = ContextCompat.getSystemService(this, ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText(label, url))

        copyResetRunnables.remove(icon)?.let(icon::removeCallbacks)
        icon.setImageResource(R.drawable.ic_camera_check)
        icon.imageTintList = ColorStateList.valueOf(COLOR_AMBER)

        val message = if (isChineseUi) "已复制：$url" else "Copied: $url"
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

        val restore = Runnable {
            icon.setImageResource(R.drawable.ic_camera_copy)
            icon.imageTintList = ColorStateList.valueOf(COLOR_TEXT_SECONDARY)
            copyResetRunnables.remove(icon)
        }
        copyResetRunnables[icon] = restore
        icon.postDelayed(restore, 1500L)
    }

    private fun toggleMicrophone() {
        if (!isAudioSupported()) {
            audioEnabled = false
            lastAudioStatus = "Microphone unavailable"
            Toast.makeText(
                this,
                localizedText("Microphone unavailable", "当前设备不支持麦克风"),
                Toast.LENGTH_SHORT
            ).show()
            updateParameterSummary()
            return
        }
        if (!audioEnabled) {
            if (!hasAudioPermission()) {
                pendingMicEnableAfterPermission = true
                audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                return
            }
            applyAudioControl(true)
        } else {
            applyAudioControl(false)
        }
    }

    private fun toggleManualFocusMode() {
        val capabilities = currentCapabilities ?: return
        if (!cameraRepository.hasManualFocus(capabilities)) return
        if (selectedFocusMode == FocusMode.MANUAL) {
            exitManualFocusMode()
        } else {
            selectedFocusMode = FocusMode.MANUAL
            selectedExposureLocked = false
            binding.focusExposureOverlay.clearLockAndHide()
            syncManualFocusDock()
            updateSessionInfo()
            pushRuntimeControlsIfStreaming()
        }
    }

    private fun exitManualFocusMode() {
        if (selectedFocusMode == FocusMode.AUTO && binding.manualFocusDock.visibility != View.VISIBLE) return
        selectedFocusMode = FocusMode.AUTO
        syncManualFocusDock()
        updateSessionInfo()
        pushRuntimeControlsIfStreaming()
    }

    private fun syncManualFocusDock() {
        val capabilities = currentCapabilities
        val showDock = selectedFocusMode == FocusMode.MANUAL &&
            capabilities != null &&
            cameraRepository.hasManualFocus(capabilities)
        binding.manualFocusDock.visibility = if (showDock) View.VISIBLE else View.GONE
        if (showDock && capabilities != null) {
            val clamped = (selectedFocusDistance ?: 0f).coerceIn(0f, capabilities.minimumFocusDistance)
            selectedFocusDistance = clamped
            suppressUiCallbacks = true
            try {
                binding.manualFocusSeekBar.progress = NativeControlFormatters.focusDistanceToProgress(
                    capabilities.minimumFocusDistance,
                    clamped
                )
            } finally {
                suppressUiCallbacks = false
            }
            updateManualFocusLabel()
        }
    }

    private fun updateManualFocusLabel() {
        val dist = selectedFocusDistance ?: 0f
        binding.manualFocusLabel.text = if (dist < 0.05f) {
            "MF ∞"
        } else {
            String.format(Locale.US, "MF %.1f", dist)
        }
    }

    private fun qualityTierTitle(tier: StreamQualityTier): String {
        return when (tier) {
            StreamQualityTier.LOW -> localizedText("Low", "低")
            StreamQualityTier.MEDIUM -> localizedText("Med", "中")
            StreamQualityTier.HIGH -> localizedText("High", "高")
        }
    }

    private fun nextCameraOption(): CameraLensOption? {
        if (options.size <= 1) return null
        val current = selectedOption ?: return options.firstOrNull()
        val oppositeFacing = options.firstOrNull { it.isFrontFacing != current.isFrontFacing }
        if (oppositeFacing != null) return oppositeFacing
        val currentIndex = options.indexOfFirst { it.logicalCameraId == current.logicalCameraId }
        return options[(currentIndex + 1).coerceAtLeast(0) % options.size]
    }

    // Permission, stream session, and camera option loading.
    private fun checkPermissionAndLoad() {
        if (hasCameraPermission()) {
            loadCameraOptions()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun startLocalPreview() {
        if (inForeground && hasLoadedCameraOptions && hasCameraPermission() && binding.previewView.cameraTexture != null) {
            streamingSession.preview()
        }
    }

    private fun ensurePermissionAndStart() {
        if (!hasCameraPermission()) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
            return
        }
        startStreaming()
    }

    private fun startStreaming() {
        if (::rtspServer.isInitialized) {
            rtspServer.clearCachedVideoConfig()
        }
        streamingSession.start()
    }

    private fun restartStreaming(reason: String) {
        if (::rtspServer.isInitialized) {
            rtspServer.clearCachedVideoConfig()
        }
        streamingSession.restart(reason)
    }

    private fun stopStreaming(status: String, keepServerAlive: Boolean = false) {
        if (::rtspServer.isInitialized) {
            rtspServer.clearCachedVideoConfig()
        }
        streamingSession.stop(status, keepServerAlive)
        rtspServer.closeActiveStreams()
        startLocalPreview()
    }

    private fun handleH264StreamRequest(): Boolean {
        val wasH264Enabled = h264EnabledForSession
        val handled = streamingSession.handleH264StreamRequest()
        if (handled && !wasH264Enabled && ::rtspServer.isInitialized) {
            rtspServer.clearCachedVideoConfig()
        }
        return handled
    }

    private fun handleRtspStreamRequest(): Boolean {
        if (!isStreaming) return false
        val videoReady = handleH264StreamRequest()
        if (videoReady && isRtspAudioAvailable()) {
            if (!audioEnabled) {
                rtspAutoEnabledAudio = true
                audioEnabled = true
                runOnUiThread { updateSessionInfo() }
            }
            startAudioStreaming()
        }
        return videoReady
    }

    private fun isRtspAudioAvailable(): Boolean = isAudioSupported() && hasAudioPermission()

    private fun onMjpegClientCountChanged() {
        if (::streamer.isInitialized) {
            streamer.onMjpegDemandStateChanged()
        }
        mjpegDemandSyncHandler.removeCallbacks(mjpegDemandSyncRunnable)
        mjpegDemandSyncHandler.postDelayed(
            mjpegDemandSyncRunnable,
            MJPEG_IDLE_GRACE_RESYNC_DELAY_MS
        )
    }

    private fun onH264ClientCountChanged() {
        h264IdleHandler.removeCallbacks(h264IdleStopRunnable)
        if (h264EnabledForSession && activeH264ClientCount() == 0) {
            h264IdleHandler.postDelayed(h264IdleStopRunnable, H264_IDLE_STOP_DELAY_MS)
        }
    }

    private fun activeH264ClientCount(): Int {
        val httpClients = if (::server.isInitialized) server.h264ClientCount() else 0
        val rtspClients = if (::rtspServer.isInitialized) rtspServer.clientCount else 0
        return httpClients + rtspClients
    }

    private fun stopH264IfStillIdle() {
        if (activeH264ClientCount() == 0) {
            streamingSession.stopH264AfterIdle("H.264 idle")
            stopRtspAutoAudioIfIdle()
        }
    }

    private fun stopRtspAutoAudioIfIdle() {
        if (!rtspAutoEnabledAudio) return
        val audioClients = if (::server.isInitialized) server.audioClientCount() else 0
        if (activeH264ClientCount() != 0 || audioClients != 0) return
        rtspAutoEnabledAudio = false
        audioEnabled = false
        stopAudioStreaming()
        updateParameterSummary()
    }

    private fun handleAudioStreamRequest(waitForReady: Boolean): Boolean {
        if (!audioEnabled) {
            lastAudioStatus = "Audio disabled"
            return false
        }
        if (!hasAudioPermission()) {
            lastAudioStatus = "Microphone permission required"
            return false
        }
        if (!isStreaming) {
            lastAudioStatus = "Audio enabled; start streaming first"
            return false
        }
        if (audioStreamer.isReady) {
            return true
        }
        if (waitForReady && audioStreamer.isRunning) {
            return waitForAudioReady()
        }
        lastAudioStatus = if (audioStreamer.isRunning) {
            "Audio starting; retry shortly"
        } else {
            lastAudioStatus.takeIf { it.isNotBlank() } ?: "Audio not ready"
        }
        return false
    }

    private fun waitForAudioReady(): Boolean {
        val deadlineMs = System.currentTimeMillis() + AUDIO_READY_WAIT_TIMEOUT_MS
        while (
            System.currentTimeMillis() < deadlineMs &&
            audioEnabled &&
            hasAudioPermission() &&
            isStreaming &&
            audioStreamer.isRunning
        ) {
            if (audioStreamer.isReady) return true
            try {
                Thread.sleep(AUDIO_READY_WAIT_INTERVAL_MS)
            } catch (_: InterruptedException) {
                break
            }
        }
        if (audioStreamer.isReady) return true
        lastAudioStatus = if (audioStreamer.isRunning) {
            "Audio starting; retry shortly"
        } else {
            lastAudioStatus.takeIf { it.isNotBlank() } ?: "Audio not ready"
        }
        return false
    }

    private fun applyAudioControl(enabled: Boolean) {
        rtspAutoEnabledAudio = false
        audioEnabled = enabled
        if (!enabled) {
            lastAudioStatus = "Audio disabled"
            stopAudioStreaming()
            updateStatus("Audio disabled")
            updateParameterSummary()
            return
        }

        if (!isAudioSupported()) {
            audioEnabled = false
            lastAudioStatus = "Microphone unavailable"
            updateStatus("Microphone unavailable")
            updateParameterSummary()
            return
        }

        if (!hasAudioPermission()) {
            audioEnabled = false
            lastAudioStatus = "Microphone permission required"
            updateStatus("Microphone permission required")
            updateParameterSummary()
            return
        }

        if (isStreaming) {
            startAudioStreaming()
        } else {
            lastAudioStatus = "Audio enabled; start streaming to capture microphone"
            updateStatus("Audio enabled")
        }
        updateParameterSummary()
    }

    private fun startAudioStreaming() {
        if (!audioEnabled || !hasAudioPermission()) {
            cancelAudioStartRetry()
            return
        }
        if (::rtspServer.isInitialized) {
            rtspServer.setAudioSampleRate(audioStreamer.activeSampleRate)
        }
        if (audioStreamer.isRunning) {
            cancelAudioStartRetry()
            return
        }
        lastAudioStatus = "Audio starting"
        when (audioStreamer.start(AudioStreamConfig())) {
            AudioStartResult.STARTED,
            AudioStartResult.ALREADY_RUNNING -> {
                if (::rtspServer.isInitialized) {
                    rtspServer.setAudioSampleRate(audioStreamer.activeSampleRate)
                }
                cancelAudioStartRetry()
            }
            AudioStartResult.RETRY_AFTER_PREVIOUS_STOP -> scheduleAudioStartRetry()
        }
        runOnUiThread { updateParameterSummary() }
    }

    private fun stopAudioStreaming() {
        cancelAudioStartRetry()
        if (::server.isInitialized) {
            server.closeAudioStreams()
        }
        if (::audioStreamer.isInitialized) {
            audioStreamer.stop()
        }
        if (!audioEnabled) {
            lastAudioStatus = "Audio disabled"
        } else if (!isStreaming) {
            lastAudioStatus = "Audio enabled; stream is stopped"
        }
    }

    private fun scheduleAudioStartRetry() {
        if (!audioEnabled || !hasAudioPermission()) return
        if (audioStartRetryAttempts >= MAX_AUDIO_START_RETRY_ATTEMPTS) {
            lastAudioStatus = "Audio stopped; retry limit reached"
            runOnUiThread { updateParameterSummary() }
            return
        }
        audioStartRetryAttempts += 1
        audioRetryHandler.removeCallbacks(audioStartRetryRunnable)
        audioRetryHandler.postDelayed(audioStartRetryRunnable, AUDIO_START_RETRY_DELAY_MS)
    }

    private fun retryAudioStreamingAfterStop() {
        if (!audioEnabled || !hasAudioPermission() || !isStreaming) {
            cancelAudioStartRetry()
            return
        }
        if (audioStreamer.isRunning) {
            cancelAudioStartRetry()
            return
        }
        startAudioStreaming()
    }

    private fun cancelAudioStartRetry() {
        audioStartRetryAttempts = 0
        audioRetryHandler.removeCallbacks(audioStartRetryRunnable)
    }

    private fun streamingStartRequest(): StreamingStartRequest {
        val option = selectedOption
        val capabilities = currentCapabilities ?: option?.let(cameraRepository::getCapabilities)
        return StreamingStartRequest(
            cameraScanInProgress = cameraScanInProgress,
            option = option,
            previewTexture = binding.previewView.cameraTexture,
            capabilities = capabilities,
            selectedOutputSize = selectedOutputSize,
            useFullMjpegSize = useFullMjpegSize,
            streamQuality = selectedStreamQuality,
            selectedTargetFps = selectedTargetFps,
            runtimeControls = if (option != null && capabilities != null) {
                resolvedRuntimeControls(option, capabilities)
            } else {
                null
            },
            focusMode = selectedFocusMode,
            mjpegPipeline = selectedMjpegPipeline
        )
    }

    private fun loadCameraOptions() {
        publicCameraOptions = cameraRepository.loadOptions()
        options = buildSelectableCameraOptions()
        selectedOption = options.firstOrNull()
        hasLoadedCameraOptions = options.isNotEmpty()
        refreshControls(resetCameraSpecificValues = true)
        if (hasLoadedCameraOptions) {
            server.start()
            val rtspStarted = rtspServer.start()
            startLocalPreview()
            updateStatus(
                if (rtspStarted) "Ready on port $port" else "Ready on port $port; RTSP port $rtspPort unavailable"
            )
        } else {
            updateStatus("Loaded ${options.size} camera entries")
            updateSessionInfo()
        }
    }

    private fun buildSelectableCameraOptions(): List<CameraLensOption> {
        return CameraOptionPresentation.buildSelectableOptions(publicCameraOptions, isChineseUi)
    }

    private fun switchCamera(option: CameraLensOption) {
        selectedOption = option
        selectedTorchEnabled = false
        selectedExposureCompensation = 0
        selectedExposureLocked = false
        selectedFocusMode = FocusMode.AUTO
        selectedFocusDistance = 0f
        binding.focusExposureOverlay.clearLockAndHide()
        if (::streamer.isInitialized) {
            streamer.setExposureLocked(false)
        }
        refreshControls(resetCameraSpecificValues = true)
    }

    private fun refreshCameraOptionsPreservingSelection() {
        if (publicCameraOptions.isEmpty()) return
        val selectedKey = selectedOption?.let(cameraRepository::controlKeyFor)
        val updatedOptions = buildSelectableCameraOptions()
        val unchanged = updatedOptions.map(cameraRepository::controlKeyFor) == options.map(cameraRepository::controlKeyFor) &&
            updatedOptions.map { it.label } == options.map { it.label }
        if (unchanged) return

        options = updatedOptions
        selectedOption = selectedKey
            ?.let { key -> options.firstOrNull { cameraRepository.controlKeyFor(it) == key } }
            ?: options.firstOrNull()
    }

    private fun refreshControls(resetCameraSpecificValues: Boolean) {
        val option = selectedOption ?: return
        val capabilities = cameraRepository.getCapabilities(option)
        val snapshot = NativeControlSnapshots.resolve(
            repository = cameraRepository,
            option = option,
            capabilities = capabilities,
            allOptions = options,
            selectedOutputSize = selectedOutputSize,
            selectedTargetFps = selectedTargetFps,
            selectedFocusMode = selectedFocusMode,
            selectedZoomRatio = selectedZoomRatio,
            selectedFocusDistance = selectedFocusDistance,
            selectedExposureCompensation = selectedExposureCompensation,
            selectedTorchEnabled = selectedTorchEnabled,
            resetCameraSpecificValues = resetCameraSpecificValues
        )

        currentCapabilities = snapshot.capabilities
        resolutionEntries = snapshot.resolutionEntries
        fpsEntries = snapshot.fpsEntries
        availableFocusModes = snapshot.availableFocusModes
        selectedOutputSize = snapshot.selectedOutputSize
        selectedTargetFps = snapshot.selectedTargetFps
        selectedFocusMode = snapshot.selectedFocusMode
        selectedZoomRatio = snapshot.selectedZoomRatio
        selectedFocusDistance = snapshot.selectedFocusDistance
        selectedExposureCompensation = snapshot.selectedExposureCompensation
        selectedTorchEnabled = snapshot.selectedTorchEnabled

        previewZoom.configure(snapshot.zoomRange, selectedZoomRatio, option.isFrontFacing)
        previewZoom.show(true)
        binding.focusExposureOverlay.configureExposure(
            range = snapshot.exposureRange,
            step = capabilities.exposureCompensationStep,
            current = selectedExposureCompensation
        )
        syncManualFocusDock()
        updatePreviewPresentation(snapshot.selectedOutputSize, capabilities.sensorOrientation)
        updateSessionInfo()
    }

    // Exact uncropped WYSIWYG 9:16 (portrait) / 16:9 (landscape) viewfinder + 4-rotation upright MJPEG output.
    private fun updatePreviewPresentation(size: Size, sensorOrientation: Int) {
        val previewBufferSize = currentCapabilities?.let { capabilities ->
            cameraRepository.choosePreviewSize(capabilities, size)
        } ?: size
        val displayRotation = lastKnownDisplayRotation
        val displayDegrees = displayRotationDegrees(displayRotation)
        val landscape = displayRotation == Surface.ROTATION_90 || displayRotation == Surface.ROTATION_270
        val sensorIsPortrait = sensorOrientation == 90 || sensorOrientation == 270
        val swapAspect = landscape != sensorIsPortrait
        val aspectW = if (swapAspect) previewBufferSize.height else previewBufferSize.width
        val aspectH = if (swapAspect) previewBufferSize.width else previewBufferSize.height

        updatePreviewFillMode()
        binding.previewView.configurePresentation(
            aspectWidth = aspectW,
            aspectHeight = aspectH,
            bufferWidth = previewBufferSize.width,
            bufferHeight = previewBufferSize.height,
            displayRotationDegrees = displayDegrees,
            sensorIsPortrait = sensorIsPortrait
        )
    }

    private fun updatePreviewFillMode() {
        binding.previewView.setFillParent(false)
        binding.previewView.setRawTransform(false)
        binding.previewView.alpha = 1f
    }

    private fun currentMjpegOutputRotationDegrees(): Int {
        val displayDegrees = displayRotationDegrees(lastKnownDisplayRotation)
        val sensorOrientation = currentCapabilities?.sensorOrientation ?: 90
        return if (selectedOption?.isFrontFacing == true) {
            (sensorOrientation + displayDegrees) % 360
        } else {
            (sensorOrientation - displayDegrees + 360) % 360
        }
    }

    private fun displayRotationDegrees(surfaceRotation: Int): Int {
        return when (surfaceRotation) {
            Surface.ROTATION_0 -> 0
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
    }

    @Suppress("DEPRECATION")
    private fun currentDisplayId(): Int? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.displayId
        } else {
            windowManager.defaultDisplay?.displayId
        }
    }

    @Suppress("DEPRECATION")
    private fun currentDisplayRotation(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.rotation ?: Surface.ROTATION_0
        } else {
            windowManager.defaultDisplay.rotation
        }
    }

    private fun refreshPreviewPresentationForSelection() {
        val size = selectedOutputSize ?: return
        val capabilities = currentCapabilities ?: return
        updatePreviewPresentation(size, capabilities.sensorOrientation)
    }

    private fun pushRuntimeControlsIfStreaming() {
        if (!isStreaming && !streamingSession.isPreviewing) return
        val option = selectedOption ?: return
        val capabilities = currentCapabilities ?: return
        val runtimeControls = resolvedRuntimeControls(option, capabilities)
        streamer.updateRuntimeControls(
            streamQuality = selectedStreamQuality,
            zoomRatio = runtimeControls.zoomRatio,
            focusMode = selectedFocusMode,
            focusDistance = runtimeControls.focusDistance,
            exposureCompensation = runtimeControls.exposureCompensation,
            torchEnabled = runtimeControls.torchEnabled,
            exposureLocked = selectedExposureLocked
        )
    }

    private fun selectPreviewZoom(ratio: Float) {
        val range = effectiveZoomRange(selectedOption, currentCapabilities) ?: return
        val value = ratio.coerceIn(range.lower, range.upper)
        selectedZoomRatio = value
        previewZoom.update(value)
        pushRuntimeControlsIfStreaming()
    }

    private fun effectiveZoomRange(
        option: CameraLensOption?,
        capabilities: CameraCapabilities?
    ): Range<Float>? {
        return NativeZoomControls.effectiveRange(cameraRepository, option, capabilities, options)
    }

    private fun resolvedRuntimeControls(
        option: CameraLensOption,
        capabilities: CameraCapabilities
    ): NativeRuntimeControlValues {
        return NativeRuntimeControls.resolve(
            repository = cameraRepository,
            option = option,
            capabilities = capabilities,
            allOptions = options,
            selectedZoomRatio = selectedZoomRatio,
            selectedFocusMode = selectedFocusMode,
            selectedFocusDistance = selectedFocusDistance,
            selectedExposureCompensation = selectedExposureCompensation,
            selectedTorchEnabled = selectedTorchEnabled
        )
    }

    // Web dashboard bridge.
    private fun buildWebControlState(): WebControlState {
        val versionInfo = currentVersionInfo()
        val option = selectedOption
        val capabilities = currentCapabilities ?: option?.let(cameraRepository::getCapabilities)
        val zoomRange = effectiveZoomRange(option, capabilities)
        val fpsOptions = capabilities?.let {
            cameraRepository.supportedFixedFpsTiers(it, selectedOutputSize ?: cameraRepository.chooseRecommendedSize(it))
        }.orEmpty()
        val focusDistanceSupported = selectedFocusMode == FocusMode.MANUAL &&
            capabilities?.let(cameraRepository::hasManualFocus) == true
        val runtimeControls = if (option != null && capabilities != null) {
            resolvedRuntimeControls(option, capabilities)
        } else {
            null
        }
        val verifiedCameraOptions = options.map {
            WebOptionItem(value = cameraRepository.controlKeyFor(it), label = it.label)
        }

        return WebControlStates.buildFromSelections(
            versionName = versionInfo.name,
            versionCode = versionInfo.code,
            versionLabel = versionInfo.label,
            repository = cameraRepository,
            streaming = isStreaming,
            cameraOptions = options,
            selectedCameraOption = option,
            capabilities = capabilities,
            selectedOutputSize = selectedOutputSize,
            fpsOptions = fpsOptions,
            selectedFps = selectedTargetFps,
            qualityValue = selectedStreamQuality,
            zoomRange = zoomRange,
            runtimeControls = runtimeControls,
            selectedFocusMode = selectedFocusMode,
            focusDistanceSupported = focusDistanceSupported,
            selectedJpegPipeline = selectedMjpegPipeline,
            mjpegFullSize = useFullMjpegSize,
            videoOverlayEnabled = selectedVideoOverlayEnabled,
            videoOverlayTheme = selectedVideoOverlayTheme,
            videoOverlaySize = selectedVideoOverlaySize,
            rtspUrl = if (::rtspServer.isInitialized && rtspServer.isRunning) rtspUrl() else "",
            rtspAvailable = ::rtspServer.isInitialized && rtspServer.isRunning,
            verifiedCameraOptions = verifiedCameraOptions,
            fallbackSelectedCameraLabel = option?.label,
            audioSupported = isAudioSupported(),
            audioPermissionGranted = hasAudioPermission(),
            audioEnabled = audioEnabled,
            audioRunning = ::audioStreamer.isInitialized && audioStreamer.isReady,
            audioClients = if (::server.isInitialized) server.audioClientCount() else 0,
            audioUrl = audioUrl(),
            audioStatus = currentAudioStatus()
        )
    }

    private fun applyWebControls(command: WebControlCommand) {
        if (handleFastWebAudioEnableFailure(command)) return
        UiThreadActions.runBlocking(
            activity = this,
            timeoutMessage = "Timed out waiting for web camera controls to apply."
        ) {
            webControlCoordinator.apply(command)
        }
    }

    private fun handleFastWebAudioEnableFailure(command: WebControlCommand): Boolean {
        if (command != WebControlCommand(audioEnabled = true)) return false
        val status = when {
            !isAudioSupported() -> "Microphone unavailable"
            !hasAudioPermission() -> "Microphone permission required"
            else -> return false
        }
        audioEnabled = false
        lastAudioStatus = status
        if (::server.isInitialized) {
            server.closeAudioStreams()
        }
        runOnUiThread {
            updateStatus(status)
            updateParameterSummary()
        }
        return true
    }

    private fun applyWebCameraSelection(command: WebControlCommand): Boolean {
        refreshCameraOptionsPreservingSelection()
        val selection = WebCameraSelections.resolve(
            repository = cameraRepository,
            options = options,
            command = command,
            currentOption = selectedOption,
            allowedDebugCameraIds = emptySet()
        ) ?: return false
        switchCamera(selection.option)
        return true
    }

    private fun applyWebResolutionSelection(
        command: WebControlCommand,
        capabilities: CameraCapabilities
    ): Boolean {
        val selection = WebResolutionSelections.resolve(
            repository = cameraRepository,
            capabilities = capabilities,
            command = command,
            selectedOutputSize = selectedOutputSize
        ) ?: return false
        selectedOutputSize = selection.outputSize
        return true
    }

    private fun applyWebFpsSelection(
        command: WebControlCommand,
        capabilities: CameraCapabilities
    ): Boolean {
        val selection = StreamControlOptions.resolveFpsCommand(
            repository = cameraRepository,
            capabilities = capabilities,
            selectedOutputSize = selectedOutputSize,
            selectedTargetFps = selectedTargetFps,
            unlimitedFpsSelected = false,
            requestedFps = command.fps
        ) ?: return false
        selectedTargetFps = selection.targetFps
        return true
    }

    private fun applyWebRuntimeControls(
        command: WebControlCommand,
        option: CameraLensOption,
        capabilities: CameraCapabilities,
        cameraChanged: Boolean
    ): Boolean {
        val selection = WebRuntimeControlSelections.resolve(
            repository = cameraRepository,
            option = option,
            capabilities = capabilities,
            allOptions = options,
            command = command,
            availableFocusModes = availableFocusModes,
            selectedStreamQuality = selectedStreamQuality,
            selectedFocusMode = selectedFocusMode,
            selectedZoomRatio = selectedZoomRatio,
            selectedFocusDistance = selectedFocusDistance,
            selectedExposureCompensation = selectedExposureCompensation,
            selectedTorchEnabled = selectedTorchEnabled,
            cameraChanged = cameraChanged
        ) ?: return false
        selectedStreamQuality = selection.streamQuality
        val enteringManualFocus = selection.focusMode == FocusMode.MANUAL && selectedFocusMode != FocusMode.MANUAL
        selectedFocusMode = selection.focusMode
        if (enteringManualFocus) {
            selectedExposureLocked = false
            binding.focusExposureOverlay.clearLockAndHide()
        }
        selectedZoomRatio = selection.zoomRatio
        selectedFocusDistance = selection.focusDistance
        selectedExposureCompensation = selection.exposureCompensation
        selectedTorchEnabled = selection.torchEnabled
        return true
    }

    // Verified direct-camera scan/cache coordination.
    private fun buildCameraScanState(): CameraScanState = cameraScanCoordinator.buildState()

    private fun runCameraScan(): CameraScanResponse {
        UiThreadActions.runBlocking(activity = this) { streamingSession.releasePreview() }
        return try {
            cameraScanCoordinator.runScan()
        } finally {
            runOnUiThread { startLocalPreview() }
        }
    }

    private fun deleteCameraScanCache(cameraId: String?): CameraScanCacheDeleteResponse {
        return cameraScanCoordinator.deleteCache(cameraId)
    }

    // Blackout power-save mode (fullscreen pure black, double-tap or back to exit).
    @SuppressLint("ClickableViewAccessibility")
    private fun enterBlackoutMode() {
        if (blackoutOverlay != null) return
        hud.dismiss()
        val decor = window.decorView as? ViewGroup ?: return
        previousScreenBrightness = window.attributes.screenBrightness
        window.attributes = window.attributes.apply {
            screenBrightness = 0.01f
        }

        val hintView = TextView(this).apply {
            text = localizedText("Double-tap to exit blackout", "双击退出黑屏省电")
            setTextColor(COLOR_TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            alpha = 0.42f
            gravity = Gravity.CENTER
        }

        val doubleTapDetector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true
                override fun onDoubleTap(e: MotionEvent): Boolean {
                    exitBlackoutMode()
                    return true
                }
            }
        )

        val overlay = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            isClickable = true
            isFocusable = true
            addView(
                hintView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )
            )
            setOnTouchListener { _, event ->
                doubleTapDetector.onTouchEvent(event)
                true
            }
        }
        hintView.postDelayed({
            if (blackoutOverlay === overlay) {
                hintView.animate().alpha(0.16f).setDuration(600L).start()
            }
        }, 3000L)

        blackoutOverlay = overlay
        binding.previewView.displayPaused = true
        decor.addView(
            overlay,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        overlay.bringToFront()
        applyImmersiveFullscreen()
    }

    private fun exitBlackoutMode() {
        val overlay = blackoutOverlay ?: return
        (overlay.parent as? ViewGroup)?.removeView(overlay)
        blackoutOverlay = null
        binding.previewView.displayPaused = binding.settingsPage.visibility == View.VISIBLE
        val restoredBrightness = previousScreenBrightness ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = window.attributes.apply {
            screenBrightness = restoredBrightness
        }
        previousScreenBrightness = null
        applyImmersiveFullscreen()
    }

    // Status, HUD updates, OS orientation lock while live, and watermark persistence.
    private fun updateStatus(message: String) {
        runOnUiThread {
            lastStatusMessage = message
        }
    }

    private fun updateStreamingUiState() {
        val targetOrientation = if (isStreaming) {
            ActivityInfo.SCREEN_ORIENTATION_LOCKED
        } else {
            ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        }
        if (requestedOrientation != targetOrientation) {
            requestedOrientation = targetOrientation
        }
        updateSessionInfo()
        applyImmersiveFullscreen()
    }

    private fun updateParameterSummary() {
        updateSessionInfo()
    }

    private fun updateSessionInfo() {
        if (!::hud.isInitialized) return
        val capabilities = currentCapabilities
        hud.update(
            cameraCount = options.size,
            size = selectedOutputSize,
            fps = selectedTargetFps,
            qualityTier = StreamQualityTier.fromPercent(selectedStreamQuality),
            flashAvailable = capabilities?.flashAvailable == true,
            torchEnabled = selectedTorchEnabled,
            audioSupported = isAudioSupported(),
            audioEnabled = audioEnabled,
            manualFocusSupported = capabilities?.let(cameraRepository::hasManualFocus) == true,
            focusMode = selectedFocusMode,
            live = isStreaming
        )
    }

    private fun updateKeepScreenOn(keepAwake: Boolean) {
        if (keepAwake) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        binding.previewStage.keepScreenOn = keepAwake
    }

    private fun compactResolution(label: String): String {
        val parts = label.lowercase(Locale.US).split("x")
        if (parts.size != 2) return label
        val height = parts[1].trim().toIntOrNull() ?: return label
        return when (height) {
            2160 -> "4K"
            1440 -> "1440P"
            1080 -> "1080P"
            720 -> "720P"
            480 -> "480P"
            else -> label
        }
    }

    private fun loadWatermarkPrefs() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        selectedVideoOverlayEnabled = prefs.getBoolean(KEY_OVERLAY_ENABLED, false)
        selectedVideoOverlayTheme = VideoOverlayTheme.fromKey(prefs.getString(KEY_OVERLAY_THEME, null))
        val rawSize = prefs.getInt(KEY_OVERLAY_SIZE, VideoOverlaySizeTier.M.percent)
        selectedVideoOverlaySize = VideoOverlaySizeTier.fromPercent(rawSize).percent
    }

    private fun persistWatermarkPrefs() {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_OVERLAY_ENABLED, selectedVideoOverlayEnabled)
            .putString(KEY_OVERLAY_THEME, selectedVideoOverlayTheme.key)
            .putInt(KEY_OVERLAY_SIZE, selectedVideoOverlaySize)
            .apply()
    }

    private fun currentVideoOverlayStatus(): VideoOverlayStatus {
        return VideoOverlayStatus(
            enabled = selectedVideoOverlayEnabled,
            sizePercent = selectedVideoOverlaySize,
            batteryPercent = batteryPercent,
            charging = batteryCharging,
            theme = selectedVideoOverlayTheme
        )
    }

    private fun updateBatteryStatus(intent: Intent?) {
        if (intent?.action != Intent.ACTION_BATTERY_CHANGED) return
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        batteryPercent = if (level >= 0 && scale > 0) {
            ((level.toFloat() / scale.toFloat()) * 100f).roundToInt().coerceIn(0, 100)
        } else {
            null
        }
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
        batteryCharging = status == BatteryManager.BATTERY_STATUS_CHARGING
    }

    private fun hasCameraPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }

    private fun hasAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }

    private fun isAudioSupported(): Boolean {
        return packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)
    }

    private fun audioUrl(): String = AppDisplayInfo.dashboardUrl(port).removeSuffix("/") + "/audio.aac"

    private fun rtspUrl(): String = AppDisplayInfo.rtspUrl(rtspPort)

    private fun currentAudioStatus(): String {
        return when {
            !isAudioSupported() -> "Microphone unavailable"
            !hasAudioPermission() && lastAudioStatus == "Microphone permission required" -> lastAudioStatus
            !audioEnabled -> "Audio disabled"
            !hasAudioPermission() -> "Microphone permission required"
            ::audioStreamer.isInitialized && audioStreamer.isReady -> {
                val clients = if (::server.isInitialized) server.audioClientCount() else 0
                "Audio running ($clients clients)"
            }
            isStreaming -> lastAudioStatus.takeIf { it.isNotBlank() } ?: "Audio enabled; starting"
            else -> "Audio enabled; stream is stopped"
        }
    }

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()

    private fun localizedText(english: String, chinese: String): String = if (isChineseUi) chinese else english

    private fun currentVersionInfo(): VersionInfo {
        val fallbackName = BuildConfig.VERSION_NAME
        val fallbackCode = BuildConfig.VERSION_CODE.toLong()
        return runCatching {
            val packageInfo = packageManager.getPackageInfo(packageName, 0)
            val versionName = packageInfo.versionName?.takeIf { it.isNotBlank() } ?: fallbackName
            val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                packageInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                packageInfo.versionCode.toLong()
            }
            VersionInfo(name = versionName, code = versionCode)
        }.getOrElse { VersionInfo(name = fallbackName, code = fallbackCode) }
    }

    private companion object {
        data class VersionInfo(
            val name: String,
            val code: Long
        ) {
            val label: String
                get() = "v$name ($code)"
        }

        const val COLOR_AMBER = 0xFFFF8A1F.toInt()
        const val COLOR_TEXT_SECONDARY = 0xFF9898A0.toInt()

        const val PREFS_NAME = "lenscast_pro_prefs"
        const val KEY_OVERLAY_ENABLED = "video_overlay_enabled"
        const val KEY_OVERLAY_THEME = "video_overlay_theme"
        const val KEY_OVERLAY_SIZE = "video_overlay_size"

        const val AUDIO_START_RETRY_DELAY_MS = 250L
        const val MAX_AUDIO_START_RETRY_ATTEMPTS = 20
        const val AUDIO_READY_WAIT_TIMEOUT_MS = 3_000L
        const val AUDIO_READY_WAIT_INTERVAL_MS = 100L
        const val MJPEG_IDLE_GRACE_MS = 5_000L
        const val MJPEG_IDLE_GRACE_RESYNC_DELAY_MS = MJPEG_IDLE_GRACE_MS + 300L
        const val H264_IDLE_STOP_DELAY_MS = 5_000L
    }
}
