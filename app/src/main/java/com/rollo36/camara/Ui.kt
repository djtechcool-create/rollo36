package com.rollo36.camara

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Colores de la cámara: piel negra, cromo, ámbar del LCD y crema del papel. */
object Tinta {
    const val AMBAR = 0xFFFFB03A.toInt()
    const val AMBAR_OSCURO = 0xFFA87428.toInt()
    const val CREMA = 0xFFE9DFC9.toInt()
    const val GRIS = 0xFF8A8276.toInt()
    const val GRIS_OSCURO = 0xFF5A544B.toInt()
    const val ROJO = 0xFFE2553F.toInt()
    const val PLACA = 0xFF201C18.toInt()
    const val PLACA_CLARA = 0xFF2C2722.toInt()
}

private fun Context.dpi(v: Float) = (v * resources.displayMetrics.density).toInt()

/**
 * Aviso estilo pantallita LCD que baja sobre el visor (sustituye a los "toast" de Android).
 */
class Aviso(private val host: FrameLayout) {
    private val ctx = host.context
    private val tv = TextView(ctx).apply {
        setTextColor(Tinta.AMBAR); textSize = 13f; typeface = ctx.mono(true); gravity = Gravity.CENTER
        letterSpacing = 0.02f
        setPadding(ctx.dpi(16f), ctx.dpi(10f), ctx.dpi(16f), ctx.dpi(10f))
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xF2241E16.toInt(), 0xF2140F0B.toInt())).apply {
            cornerRadius = ctx.dpi(8f).toFloat(); setStroke(ctx.dpi(1f), 0x66FFB03A)
        }
        setShadowLayer(ctx.dpi(5f).toFloat(), 0f, 0f, 0x88FF8C1E.toInt())
        alpha = 0f; visibility = View.GONE
        elevation = ctx.dpi(8f).toFloat()
    }
    private val hide = Runnable {
        tv.animate().alpha(0f).translationY(-ctx.dpi(8f).toFloat()).setDuration(220).withEndAction { tv.visibility = View.GONE }.start()
    }
    var top = 0

    fun show(msg: String, long: Boolean = false) {
        if (tv.parent == null) host.addView(tv, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            leftMargin = ctx.dpi(24f); rightMargin = ctx.dpi(24f)
        })
        (tv.layoutParams as FrameLayout.LayoutParams).topMargin = top
        tv.requestLayout()
        tv.text = msg
        tv.removeCallbacks(hide)
        tv.animate().cancel()
        if (tv.visibility != View.VISIBLE) { tv.translationY = -ctx.dpi(8f).toFloat(); tv.alpha = 0f }
        tv.visibility = View.VISIBLE
        tv.bringToFront()
        tv.animate().alpha(1f).translationY(0f).setDuration(200).setInterpolator(DecelerateInterpolator()).start()
        tv.postDelayed(hide, if (long) 3800L else 2200L)
    }
}

/** Interruptor mecánico: ranura, palanquita cromada y piloto ámbar cuando está encendido. */
class Interruptor(ctx: Context) : View(ctx) {
    var on = false
        set(v) {
            field = v; target = if (v) 1f else 0f
            if (!isAttachedToWindow) pos = target
            postInvalidateOnAnimation()
        }
    private var pos = 0f
    private var target = 0f
    private val d = ctx.resources.displayMetrics.density
    private val slot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG)
    private val led = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(c: Canvas) {
        pos += (target - pos) * 0.35f
        if (kotlin.math.abs(target - pos) > 0.01f) postInvalidateOnAnimation() else pos = target
        val w = width.toFloat(); val h = height.toFloat()
        val sh = h * 0.5f; val sy = h / 2
        val sl = w * 0.08f; val sr = w * 0.78f
        slot.shader = LinearGradient(0f, sy - sh / 2, 0f, sy + sh / 2, intArrayOf(0xFF0B0907.toInt(), 0xFF1E1A16.toInt()), null, Shader.TileMode.CLAMP)
        c.drawRoundRect(RectF(sl, sy - sh / 2, sr, sy + sh / 2), sh / 2, sh / 2, slot)
        val kr = h * 0.36f
        val kx = sl + kr * 0.75f + (sr - sl - kr * 1.5f) * pos
        knob.shader = RadialGradient(kx - kr * 0.3f, sy - kr * 0.35f, kr * 1.4f, intArrayOf(0xFFF4F0E8.toInt(), 0xFFA8A296.toInt(), 0xFF4A4640.toInt()), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(kx, sy, kr, knob)
        // piloto
        val lx = w * 0.91f
        led.shader = null
        led.color = if (pos > 0.5f) Tinta.AMBAR else 0xFF3A332B.toInt()
        if (pos > 0.5f) led.setShadowLayer(d * 5, 0f, 0f, 0xCCFF8C1E.toInt()) else led.clearShadowLayer()
        c.drawCircle(lx, sy, d * 3.2f, led)
    }

    init { setLayerType(LAYER_TYPE_SOFTWARE, null) }
}

