package com.opencode.multilensipcam

import android.graphics.SurfaceTexture
import android.opengl.EGL14.*
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.Surface

/** Immutable snapshots published by the UI. Positions use the preview's top-left origin. */
internal data class GlassPane(
    val x: Float, val y: Float, val halfWidth: Float, val halfHeight: Float, val radius: Float
)

internal data class GlassPaneSnapshot(
    val previewWidth: Int,
    val previewHeight: Int,
    val panes: List<GlassPane>
) {
    companion object {
        val EMPTY = GlassPaneSnapshot(0, 0, emptyList())
    }
}

internal class PreviewViewport(
    val width: Int,
    val height: Int,
    val uv: FloatArray,
    val displayRotationDegrees: Int = 0
) {
    val orientation: PreviewOrientation
        get() = PreviewRotationGeometry.orientationOf(width, height)
}

internal data class PreviewViewportState(
    val active: PreviewViewport? = null,
    val fallback: PreviewViewport? = null
) {
    fun withPublished(viewport: PreviewViewport): PreviewViewportState {
        val current = active
        val nextFallback = when {
            current == null -> null
            current.orientation != viewport.orientation -> current
            else -> null
        }
        return PreviewViewportState(active = viewport, fallback = nextFallback)
    }
}

/**
 * One external camera texture, one output buffer and one swap per displayed frame.
 * Only the local preview goes through EGL. Camera2 still writes directly to the encoders.
 */
internal class PreviewGlRenderer(private val output: SurfaceTexture, private val density: Float) {
    @Volatile var viewportState: PreviewViewportState = PreviewViewportState()
    @Volatile var paneSnapshot: GlassPaneSnapshot = GlassPaneSnapshot.EMPTY
    @Volatile var paused = false
    @Volatile var rotationFrozen: Boolean = false
    @Volatile var unfrozenTargetSwapCompleted: Boolean = false
        private set
    @Volatile private var closed = false

    private val freezeLock = Any()
    private var pendingFirstUnfrozenSwap: (() -> Unit)? = null
    private var pendingUnfrozenExpectedOrientation: PreviewOrientation? = null

    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("LensCast-Preview").apply { start() }
    private val worker = Handler(thread.looper)
    private var display = EGL_NO_DISPLAY
    private var context = EGL_NO_CONTEXT
    private var window = EGL_NO_SURFACE
    private var surface: Surface? = null
    private var camera: SurfaceTexture? = null
    private lateinit var compositor: PreviewCompositor
    private val cameraMatrix = FloatArray(16)
    private val eglSurfaceSize = IntArray(2)
    private var hasFrame = false
    private var framePending = false
    private var drawQueued = false
    private var settledActive: PreviewViewport? = null
    private var fallbackSyncTarget: PreviewViewport? = null
    private var fallbackSyncRetries = 0
    private lateinit var onInput: (SurfaceTexture?) -> Unit

    fun publishViewport(viewport: PreviewViewport, requestRender: Boolean = true) {
        viewportState = viewportState.withPublished(viewport)
        if (requestRender) {
            requestRender()
        }
    }

    fun setRotationFrozen(
        frozen: Boolean,
        onFirstUnfrozenSwap: (() -> Unit)? = null
    ) {
        setRotationFrozen(
            frozen = frozen,
            expectedOrientation = null,
            onFirstUnfrozenSwap = onFirstUnfrozenSwap
        )
    }

    fun setRotationFrozen(
        frozen: Boolean,
        expectedOrientation: PreviewOrientation?,
        onFirstUnfrozenSwap: (() -> Unit)? = null
    ) {
        if (frozen) {
            synchronized(freezeLock) {
                rotationFrozen = true
                unfrozenTargetSwapCompleted = false
                pendingFirstUnfrozenSwap = null
                pendingUnfrozenExpectedOrientation = null
            }
            return
        }
        synchronized(freezeLock) {
            unfrozenTargetSwapCompleted = false
            pendingFirstUnfrozenSwap = onFirstUnfrozenSwap
            pendingUnfrozenExpectedOrientation = expectedOrientation
            rotationFrozen = false
        }
        requestRender()
    }

    fun requestRender() {
        if (closed || rotationFrozen) return
        worker.post {
            if (!closed && hasFrame && !rotationFrozen) {
                scheduleDrawOnWorker()
            }
        }
    }

    fun start(callback: (SurfaceTexture?) -> Unit) {
        onInput = callback
        worker.post {
            if (closed) return@post
            try {
                openWindow()
                compositor = PreviewCompositor(density)
                val input = SurfaceTexture(compositor.cameraTexture)
                camera = input
                input.setOnFrameAvailableListener({
                    // Coalesce callbacks already waiting in the GL looper. updateTexImage
                    // acquires the latest buffer, so there is no backlog of old images.
                    if (!closed) {
                        framePending = true
                        scheduleDrawOnWorker()
                    }
                }, worker)
                main.post { if (!closed) onInput(input) }
            } catch (e: RuntimeException) {
                fail(e)
            }
        }
    }

    private fun scheduleDrawOnWorker() {
        if (!drawQueued) {
            drawQueued = true
            worker.post(draw)
        }
    }

