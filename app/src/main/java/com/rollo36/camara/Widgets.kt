package com.rollo36.camara

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.OverScroller
import androidx.core.content.res.ResourcesCompat
import java.util.Random
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private fun Context.dp(v: Float) = v * resources.displayMetrics.density
fun Context.mono(bold: Boolean = false): Typeface =
    ResourcesCompat.getFont(this, if (bold) R.font.courier_prime_bold else R.font.courier_prime) ?: Typeface.MONOSPACE

/** Ruido en escala de grises usado como "cuero" de la cámara y como grano del visor. */
fun noiseBitmap(size: Int, seed: Long, alphaNoise: Boolean): Bitmap {
    val r = Random(seed)
    val px = IntArray(size * size) {
        val g = (r.nextGaussian() * 40 + 128).toInt().coerceIn(0, 255)
        if (alphaNoise) {
            val a = (abs(g - 128) * 2).coerceAtMost(255)
            if (g > 128) Color.argb(a, 255, 255, 255) else Color.argb(a, 0, 0, 0)
        } else Color.rgb(g, g, g)
    }
    return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
}

/**
 * Rueda de ajuste horizontal: marcas de regla, número encima, clic háptico en cada paso.
 */
class DialView(ctx: Context) : View(ctx) {
    var labels: List<String> = emptyList()
        set(v) { field = v; index = index.coerceIn(0, (v.size - 1).coerceAtLeast(0)); offset = index * step; invalidate() }
    var index = 0
        private set
    var onChange: ((Int) -> Unit)? = null
    var onTick: (() -> Unit)? = null

    private val step = ctx.dp(52f)
    private var offset = 0f
    private val scroller = OverScroller(ctx, DecelerateInterpolator())
    private var lastX = 0f
    private var velocityTracker: android.view.VelocityTracker? = null

    private val tickP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(196, 189, 176); strokeWidth = ctx.dp(1.2f) }
    private val textP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(226, 219, 205); textSize = ctx.dp(13f); textAlign = Paint.Align.CENTER; typeface = ctx.mono(true)
    }
    private val markP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(214, 64, 44); strokeWidth = ctx.dp(2.2f) }

    fun setIndex(i: Int, notify: Boolean = false) {
        index = i.coerceIn(0, (labels.size - 1).coerceAtLeast(0))
        scroller.forceFinished(true)
        offset = index * step
        invalidate()
        if (notify) onChange?.invoke(index)
    }

    override fun onDraw(c: Canvas) {
        if (labels.isEmpty()) return
        val cx = width / 2f
        val h = height.toFloat()
        val sub = step / 4f
        val first = ((offset - cx) / sub).toInt() - 1
        val last = ((offset + cx) / sub).toInt() + 1
        for (k in first..last) {
            val x = cx + k * sub - offset
            val major = k % 4 == 0
            val i = k / 4
            if (k < 0 || i >= labels.size) continue
            if (!major && i >= labels.size - 1) continue
            val fade = 1f - (abs(x - cx) / cx).coerceIn(0f, 1f)
            tickP.alpha = (fade * 255).toInt()
            val th = if (major) h * 0.32f else h * 0.16f
            c.drawLine(x, h - th, x, h, tickP)
            if (major) {
                textP.alpha = (fade * fade * 255).toInt()
                c.drawText(labels[i], x, h * 0.42f, textP)
            }
        }
        val tri = Path().apply { moveTo(cx - 10f, 0f); lineTo(cx + 10f, 0f); lineTo(cx, 14f); close() }
        markP.style = Paint.Style.FILL
        c.drawPath(tri, markP)
        c.drawLine(cx, h * 0.55f, cx, h, markP)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (velocityTracker == null) velocityTracker = android.view.VelocityTracker.obtain()
        velocityTracker!!.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { scroller.forceFinished(true); lastX = e.x; parent.requestDisallowInterceptTouchEvent(true) }
            MotionEvent.ACTION_MOVE -> { moveBy(lastX - e.x); lastX = e.x }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                velocityTracker!!.computeCurrentVelocity(1000)
                val vx = velocityTracker!!.xVelocity
                velocityTracker!!.recycle(); velocityTracker = null
                val max = ((labels.size - 1) * step).toInt()
                scroller.fling(offset.toInt(), 0, (-vx * 0.6f).toInt(), 0, 0, max, 0, 0)
                // ajusta el final a la marca más cercana
                val target = ((scroller.finalX / step).roundToInt() * step).toInt().coerceIn(0, max)
                scroller.forceFinished(true)
                val dist = target - offset.toInt()
                scroller.startScroll(offset.toInt(), 0, dist, 0, (180 + abs(dist) / 3).coerceAtMost(900))
                postInvalidateOnAnimation()
            }
        }
        return true
    }

    private fun moveBy(d: Float) {
        offset = (offset + d).coerceIn(0f, (labels.size - 1) * step)
        updateIndex()
        invalidate()
    }

    private fun updateIndex() {
        val i = (offset / step).roundToInt().coerceIn(0, labels.size - 1)
        if (i != index) {
            index = i
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            onTick?.invoke()
            onChange?.invoke(i)
        }
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            offset = scroller.currX.toFloat()
            updateIndex()
            postInvalidateOnAnimation()
        }
    }
}

