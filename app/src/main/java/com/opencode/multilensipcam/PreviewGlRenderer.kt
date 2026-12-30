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
internal class PreviewViewport(val width: Int, val height: Int, val uv: FloatArray)

/**
 * One external camera texture, one output buffer and one swap per displayed frame.
 * Only the local preview goes through EGL. Camera2 still writes directly to the encoders.
 */
internal class PreviewGlRenderer(private val output: SurfaceTexture, private val density: Float) {
    @Volatile var viewport: PreviewViewport? = null
    @Volatile var panes: List<GlassPane> = emptyList()
    @Volatile var paused = false
    @Volatile private var closed = false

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
    private var queued = false
    private lateinit var onInput: (SurfaceTexture?) -> Unit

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
                    if (!closed && !queued) {
                        queued = true
                        worker.post(draw)
                    }
                }, worker)
                main.post { if (!closed) onInput(input) }
            } catch (e: RuntimeException) {
                fail(e)
            }
        }
    }

    private val draw = Runnable {
        queued = false
        if (closed) return@Runnable
        val input = camera ?: return@Runnable
        try {
            // Drain hidden previews too, otherwise a full camera queue can stall the live feed.
            input.updateTexImage()
            val size = viewport ?: return@Runnable
            if (paused) return@Runnable
            input.getTransformMatrix(cameraMatrix)
            compositor.draw(size, cameraMatrix, panes)
            checkEgl(eglSwapBuffers(display, window), "swap")
        } catch (e: RuntimeException) {
            fail(e)
        }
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
        releaseGl()
        thread.quitSafely()
        main.post { if (!closed) onInput(null) }
    }

    fun close() {
        closed = true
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
}
