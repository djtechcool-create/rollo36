package com.rollo36.camara

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import androidx.camera.core.CameraEffect
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.Random
import java.util.concurrent.Executor
import kotlin.math.sin

/** Formatos de cine: proporción del cuadro y "carácter" del soporte. */
enum class CineFormat(
    val label: String,
    val aspect: Float,
    val grain: Float,       // multiplica el grano del carrete
    val grainSize: Float,
    val weave: Float,       // vaivén de la película en la ventanilla (px a 1080)
    val flicker: Float,     // parpadeo de exposición
    val dust: Float,        // polvo y rayas
    val gate: Float,        // redondeo de las esquinas de la ventanilla
    val fps: Int,
) {
    SUPER8("SUPER 8", 4f / 3f, 1.35f, 2f, 3.2f, 1f, 1f, 0.09f, 18),
    MM16("16MM", 1.37f, 1.05f, 1.6f, 1.8f, 0.6f, 0.6f, 0.05f, 24),
    MM35("35MM", 1.85f, 0.7f, 1.3f, 0.7f, 0.25f, 0.25f, 0.015f, 24),
    ANAMORFICO("35MM ANAMÓRFICO", 2.39f, 0.7f, 1.3f, 0.7f, 0.25f, 0.25f, 0.015f, 24),
    MM70("70MM", 2.2f, 0.4f, 1f, 0.25f, 0.08f, 0.08f, 0.008f, 24),
}

/** Efecto de CameraX que aplica el carrete y el formato al visor y al video. */
class CineEffect(processor: CineProcessor) :
    CameraEffect(PREVIEW or VIDEO_CAPTURE, processor.executor, processor, { it.printStackTrace() })

/**
 * Procesa los cuadros de la cámara con OpenGL: recibe la imagen en una textura externa y la
 * dibuja, con el revelado de película, en cada salida (visor y grabación).
 */
class CineProcessor : SurfaceProcessor {
    @Volatile var stock: FilmStock = FilmStock.ALL[0]
    @Volatile var format: CineFormat = CineFormat.MM16

    private val thread = HandlerThread("cine-gl").apply { start() }
    private val handler = Handler(thread.looper)
    val executor = Executor { handler.post(it) }

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var config: EGLConfig? = null
    private var pbuffer: EGLSurface = EGL14.EGL_NO_SURFACE
    private var program = 0
    private var texId = 0
    private var surfaceTexture: SurfaceTexture? = null
    private val outputs = LinkedHashMap<SurfaceOutput, EGLSurface>()
    private val texMatrix = FloatArray(16)
    private val outMatrix = FloatArray(16)
    private val rnd = Random()
    private var frame = 0L
    private var scratchX = -1f
    private var scratchLife = 0
    private var released = false