/** Fotómetro de aguja, como el de una réflex de los 70. */
class MeterView(ctx: Context) : View(ctx) {
    private var target = 0f
    private var value = 0f
    var active = true
        set(v) { field = v; invalidate() }

    private val scaleP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(30, 26, 22); strokeWidth = ctx.dp(1.4f); style = Paint.Style.STROKE }
    private val txtP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(30, 26, 22); textSize = ctx.dp(9f); textAlign = Paint.Align.CENTER; typeface = ctx.mono(true) }
    private val needleP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(190, 40, 28); strokeWidth = ctx.dp(1.8f); strokeCap = Paint.Cap.ROUND }
    private val faceP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glassP = Paint(Paint.ANTI_ALIAS_FLAG)

    /** ev: desviación de la exposición en pasos (-2..+2) */
    fun setEv(ev: Float) { target = ev.coerceIn(-2.4f, 2.4f); postInvalidateOnAnimation() }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val r = RectF(0f, 0f, w, h)
        faceP.shader = LinearGradient(0f, 0f, 0f, h, Color.rgb(238, 228, 205), Color.rgb(214, 200, 170), Shader.TileMode.CLAMP)
        c.drawRoundRect(r, h * 0.18f, h * 0.18f, faceP)
        val cx = w / 2f; val cy = h * 1.55f; val rad = h * 1.25f
        val arc = RectF(cx - rad, cy - rad, cx + rad, cy + rad)
        c.drawArc(arc, -90f - 34f, 68f, false, scaleP)
        val marks = listOf(-2 to "-2", -1 to "-1", 0 to "0", 1 to "+1", 2 to "+2")
        for ((ev, label) in marks) {
            val a = Math.toRadians((-90 + ev * 15).toDouble())
            val x1 = cx + cos(a).toFloat() * rad; val y1 = cy + sin(a).toFloat() * rad
            val x2 = cx + cos(a).toFloat() * (rad - h * 0.14f); val y2 = cy + sin(a).toFloat() * (rad - h * 0.14f)
            scaleP.color = if (ev == 0) Color.rgb(190, 40, 28) else Color.rgb(30, 26, 22)
            c.drawLine(x1, y1, x2, y2, scaleP)
            val xt = cx + cos(a).toFloat() * (rad + h * 0.16f); val yt = cy + sin(a).toFloat() * (rad + h * 0.16f)
            c.drawText(label, xt, yt + txtP.textSize * 0.35f, txtP)
        }
        scaleP.color = Color.rgb(30, 26, 22)
        // amortiguación de la aguja
        value += (target - value) * 0.18f
        val shown = if (active) value else -2.6f
        val a = Math.toRadians((-90 + shown * 15).toDouble())
        c.drawLine(cx, cy, cx + cos(a).toFloat() * (rad + h * 0.05f), cy + sin(a).toFloat() * (rad + h * 0.05f), needleP)
        glassP.shader = LinearGradient(0f, 0f, 0f, h * 0.5f, Color.argb(70, 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        c.drawRoundRect(r, h * 0.18f, h * 0.18f, glassP)
        if (abs(target - value) > 0.01f) postInvalidateOnAnimation()
    }
}

/**
 * Capa encima del visor: grano animado, viñeta, marcas de encuadre tipo telémetro,
 * cuadro de enfoque y el "apagón" del espejo al disparar.
 */
