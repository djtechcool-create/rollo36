package com.rollo36.camara

import java.util.Random
import java.util.stream.IntStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * El "laboratorio": recibe píxeles ARGB y los revela según un carrete.
 * No usa nada de Android para poder probarse en la JVM.
 *
 * Orden: objetivo (suavidad + desenfoque de fondo + aberración cromática) -> balance de blancos -> saturación / mezcla B/N -> curva característica (S + desvanecido +
 * gamma por canal) -> virado de sombras y luces -> halación y bloom -> viñeta -> grano.
 */
object FilmCore {
    private const val LUT_N = 1024
    private const val NOISE_N = 256

    fun develop(px: IntArray, w: Int, h: Int, s: FilmStock, seed: Long, lens: Boolean = true) {
        val longEdge = max(w, h)
        val rnd = Random(seed)
        if (lens && s.lens > 0f && min(w, h) >= 64) lens(px, w, h, s.lens, if (s.bw) 0f else 1f)

        // ---- balance de blancos
        val wr = 1f + s.temp * 0.12f + s.tint * 0.04f
        val wg = 1f - s.tint * 0.08f
        val wb = 1f - s.temp * 0.12f + s.tint * 0.04f

        // ---- curva característica por canal
        val a = (1f + s.contrast * 1.5f).coerceAtLeast(0.35f)
        val lut = Array(3) { ch ->
            FloatArray(LUT_N) { i ->
                val x = i / (LUT_N - 1f)
                val xa = x.pow(a)
                var y = xa / (xa + (1f - x).pow(a))
                // hombro suave arriba: la película no recorta de golpe
                y = 1f - (1f - y).pow(1.08f)
                y = s.fade + y * (s.whitePoint - s.fade)
                y.coerceIn(0f, 1f).pow(s.gamma[ch])
            }
        }

        // ---- mapas de halación / bloom a baja resolución, desde la escena original
        val f = max(4, longEdge / 400)
        val mw = (w + f - 1) / f
        val mh = (h + f - 1) / f
        val hiMap = FloatArray(mw * mh)
        for (my in 0 until mh) for (mx in 0 until mw) {
            val p = px[min(h - 1, my * f + f / 2) * w + min(w - 1, mx * f + f / 2)]
            val l = (0.299f * ((p shr 16) and 255) + 0.587f * ((p shr 8) and 255) + 0.114f * (p and 255)) / 255f
            val t = ((l - 0.72f) / 0.28f).coerceIn(0f, 1f)
            hiMap[my * mw + mx] = t * t * (3 - 2 * t)
        }
        val halMap = if (s.halation > 0f) blur(hiMap.copyOf(), mw, mh, 2, 2) else null
        val bloomMap = if (s.bloom > 0f) blur(hiMap.copyOf(), mw, mh, 7, 3) else null

        // ---- grano: dos baldosas de ruido gaussiano, la segunda para el ruido de color
        val noiseA = FloatArray(NOISE_N * NOISE_N) { rnd.nextGaussian().toFloat() }
        val noiseB = FloatArray(NOISE_N * NOISE_N) { rnd.nextGaussian().toFloat() }
        val gScale = max(1f, longEdge / 1500f) * s.grainSize
        val invG = 1f / gScale
        val ox = rnd.nextInt(NOISE_N).toFloat()
        val oy = rnd.nextInt(NOISE_N).toFloat()
        val gAmp = s.grain * 0.11f
        val chroma = if (s.bw) 0f else 0.3f

        val sat = s.saturation
        val mixR = s.bwMix[0]; val mixG = s.bwMix[1]; val mixB = s.bwMix[2]
        val st = s.shadowTint; val ht = s.highTint
        val sAmt = s.shadowAmt * 0.6f; val hAmt = s.highAmt * 0.6f
        val hal = s.halation; val bl = s.bloom
        val vig = s.vignette * 0.6f
        val cx = w / 2f; val cy = h / 2f
        val inv = 1f / sqrt(cx * cx + cy * cy)
        val lutMax = LUT_N - 1

        val band = 32
        val bands = (h + band - 1) / band
        IntStream.range(0, bands).parallel().forEach { b ->
            val y0 = b * band
            val y1 = min(h, y0 + band)
            for (y in y0 until y1) {
                val dy = (y - cy) * inv
                val ny = y * invG + oy
                val my = y.toFloat() / f
                val row = y * w
                for (x in 0 until w) {
                    val p = px[row + x]
                    var r = ((p shr 16) and 255) / 255f * wr
                    var g = ((p shr 8) and 255) / 255f * wg
                    var bb = (p and 255) / 255f * wb

                    if (s.bw) {
                        val l = r * mixR + g * mixG + bb * mixB
                        r = l; g = l; bb = l
                    } else {
                        val l = 0.299f * r + 0.587f * g + 0.114f * bb
                        r = l + (r - l) * sat
                        g = l + (g - l) * sat
                        bb = l + (bb - l) * sat
                    }

                    r = lut[0][(r.coerceIn(0f, 1f) * lutMax).toInt()]
                    g = lut[1][(g.coerceIn(0f, 1f) * lutMax).toInt()]
                    bb = lut[2][(bb.coerceIn(0f, 1f) * lutMax).toInt()]

                    // virado
                    val l2 = 0.299f * r + 0.587f * g + 0.114f * bb
                    val sw = (1f - l2) * (1f - l2) * sAmt
                    val hw = l2 * l2 * hAmt
                    r += (st[0] - 0.5f) * sw + (ht[0] - 0.5f) * hw
                    g += (st[1] - 0.5f) * sw + (ht[1] - 0.5f) * hw
                    bb += (st[2] - 0.5f) * sw + (ht[2] - 0.5f) * hw

                    // halación (rojo-naranja alrededor de las luces) y bloom
                    if (halMap != null || bloomMap != null) {
                        val mx = x.toFloat() / f
                        if (halMap != null) {
                            val hv = sample(halMap, mw, mh, mx, my) * hal
                            r += (1f - r) * hv * 0.6f
                            g += (1f - g) * hv * 0.14f
                            bb += (1f - bb) * hv * 0.04f
                        }
                        if (bloomMap != null) {
                            val bv = sample(bloomMap, mw, mh, mx, my) * bl * 0.45f
                            r += (1f - r) * bv
                            g += (1f - g) * bv * 0.95f
                            bb += (1f - bb) * bv * 0.85f
                        }
                    }

                    // viñeta
                    if (vig > 0f) {
                        val dx = (x - cx) * inv
                        val d = dx * dx + dy * dy
                        val t = ((d - 0.25f) / 0.75f).coerceIn(0f, 1f)
                        val v = 1f - vig * t * t
                        r *= v; g *= v; bb *= v
                    }

                    // grano: más visible en medios tonos, como en la película real
                    if (gAmp > 0f) {
                        val l3 = (0.299f * r + 0.587f * g + 0.114f * bb).coerceIn(0f, 1f)
                        val amp = gAmp * (0.3f + 2.8f * l3 * (1f - l3))
                        val nx = x * invG + ox
                        val n = sample(noiseA, NOISE_N, NOISE_N, nx, ny, wrap = true) * amp
                        if (chroma > 0f) {
                            val n2 = sample(noiseB, NOISE_N, NOISE_N, nx, ny, wrap = true) * amp * chroma
                            r += n + n2; g += n; bb += n - n2
                        } else {
                            r += n; g += n; bb += n
                        }
                    }

                    val ri = (r * 255f + 0.5f).toInt().coerceIn(0, 255)
                    val gi = (g * 255f + 0.5f).toInt().coerceIn(0, 255)
                    val bi = (bb * 255f + 0.5f).toInt().coerceIn(0, 255)
                    px[row + x] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
                }
            }
        }
    }