    private val quad: FloatBuffer = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f, -1f, 0f, 0f, 1f, -1f, 1f, 0f, -1f, 1f, 0f, 1f, 1f, 1f, 1f, 1f)); position(0)
    }

    // ------------------------------------------------------------------ CameraX

    override fun onInputSurface(request: SurfaceRequest) {
        if (released) { request.willNotProvideSurface(); return }
        initGl()
        val st = SurfaceTexture(texId)
        st.setDefaultBufferSize(request.resolution.width, request.resolution.height)
        val surface = Surface(st)
        surfaceTexture = st
        st.setOnFrameAvailableListener({ drawFrame(it) }, handler)
        request.provideSurface(surface, executor) {
            st.setOnFrameAvailableListener(null)
            st.release()
            surface.release()
            if (surfaceTexture === st) surfaceTexture = null
        }
    }

    override fun onOutputSurface(out: SurfaceOutput) {
        if (released) { out.close(); return }
        initGl()
        val surface = out.getSurface(executor) {
            outputs.remove(out)?.let { EGL14.eglDestroySurface(display, it) }
            out.close()
        }
        val egl = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
        outputs[out] = egl
    }

    fun release() {
        executor.execute {
            released = true
            outputs.forEach { (o, s) -> EGL14.eglDestroySurface(display, s); o.close() }
            outputs.clear()
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                EGL14.eglDestroySurface(display, pbuffer)
                EGL14.eglDestroyContext(display, context)
                EGL14.eglTerminate(display)
            }
            thread.quitSafely()
        }
    }

    // ------------------------------------------------------------------ OpenGL

    private fun initGl() {
        if (display != EGL14.EGL_NO_DISPLAY) return
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2)
        EGL14.eglInitialize(display, v, 0, v, 1)
        val attrs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGLExt.EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        EGL14.eglChooseConfig(display, attrs, 0, configs, 0, 1, n, 0)
        config = configs[0]
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        pbuffer = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)

        program = link(VERT, FRAG)
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        texId = t[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    private fun drawFrame(st: SurfaceTexture) {
        if (released || outputs.isEmpty()) {
            if (!released) { EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context); st.updateTexImage() }
            return
        }
        EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)
        st.updateTexImage()
        st.getTransformMatrix(texMatrix)
        frame++

        // valores que cambian por cuadro: vaivén, parpadeo, rayas
        val f = format
        val s = stock
        val t = frame / 24f
        val weaveX = (sin(t * 7.1f) * 0.6f + (rnd.nextFloat() - 0.5f) * 0.8f) * f.weave
        val weaveY = (sin(t * 5.3f + 1f) * 0.6f + (rnd.nextFloat() - 0.5f) * 0.8f) * f.weave
        val flicker = 1f + (rnd.nextFloat() - 0.5f) * 0.07f * f.flicker
        if (scratchLife > 0) {
            scratchLife--; scratchX += (rnd.nextFloat() - 0.5f) * 0.002f
        } else {
            scratchX = -1f
            if (rnd.nextFloat() < 0.012f * f.dust * s.damage) { scratchX = 0.1f + rnd.nextFloat() * 0.8f; scratchLife = 6 + rnd.nextInt(30) }
        }

        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        val pos = GLES20.glGetAttribLocation(program, "aPos")
        val uv = GLES20.glGetAttribLocation(program, "aUv")
        quad.position(0)
        GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(pos)
        quad.position(2)
        GLES20.glVertexAttribPointer(uv, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(uv)

        val wr = 1f + s.temp * 0.12f + s.tint * 0.04f
        val wg = 1f - s.tint * 0.08f
        val wb = 1f - s.temp * 0.12f + s.tint * 0.04f
        u3("uWb", wr, wg, wb)
        u1("uSat", s.saturation)
        u1("uA", (1f + s.contrast * 1.5f).coerceAtLeast(0.35f))
        u1("uFade", s.fade); u1("uWhite", s.whitePoint)
        u3("uGamma", s.gamma[0], s.gamma[1], s.gamma[2])
        val sa = s.shadowAmt * 0.6f; val ha = s.highAmt * 0.6f
        u3("uSh", (s.shadowTint[0] - .5f) * sa, (s.shadowTint[1] - .5f) * sa, (s.shadowTint[2] - .5f) * sa)
        u3("uHi", (s.highTint[0] - .5f) * ha, (s.highTint[1] - .5f) * ha, (s.highTint[2] - .5f) * ha)
        u1("uBw", if (s.bw) 1f else 0f)
        u3("uMix", s.bwMix[0], s.bwMix[1], s.bwMix[2])
        u1("uVig", s.vignette * 0.6f)
        u1("uGrain", (s.grain * f.grain).coerceAtMost(1.2f) * 0.045f)
        u1("uHal", s.halation)
        u1("uAspect", f.aspect); u1("uGate", f.gate)
        u1("uFlicker", flicker); u1("uDust", f.dust * s.damage)
        u1("uScratch", scratchX)
        u1("uSeed", (frame % 997).toFloat())

        for ((out, egl) in outputs) {
            val size = out.size
            EGL14.eglMakeCurrent(display, egl, egl, context)
            out.updateTransformMatrix(outMatrix, texMatrix)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uTexM"), 1, false, outMatrix, 0)
            val scale = size.width.coerceAtMost(size.height) / 1080f
            u2("uSize", size.width.toFloat(), size.height.toFloat())
            u2("uWeave", weaveX * scale / size.width, weaveY * scale / size.height)
            u1("uGrainPx", (f.grainSize * s.grainSize * scale.coerceAtLeast(0.5f)).coerceAtLeast(1.5f))
            GLES20.glViewport(0, 0, size.width, size.height)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            EGLExt.eglPresentationTimeANDROID(display, egl, st.timestamp)
            EGL14.eglSwapBuffers(display, egl)
        }
    }

    private fun loc(n: String) = GLES20.glGetUniformLocation(program, n)
    private fun u1(n: String, a: Float) = GLES20.glUniform1f(loc(n), a)
    private fun u2(n: String, a: Float, b: Float) = GLES20.glUniform2f(loc(n), a, b)
    private fun u3(n: String, a: Float, b: Float, c: Float) = GLES20.glUniform3f(loc(n), a, b, c)

    private fun link(vs: String, fs: String): Int {
        fun compile(type: Int, src: String): Int {
            val sh = GLES20.glCreateShader(type)
            GLES20.glShaderSource(sh, src)
            GLES20.glCompileShader(sh)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(sh, GLES20.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) throw RuntimeException("shader: " + GLES20.glGetShaderInfoLog(sh))
            return sh
        }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, compile(GLES20.GL_VERTEX_SHADER, vs))
        GLES20.glAttachShader(p, compile(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glLinkProgram(p)
        return p
    }

    companion object {
        private const val VERT = """
attribute vec2 aPos;
attribute vec2 aUv;
varying vec2 vUv;
void main() { vUv = aUv; gl_Position = vec4(aPos, 0.0, 1.0); }
"""

        private const val FRAG = """
#extension GL_OES_EGL_image_external : require
precision highp float;
varying vec2 vUv;
uniform samplerExternalOES uTex;
uniform mat4 uTexM;
uniform vec2 uSize, uWeave;
uniform vec3 uWb, uGamma, uSh, uHi, uMix;
uniform float uSat, uA, uFade, uWhite, uBw, uVig, uGrain, uGrainPx, uHal;
uniform float uAspect, uGate, uFlicker, uDust, uScratch, uSeed;

// hash sin seno: en las GPU de los móviles sin() con números grandes pinta rayas
float hash(vec2 p) { vec3 p3 = fract(vec3(p.xyx) * 0.1031 + uSeed * 0.0619); p3 += dot(p3, p3.yzx + 33.33); return fract((p3.x + p3.y) * p3.z); }
vec3 tex(vec2 uv) { return texture2D(uTex, (uTexM * vec4(uv, 0.0, 1.0)).xy).rgb; }
float curve(float x) { x = clamp(x, 0.0, 1.0); float a = pow(x, uA); float y = a / (a + pow(1.0 - x, uA)); y = 1.0 - pow(1.0 - y, 1.08); return uFade + y * (uWhite - uFade); }

void main() {
    // el eje largo de la salida es el eje horizontal de la película
    bool portrait = uSize.y > uSize.x;
    vec2 fc = portrait ? vec2(vUv.y, vUv.x) : vUv;
    float L = max(uSize.x, uSize.y), S = min(uSize.x, uSize.y);
    float R = L / S;
    vec2 hf = uAspect >= R ? vec2(0.5, 0.5 * R / uAspect) : vec2(0.5 * uAspect / R, 0.5);
    vec2 d = abs(fc - 0.5);
    // ventanilla con esquinas redondeadas (en píxeles)
    vec2 dpx = (d - hf) * vec2(L, S);
    float rad = uGate * S;
    vec2 q = dpx + rad;
    float sdf = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - rad;
    if (sdf > 0.0) { gl_FragColor = vec4(0.015, 0.012, 0.01, 1.0); return; }

    // un pelín de zoom para que el vaivén nunca muestre el borde del sensor (la "línea blanca")
    vec2 uv = 0.5 + (vUv - 0.5) * 0.97 + uWeave;
    vec3 c = tex(uv) * uWb;
    if (uBw > 0.5) { float l = dot(c, uMix); c = vec3(l); }
    else { float l = dot(c, vec3(0.299, 0.587, 0.114)); c = mix(vec3(l), c, uSat); }
    c = vec3(pow(curve(c.r), uGamma.r), pow(curve(c.g), uGamma.g), pow(curve(c.b), uGamma.b));
    float l2 = dot(c, vec3(0.299, 0.587, 0.114));
    c += uSh * (1.0 - l2) * (1.0 - l2) + uHi * l2 * l2;

    if (uHal > 0.0) {
        vec2 o = 7.0 / uSize;
        float h = 0.0;
        h += smoothstep(0.72, 1.0, dot(tex(uv + vec2(o.x, 0.0)), vec3(0.333)));
        h += smoothstep(0.72, 1.0, dot(tex(uv - vec2(o.x, 0.0)), vec3(0.333)));
        h += smoothstep(0.72, 1.0, dot(tex(uv + vec2(0.0, o.y)), vec3(0.333)));
        h += smoothstep(0.72, 1.0, dot(tex(uv - vec2(0.0, o.y)), vec3(0.333)));
        h *= 0.25 * uHal;
        c += (1.0 - c) * h * vec3(0.6, 0.14, 0.04);
    }

    // viñeta relativa al cuadro
    vec2 vv = d / hf * 0.72;
    float t = clamp((dot(vv, vv) - 0.25) / 0.75, 0.0, 1.0);
    c *= 1.0 - uVig * t * t;
    // borde de la ventanilla un poco quemado
    c *= 0.75 + 0.25 * clamp(-sdf / (S * 0.012), 0.0, 1.0);
    c *= uFlicker;

    // grano
    vec2 g = floor(gl_FragCoord.xy / uGrainPx);
    float n = (hash(g) + hash(g + 17.3) + hash(g + 41.9) - 1.5) * 1.6;
    float l3 = clamp(dot(c, vec3(0.299, 0.587, 0.114)), 0.0, 1.0);
    c += n * uGrain * (0.3 + 2.8 * l3 * (1.0 - l3));

    // polvo y rayas
    if (uDust > 0.0) {
        vec2 cell = floor(fc * vec2(R, 1.0) * 90.0);
        float p = hash(cell + 3.1);
        if (p > 1.0 - 0.0016 * uDust) {
            vec2 f = fract(fc * vec2(R, 1.0) * 90.0) - 0.5;
            float k = 1.0 - smoothstep(0.05, 0.25, length(f));
            c = mix(c, vec3(p > 1.0 - 0.0008 * uDust ? 0.95 : 0.02), k * 0.85);
        }
        if (uScratch >= 0.0) {
            float sx = abs(fc.x - (0.5 - hf.x + uScratch * 2.0 * hf.x)) * L;
            c = mix(c, vec3(0.92, 0.9, 0.85), (1.0 - smoothstep(0.2, 1.4, sx)) * 0.55);
        }
    }
    gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);
}
"""
    }
}
