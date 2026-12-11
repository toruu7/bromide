package com.toruu7.openfilm.engine

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.util.Half
import android.util.Log
import android.view.Surface
import android.content.Context
import com.toruu7.openfilm.filmpack.CubeLutParser
import com.toruu7.openfilm.filmpack.LookManifest
import com.toruu7.openfilm.filmpack.ParsedLut3D
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A film look the viewfinder can show live: the camera's LUT plus its finishing tone controls. */
data class LivePreviewLook(
    /** Stable identity so the 3D LUT is only uploaded when the look actually changes. */
    val key: String,
    val lut: ParsedLut3D,
    /** True for imported .cube files (display sRGB input); false for built-in looks (OpenFilm log shaper). */
    val lutExpectsSrgb: Boolean,
    val contrast: Float = 1f,
    val saturation: Float = 1f,
    val shadowLift: Float = 0f
) {
    companion object {
        /**
         * Builds the live look for a camera (or for an imported .cube that replaces it). Parses or
         * reads the cached LUT, so call it off the main thread. Returns null if the LUT is unusable.
         */
        fun load(context: Context, look: LookManifest, customLutPath: String?): LivePreviewLook? = runCatching {
            val custom = customLutPath?.let { File(it) }?.takeIf { it.exists() }
            if (custom != null) {
                val lut = custom.inputStream().buffered().use { CubeLutParser.parseStream(it, custom.name) }
                LivePreviewLook("custom:${custom.absolutePath}:${custom.lastModified()}", lut, lutExpectsSrgb = true)
            } else {
                val cacheDir = File(context.cacheDir, "lut_bin_cache").apply { mkdirs() }
                val cacheKey = if (look.lutAssetPath.endsWith(".lut5", ignoreCase = true)) look.lutAssetPath else look.id
                val lut = CubeLutParser.parseOrLoadCached(cacheDir, cacheKey) { context.assets.open(look.lutAssetPath) }
                LivePreviewLook(
                    key = "look:${look.id}",
                    lut = lut,
                    lutExpectsSrgb = false,
                    contrast = look.contrast,
                    saturation = look.saturation,
                    shadowLift = look.shadowLift
                )
            }
        }.onFailure { Log.w("BromideLivePreview", "Could not load live look ${look.id}", it) }.getOrNull()
    }
}

/**
 * Puts a GPU pass between the camera and the viewfinder so the preview shows the selected film look.
 *
 * The camera renders into an input SurfaceTexture owned by this class; every frame is drawn, with
 * the camera's texture transform, into the TextureView's own SurfaceTexture at the same buffer size.
 * The viewfinder therefore keeps its existing buffer geometry and centre-crop transform. With no look
 * set the pass is a plain copy. All GL work happens on one dedicated thread.
 */
class LivePreviewRenderer {

    companion object {
        private const val TAG = "BromideLivePreview"
    }

    private val thread = HandlerThread("BromideLivePreview").apply { start() }
    private val handler = Handler(thread.looper)

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var windowSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var outputSurface: Surface? = null

    private var program = 0
    private var vao = 0
    private var cameraTex = 0
    private var lutTex = 0
    private var uploadedLutKey: String? = null
    private var inputTexture: SurfaceTexture? = null
    private var inputSurface: Surface? = null
    private val texMatrix = FloatArray(16)
    private val uniformCache = HashMap<String, Int>()

    @Volatile private var pendingLook: LivePreviewLook? = null
    @Volatile private var released = false

    /**
     * Starts rendering into [output] and hands the camera-facing input surface to [onInputReady]
     * (on the GL thread). [onError] is called instead if EGL or shader setup fails, so the caller can
     * fall back to letting the camera draw into [output] directly.
     */
    fun start(
        output: SurfaceTexture,
        onInputReady: (SurfaceTexture, Surface) -> Unit,
        onError: (Throwable) -> Unit
    ) {
        handler.post {
            if (released) return@post
            try {
                setUpGl(output)
                val st = SurfaceTexture(cameraTex)
                st.setOnFrameAvailableListener({ drawFrame() }, handler)
                inputTexture = st
                val surface = Surface(st)
                inputSurface = surface
                onInputReady(st, surface)
            } catch (t: Throwable) {
                Log.w(TAG, "Live preview GL setup failed; falling back to direct preview", t)
                tearDownGl()
                onError(t)
            }
        }
    }

    /** Sets the look to show, or null for an unmodified preview. Safe to call from any thread. */
    fun setLook(look: LivePreviewLook?) {
        pendingLook = look
    }