class ViewfinderOverlay(ctx: Context) : View(ctx) {
    private val grain = noiseBitmap(256, 7, true)
    private val grainP = Paint().apply { shader = BitmapShader(grain, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT); isFilterBitmap = true }
    private val gm = Matrix()
    private val rnd = Random()
    private val vigP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lineP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(200, 240, 232, 214); style = Paint.Style.STROKE; strokeWidth = ctx.dp(1.3f) }
    private val focusP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 176, 58); style = Paint.Style.STROKE; strokeWidth = ctx.dp(1.6f) }
    private val blackP = Paint().apply { color = Color.BLACK }
    private var lastFrame = 0L
    private var grainAmt = 0.3f
    private var vignette = 0.3f
    private var blackoutUntil = 0L
    private var focusAt: Pair<Float, Float>? = null
    private var focusUntil = 0L
    private val scale = ctx.resources.displayMetrics.density
    private var peakBmp: Bitmap? = null
    private var peakRot = 0
    private var peakMirror = false
    private val peakP = Paint(Paint.FILTER_BITMAP_FLAG)
    private val peakM = Matrix()
    private val mfP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 176, 58); textSize = ctx.dp(12f); typeface = ctx.mono(true)
    }
    var manualFocus: String? = null
        set(v) { field = v; invalidate() }
    var cine = false
    var recording = false
    /** Cuadrícula de tercios grabada en la pantalla de enfoque. */
    var grid = false
        set(v) { field = v; invalidate() }
    /** Inclinación en grados (null = nivel apagado). */
    var level: Float? = null
    /** Segundos que faltan del disparador automático (0 = apagado). */
    var timer = 0
    private val gridP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(70, 240, 232, 214); strokeWidth = ctx.dp(0.8f) }
    private val levelP = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = ctx.dp(1.6f); strokeCap = Paint.Cap.ROUND }
    private val timerP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 50, 36) }
    private val timerT = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 255, 236, 220); textSize = ctx.dp(44f); typeface = ctx.mono(true); textAlign = Paint.Align.CENTER
    }
    private val recP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(230, 40, 30) }
    private val recT = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(240, 235, 225); textSize = ctx.dp(12f); typeface = ctx.mono(true) }

    fun setPeaking(b: Bitmap?, rotation: Int, mirror: Boolean) {
        peakBmp = b; peakRot = rotation; peakMirror = mirror
    }

    fun setLook(s: FilmStock) {
        grainAmt = s.grain; vignette = s.vignette
        vigP.shader = null
        invalidate()
    }

    fun blackout(ms: Long) { blackoutUntil = System.currentTimeMillis() + ms; invalidate() }
    fun focus(x: Float, y: Float) { focusAt = x to y; focusUntil = System.currentTimeMillis() + 1200; invalidate() }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { vigP.shader = null; eyeP.shader = null }

    private val eyeP = Paint()
    private val screenP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 235, 230, 218); style = Paint.Style.STROKE; strokeWidth = ctx.dp(1f) }
    private val splitP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(110, 0, 0, 0); strokeWidth = ctx.dp(1.2f) }
    private val prismP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = BitmapShader(prismTile(ctx), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }
    private val ringPath = Path().apply { fillType = Path.FillType.EVEN_ODD }

    /** Pantalla de enfoque de réflex: telémetro partido, anillo de microprismas y marco de medición. */
    private fun drawFocusingScreen(c: Canvas, w: Float, h: Float) {
        val cx = w / 2; val cy = h / 2
        val r = w * 0.075f
        val r2 = r * 1.75f
        // anillo de microprismas (brilla y "titila" si la imagen está desenfocada)
        ringPath.reset()
        ringPath.addCircle(cx, cy, r2, Path.Direction.CW)
        ringPath.addCircle(cx, cy, r, Path.Direction.CW)
        prismP.alpha = if (manualFocus != null) 55 else 28
        c.drawPath(ringPath, prismP)
        c.drawCircle(cx, cy, r2, screenP)
        // círculo partido: mitades con tono ligeramente distinto, como las dos cuñas del prisma
        splitP.style = Paint.Style.FILL
        splitP.color = Color.argb(28, 255, 240, 210)
        c.drawArc(cx - r, cy - r, cx + r, cy + r, 180f, 180f, true, splitP)
        splitP.color = Color.argb(28, 0, 10, 30)
        c.drawArc(cx - r, cy - r, cx + r, cy + r, 0f, 180f, true, splitP)
        splitP.style = Paint.Style.STROKE
        splitP.color = Color.argb(150, 20, 18, 16)
        c.drawLine(cx - r, cy, cx + r, cy, splitP)
        c.drawCircle(cx, cy, r, screenP)
        // círculo de medición ponderada al centro
        val rm = w * 0.3f
        screenP.alpha = 70
        c.drawCircle(cx, cy, rm, screenP)
        screenP.alpha = 150
        // pequeño marco del área cubierta (~95%), como en las réflex reales
        val m = w * 0.025f
        screenP.alpha = 60
        c.drawRoundRect(m, m, w - m, h - m, m, m, screenP)
        screenP.alpha = 150
    }

    private fun prismTile(ctx: Context): Bitmap {
        val n = (ctx.dp(1.6f)).toInt().coerceAtLeast(2)
        val b = Bitmap.createBitmap(n * 2, n * 2, Bitmap.Config.ARGB_8888)
        val cv = Canvas(b)
        val light = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 255, 255, 255) }
        val dark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 0, 0, 0) }
        // pirámides diminutas: una mitad clara y una oscura en cada celda
        for (i in 0..1) for (j in 0..1) {
            val x = i * n.toFloat(); val y = j * n.toFloat()
            val tri1 = Path().apply { moveTo(x, y); lineTo(x + n, y); lineTo(x, y + n); close() }
            val tri2 = Path().apply { moveTo(x + n, y); lineTo(x + n, y + n); lineTo(x, y + n); close() }
            cv.drawPath(tri1, if ((i + j) % 2 == 0) light else dark)
            cv.drawPath(tri2, if ((i + j) % 2 == 0) dark else light)
        }
        return b
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val now = System.currentTimeMillis()
        // el grano cambia a ~20 fps, como si "hirviera"
        if (now - lastFrame > 400) {
            lastFrame = now
            gm.setScale(scale * 0.9f, scale * 0.9f)
            gm.postTranslate(rnd.nextFloat() * 256, rnd.nextFloat() * 256)
            grainP.shader.setLocalMatrix(gm)
        }
        // un visor real no tiene grano: solo una textura esmerilada casi invisible
        grainP.alpha = 10
        c.drawRect(0f, 0f, w, h, grainP)

        if (vigP.shader == null) {
            vigP.shader = RadialGradient(
                w / 2, h / 2, (Math.hypot(w.toDouble(), h.toDouble()) / 2).toFloat(),
                intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.argb((vignette * 230).toInt(), 0, 0, 0)),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
            )
        }
        c.drawRect(0f, 0f, w, h, vigP)

        if (cine) {
            // visor de cámara de cine: cruz central y piloto rojo de grabación
            val cx = w / 2; val cy = h / 2; val k = w * 0.03f
            c.drawLine(cx - k, cy, cx + k, cy, screenP); c.drawLine(cx, cy - k, cx, cy + k, screenP)
            if (recording && (now / 500) % 2 == 0L) {
                c.drawCircle(w * 0.07f, w * 0.07f, w * 0.018f, recP)
                c.drawText("REC", w * 0.07f + w * 0.035f, w * 0.07f + recT.textSize * 0.36f, recT)
            }
        } else drawFocusingScreen(c, w, h)

        if (grid) {
            c.drawLine(w / 3, 0f, w / 3, h, gridP); c.drawLine(2 * w / 3, 0f, 2 * w / 3, h, gridP)
            c.drawLine(0f, h / 3, w, h / 3, gridP); c.drawLine(0f, 2 * h / 3, w, 2 * h / 3, gridP)
        }
        level?.let { a ->
            // dos marcas fijas a los lados y una línea que gira con el teléfono
            val ok = kotlin.math.abs(a) < 1f
            levelP.color = if (ok) Color.rgb(255, 176, 58) else Color.argb(170, 240, 232, 214)
            val cx = w / 2; val cy = h / 2; val L = w * 0.16f; val gap = w * 0.2f
            c.drawLine(cx - gap - L * 0.4f, cy, cx - gap, cy, levelP)
            c.drawLine(cx + gap, cy, cx + gap + L * 0.4f, cy, levelP)
            c.save(); c.rotate(a, cx, cy)  // el horizonte real gira al revés que el teléfono
            c.drawLine(cx - gap - L, cy, cx - gap - L * 0.5f, cy, levelP)
            c.drawLine(cx + gap + L * 0.5f, cy, cx + gap + L, cy, levelP)
            c.restore()
        }
        if (timer > 0) {
            // piloto rojo del disparador automático: parpadea más rápido al final
            val period = if (timer > 2) 500L else 125L
            if ((now / period) % 2 == 0L) {
                timerP.setShadowLayer(w * 0.03f, 0f, 0f, Color.argb(220, 255, 40, 20))
                c.drawCircle(w - w * 0.08f, w * 0.08f, w * 0.02f, timerP)
            }
            c.drawText(timer.toString(), w / 2, h * 0.3f, timerT)
        }

        focusAt?.let { (fx, fy) ->
            if (now < focusUntil) {
                val s = w * 0.08f
                c.drawRect(fx - s, fy - s, fx + s, fy + s, focusP)
            } else focusAt = null
        }

        peakBmp?.let { pb ->
            // gira el cuadro del analizador y lo ajusta como FILL_CENTER del visor
            val rotated = peakRot % 180 != 0
            val bw = if (rotated) pb.height.toFloat() else pb.width.toFloat()
            val bh = if (rotated) pb.width.toFloat() else pb.height.toFloat()
            val k = maxOf(w / bw, h / bh)
            peakM.reset()
            peakM.postTranslate(-pb.width / 2f, -pb.height / 2f)
            peakM.postRotate(peakRot.toFloat())
            if (peakMirror) peakM.postScale(-1f, 1f)
            peakM.postScale(k, k)
            peakM.postTranslate(w / 2f, h / 2f)
            peakP.alpha = 220
            c.drawBitmap(pb, peakM, peakP)
        }
        // sombra del ocular: el borde de la imagen se oscurece como al mirar por un prisma
        if (eyeP.shader == null) {
            eyeP.shader = RadialGradient(
                w / 2, h / 2, (Math.hypot(w.toDouble(), h.toDouble()) / 2).toFloat(),
                intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.argb(120, 0, 0, 0), Color.argb(235, 0, 0, 0)),
                floatArrayOf(0f, 0.62f, 0.86f, 1f), Shader.TileMode.CLAMP
            )
        }
        c.drawRect(0f, 0f, w, h, eyeP)

        if (now < blackoutUntil) c.drawRect(0f, 0f, w, h, blackP)
        postInvalidateOnAnimation()
    }
}