    /**
     * Un objetivo de los de antes, no un sensor de medio formato:
     *  - un poco de suavidad general (se mezcla con una copia a media resolución),
     *  - desenfoque de fondo hacia los bordes con disco de diafragma (las luces se vuelven bolitas),
     *  - un toque de aberración cromática en las esquinas.
     */
    private fun lens(px: IntArray, w: Int, h: Int, k: Float, caK: Float) {
        val src = px.copyOf()
        val longEdge = max(w, h)

        // --- copia a media resolución para la suavidad
        val hq = max(2, longEdge / 1800)
        val hw = (w + hq - 1) / hq; val hh = (h + hq - 1) / hq
        val half = Array(3) { FloatArray(hw * hh) }
        downscale(src, w, h, hq, hw, hh, half, linear = false)

        // --- mapa desenfocado para el fondo (en luz lineal, las altas luces pesan más)
        val q = max(2, longEdge / 700)
        val sw = (w + q - 1) / q; val sh = (h + q - 1) / q
        val small = Array(3) { FloatArray(sw * sh) }
        downscale(src, w, h, q, sw, sh, small, linear = true)
        val wts = FloatArray(sw * sh) { i ->
            val l = 0.299f * small[0][i] + 0.587f * small[1][i] + 0.114f * small[2][i]
            val t = ((l - 0.45f) / 0.55f).coerceIn(0f, 1f)
            1f + 10f * t * t
        }
        val rad = (longEdge * 0.003f / q).coerceIn(1f, 4f)
        val ri = rad.toInt() + 1
        // núcleo: disco con el borde algo más brillante (como los objetivos antiguos)
        val kx = ArrayList<Int>(); val ky = ArrayList<Int>(); val kw = ArrayList<Float>()
        for (j in -ri..ri) for (i in -ri..ri) {
            val d = sqrt((i * i + j * j).toFloat()) / rad
            if (d <= 1f) { kx += i; ky += j; kw += if (d > 0.75f) 1.35f else 1f }
        }
        val nK = kx.size
        val kxa = kx.toIntArray(); val kya = ky.toIntArray(); val kwa = kw.toFloatArray()
        val bok = Array(3) { FloatArray(sw * sh) }
        IntStream.range(0, sh).parallel().forEach { y ->
            for (x in 0 until sw) {
                var ar = 0f; var ag = 0f; var ab = 0f; var aw = 0f
                for (n in 0 until nK) {
                    val xx = (x + kxa[n]).coerceIn(0, sw - 1)
                    val yy = (y + kya[n]).coerceIn(0, sh - 1)
                    val idx = yy * sw + xx
                    val ww = wts[idx] * kwa[n]
                    ar += small[0][idx] * ww; ag += small[1][idx] * ww; ab += small[2][idx] * ww; aw += ww
                }
                val o = y * sw + x
                // de vuelta a gamma
                bok[0][o] = (ar / aw).pow(1f / 2.2f)
                bok[1][o] = (ag / aw).pow(1f / 2.2f)
                bok[2][o] = (ab / aw).pow(1f / 2.2f)
            }
        }

        // todo "apenitas": la mayoría de la foto queda igual de nítida
        val kk = k.coerceAtMost(1.2f)
        val softAmt = 0.2f * kk
        val bokAmt = 0.2f * kk
        val ca = 0.0008f * kk * caK
        val cx = (w - 1) / 2f; val cy = (h - 1) / 2f
        val invHq = 1f / hq; val invQ = 1f / q
        IntStream.range(0, h).parallel().forEach { y ->
            val ny = (y - cy) / cy
            val row = y * w
            for (x in 0 until w) {
                val nx = (x - cx) / cx
                val d2 = (nx * nx + ny * ny) * 0.5f       // 0 en el centro, 1 en las esquinas
                // aberración cromática: rojo un pelín hacia fuera, azul hacia dentro
                val sR = 1f + ca * d2; val sB = 1f - ca * d2
                val rx = (cx + (x - cx) * sR + 0.5f).toInt().coerceIn(0, w - 1)
                val ry = (cy + (y - cy) * sR + 0.5f).toInt().coerceIn(0, h - 1)
                val bx = (cx + (x - cx) * sB + 0.5f).toInt().coerceIn(0, w - 1)
                val by = (cy + (y - cy) * sB + 0.5f).toInt().coerceIn(0, h - 1)
                val pg = src[row + x]
                var r = ((src[ry * w + rx] shr 16) and 255) / 255f
                var g = ((pg shr 8) and 255) / 255f
                var b = (src[by * w + bx] and 255) / 255f
                // suavidad
                val hx = (x + 0.5f) * invHq - 0.5f; val hy = (y + 0.5f) * invHq - 0.5f
                r += (sampleC(half[0], hw, hh, hx, hy) - r) * softAmt
                g += (sampleC(half[1], hw, hh, hx, hy) - g) * softAmt
                b += (sampleC(half[2], hw, hh, hx, hy) - b) * softAmt
                // fondo desenfocado hacia los bordes
                val dd = sqrt(d2 * 2f)
                var m = ((dd - 0.72f) / 0.7f).coerceIn(0f, 1f)
                m = m * m * (3 - 2 * m) * bokAmt
                if (m > 0.002f) {
                    val bx2 = (x + 0.5f) * invQ - 0.5f; val by2 = (y + 0.5f) * invQ - 0.5f
                    r += (sampleC(bok[0], sw, sh, bx2, by2) - r) * m
                    g += (sampleC(bok[1], sw, sh, bx2, by2) - g) * m
                    b += (sampleC(bok[2], sw, sh, bx2, by2) - b) * m
                }
                val ri2 = (r * 255f + 0.5f).toInt().coerceIn(0, 255)
                val gi = (g * 255f + 0.5f).toInt().coerceIn(0, 255)
                val bi = (b * 255f + 0.5f).toInt().coerceIn(0, 255)
                px[row + x] = (0xFF shl 24) or (ri2 shl 16) or (gi shl 8) or bi
            }
        }
    }