    /** Stops rendering and frees every GL and EGL resource. The instance cannot be restarted. */
    fun release() {
        released = true
        handler.post {
            tearDownGl()
            thread.quitSafely()
        }
    }

    private fun setUpGl(output: SurfaceTexture) {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(display != EGL14.EGL_NO_DISPLAY) { "eglGetDisplay failed" }
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize failed" }
        val attribs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        check(EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, count, 0) && count[0] > 0) {
            "No ES3 window EGL config"
        }
        val config = configs[0]!!
        eglContext = EGL14.eglCreateContext(
            display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0
        )
        check(eglContext != EGL14.EGL_NO_CONTEXT) { "eglCreateContext failed" }
        val surface = Surface(output)
        // Keep the 30/60 fps preview from voting the display down from its 120 Hz UI refresh rate
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                surface.setFrameRate(0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT, Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS)
            } else {
                surface.setFrameRate(0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
            }
        }
        outputSurface = surface
        windowSurface = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
        check(windowSurface != EGL14.EGL_NO_SURFACE) { "eglCreateWindowSurface failed" }
        check(EGL14.eglMakeCurrent(display, windowSurface, windowSurface, eglContext)) { "eglMakeCurrent failed" }

        program = linkProgram(LivePreviewShaders.LIVE_PREVIEW_VERT, LivePreviewShaders.LIVE_PREVIEW_FRAG)
        val ids = IntArray(1)
        GLES30.glGenVertexArrays(1, ids, 0)
        vao = ids[0]
        GLES30.glGenTextures(1, ids, 0)
        cameraTex = ids[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTex)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    }

    private fun drawFrame() {
        val st = inputTexture ?: return
        if (released || windowSurface == EGL14.EGL_NO_SURFACE) return
        try {
            st.updateTexImage()
            st.getTransformMatrix(texMatrix)
            val look = pendingLook
            if (look != null && look.key != uploadedLutKey) uploadLut(look)

            val size = IntArray(1)
            EGL14.eglQuerySurface(display, windowSurface, EGL14.EGL_WIDTH, size, 0)
            val w = size[0]
            EGL14.eglQuerySurface(display, windowSurface, EGL14.EGL_HEIGHT, size, 0)
            val h = size[0]
            GLES30.glViewport(0, 0, w, h)
            GLES30.glUseProgram(program)
            GLES30.glBindVertexArray(vao)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTex)
            GLES30.glUniform1i(uniform("uCamTex"), 0)
            GLES30.glUniformMatrix4fv(uniform("uTexMatrix"), 1, false, texMatrix, 0)
            if (look != null && lutTex != 0) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTex)
                GLES30.glUniform1i(uniform("uLut"), 1)
                GLES30.glUniform1i(uniform("uMode"), if (look.lutExpectsSrgb) 2 else 1)
                GLES30.glUniform1f(uniform("uLutSize"), look.lut.size.toFloat())
                GLES30.glUniform3f(uniform("uDomainMin"), look.lut.domainMin[0], look.lut.domainMin[1], look.lut.domainMin[2])
                GLES30.glUniform3f(uniform("uDomainMax"), look.lut.domainMax[0], look.lut.domainMax[1], look.lut.domainMax[2])
                GLES30.glUniform1f(uniform("uContrast"), look.contrast)
                GLES30.glUniform1f(uniform("uSaturation"), look.saturation)
                GLES30.glUniform1f(uniform("uShadowLift"), look.shadowLift)
            } else {
                GLES30.glUniform1i(uniform("uMode"), 0)
            }
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
            EGL14.eglSwapBuffers(display, windowSurface)
        } catch (t: Throwable) {
            Log.w(TAG, "Live preview frame failed", t)
        }
    }

    private fun uploadLut(look: LivePreviewLook) {
        val lut = look.lut
        val n = lut.size
        // Half floats with hardware trilinear filtering keep the per-pixel cost to one 3D fetch
        val buf = ByteBuffer.allocateDirect(n * n * n * 4 * 2).order(ByteOrder.nativeOrder())
        val shorts = buf.asShortBuffer()
        for (v in lut.rgbaFloats) shorts.put(Half.toHalf(v))
        buf.position(0)
        if (lutTex == 0) {
            val ids = IntArray(1)
            GLES30.glGenTextures(1, ids, 0)
            lutTex = ids[0]
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTex)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGBA16F, n, n, n, 0,
            GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, buf
        )
        uploadedLutKey = look.key
    }

    private fun uniform(name: String): Int =
        uniformCache.getOrPut(name) { GLES30.glGetUniformLocation(program, name) }

    private fun tearDownGl() {
        runCatching { inputTexture?.setOnFrameAvailableListener(null) }
        if (display != EGL14.EGL_NO_DISPLAY && eglContext != EGL14.EGL_NO_CONTEXT && windowSurface != EGL14.EGL_NO_SURFACE) {
            runCatching {
                EGL14.eglMakeCurrent(display, windowSurface, windowSurface, eglContext)
                if (program != 0) GLES30.glDeleteProgram(program)
                if (vao != 0) GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
                val textures = intArrayOf(cameraTex, lutTex).filter { it != 0 }.toIntArray()
                if (textures.isNotEmpty()) GLES30.glDeleteTextures(textures.size, textures, 0)
            }
        }
        program = 0
        vao = 0
        cameraTex = 0
        lutTex = 0
        uploadedLutKey = null
        uniformCache.clear()
        runCatching { inputSurface?.release() }
        runCatching { inputTexture?.release() }
        inputSurface = null
        inputTexture = null
        if (display != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (windowSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, windowSurface)
            if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, eglContext)
            EGL14.eglReleaseThread()
            // Never eglTerminate the shared default display: the still renderers use it too
        }
        runCatching { outputSurface?.release() }
        outputSurface = null
        windowSurface = EGL14.EGL_NO_SURFACE
        eglContext = EGL14.EGL_NO_CONTEXT
        display = EGL14.EGL_NO_DISPLAY
    }

    private fun linkProgram(vertSrc: String, fragSrc: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vertSrc)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragSrc)
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glLinkProgram(prog)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        val status = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(prog)
            GLES30.glDeleteProgram(prog)
            throw IllegalStateException("Live preview program link failed: $log")
        }
        return prog
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            throw IllegalStateException("Live preview shader compile failed: $log")
        }
        return shader
    }
}