/**
 * Hoja que sube desde abajo, como la tapa de los mandos de una cámara: ajustes y preguntas.
 */
@SuppressLint("ViewConstructor")
class Hoja(ctx: Context, titulo: String, private val sound: AnalogSound?) : FrameLayout(ctx) {
    var onClose: (() -> Unit)? = null
    private val sheet = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xFF2E2924.toInt(), 0xFF1C1916.toInt(), 0xFF15120F.toInt())).apply {
            cornerRadii = floatArrayOf(ctx.dpi(18f).toFloat(), ctx.dpi(18f).toFloat(), ctx.dpi(18f).toFloat(), ctx.dpi(18f).toFloat(), 0f, 0f, 0f, 0f)
        }
        setPadding(0, ctx.dpi(10f), 0, ctx.dpi(18f))
        isClickable = true
        elevation = ctx.dpi(16f).toFloat()
    }
    private val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    var bottomInset = 0
        set(v) { field = v; sheet.setPadding(0, context.dpi(10f), 0, context.dpi(18f) + v) }

    init {
        setBackgroundColor(0x99000000.toInt())
        setOnClickListener { dismiss() }
        // asa
        sheet.addView(View(ctx).apply {
            background = GradientDrawable().apply { cornerRadius = ctx.dpi(2f).toFloat(); setColor(0xFF4A433B.toInt()) }
        }, LinearLayout.LayoutParams(ctx.dpi(40f), ctx.dpi(4f)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = ctx.dpi(12f) })
        sheet.addView(TextView(ctx).apply {
            text = titulo; setTextColor(Tinta.AMBAR); textSize = 12f; typeface = ctx.mono(true); letterSpacing = 0.3f
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ctx.dpi(8f) })
        val scroll = object : ScrollView(ctx) {
            override fun onMeasure(w: Int, h: Int) {
                val max = (resources.displayMetrics.heightPixels * 0.72f).toInt()
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST))
            }
        }
        scroll.isVerticalScrollBarEnabled = false
        scroll.addView(list, LayoutParams(-1, -2))
        sheet.addView(scroll, LinearLayout.LayoutParams(-1, -2))
        addView(sheet, LayoutParams(-1, -2, Gravity.BOTTOM))
    }

    fun seccion(nombre: String) {
        list.addView(TextView(context).apply {
            text = nombre; setTextColor(Tinta.GRIS); textSize = 10.5f; typeface = context.mono(true); letterSpacing = 0.25f
            setPadding(context.dpi(22f), context.dpi(14f), context.dpi(22f), context.dpi(4f))
        })
        list.addView(View(context).apply { setBackgroundColor(0xFF3A342D.toInt()) }, LinearLayout.LayoutParams(-1, context.dpi(1f)).apply {
            leftMargin = context.dpi(22f); rightMargin = context.dpi(22f); bottomMargin = context.dpi(2f)
        })
    }

    private fun fila(nombre: String, detalle: String?, color: Int = Tinta.CREMA): Pair<LinearLayout, LinearLayout> {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dpi(22f), context.dpi(10f), context.dpi(14f), context.dpi(10f))
            minimumHeight = context.dpi(54f)
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33FFB03A), null, android.graphics.drawable.ColorDrawable(Color.WHITE))
        }
        val texts = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(context).apply {
            text = nombre; setTextColor(color); textSize = 14.5f; typeface = context.mono(true)
        })
        if (detalle != null) texts.addView(TextView(context).apply {
            text = detalle; setTextColor(Tinta.GRIS); textSize = 11.5f; typeface = context.mono(false)
            maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        })
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        list.addView(row, LinearLayout.LayoutParams(-1, -2))
        return row to texts
    }

    fun interruptor(nombre: String, detalle: String?, valor: Boolean, cambio: (Boolean) -> Unit) {
        val (row, _) = fila(nombre, detalle)
        val sw = Interruptor(context).apply { on = valor }
        row.addView(sw, LinearLayout.LayoutParams(context.dpi(62f), context.dpi(30f)))
        row.setOnClickListener {
            sw.on = !sw.on
            sound?.tick()
            cambio(sw.on)
        }
    }

    fun accion(nombre: String, detalle: String?, destacada: Boolean = false, cerrar: Boolean = true, hacer: () -> Unit) {
        val (row, _) = fila(nombre, detalle, if (destacada) Tinta.AMBAR else Tinta.CREMA)
        row.addView(TextView(context).apply { text = "›"; setTextColor(Tinta.GRIS); textSize = 22f; typeface = context.mono(false) })
        row.setOnClickListener {
            sound?.tick()
            if (cerrar) dismiss()
            hacer()
        }
    }

    fun texto(t: String) {
        list.addView(TextView(context).apply {
            text = t; setTextColor(Tinta.CREMA); textSize = 14f; typeface = context.mono(false)
            setLineSpacing(0f, 1.15f)
            setPadding(context.dpi(22f), context.dpi(6f), context.dpi(22f), context.dpi(12f))
        })
    }

    /** Fila de ficha técnica: nombre y una barrita de 10 segmentos (o un texto). */
    fun dato(nombre: String, valor: Float?, texto: String? = null) {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dpi(22f), context.dpi(5f), context.dpi(22f), context.dpi(5f))
        }
        row.addView(TextView(context).apply { text = nombre; setTextColor(Tinta.CREMA); textSize = 13f; typeface = context.mono(false) },
            LinearLayout.LayoutParams(context.dpi(124f), -2))
        if (valor != null) row.addView(Segmentos(context, valor.coerceIn(0f, 1f)), LinearLayout.LayoutParams(0, context.dpi(12f), 1f))
        else row.addView(TextView(context).apply { text = texto; setTextColor(Tinta.AMBAR); textSize = 13f; typeface = context.mono(true) })
        list.addView(row, LinearLayout.LayoutParams(-1, -2))
    }

    fun botones(si: String, no: String?, peligro: Boolean = false, alSi: () -> Unit) {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END
            setPadding(context.dpi(16f), context.dpi(8f), context.dpi(16f), 0)
        }
        fun boton(t: String, lleno: Boolean, click: () -> Unit) = TextView(context).apply {
            text = t; textSize = 13f; typeface = context.mono(true); letterSpacing = 0.08f; gravity = Gravity.CENTER
            setPadding(context.dpi(18f), 0, context.dpi(18f), 0)
            setTextColor(if (lleno) 0xFF1A140E.toInt() else Tinta.CREMA)
            background = GradientDrawable().apply {
                cornerRadius = context.dpi(22f).toFloat()
                if (lleno) setColor(if (peligro) Tinta.ROJO else Tinta.AMBAR) else setStroke(context.dpi(1f), Tinta.GRIS_OSCURO)
            }
            setOnClickListener { sound?.tick(); dismiss(); click() }
        }
        if (no != null) row.addView(boton(no, false) {}, LinearLayout.LayoutParams(-2, context.dpi(44f)).apply { rightMargin = context.dpi(10f) })
        row.addView(boton(si, true, alSi), LinearLayout.LayoutParams(-2, context.dpi(44f)))
        list.addView(row, LinearLayout.LayoutParams(-1, -2))
    }

    fun pie(t: String) {
        list.addView(TextView(context).apply {
            text = t; setTextColor(Tinta.GRIS_OSCURO); textSize = 10f; typeface = context.mono(true); letterSpacing = 0.2f
            gravity = Gravity.CENTER
            setPadding(0, context.dpi(16f), 0, 0)
        })
    }

    fun show(host: ViewGroup) {
        host.addView(this, LayoutParams(-1, -1))
        alpha = 0f
        animate().alpha(1f).setDuration(180).start()
        sheet.translationY = resources.displayMetrics.heightPixels * 0.5f
        sheet.animate().translationY(0f).setDuration(260).setInterpolator(DecelerateInterpolator(1.6f)).start()
    }

    private var closing = false
    fun dismiss() {
        if (closing) return
        closing = true
        sheet.animate().translationY(sheet.height.toFloat()).setDuration(200).start()
        animate().alpha(0f).setDuration(200).withEndAction {
            (parent as? ViewGroup)?.removeView(this)
            onClose?.invoke()
        }.start()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean = super.onTouchEvent(event)
}

/** Barrita de 10 segmentos ámbar, como el indicador de batería de una cámara. */
@SuppressLint("ViewConstructor")
class Segmentos(ctx: Context, private val v: Float) : View(ctx) {
    private val on = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Tinta.AMBAR }
    private val off = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3A332B.toInt() }
    override fun onDraw(c: Canvas) {
        val n = 10; val gap = width * 0.015f
        val sw = (width - gap * (n - 1)) / n
        val lit = (v * n + 0.5f).toInt()
        for (i in 0 until n) {
            val x = i * (sw + gap)
            c.drawRoundRect(RectF(x, 0f, x + sw, height.toFloat()), height * 0.18f, height * 0.18f, if (i < lit) on else off)
        }
    }
}