    private val draw = Runnable {
        drawQueued = false
        if (closed) return@Runnable
        val input = camera ?: return@Runnable
        try {
            if (framePending) {
                framePending = false
                // Drain hidden and rotation-frozen previews too, otherwise a full camera queue can stall the live feed.
                input.updateTexImage()
                input.getTransformMatrix(cameraMatrix)
                hasFrame = true
            }
            if (!hasFrame || paused || rotationFrozen) return@Runnable
            if (!queryEglSurfaceSize()) return@Runnable
            val surfaceW = eglSurfaceSize[0]
            val surfaceH = eglSurfaceSize[1]

            val state = viewportState
            val allowFallback = state.active !== settledActive
            val resolution = PreviewRotationGeometry.resolveViewportForSurface(
                state = state,
                surfaceWidth = surfaceW,
                surfaceHeight = surfaceH,
                allowFallback = allowFallback
            ) ?: return@Runnable

            val resolvedViewport = resolution.viewport
            val currentPanes = paneSnapshot
            val activePanes = if (
                currentPanes.panes.isNotEmpty() &&
                PreviewRotationGeometry.arePanesCompatibleWithSurface(
                    panesPreviewWidth = currentPanes.previewWidth,
                    panesPreviewHeight = currentPanes.previewHeight,
                    surfaceWidth = resolvedViewport.width,
                    surfaceHeight = resolvedViewport.height
                )
            ) {
                currentPanes.panes
            } else {
                emptyList()
            }

            if (rotationFrozen) return@Runnable
            compositor.draw(resolvedViewport, cameraMatrix, activePanes)
            checkEgl(eglSwapBuffers(display, window), "swap")

            if (!resolution.usedFallback) {
                settledActive = state.active
                fallbackSyncTarget = null
                fallbackSyncRetries = 0
                val callbackToInvoke: (() -> Unit)? = synchronized(freezeLock) {
                    val expected = pendingUnfrozenExpectedOrientation
                    val matchesExpected = expected == null ||
                        PreviewRotationGeometry.orientationsCompatible(resolvedViewport.orientation, expected)
                    if (!rotationFrozen && matchesExpected) {
                        unfrozenTargetSwapCompleted = true
                        pendingUnfrozenExpectedOrientation = null
                        val callback = pendingFirstUnfrozenSwap
                        pendingFirstUnfrozenSwap = null
                        callback
                    } else {
                        null
                    }
                }
                if (callbackToInvoke != null) {
                    main.post {
                        if (!closed) callbackToInvoke()
                    }
                }
            } else if (state.active != null) {
                // EGL still held the pre-resize buffer for this swap. Trigger up to 2 immediate
                // redraws so the newly resized BufferQueue slot is dequeued without waiting for
                // the next camera frame.
                if (fallbackSyncTarget !== state.active) {
                    fallbackSyncTarget = state.active
                    fallbackSyncRetries = 0
                }
                if (fallbackSyncRetries < MAX_FALLBACK_SYNC_RETRIES) {
                    fallbackSyncRetries += 1
                    scheduleDrawOnWorker()
                }
            }
        } catch (e: RuntimeException) {
            fail(e)
        }
    }

    private fun queryEglSurfaceSize(): Boolean {
        if (display == EGL_NO_DISPLAY || window == EGL_NO_SURFACE) return false
        val okW = eglQuerySurface(display, window, EGL_WIDTH, eglSurfaceSize, 0)
        val okH = eglQuerySurface(display, window, EGL_HEIGHT, eglSurfaceSize, 1)
        return okW && okH && eglSurfaceSize[0] > 0 && eglSurfaceSize[1] > 0
    }

    private fun openWindow() {
        display = eglGetDisplay(EGL_DEFAULT_DISPLAY)
        checkEgl(display != EGL_NO_DISPLAY && eglInitialize(display, null, 0, null, 0), "initialize")
        val attributes = intArrayOf(
            EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT, EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
            EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8, EGL_NONE
        )
        val configs = arrayOfNulls<android.opengl.EGLConfig>(1)
        val count = IntArray(1)
        checkEgl(eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) && count[0] > 0, "config")
        val config = checkNotNull(configs[0])
        context = eglCreateContext(display, config, EGL_NO_CONTEXT, intArrayOf(EGL_CONTEXT_CLIENT_VERSION, 2, EGL_NONE), 0)
        checkEgl(context != EGL_NO_CONTEXT, "context")
        surface = Surface(output)
        window = eglCreateWindowSurface(display, config, surface, intArrayOf(EGL_NONE), 0)
        checkEgl(window != EGL_NO_SURFACE && eglMakeCurrent(display, window, window, context), "window")
        // Camera-paced rendering. Prefer the latest image when the display is slower.
        eglSwapInterval(display, 0)
    }

    private fun checkEgl(ok: Boolean, operation: String) {
        check(ok) { "EGL $operation failed (0x${eglGetError().toString(16)})" }
    }

    private fun fail(error: RuntimeException) {
        Log.w("LensCastPreview", "GPU preview unavailable, switching to direct camera preview", error)
        synchronized(freezeLock) {
            pendingFirstUnfrozenSwap = null
            pendingUnfrozenExpectedOrientation = null
        }
        releaseGl()
        thread.quitSafely()
        main.post { if (!closed) onInput(null) }
    }

    fun close() {
        closed = true
        synchronized(freezeLock) {
            pendingFirstUnfrozenSwap = null
            pendingUnfrozenExpectedOrientation = null
        }
        if (!worker.post {
                releaseGl()
                output.release()
                thread.quitSafely()
            }) {
            // The failure path already disconnected EGL.
            output.release()
        }
    }

    private fun releaseGl() {
        camera?.setOnFrameAvailableListener(null)
        camera?.release()
        camera = null
        // No resources are shared. Destroying this context frees all programs, FBOs and textures.
        if (display != EGL_NO_DISPLAY) {
            eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT)
            if (window != EGL_NO_SURFACE) eglDestroySurface(display, window)
            if (context != EGL_NO_CONTEXT) eglDestroyContext(display, context)
            eglTerminate(display)
            eglReleaseThread()
            display = EGL_NO_DISPLAY
        }
        surface?.release()
        surface = null
    }

    private companion object {
        const val MAX_FALLBACK_SYNC_RETRIES = 2
    }
}