/** Una lata de carrete dibujada, para el selector. */
class CanisterView(ctx: Context, val stock: FilmStock) : View(ctx) {
    var selectedState = false
        set(v) { field = v; invalidate() }
    private val body = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cap = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = ctx.mono(true) }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = ctx.dp(2f); color = Color.rgb(255, 176, 58) }
    private val d = ctx.dp(1f)

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val lift = if (selectedState) 0f else d * 6
        val bw = w * 0.74f; val left = (w - bw) / 2
        val top = d * 8 + lift; val bottom = h - d * 16 + lift
        cap.shader = LinearGradient(left, 0f, left + bw, 0f,
            intArrayOf(Color.rgb(70, 66, 60), Color.rgb(196, 190, 180), Color.rgb(60, 56, 52)), floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
        // tapa superior con el eje
        c.drawRoundRect(RectF(w / 2 - d * 5, top - d * 6, w / 2 + d * 5, top + d * 2), d * 2, d * 2, cap)
        c.drawRoundRect(RectF(left - d, top, left + bw + d, top + d * 7), d * 3, d * 3, cap)
        c.drawRoundRect(RectF(left - d, bottom - d * 7, left + bw + d, bottom), d * 3, d * 3, cap)
        body.shader = LinearGradient(left, 0f, left + bw, 0f,
            intArrayOf(shade(stock.canister, 0.6f), stock.canister, shade(stock.canister, 1.15f), shade(stock.canister, 0.55f)),
            floatArrayOf(0f, 0.3f, 0.45f, 1f), Shader.TileMode.CLAMP)
        val br = RectF(left, top + d * 6, left + bw, bottom - d * 6)
        c.drawRect(br, body)
        txt.color = stock.label
        // el nombre corre a lo largo de la lata y se achica si no cabe
        txt.textSize = d * 8.5f
        val room = br.height() - d * 8
        val tw = txt.measureText(stock.name)
        if (tw > room) txt.textSize *= room / tw
        c.save(); c.rotate(-90f, w / 2, br.centerY())
        c.drawText(stock.name, w / 2, br.centerY() + txt.textSize * 0.35f, txt)
        c.restore()
        txt.textSize = d * 9f
        txt.color = Color.rgb(230, 222, 205)
        c.drawText(stock.iso.toString(), w / 2, h - d * 2f, txt)
        if (selectedState) c.drawRoundRect(RectF(left - d * 4, top - d * 8, left + bw + d * 4, bottom + d * 2), d * 5, d * 5, ring)
    }

    private fun shade(col: Int, f: Float) = Color.rgb(
        (Color.red(col) * f).toInt().coerceIn(0, 255), (Color.green(col) * f).toInt().coerceIn(0, 255), (Color.blue(col) * f).toInt().coerceIn(0, 255)
    )
}


