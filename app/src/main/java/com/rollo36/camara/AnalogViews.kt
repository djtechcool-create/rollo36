package com.rollo36.camara

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private fun Context.px(v: Float) = v * resources.displayMetrics.density

/**
 * Palanca de avance a lo ancho de la pantalla: se arrastra la palanca deslizando el pulgar
 * en horizontal por cualquier parte de la franja (no hace falta acertar a la palanca).
 * También avanza sola con el botón de subir volumen. Si la película ya está avanzada, está trabada.
 */
class LeverView(ctx: Context) : View(ctx) {
    var locked = false
        set(v) { field = v; invalidate() }
    var onStep: (() -> Unit)? = null
    var onWound: (() -> Unit)? = null
    var onLockedTry: (() -> Unit)? = null

    private var p = 0f              // 0 reposo .. 1 tope
    private var lastStep = 0
    private var dragging = false
    private var downX = 0f
    private var startP = 0f
    private var anim: ValueAnimator? = null
    private var vt: android.view.VelocityTracker? = null
    private var phase = 0f
    private val d = ctx.px(1f)

    private val plate = Paint(Paint.ANTI_ALIAS_FLAG)
    private val slot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(14, 12, 10) }
    private val teeth = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(70, 64, 56); strokeWidth = ctx.px(1.2f) }
    private val arm = Paint(Paint.ANTI_ALIAS_FLAG)
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG)
    private val chrome = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = ctx.px(11f); typeface = ctx.mono(true); textAlign = Paint.Align.CENTER
    }
    private val amber = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 176, 58); style = Paint.Style.STROKE; strokeWidth = ctx.px(2.2f); strokeCap = Paint.Cap.ROUND }

    private var plateH = 0f
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 176, 58) }

    private fun travel() = width * 0.5f

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                anim?.cancel()
                dragging = true
                downX = e.x; startP = p
                vt?.recycle(); vt = android.view.VelocityTracker.obtain().also { it.addMovement(e) }
                parent.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> if (dragging) {
                vt?.addMovement(e)
                val dist = kotlin.math.abs(e.x - downX)
                p = (startP + dist / travel()).coerceIn(0f, if (locked) 0.05f else 1f)
                val step = (p * 10).toInt()
                if (step != lastStep && !locked) { if (step > lastStep) onStep?.invoke(); lastStep = step }
                if (!locked && p >= 0.85f) finish()
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!dragging) return true
                dragging = false
                vt?.addMovement(e); vt?.computeCurrentVelocity(1000)
                val speed = kotlin.math.abs(vt?.xVelocity ?: 0f)
                vt?.recycle(); vt = null
                when {
                    locked -> { if (e.actionMasked == MotionEvent.ACTION_UP) onLockedTry?.invoke(); springBack() }
                    e.actionMasked == MotionEvent.ACTION_UP && p > 0.12f && speed > context.px(450f) -> finish()
                    else -> springBack()
                }
            }
        }
        return true
    }

    /** Avance completo sin tocar la pantalla (botón de subir volumen). */
    fun autoWind() {
        if (locked) { onLockedTry?.invoke(); return }
        if (anim?.isRunning == true) return
        p = 0f; finish(220)
    }

    private fun finish(ms: Long = -1) {
        dragging = false
        anim?.cancel()
        anim = ValueAnimator.ofFloat(p, 1f).apply {
            duration = if (ms > 0) ms else ((1f - p) * 180).toLong().coerceAtLeast(30)
            addUpdateListener {
                p = it.animatedValue as Float
                val step = (p * 10).toInt(); if (step > lastStep) { onStep?.invoke(); lastStep = step }
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (p >= 0.99f) { onWound?.invoke(); springBack() }
                }
            })
            start()
        }
    }

    private fun springBack() {
        lastStep = 0
        anim?.cancel()
        anim = ValueAnimator.ofFloat(p, 0f).apply {
            duration = 280
            interpolator = OvershootInterpolator(1.4f)
            addUpdateListener { p = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val r = h * 0.22f
        // placa superior de la cámara
        if (plate.shader == null || plateH != h) {
            plateH = h
            plate.shader = LinearGradient(0f, 0f, 0f, h, intArrayOf(Color.rgb(58, 54, 48), Color.rgb(32, 29, 26), Color.rgb(22, 20, 18)), null, Shader.TileMode.CLAMP)
        }
        c.drawRoundRect(RectF(d * 4, d * 4, w - d * 4, h - d * 4), d * 12, d * 12, plate)
        // ranura con dientes de trinquete
        val sx0 = h * 0.55f; val sx1 = w - h * 0.55f
        val sy = h * 0.5f
        c.drawRoundRect(RectF(sx0 - r * 0.3f, sy - r * 0.45f, sx1 + r * 0.3f, sy + r * 0.45f), r, r, slot)
        var x = sx0
        while (x < sx1) { c.drawLine(x, sy - r * 0.3f, x, sy + r * 0.3f, teeth); x += d * 7 }
        // texto
        label.color = if (locked) Color.rgb(140, 132, 118) else Color.rgb(233, 223, 201)
        val txt = if (locked) "LISTA · DISPARA" else "DESLIZA PARA AVANZAR"
        c.drawText(txt, w / 2, h - d * 9, label)
        // flechas que invitan a deslizar
        if (!locked && !dragging && p < 0.01f) {
            phase = (phase + 0.02f) % 1f
            for (i in 0 until 3) {
                val a = ((phase + i / 3f) % 1f)
                amber.alpha = (255 * kotlin.math.sin(a * Math.PI).toFloat()).toInt().coerceIn(0, 255)
                val ax = sx0 + (sx1 - sx0) * (0.35f + a * 0.4f)
                c.drawLine(ax - d * 5, sy - d * 6 - h * 0.2f, ax, sy - h * 0.2f, amber)
                c.drawLine(ax - d * 5, sy + d * 6 - h * 0.2f, ax, sy - h * 0.2f, amber)
            }
            postInvalidateDelayed(33)
        }
        // brazo cromado desde el eje (izquierda) hasta el mango que se desliza
        val hx = sx0 + (sx1 - sx0) * p
        val pivX = sx0 - r * 0.2f
        arm.shader = LinearGradient(0f, sy - d * 6, 0f, sy + d * 6,
            intArrayOf(Color.rgb(236, 232, 222), Color.rgb(150, 144, 134), Color.rgb(80, 76, 70)), null, Shader.TileMode.CLAMP)
        c.drawRoundRect(RectF(pivX, sy - d * 5, hx, sy + d * 5), d * 5, d * 5, arm)
        chrome.shader = RadialGradient(pivX - d * 3, sy - d * 3, r * 1.4f, Color.rgb(240, 236, 228), Color.rgb(90, 86, 80), Shader.TileMode.CLAMP)
        c.drawCircle(pivX, sy, r * 0.9f, chrome)
        // mango negro moleteado
        knob.shader = RadialGradient(hx - d * 3, sy - d * 4, r * 1.6f, Color.rgb(78, 72, 64), Color.rgb(12, 10, 9), Shader.TileMode.CLAMP)
        c.drawRoundRect(RectF(hx - r * 0.9f, sy - r * 1.25f, hx + r * 0.9f, sy + r * 1.25f), r * 0.5f, r * 0.5f, knob)
        teeth.color = Color.rgb(95, 88, 78)
        var k = -r * 0.6f
        while (k <= r * 0.6f) { c.drawLine(hx + k, sy - r, hx + k, sy + r, teeth); k += d * 4 }
        teeth.color = Color.rgb(70, 64, 56)
        if (!locked) {
            c.drawCircle(hx, sy - r * 1.6f, d * 3f, dot)
        }
    }
}

/**
 * Animación para cargar el rollo: elegir largo, abrir la tapa, meter el carrete,
 * llevar la punta al carrete receptor, cerrar y avanzar hasta el 1.
 */
class LoadingView(ctx: Context, var stock: FilmStock, private val sound: AnalogSound) : FrameLayout(ctx) {
    var onLoaded: ((Int) -> Unit)? = null
    var onCancel: (() -> Unit)? = null

    private var step = 0
    private var total = 36
    private var door = 1f          // 1 = cerrada, 0 = abierta
    private var canDrop = 0f       // 0 arriba, 1 en su sitio
    private var leader = 0f        // 0..1 hasta el receptor
    private var winds = 0
    private val d = ctx.px(1f)

    private val art = object : View(ctx) {
        override fun onDraw(c: Canvas) = drawArt(c, width.toFloat(), height.toFloat())
    }
    private val hint = TextView(ctx).apply {
        setTextColor(Color.rgb(233, 223, 201)); textSize = 16f; typeface = ctx.mono(true); gravity = Gravity.CENTER
        setPadding((24 * d).toInt(), 0, (24 * d).toInt(), 0)
    }
    private val title = TextView(ctx).apply {
        setTextColor(Color.rgb(255, 176, 58)); textSize = 13f; typeface = ctx.mono(true); gravity = Gravity.CENTER
        letterSpacing = 0.2f
    }
    private val lever = LeverView(ctx)
    private val cancel = TextView(ctx).apply {
        text = "✕"; textSize = 22f; setTextColor(Color.rgb(160, 150, 136)); gravity = Gravity.CENTER
        setOnClickListener { onCancel?.invoke() }
    }

    private val body = Paint(Paint.ANTI_ALIAS_FLAG)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = ctx.mono(true); textAlign = Paint.Align.CENTER }
    private val leather = noiseBitmap(96, 11, false)

    // zonas del dibujo (se calculan en drawArt)
    private val canRect = RectF(); private val spoolRect = RectF(); private val gateRect = RectF()
    private val choice = Array(3) { RectF() }

    init {
        setBackgroundColor(Color.rgb(16, 13, 11))
        isClickable = true
        addView(art, LayoutParams(-1, -1))
        addView(title, LayoutParams(-1, -2, Gravity.TOP).apply { topMargin = (90 * d).toInt() })
        addView(hint, LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = (170 * d).toInt() })
        addView(cancel, LayoutParams((56 * d).toInt(), (56 * d).toInt(), Gravity.TOP or Gravity.END).apply { topMargin = (40 * d).toInt() })
        addView(lever, LayoutParams(-1, (80 * d).toInt(), Gravity.BOTTOM).apply { bottomMargin = (24 * d).toInt(); leftMargin = (12 * d).toInt(); rightMargin = (12 * d).toInt() })
        lever.visibility = GONE
        lever.onStep = { sound.ratchet() }
        lever.onWound = {
            sound.wind()
            winds++
            if (winds >= 2) {
                lever.locked = true
                postDelayed({ onLoaded?.invoke(total) }, 650)
            }
            update(); art.invalidate()
        }
        title.setOnTouchListener { v, e ->
            if (e.action == MotionEvent.ACTION_UP && step == 0) {
                val all = FilmStock.ALL
                val i = all.indexOfFirst { it.id == stock.id }
                val n = if (e.x < v.width / 2f) i - 1 else i + 1
                stock = all[(n + all.size) % all.size]
                sound.tick(); setTitle(); art.invalidate()
            }
            true
        }
        setTitle()
        update()
    }

    private fun setTitle() {
        title.text = if (step == 0) "‹   ${stock.name} ${stock.iso}   ›\n${stock.kind}" else "${stock.name} ${stock.iso} · ${stock.kind}"
        title.textSize = if (step == 0) 16f else 13f
    }

    private fun update() {
        setTitle()
        hint.text = when (step) {
            0 -> "Elige el carrete con ‹ ›\ny toca de cuántas fotos es el rollo"
            1 -> "Toca la cámara para abrir la tapa"
            2 -> "Toca para meter el carrete"
            3 -> "Arrastra la punta de la película\nhasta el carrete de la derecha"
            4 -> "Toca para cerrar la tapa"
            else -> when (winds) {
                0 -> "Desliza la palanca (o sube el volumen) para pasar el velado"
                1 -> "Una vez más, hasta el 1"
                else -> "Listo. ¡A disparar!"
            }
        }
        lever.visibility = if (step >= 5) VISIBLE else GONE
    }

    private fun anim(from: Float, to: Float, ms: Long, set: (Float) -> Unit, end: () -> Unit) {
        ValueAnimator.ofFloat(from, to).apply {
            duration = ms; interpolator = DecelerateInterpolator()
            addUpdateListener { set(it.animatedValue as Float); art.invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) = end()
            })
            start()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (step) {
            0 -> if (e.action == MotionEvent.ACTION_UP) {
                val i = choice.indexOfFirst { it.contains(e.x, e.y) }
                if (i >= 0) { total = intArrayOf(12, 24, 36)[i]; sound.tick(); step = 1; update(); art.invalidate() }
            }
            1 -> if (e.action == MotionEvent.ACTION_UP) {
                sound.recStop(); step = -1
                anim(1f, 0f, 700, { door = it }) { step = 2; update() }
            }
            2 -> if (e.action == MotionEvent.ACTION_UP) {
                step = -1
                anim(0f, 1f, 600, { canDrop = it }) { sound.tick(); step = 3; update() }
            }
            3 -> when (e.actionMasked) {
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_DOWN -> {
                    val span = spoolRect.left - canRect.right
                    if (span > 0) {
                        val v = ((e.x - canRect.right) / span).coerceIn(0f, 1f)
                        if (v > leader) { if ((v * 8).toInt() != (leader * 8).toInt()) sound.tick(); leader = v }
                        art.invalidate()
                    }
                    if (leader >= 0.97f) { leader = 1f; step = 4; sound.wind(); update() }
                }
            }
            4 -> if (e.action == MotionEvent.ACTION_UP) {
                step = -1
                anim(0f, 1f, 650, { door = it }) { sound.recStop(); step = 5; update() }
            }
        }
        return true
    }

    private fun drawArt(c: Canvas, w: Float, h: Float) {
        val cx = w / 2
        if (step == 0) {
            txt.color = Color.rgb(233, 223, 201)
            val bw = w * 0.24f; val gap = w * 0.05f
            val x0 = cx - bw * 1.5f - gap
            val y0 = h * 0.36f
            listOf(12, 24, 36).forEachIndexed { i, n ->
                val r = choice[i]; r.set(x0 + i * (bw + gap), y0, x0 + i * (bw + gap) + bw, y0 + bw * 1.5f)
                drawCanister(c, r, stock)
                txt.textSize = d * 22; c.drawText("$n", r.centerX(), r.bottom + d * 30, txt)
                txt.textSize = d * 10; c.drawText("EXP.", r.centerX(), r.bottom + d * 44, txt)
            }
            return
        }
        // cuerpo de la cámara visto por detrás
        val body0 = RectF(w * 0.05f, h * 0.3f, w * 0.95f, h * 0.58f)
        body.shader = LinearGradient(0f, body0.top, 0f, body0.bottom, Color.rgb(46, 42, 38), Color.rgb(20, 18, 16), Shader.TileMode.CLAMP)
        c.drawRoundRect(body0, d * 18, d * 18, body)
        val inner = RectF(body0.left + d * 14, body0.top + d * 14, body0.right - d * 14, body0.bottom - d * 14)
        p.shader = null; p.color = Color.rgb(8, 7, 6)
        c.drawRoundRect(inner, d * 8, d * 8, p)
        // cámara del carrete, ventanilla, rodillo receptor
        canRect.set(inner.left + d * 8, inner.top + d * 10, inner.left + inner.width() * 0.2f, inner.bottom - d * 10)
        spoolRect.set(inner.right - inner.width() * 0.17f, inner.top + d * 14, inner.right - d * 10, inner.bottom - d * 14)
        gateRect.set(inner.left + inner.width() * 0.3f, inner.top + d * 16, inner.right - inner.width() * 0.26f, inner.bottom - d * 16)
        p.color = Color.rgb(28, 26, 24)
        c.drawRect(gateRect, p)
        p.color = Color.rgb(120, 116, 108)
        c.drawRect(gateRect.left, gateRect.top - d * 5, gateRect.right, gateRect.top - d * 2, p)
        c.drawRect(gateRect.left, gateRect.bottom + d * 2, gateRect.right, gateRect.bottom + d * 5, p)
        // rodillo receptor con ranuras
        p.shader = LinearGradient(spoolRect.left, 0f, spoolRect.right, 0f,
            intArrayOf(Color.rgb(60, 58, 54), Color.rgb(170, 166, 158), Color.rgb(50, 48, 44)), null, Shader.TileMode.CLAMP)
        c.drawRoundRect(spoolRect, d * 6, d * 6, p)
        p.shader = null; p.color = Color.rgb(20, 18, 16)
        for (k in 0..2) {
            val y = spoolRect.top + spoolRect.height() * (0.25f + k * 0.25f)
            c.drawRect(spoolRect.left + d * 4, y - d * 2, spoolRect.right - d * 4, y + d * 2, p)
        }
        // carrete cayendo en su sitio
        if (canDrop > 0f) {
            val off = (1f - canDrop) * -h * 0.35f
            val r = RectF(canRect.left, canRect.top + off, canRect.right, canRect.bottom + off)
            drawCanister(c, r, stock)
            // película: lengüeta hasta donde el usuario la lleve
            if (leader > 0f || step >= 3) {
                val x1 = canRect.right + (spoolRect.left - canRect.right) * max(leader, 0.08f)
                val fy0 = gateRect.top - d * 4; val fy1 = gateRect.bottom + d * 4
                p.color = Color.rgb(92, 52, 24)
                c.drawRect(canRect.right - d * 2, fy0, x1, fy1, p)
                p.color = Color.rgb(20, 12, 8)
                var hx = canRect.right + d * 4
                while (hx < x1 - d * 6) {
                    c.drawRect(hx, fy0 + d * 3, hx + d * 4, fy0 + d * 8, p)
                    c.drawRect(hx, fy1 - d * 8, hx + d * 4, fy1 - d * 3, p)
                    hx += d * 10
                }
                if (step == 3) {
                    // flecha de ayuda
                    txt.color = Color.argb(200, 255, 176, 58); txt.textSize = d * 26
                    c.drawText("→", x1 + d * 22, (fy0 + fy1) / 2 + d * 9, txt)
                }
            }
        }
        // tapa trasera (se abre hacia la bisagra izquierda)
        if (door > 0.01f) {
            val dr = RectF(inner.left, inner.top, inner.left + inner.width() * door, inner.bottom)
            p.shader = android.graphics.BitmapShader(leather, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
            p.colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setScale(0.25f, 0.22f, 0.2f, 1f) })
            c.drawRoundRect(dr, d * 8, d * 8, p)
            p.shader = null; p.colorFilter = null
            // ventanita del carrete y nombre
            if (door > 0.6f) {
                p.color = Color.rgb(12, 10, 9)
                val win = RectF(dr.left + d * 16, dr.centerY() - d * 22, dr.left + d * 60, dr.centerY() + d * 22)
                c.drawRoundRect(win, d * 4, d * 4, p)
                if (step >= 5) { p.color = stock.canister; c.drawRect(win.left + d * 4, win.top + d * 4, win.right - d * 4, win.bottom - d * 4, p) }
                txt.color = Color.rgb(140, 132, 120); txt.textSize = d * 11
                c.drawText("ROLLO36", dr.centerX() + d * 20, dr.centerY() + d * 4, txt)
            }
        }
        // contador de fotos encima del cuerpo
        if (step >= 5) {
            txt.color = Color.rgb(255, 176, 58); txt.textSize = d * 34
            val n = when (winds) { 0 -> "S"; 1 -> "0"; else -> "1" }
            c.drawText(n, cx, body0.top - d * 28, txt)
            txt.textSize = d * 10; txt.color = Color.rgb(160, 150, 136)
            c.drawText("CONTADOR", cx, body0.top - d * 12, txt)
        }
    }

    private fun drawCanister(c: Canvas, r: RectF, s: FilmStock) {
        val capH = r.height() * 0.1f
        p.shader = LinearGradient(r.left, 0f, r.right, 0f,
            intArrayOf(Color.rgb(70, 66, 60), Color.rgb(200, 194, 184), Color.rgb(60, 56, 52)), floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
        c.drawRoundRect(RectF(r.left, r.top, r.right, r.top + capH), d * 3, d * 3, p)
        c.drawRoundRect(RectF(r.left, r.bottom - capH, r.right, r.bottom), d * 3, d * 3, p)
        c.drawRoundRect(RectF(r.centerX() - r.width() * 0.12f, r.top - capH * 0.8f, r.centerX() + r.width() * 0.12f, r.top + d), d * 2, d * 2, p)
        p.shader = LinearGradient(r.left, 0f, r.right, 0f,
            intArrayOf(dark(s.canister, 0.55f), s.canister, dark(s.canister, 1.15f), dark(s.canister, 0.5f)),
            floatArrayOf(0f, 0.3f, 0.45f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(r.left + d * 2, r.top + capH, r.right - d * 2, r.bottom - capH, p)
        p.shader = null
        txt.color = s.label; txt.textSize = min(r.width() * 0.2f, d * 14)
        c.save(); c.rotate(-90f, r.centerX(), r.centerY())
        c.drawText(s.name, r.centerX(), r.centerY() + txt.textSize * 0.35f, txt)
        c.restore()
    }

    private fun dark(col: Int, f: Float) = Color.rgb(
        (Color.red(col) * f).toInt().coerceIn(0, 255), (Color.green(col) * f).toInt().coerceIn(0, 255), (Color.blue(col) * f).toInt().coerceIn(0, 255))
}

/**
 * Cuarto oscuro: cada foto aparece primero como negativo y se va "revelando" hasta el positivo,
 * bajo la luz roja de seguridad. Al final, hoja de contactos con todo el rollo.
 */
class DarkroomView(ctx: Context, private val files: List<File>, private val bw: Boolean, private val sound: AnalogSound) : FrameLayout(ctx) {
    var onDone: (() -> Unit)? = null
    private val d = ctx.px(1f)
    private val tray = ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_CENTER; adjustViewBounds = true }
    private val trayFrame = FrameLayout(ctx).apply { setPadding((10 * d).toInt(), (10 * d).toInt(), (10 * d).toInt(), (10 * d).toInt()); setBackgroundColor(Color.rgb(242, 238, 228)) }
    private val caption = TextView(ctx).apply { setTextColor(Color.rgb(255, 196, 180)); textSize = 13f; typeface = ctx.mono(true); gravity = Gravity.CENTER; letterSpacing = 0.15f }
    private val title = TextView(ctx).apply { setTextColor(Color.rgb(255, 120, 96)); textSize = 13f; typeface = ctx.mono(true); gravity = Gravity.CENTER; letterSpacing = 0.25f; text = "CUARTO OSCURO" }
    private val skip = TextView(ctx).apply { setTextColor(Color.rgb(200, 140, 120)); textSize = 12f; typeface = ctx.mono(true); gravity = Gravity.CENTER; text = "toca para pasar a la siguiente" }
    private var index = 0
    private var current: ValueAnimator? = null
    private val bitmaps = mutableListOf<Bitmap?>()

    init {
        isClickable = true
        background = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.rgb(74, 12, 8), Color.rgb(36, 6, 4), Color.rgb(14, 3, 2))
        )
        addView(title, LayoutParams(-1, -2, Gravity.TOP).apply { topMargin = (60 * d).toInt() })
        trayFrame.addView(tray, LayoutParams(-1, -2))
        addView(trayFrame, LayoutParams(-1, -2, Gravity.CENTER).apply { leftMargin = (28 * d).toInt(); rightMargin = (28 * d).toInt() })
        addView(caption, LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = (120 * d).toInt() })
        addView(skip, LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = (90 * d).toInt() })
        setOnClickListener { if (index < files.size) { current?.end() } }
        trayFrame.rotation = -1.2f
        post { next() }
    }

    private fun load(f: File): Bitmap? = runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var s = 1
        while (max(o.outWidth, o.outHeight) / s > 1400) s *= 2
        BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
    }.getOrNull()

    /** Negativo: invertido y, en color, con la máscara naranja de la película. */
    private fun negative(): FloatArray {
        val m = if (bw) floatArrayOf(1f, 1f, 1f) else floatArrayOf(1f, 0.62f, 0.38f)
        return floatArrayOf(
            -m[0], 0f, 0f, 0f, 255f * m[0],
            0f, -m[1], 0f, 0f, 255f * m[1],
            0f, 0f, -m[2], 0f, 255f * m[2],
            0f, 0f, 0f, 1f, 0f
        )
    }

    private fun next() {
        if (index >= files.size) { contactSheet(); return }
        val bmp = load(files[index])
        bitmaps += bmp
        tray.setImageBitmap(bmp)
        caption.text = "REVELANDO  ${index + 1} / ${files.size}"
        val neg = negative()
        val id = ColorMatrix().array
        // luz roja de seguridad encima de todo, que se va quitando al final
        val safelight = floatArrayOf(1f, 0f, 0f, 0f, 0f, 0.3f, 0.2f, 0f, 0f, 0f, 0.2f, 0.1f, 0.1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)
        tray.alpha = 0f
        tray.animate().alpha(1f).setDuration(500).start()
        sound.tick()
        current = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 3400
            addUpdateListener {
                val t = it.animatedValue as Float
                val m = FloatArray(20)
                when {
                    t < 0.3f -> { // negativo quieto
                        for (i in 0 until 20) m[i] = neg[i]
                    }
                    t < 0.85f -> { // la imagen "aparece" en el revelador: del negativo al positivo
                        val k = smooth((t - 0.3f) / 0.55f)
                        for (i in 0 until 20) m[i] = neg[i] + (id[i] - neg[i]) * k
                        // bajo la luz roja mientras revela
                        val r = ColorMatrix(m); r.postConcat(ColorMatrix(mix(safelight, id, k * 0.6f))); r.array.copyInto(m)
                    }
                    else -> {
                        val k = smooth((t - 0.85f) / 0.15f)
                        val sl = mix(safelight, id, 0.6f + 0.4f * k)
                        ColorMatrix(sl).array.copyInto(m)
                    }
                }
                tray.colorFilter = ColorMatrixColorFilter(m)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) {
                    tray.colorFilter = null
                    index++
                    postDelayed({ next() }, 500)
                }
            })
            start()
        }
    }

    private fun smooth(x: Float): Float { val t = x.coerceIn(0f, 1f); return t * t * (3 - 2 * t) }
    private fun mix(a: FloatArray, b: FloatArray, k: Float) = FloatArray(20) { a[it] + (b[it] - a[it]) * k }

    /** Hoja de contactos final con todas las fotos, y el botón para cargar otro rollo. */
    private fun contactSheet() {
        removeAllViews()
        setBackgroundColor(Color.rgb(20, 16, 13))
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding((14 * d).toInt(), (56 * d).toInt(), (14 * d).toInt(), (24 * d).toInt()) }
        col.addView(TextView(context).apply {
            text = "HOJA DE CONTACTOS · ${files.size} FOTOS"; setTextColor(Color.rgb(255, 176, 58)); textSize = 13f
            typeface = context.mono(true); letterSpacing = 0.15f; gravity = Gravity.CENTER
            setPadding(0, 0, 0, (12 * d).toInt())
        })
        val grid = GridLayout(context).apply { columnCount = 3; setBackgroundColor(Color.BLACK); setPadding((6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt()) }
        val cell = ((resources.displayMetrics.widthPixels - 40 * d) / 3).toInt()
        files.forEachIndexed { i, f ->
            val iv = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setImageBitmap(bitmaps.getOrNull(i) ?: load(f))
                setPadding((2 * d).toInt(), (2 * d).toInt(), (2 * d).toInt(), (2 * d).toInt())
            }
            grid.addView(iv, GridLayout.LayoutParams().apply { width = cell; height = (cell * 0.75f).toInt() })
        }
        col.addView(grid)
        col.addView(TextView(context).apply {
            text = "Las fotos ya están en tu galería, en Imágenes/Rollo36."
            setTextColor(Color.rgb(200, 190, 172)); textSize = 13f; gravity = Gravity.CENTER
            setPadding(0, (16 * d).toInt(), 0, (16 * d).toInt())
        })
        col.addView(TextView(context).apply {
            text = "CARGAR OTRO ROLLO"; setTextColor(Color.rgb(20, 16, 13)); setBackgroundColor(Color.rgb(255, 176, 58))
            textSize = 15f; typeface = context.mono(true); gravity = Gravity.CENTER; letterSpacing = 0.12f
            setPadding(0, (16 * d).toInt(), 0, (16 * d).toInt())
            setOnClickListener { onDone?.invoke() }
        })
        addView(ScrollView(context).apply { addView(col) }, LayoutParams(-1, -1))
    }
}