internal object LivePreviewShaders {
    val LIVE_PREVIEW_VERT = """#version 300 es
precision highp float;
uniform mat4 uTexMatrix;
out vec2 vUv;
void main() {
    float x = float((gl_VertexID & 1) << 2) - 1.0;
    float y = float((gl_VertexID & 2) << 1) - 1.0;
    vec2 uv = vec2(x * 0.5 + 0.5, y * 0.5 + 0.5);
    vUv = (uTexMatrix * vec4(uv, 0.0, 1.0)).xy;
    gl_Position = vec4(x, y, 0.0, 1.0);
}
"""

    // Same tone path as the still finish pass, minus grain and optics: camera frames are display
    // sRGB, so they are linearised, shoulder-compressed like film and pushed through the look's LUT.
    val LIVE_PREVIEW_FRAG = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
precision mediump sampler3D;
in vec2 vUv;
out vec4 fragColor;
uniform samplerExternalOES uCamTex;
uniform sampler3D uLut;
uniform int uMode;          // 0 = passthrough, 1 = OpenFilm shaper LUT, 2 = sRGB-input .cube LUT
uniform float uLutSize;
uniform vec3 uDomainMin;
uniform vec3 uDomainMax;
uniform float uContrast;
uniform float uSaturation;
uniform float uShadowLift;

const float SHAPER_K = 24.0;
const float SHAPER_INV_LN_MAX = 0.19001614;

vec3 srgbToLinear(vec3 s) {
    vec3 c = clamp(s, 0.0, 1.0);
    return mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), greaterThan(c, vec3(0.04045)));
}

void main() {
    vec3 rgb = texture(uCamTex, vUv).rgb;
    if (uMode == 0) {
        fragColor = vec4(rgb, 1.0);
        return;
    }
    vec3 lutIn;
    if (uMode == 2) {
        lutIn = rgb;
    } else {
        vec3 lin = srgbToLinear(rgb);
        lutIn = log(1.0 + SHAPER_K * lin) * SHAPER_INV_LN_MAX;
    }
    lutIn = clamp((lutIn - uDomainMin) / max(uDomainMax - uDomainMin, vec3(1e-5)), 0.0, 1.0);
    // Map [0,1] onto texel centres so hardware trilinear filtering matches the exact LUT samples
    vec3 coord = (lutIn * (uLutSize - 1.0) + 0.5) / uLutSize;
    vec3 graded = texture(uLut, coord).rgb;
    graded = clamp((graded - 0.5) * uContrast + 0.5, 0.0, 1.0);
    float lum = dot(graded, vec3(0.2126, 0.7152, 0.0722));
    graded = clamp(mix(vec3(lum), graded, uSaturation), 0.0, 1.0);
    float lift = clamp(uShadowLift, 0.0, 0.45);
    graded = lift + graded * (1.0 - lift);
    fragColor = vec4(graded, 1.0);
}
"""
}
