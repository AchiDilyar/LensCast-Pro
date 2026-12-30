package com.opencode.multilensipcam

import android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES
import android.opengl.GLES20.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** GL-thread only. All passes sample the same latched frame in display orientation. */
internal class PreviewCompositor(density: Float) {
    private val quad = floatBuffer().apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).rewind() }
    private val coordinates = floatBuffer()
    private val pitch = (density * 3f).coerceIn(2f, 8f)
    private var lastViewport: PreviewViewport? = null
    private var blurWidth = 0
    private var blurHeight = 0
    private val targets = IntArray(2)
    private val textures = IntArray(2)

    private val sharp = program(CAMERA_VERTEX, EXTERNAL + SHARP)
    private val reduce = program(CAMERA_VERTEX, EXTERNAL + REDUCE)
    private val blur = program(QUAD_VERTEX, GAUSSIAN)
    private val glass = program(PANE_VERTEX, PANE_FRAGMENT)
    private val sharpMatrix = glGetUniformLocation(sharp, "uCamera")
    private val reduceMatrix = glGetUniformLocation(reduce, "uCamera")
    private val stepX = glGetUniformLocation(reduce, "uStepX")
    private val stepY = glGetUniformLocation(reduce, "uStepY")
    private val axis = glGetUniformLocation(blur, "uAxis")
    private val screen = glGetUniformLocation(glass, "uSize")
    private val bounds = glGetUniformLocation(glass, "uBounds")
    private val radius = glGetUniformLocation(glass, "uRadius")
    val cameraTexture: Int

    init {
        glGenTextures(2, textures, 0)
        glGenFramebuffers(2, targets, 0)
        for (texture in textures) setupTexture(GL_TEXTURE_2D, texture)
        val id = IntArray(1)
        glGenTextures(1, id, 0)
        cameraTexture = id[0]
        setupTexture(GL_TEXTURE_EXTERNAL_OES, cameraTexture)
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, quad)
        glEnableVertexAttribArray(0)
        check(glGetError() == GL_NO_ERROR) { "Preview GL setup failed" }
    }

    fun draw(view: PreviewViewport, matrix: FloatArray, panes: List<GlassPane>) {
        val last = lastViewport
        if (last == null || (last !== view && (last.width != view.width || last.height != view.height || !last.uv.contentEquals(view.uv)))) {
            coordinates.clear()
            coordinates.put(view.uv)
            coordinates.rewind()
            glVertexAttribPointer(1, 2, GL_FLOAT, false, 0, coordinates)
            resizeTargets(view)
            lastViewport = view
        }
        glEnableVertexAttribArray(1)
        glBindTexture(GL_TEXTURE_EXTERNAL_OES, cameraTexture)
        if (panes.isNotEmpty()) {
            // Prefilter before decimation. Without it, thin lines shimmer as they move across
            // the smaller grid. Step vectors include both the display and SurfaceTexture transforms.
            glViewport(0, 0, blurWidth, blurHeight)
            glBindFramebuffer(GL_FRAMEBUFFER, targets[0])
            glUseProgram(reduce)
            glUniformMatrix4fv(reduceMatrix, 1, false, matrix, 0)
            setStep(stepX, view.uv, matrix, 2, blurWidth)
            setStep(stepY, view.uv, matrix, 4, blurHeight)
            drawQuad()
            glDisableVertexAttribArray(1)

            glUseProgram(blur)
            blurPass(0, 1, 1f / blurWidth, 0f)
            blurPass(1, 0, 0f, 1f / blurHeight)
            glEnableVertexAttribArray(1)
        }

        // Never run an expensive mask or blur shader on the full-resolution camera image.
        glBindFramebuffer(GL_FRAMEBUFFER, 0)
        glViewport(0, 0, view.width, view.height)
        glUseProgram(sharp)
        glUniformMatrix4fv(sharpMatrix, 1, false, matrix, 0)
        drawQuad()
        glDisableVertexAttribArray(1)
        if (panes.isEmpty()) return

        glUseProgram(glass)
        glBindTexture(GL_TEXTURE_2D, textures[0])
        glUniform2f(screen, view.width.toFloat(), view.height.toFloat())
        for (i in panes.indices) {
            val pane = panes[i]
            glUniform4f(bounds, pane.x, pane.y, pane.halfWidth, pane.halfHeight)
            glUniform1f(radius, pane.radius)
            drawQuad()
        }
    }

    private fun setStep(location: Int, uv: FloatArray, m: FloatArray, corner: Int, pixels: Int) {
        val dx = (uv[corner] - uv[0]) / (4 * pixels)
        val dy = (uv[corner + 1] - uv[1]) / (4 * pixels)
        glUniform2f(location, m[0] * dx + m[4] * dy, m[1] * dx + m[5] * dy)
    }

    private fun blurPass(src: Int, dst: Int, x: Float, y: Float) {
        glBindFramebuffer(GL_FRAMEBUFFER, targets[dst])
        glBindTexture(GL_TEXTURE_2D, textures[src])
        glUniform2f(axis, x, y)
        drawQuad()
    }

    private fun resizeTargets(view: PreviewViewport) {
        val w = (view.width / pitch).roundToInt().coerceAtLeast(1)
        val h = (view.height / pitch).roundToInt().coerceAtLeast(1)
        if (blurWidth == w && blurHeight == h) return
        blurWidth = w
        blurHeight = h
        for (i in textures.indices) {
            glBindTexture(GL_TEXTURE_2D, textures[i])
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
            glBindFramebuffer(GL_FRAMEBUFFER, targets[i])
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, textures[i], 0)
            check(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE)
        }
    }

    private fun setupTexture(target: Int, id: Int) {
        glBindTexture(target, id)
        glTexParameteri(target, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(target, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(target, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(target, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
    }

    private fun floatBuffer() = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private fun drawQuad() = glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)

    private fun program(vertex: String, fragment: String): Int {
        val status = IntArray(1)
        val program = glCreateProgram()
        fun attach(type: Int, source: String) {
            val shader = glCreateShader(type)
            glShaderSource(shader, source)
            glCompileShader(shader)
            glGetShaderiv(shader, GL_COMPILE_STATUS, status, 0)
            check(status[0] != 0) { glGetShaderInfoLog(shader) }
            glAttachShader(program, shader)
            glDeleteShader(shader)
        }
        attach(GL_VERTEX_SHADER, vertex)
        attach(GL_FRAGMENT_SHADER, fragment)
        glBindAttribLocation(program, 0, "aPosition")
        glBindAttribLocation(program, 1, "aUv")
        glLinkProgram(program)
        glGetProgramiv(program, GL_LINK_STATUS, status, 0)
        check(status[0] != 0) { glGetProgramInfoLog(program) }
        return program
    }

    private companion object {
        const val CAMERA_VERTEX = """
            attribute vec2 aPosition;
            attribute vec2 aUv;
            uniform mat4 uCamera;
            varying highp vec2 vUv;
            void main() {
                gl_Position = vec4(aPosition, 0.0, 1.0);
                vUv = (uCamera * vec4(aUv, 0.0, 1.0)).xy;
            }
        """
        const val EXTERNAL = """
            #extension GL_OES_EGL_image_external : require
            precision highp float;
            uniform samplerExternalOES uImage;
            varying highp vec2 vUv;
        """
        const val SHARP = """
            void main() { gl_FragColor = texture2D(uImage, vUv); }
        """
        const val REDUCE = """
            uniform vec2 uStepX, uStepY;
            void main() {
                vec4 sum = vec4(0.0);
                for (int y = 0; y < 4; ++y)
                    for (int x = 0; x < 4; ++x)
                        sum += texture2D(uImage, vUv + (float(x)-1.5)*uStepX + (float(y)-1.5)*uStepY);
                gl_FragColor = sum / 16.0;
            }
        """
        const val QUAD_VERTEX = """
            attribute vec2 aPosition;
            varying highp vec2 vUv;
            void main() {
                vUv = aPosition * 0.5 + 0.5;
                gl_Position = vec4(aPosition, 0.0, 1.0);
            }
        """
        // Nine Gaussian weights per axis in five bilinear texture reads.
        const val GAUSSIAN = """
            precision highp float;
            varying highp vec2 vUv;
            uniform sampler2D uImage;
            uniform vec2 uAxis;
            void main() {
                vec2 a = 1.384615 * uAxis;
                vec2 b = 3.230769 * uAxis;
                gl_FragColor = 0.227028 * texture2D(uImage, vUv)
                    + 0.316216 * (texture2D(uImage, vUv-a) + texture2D(uImage, vUv+a))
                    + 0.070270 * (texture2D(uImage, vUv-b) + texture2D(uImage, vUv+b));
            }
        """
        const val PANE_VERTEX = """
            attribute vec2 aPosition;
            uniform vec2 uSize;
            uniform vec4 uBounds;
            varying highp vec2 vUv, vOffset;
            void main() {
                vOffset = aPosition * uBounds.zw;
                vec2 p = (uBounds.xy + vOffset) / uSize;
                vUv = vec2(p.x, 1.0-p.y);
                gl_Position = vec4(vUv * 2.0 - 1.0, 0.0, 1.0);
            }
        """
        const val PANE_FRAGMENT = """
            precision highp float;
            varying highp vec2 vUv, vOffset;
            uniform vec4 uBounds;
            uniform float uRadius;
            uniform sampler2D uImage;
            void main() {
                vec2 d = max(abs(vOffset) - (uBounds.zw - uRadius), 0.0);
                if (dot(d,d) > uRadius*uRadius) discard;
                gl_FragColor = texture2D(uImage, vUv);
            }
        """
    }
}