    private fun downscale(src: IntArray, w: Int, h: Int, q: Int, sw: Int, sh: Int, out: Array<FloatArray>, linear: Boolean) {
        IntStream.range(0, sh).parallel().forEach { y ->
            for (x in 0 until sw) {
                var r = 0f; var g = 0f; var b = 0f; var n = 0
                val y0 = y * q; val x0 = x * q
                for (yy in y0 until min(h, y0 + q)) for (xx in x0 until min(w, x0 + q)) {
                    val p = src[yy * w + xx]
                    var cr = ((p shr 16) and 255) / 255f; var cg = ((p shr 8) and 255) / 255f; var cb = (p and 255) / 255f
                    if (linear) { cr = cr.pow(2.2f); cg = cg.pow(2.2f); cb = cb.pow(2.2f) }
                    r += cr; g += cg; b += cb; n++
                }
                val o = y * sw + x
                out[0][o] = r / n; out[1][o] = g / n; out[2][o] = b / n
            }
        }
    }

    /** Bilineal con borde recortado y coordenadas negativas permitidas. */
    private fun sampleC(m: FloatArray, w: Int, h: Int, x: Float, y: Float) =
        sample(m, w, h, x.coerceIn(0f, w - 1f), y.coerceIn(0f, h - 1f))

    private val toLin = FloatArray(256) { (it / 255f).pow(2.2f) }

