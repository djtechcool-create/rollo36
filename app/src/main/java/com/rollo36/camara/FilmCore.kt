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
 * Orden: balance de blancos -> saturación / mezcla B/N -> curva característica (S + desvanecido +
 * gamma por canal) -> virado de sombras y luces -> halación y bloom -> viñeta -> grano.
 */
object FilmCore {
    private const val LUT_N = 1024
    private const val NOISE_N = 256

    fun develop(px: IntArray, w: Int, h: Int, s: FilmStock, seed: Long) {
        val longEdge = max(w, h)
        val rnd = Random(seed)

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
