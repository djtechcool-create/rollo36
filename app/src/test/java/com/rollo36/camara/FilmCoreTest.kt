package com.rollo36.camara

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class FilmCoreTest {

    @Test
    fun everyStockProducesValidPixels() {
        val w = 300; val h = 200
        for (s in FilmStock.ALL) {
            val px = IntArray(w * h) { i ->
                val x = i % w; val y = i / w
                (0xFF shl 24) or ((x * 255 / w) shl 16) or ((y * 255 / h) shl 8) or 128
            }
            FilmCore.develop(px, w, h, s, 42L)
            assertTrue(px.all { (it ushr 24) == 0xFF })
            if (s.bw && s.shadowAmt < 0.2f && s.highAmt < 0.2f) {
                val p = px[w * h / 2 + w / 2]
                // en B/N los canales deben ser casi iguales (solo varía el virado)
                assertTrue(kotlin.math.abs(((p shr 16) and 255) - (p and 255)) < 12)
            }
        }
    }

    @Test
    fun sameSeedSameResult() {
        val a = IntArray(64 * 64) { 0xFF808080.toInt() }
        val b = a.copyOf()
        FilmCore.develop(a, 64, 64, FilmStock.ALL[0], 7)
        FilmCore.develop(b, 64, 64, FilmStock.ALL[0], 7)
        assertEquals(a.toList(), b.toList())
    }

    /** Genera hojas de contacto si se pasa -Dsamples.in=dir -Dsamples.out=dir */
    @Test
    fun renderSamples() {
        val inDir = System.getProperty("samples.in") ?: return
        val outDir = File(System.getProperty("samples.out") ?: return).apply { mkdirs() }
        File(inDir).listFiles { f -> f.extension == "ppm" }!!.sorted().forEach { f ->
            val (w, h, base) = readPpm(f)
            for (s in FilmStock.ALL) {
                val px = base.copyOf()
                val t0 = System.nanoTime()
                FilmCore.develop(px, w, h, s, 1234L)
                val ms = (System.nanoTime() - t0) / 1e6
                writePpm(File(outDir, "${f.nameWithoutExtension}_${s.id}.ppm"), w, h, px)
                println("${f.name} ${s.id} ${w}x$h ${"%.0f".format(ms)}ms")
            }
        }
    }

    private fun readPpm(f: File): Triple<Int, Int, IntArray> {
        val bytes = f.readBytes()
        var pos = 0
        fun token(): String {
            while (bytes[pos].toInt().toChar().isWhitespace()) pos++
            val st = pos
            while (!bytes[pos].toInt().toChar().isWhitespace()) pos++
            return String(bytes, st, pos - st)
        }
        check(token() == "P6")
        val w = token().toInt(); val h = token().toInt(); token()
        pos++
        val px = IntArray(w * h) { i ->
            val o = pos + i * 3
            (0xFF shl 24) or ((bytes[o].toInt() and 255) shl 16) or ((bytes[o + 1].toInt() and 255) shl 8) or (bytes[o + 2].toInt() and 255)
        }
        return Triple(w, h, px)
    }

    private fun writePpm(f: File, w: Int, h: Int, px: IntArray) {
        val head = "P6\n$w $h\n255\n".toByteArray()
        val body = ByteArray(w * h * 3)
        for (i in px.indices) {
            body[i * 3] = (px[i] shr 16).toByte(); body[i * 3 + 1] = (px[i] shr 8).toByte(); body[i * 3 + 2] = px[i].toByte()
        }
        f.writeBytes(head + body)
    }
}
