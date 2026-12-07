package com.rollo36.camara

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.res.ResourcesCompat
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Random
import kotlin.math.max
import kotlin.math.min

object FilmProcessor {
    private const val MAX_EDGE = 4096

    data class Options(
        val dateStamp: Boolean,
        val border: Boolean,
        val leaks: Boolean,
        val frame: Int,
        val roll: Int,
        val lens: Boolean = true,
        val exposureSec: Double = 0.0,   // velocidad real del disparo (para el EXIF)
        val fNumber: Float = 0f,
        val multiple: Boolean = false,
    )

    fun decode(bytes: ByteArray, rotation: Int?, mirror: Boolean = false): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight)
            inMutable = true
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        val rot = rotation ?: ExifInterface(ByteArrayInputStream(bytes)).rotationDegrees
        return orient(bmp, rot, mirror)
    }

    fun decode(ctx: Context, uri: Uri): Bitmap {
        val cr = ctx.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight)
            inMutable = true
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bmp = cr.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, opts) }!!
        val rot = runCatching { cr.openInputStream(uri)!!.use { ExifInterface(it).rotationDegrees } }.getOrDefault(0)
        return orient(bmp, rot, false)
    }

    private fun sampleSize(w: Int, h: Int): Int {
        var s = 1
        while (max(w, h) / s > MAX_EDGE) s *= 2
        return s
    }

    private fun orient(bmp: Bitmap, rot: Int, mirror: Boolean): Bitmap {
        if (rot == 0 && !mirror) return bmp
        val m = Matrix()
        m.postRotate(rot.toFloat())
        if (mirror) m.postScale(-1f, 1f)
        val out = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        if (out !== bmp) bmp.recycle()
        return if (out.isMutable) out else out.copy(Bitmap.Config.ARGB_8888, true).also { out.recycle() }
    }

    /** Revela la foto. Corre en un hilo de fondo. */
    fun develop(ctx: Context, src: Bitmap, stock: FilmStock, opt: Options): Bitmap {
        val w = src.width
        val h = src.height
        val seed = System.nanoTime()
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        FilmCore.develop(px, w, h, stock, seed, opt.lens)
        src.setPixels(px, 0, w, 0, 0, w, h)

        val rnd = Random(seed)
        val canvas = Canvas(src)
        if (opt.leaks && rnd.nextFloat() < max(stock.leakChance, 0.35f)) lightLeak(canvas, w, h, rnd)
        if (opt.dateStamp) dateStamp(ctx, canvas, w, h)

        if (!opt.border) return src
        val framed = when (stock.border) {
            Border.NEGATIVE -> negativeBorder(ctx, src, stock, opt)
            Border.INSTANT -> instantBorder(src, rnd)
        }
        src.recycle()
        return framed
    }

    private fun lightLeak(c: Canvas, w: Int, h: Int, rnd: Random) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN) }
        val colors = intArrayOf(0xFFFF5A1F.toInt(), 0xFFFF2E2E.toInt(), 0xFFFFB13B.toInt(), 0xFFFF7A2F.toInt())
        val n = 1 + rnd.nextInt(2)
        val longEdge = max(w, h).toFloat()
        val fromLeft = rnd.nextBoolean()
        repeat(n) {
            val x = if (fromLeft) -longEdge * 0.05f else w + longEdge * 0.05f
            val y = h * (0.15f + rnd.nextFloat() * 0.7f)
            val r = longEdge * (0.25f + rnd.nextFloat() * 0.35f)
            val col = colors[rnd.nextInt(colors.size)]
            val a = (150 + rnd.nextInt(90))
            p.shader = RadialGradient(
                x, y, r,
                intArrayOf(Color.argb(a, Color.red(col), Color.green(col), Color.blue(col)), Color.argb(a / 3, 255, 120, 40), Color.TRANSPARENT),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP
            )
            c.drawCircle(x, y, r, p)
        }
    }

    private fun font(ctx: Context): Typeface =
        ResourcesCompat.getFont(ctx, R.font.courier_prime_bold) ?: Typeface.MONOSPACE

    private fun dateStamp(ctx: Context, c: Canvas, w: Int, h: Int) {
        val text = "'" + SimpleDateFormat("yy  M  d", Locale.US).format(Date())
        val size = min(w, h) * 0.045f
        val tf = Typeface.create(font(ctx), Typeface.BOLD)
        val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = tf; textSize = size; color = Color.argb(170, 255, 96, 20)
            maskFilter = BlurMaskFilter(size * 0.35f, BlurMaskFilter.Blur.NORMAL)
            textAlign = Paint.Align.RIGHT
        }
        val core = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = tf; textSize = size; color = Color.argb(225, 255, 168, 60)
            maskFilter = BlurMaskFilter(size * 0.04f, BlurMaskFilter.Blur.NORMAL)
            textAlign = Paint.Align.RIGHT
            letterSpacing = 0.05f
        }
        val x = w - min(w, h) * 0.07f
        val y = h - min(w, h) * 0.06f
        c.drawText(text, x, y, glow)
        c.drawText(text, x, y, core)
    }

    private fun negativeBorder(ctx: Context, img: Bitmap, stock: FilmStock, opt: Options): Bitmap {
        val w = img.width; val h = img.height
        val landscape = w >= h
        // las perforaciones van en los lados largos de la tira
        val side = (min(w, h) * 0.035f).toInt()
        val strip = (min(w, h) * 0.13f).toInt()
        val ow = if (landscape) w + side * 2 else w + strip * 2
        val oh = if (landscape) h + strip * 2 else h + side * 2
        val out = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(Color.rgb(14, 11, 10))
        val ix = if (landscape) side else strip
        val iy = if (landscape) strip else side
        c.drawBitmap(img, ix.toFloat(), iy.toFloat(), null)

        if (!landscape) {
            c.save(); c.rotate(-90f); c.translate(-oh.toFloat(), 0f)
        }
        val lw = if (landscape) ow else oh
        val stripH = strip.toFloat()
        val hole = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(232, 224, 208) }
        val hw = stripH * 0.26f
        val hh = stripH * 0.36f
        var x = hw * 0.6f
        while (x < lw - hw) {
            val r1 = RectF(x, stripH * 0.38f - hh / 2, x + hw, stripH * 0.38f + hh / 2)
            c.drawRoundRect(r1, hw * 0.18f, hw * 0.18f, hole)
            val y2 = (if (landscape) oh else ow) - stripH * 0.38f
            val r2 = RectF(x, y2 - hh / 2, x + hw, y2 + hh / 2)
            c.drawRoundRect(r2, hw * 0.18f, hw * 0.18f, hole)
            x += hw * 1.95f
        }
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = font(ctx); textSize = stripH * 0.22f; color = Color.rgb(244, 160, 60)
            maskFilter = BlurMaskFilter(stripH * 0.012f, BlurMaskFilter.Blur.NORMAL)
            letterSpacing = 0.12f
        }
        val ty = stripH * 0.86f
        val f = opt.frame
        c.drawText("ROLLO36  ${stock.name} ${stock.iso}", lw * 0.06f, ty, ink)
        c.drawText("▸ $f", lw * 0.50f, ty, ink)
        c.drawText("${f}A", lw * 0.80f, ty, ink)
        val ty2 = (if (landscape) oh else ow) - stripH * 0.68f
        c.drawText("${f}  ▸  R${opt.roll}", lw * 0.12f, ty2, ink)
        c.drawText("${stock.kind}", lw * 0.62f, ty2, ink)
        if (!landscape) c.restore()
        return out
    }

    private fun instantBorder(img: Bitmap, rnd: Random): Bitmap {
        val w = img.width; val h = img.height
        val side = (min(w, h) * 0.06f).toInt()
        val bottom = (min(w, h) * 0.24f).toInt()
        val out = Bitmap.createBitmap(w + side * 2, h + side + bottom, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(Color.rgb(242, 238, 228))
        // textura de papel muy sutil
        val p = Paint()
        val cell = max(2, min(w, h) / 600)
        var y = 0
        while (y < out.height) {
            var x = 0
            while (x < out.width) {
                if (rnd.nextFloat() < 0.18f) {
                    val v = 222 + rnd.nextInt(20)
                    p.color = Color.rgb(v, v - 3, v - 10)
                    c.drawRect(x.toFloat(), y.toFloat(), (x + cell).toFloat(), (y + cell).toFloat(), p)
                }
                x += cell * 3
            }
            y += cell * 3
        }
        c.drawBitmap(img, side.toFloat(), side.toFloat(), null)
        return out
    }

    /** Copia a la galería un JPEG ya revelado (modo analógico). */
    fun saveFile(ctx: Context, file: java.io.File, name: String): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Rollo36")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val cr = ctx.contentResolver
        val uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        cr.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
        if (Build.VERSION.SDK_INT >= 29) {
            values.clear(); values.put(MediaStore.Images.Media.IS_PENDING, 0); cr.update(uri, values, null, null)
        }
        return uri
    }

    fun save(ctx: Context, bmp: Bitmap, stock: FilmStock, opt: Options): Uri? {
        val name = "R36_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".jpg"
        val tmp = java.io.File(ctx.cacheDir, name)
        try {
            tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 94, it) }
            writeExif(tmp, stock, opt)
            return saveFile(ctx, tmp, name)
        } finally {
            tmp.delete()
        }
    }

    /**
     * Anota el negativo como lo haría un fotógrafo en su libreta: carrete, ISO de la caja,
     * velocidad, diafragma, rollo y fotograma. Se ve en cualquier visor de EXIF.
     */
    fun writeExif(file: java.io.File, stock: FilmStock, opt: Options) {
        runCatching {
            val ex = ExifInterface(file)
            val now = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date())
            val desc = "${stock.name} ${stock.iso} · ${stock.kind.lowercase()} · rollo ${opt.roll} · foto ${String.format(Locale.US, "%02d", opt.frame)}" +
                (if (opt.multiple) " · exposición múltiple" else "")
            ex.setAttribute(ExifInterface.TAG_MAKE, "Rollo36")
            ex.setAttribute(ExifInterface.TAG_MODEL, "Rollo36 · ${stock.name} ${stock.iso}")
            ex.setAttribute(ExifInterface.TAG_SOFTWARE, "Rollo36")
            ex.setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, desc)
            ex.setAttribute(ExifInterface.TAG_USER_COMMENT, desc)
            ex.setAttribute(ExifInterface.TAG_DATETIME, now)
            ex.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, now)
            ex.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, now)
            ex.setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, stock.iso.coerceAtMost(65535).toString())
            if (opt.exposureSec > 0) ex.setAttribute(ExifInterface.TAG_EXPOSURE_TIME, String.format(Locale.US, "%.6f", opt.exposureSec))
            if (opt.fNumber > 0) ex.setAttribute(ExifInterface.TAG_F_NUMBER, String.format(Locale.US, "%.1f", opt.fNumber))
            ex.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            ex.saveAttributes()
        }
    }

    /**
     * Exposición múltiple: dos tomas sobre el mismo fotograma. La película suma luz,
     * así que se suman en luz lineal (cada una "a medio paso") y se recorta arriba.
     */
    fun multiExpose(a: Bitmap, b: Bitmap): Bitmap {
        val w = a.width; val h = a.height
        val bb = if (b.width == w && b.height == h) b else Bitmap.createScaledBitmap(b, w, h, true)
        val pa = IntArray(w * h); val pb = IntArray(w * h)
        a.getPixels(pa, 0, w, 0, 0, w, h); bb.getPixels(pb, 0, w, 0, 0, w, h)
        FilmCore.multiExpose(pa, pb)
        val out = a.copy(Bitmap.Config.ARGB_8888, true)
        out.setPixels(pa, 0, w, 0, 0, w, h)
        if (bb !== b) bb.recycle()
        return out
    }

}