    /** Suma dos exposiciones en luz lineal (resultado en [a]). */
    fun multiExpose(a: IntArray, b: IntArray) {
        IntStream.range(0, a.size).parallel().forEach { i ->
            val p = a[i]; val q = b[i]
            fun ch(sh: Int): Int {
                val v = (toLin[(p shr sh) and 255] + toLin[(q shr sh) and 255]) * 0.62f
                return ((v.coerceIn(0f, 1f)).pow(1f / 2.2f) * 255f + 0.5f).toInt()
            }
            a[i] = (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }
    }

    private fun sample(m: FloatArray, w: Int, h: Int, x: Float, y: Float, wrap: Boolean = false): Float {
        var x0 = x.toInt(); var y0 = y.toInt()
        val fx = x - x0; val fy = y - y0
        var x1 = x0 + 1; var y1 = y0 + 1
        if (wrap) {
            x0 %= w; x1 %= w; y0 %= h; y1 %= h
        } else {
            x0 = min(x0, w - 1); x1 = min(x1, w - 1); y0 = min(y0, h - 1); y1 = min(y1, h - 1)
        }
        val a = m[y0 * w + x0]; val b = m[y0 * w + x1]
        val c = m[y1 * w + x0]; val d = m[y1 * w + x1]
        val top = a + (b - a) * fx
        val bot = c + (d - c) * fx
        return top + (bot - top) * fy
    }

    /** Desenfoque de caja separable, repetido para aproximar uno gaussiano. */
    private fun blur(m: FloatArray, w: Int, h: Int, radius: Int, passes: Int): FloatArray {
        val tmp = FloatArray(m.size)
        val norm = 1f / (2 * radius + 1)
        repeat(passes) {
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w) {
                    var acc = 0f
                    for (k in -radius..radius) acc += m[row + (x + k).coerceIn(0, w - 1)]
                    tmp[row + x] = acc * norm
                }
            }
            for (x in 0 until w) {
                for (y in 0 until h) {
                    var acc = 0f
                    for (k in -radius..radius) acc += tmp[(y + k).coerceIn(0, h - 1) * w + x]
                    m[y * w + x] = acc * norm
                }
            }
        }
        return m
    }
}