/**
 * Franja de datos bajo la imagen, como los LEDs verdes del visor de una réflex:
 * velocidad, diafragma, escala de exposición, ISO y fotos restantes.
 */
class LedBarView(ctx: Context) : View(ctx) {
    var shutter = "125"; var aperture = "1.8"; var iso = "400"
    var manual = false; var mf: String? = null; var frames = 36; var flash = false
    var cineText: String? = null
    /** Indicadores extra a la izquierda del contador: 10s (temporizador), ME1/ME2 (múltiple). */
    var extra: String? = null
    private var ev = 0f
    private var shownEv = 0f
    private val green = Color.rgb(120, 255, 106)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = ctx.mono(true); textSize = ctx.dp(12.5f); color = green
        setShadowLayer(ctx.dp(4f), 0f, 0f, Color.argb(200, 70, 255, 60))
    }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = ctx.mono(true); textSize = ctx.dp(9f); color = green
        setShadowLayer(ctx.dp(3f), 0f, 0f, Color.argb(200, 70, 255, 60))
    }
    private val dim = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(70, 120, 255, 106); strokeWidth = ctx.dp(1.4f) }
    private val lit = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = green; style = Paint.Style.FILL
        setShadowLayer(ctx.dp(4f), 0f, 0f, Color.argb(220, 70, 255, 60))
    }
    private val amber = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = ctx.mono(true); textSize = ctx.dp(13f); color = Color.rgb(255, 176, 58)
        setShadowLayer(ctx.dp(4f), 0f, 0f, Color.argb(200, 255, 140, 30))
    }
    private val d = ctx.dp(1f)

    init { setLayerType(LAYER_TYPE_SOFTWARE, null) }  // para el brillo de los LEDs

    fun setEv(v: Float) { ev = v.coerceIn(-2.4f, 2.4f); postInvalidateOnAnimation() }
    fun refresh() = invalidate()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val base = h * 0.66f
        var x = d * 8
        c.drawText(shutter, x, base, txt); x += txt.measureText(shutter) + d * 10
        val ap = "F$aperture"
        c.drawText(ap, x, base, txt); x += txt.measureText(ap) + d * 12

        // escala de exposición  − · · ▪ · · +
        val scaleW = (w * 0.26f).coerceAtMost(d * 112)
        val sx = x; val mid = h * 0.42f
        c.drawText("−", sx, base, small)
        c.drawText("+", sx + scaleW - small.measureText("+"), base, small)
        val left = sx + d * 9; val right = sx + scaleW - d * 9
        for (k in -4..4) {
            val tx = left + (right - left) * (k + 4) / 8f
            val th = if (k % 2 == 0) h * 0.22f else h * 0.12f
            c.drawLine(tx, mid - th / 2 + d * 2, tx, mid + th / 2 + d * 2, dim)
        }
        shownEv += (ev - shownEv) * 0.25f
        val mx = left + (right - left) * ((shownEv / 2.4f).coerceIn(-1f, 1f) + 1f) / 2f
        val tri = Path().apply { moveTo(mx - d * 4, h * 0.8f); lineTo(mx + d * 4, h * 0.8f); lineTo(mx, h * 0.62f); close() }
        c.drawPath(tri, lit)
        x = sx + scaleW + d * 12

        c.drawText(iso, x, base, txt); x += txt.measureText(iso) + d * 3
        c.drawText("ISO", x, base - d * 5, small); x += small.measureText("ISO") + d * 10
        mf?.let { c.drawText("MF", x, base - d * 5, small) }

        // a la derecha: rayo de flash (ámbar) y fotos restantes, como el contador del visor
        val fr = cineText ?: frames.coerceAtLeast(0).toString()
        val fw = txt.measureText(fr)
        c.drawText(fr, w - fw - d * 8, base, txt)
        var rx = w - fw - d * 8 - d * 8
        if (flash) { rx -= amber.measureText("ϟ"); c.drawText("ϟ", rx, base, amber); rx -= d * 6 }
        if (manual) { rx -= txt.measureText("M"); c.drawText("M", rx, base, txt); rx -= d * 6 }
        extra?.let { e -> rx -= amber.measureText(e); c.drawText(e, rx, base, amber) }
        if (abs(ev - shownEv) > 0.01f) postInvalidateOnAnimation()
    }
}
