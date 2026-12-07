package com.rollo36.camara

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin

/**
 * Sonidos y vibración mecánicos. Los sonidos se sintetizan (ruido + resonancias cortas) para que
 * suenen a cortinilla, palanca de avance y manivela; se guardan como WAV y se tocan con SoundPool
 * por el canal de multimedia, que no se silencia con el modo vibración/notificaciones.
 */
class AnalogSound(private val ctx: Context) {
    private val rate = 44100
    private val rnd = Random(36)
    var enabled = true

    private val pool: SoundPool = SoundPool.Builder()
        .setMaxStreams(6)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        ).build()

    // obturador para distintas velocidades: 1/1000, 1/250, 1/60, 1/15, 1/4, 1"
    private val shutterTimes = doubleArrayOf(0.001, 0.004, 0.0167, 0.0667, 0.25, 1.0)
    private val shutterIds = IntArray(shutterTimes.size)
    private var windId = 0
    private var rewindId = 0
    private var tickId = 0

    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= 31) {
        (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    init {
        Thread {
            val dir = File(ctx.cacheDir, "sonidos").apply { mkdirs() }
            shutterTimes.forEachIndexed { i, t -> shutterIds[i] = load(dir, "obt$i", shutterPcm(t)) }
            windId = load(dir, "avance", windGen())
            rewindId = load(dir, "rebobinar", rewindGen())
            tickId = load(dir, "clic", buf(0.03f).also { click(it, 0, 0.35f, 4200f, 0.0015f) })
        }.start()
    }

    private fun load(dir: File, name: String, pcm: FloatArray): Int {
        val f = File(dir, "$name.wav")
        writeWav(f, pcm)
        return pool.load(f.path, 1)
    }

    // ---------------------------------------------------------------- reproducir

    fun shutter(exposureSec: Double) {
        // cortinilla abre (golpe fuerte) ... cortinilla cierra (golpe más suave)
        val gapMs = (exposureSec.coerceIn(0.012, 1.0) * 1000).toLong()
        vibrate(longArrayOf(0, 18, gapMs, 12), intArrayOf(0, 255, 0, 160))
        if (!enabled) return
        var best = 0
        var bestD = Double.MAX_VALUE
        shutterTimes.forEachIndexed { i, t ->
            val d = abs(ln(t) - ln(exposureSec.coerceAtLeast(0.0001)))
            if (d < bestD) { bestD = d; best = i }
        }
        play(shutterIds[best], 1f)
    }

    fun wind() {
        // trinquete de la palanca de avance: varios toques cortos
        val timings = LongArray(24) { if (it % 2 == 0) 22L else 6L }
        val amps = IntArray(24) { if (it % 2 == 0) 0 else 90 }
        vibrate(timings, amps)
        if (enabled) play(windId, 0.9f)
    }

    fun rewindSound() {
        val timings = LongArray(60) { if (it % 2 == 0) 20L else 5L }
        val amps = IntArray(60) { if (it % 2 == 0) 0 else 60 }
        vibrate(timings, amps)
        if (enabled) play(rewindId, 0.85f)
    }

    private var lastTick = 0L
    fun tick() {
        val now = System.currentTimeMillis()
        if (now - lastTick < 35) return
        lastTick = now
        vibrate(longArrayOf(0, 8), intArrayOf(0, 120))
        if (enabled) play(tickId, 0.6f)
    }

    private fun play(id: Int, vol: Float) {
        if (id != 0) pool.play(id, vol, vol, 1, 0, 1f)
    }

    private fun vibrate(timings: LongArray, amps: IntArray) {
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        try {
            if (v.hasAmplitudeControl()) {
                v.vibrate(VibrationEffect.createWaveform(timings, amps, -1))
            } else {
                // sin control de intensidad: solo los toques más fuertes
                val t = timings.mapIndexed { i, x -> if (amps[i] in 1..99) 0L else x }.toLongArray()
                v.vibrate(VibrationEffect.createWaveform(t, -1))
            }
        } catch (_: Exception) {
        }
    }

    fun release() = pool.release()

    // ---------------------------------------------------------------- síntesis

    private fun buf(sec: Float) = FloatArray((rate * sec).toInt())

    /** Golpe con ruido + resonancia amortiguada. */
    private fun click(b: FloatArray, at: Int, amp: Float, freq: Float, decay: Float) {
        val n = (rate * decay * 8).toInt()
        for (i in 0 until n) {
            val idx = at + i
            if (idx >= b.size) break
            val t = i.toFloat() / rate
            val env = exp(-t / decay)
            val noise = (rnd.nextFloat() * 2 - 1) * exp(-t / (decay * 0.35f))
            b[idx] += amp * env * (0.55f * sin(2 * PI * freq * t).toFloat() + 0.6f * noise)
        }
    }

    private fun thump(b: FloatArray, at: Int, amp: Float, freq: Float, decay: Float) {
        val n = (rate * decay * 6).toInt()
        for (i in 0 until n) {
            val idx = at + i
            if (idx >= b.size) break
            val t = i.toFloat() / rate
            b[idx] += amp * exp(-t / decay) * sin(2 * PI * freq * t).toFloat()
        }
    }

    private fun shutterPcm(exposureSec: Double): FloatArray {
        val gap = (exposureSec.coerceIn(0.012, 1.0) * rate).toInt()
        val b = FloatArray(gap + (rate * 0.15f).toInt())
        // espejo sube + primera cortinilla
        click(b, 0, 0.9f, 2300f, 0.004f)
        thump(b, 0, 0.6f, 140f, 0.02f)
        click(b, (rate * 0.003).toInt(), 0.45f, 5200f, 0.002f)
        // segunda cortinilla + espejo baja
        click(b, gap, 0.8f, 1900f, 0.005f)
        thump(b, gap, 0.45f, 110f, 0.022f)
        click(b, gap + (rate * 0.008).toInt(), 0.35f, 3300f, 0.003f)
        return b
    }

    private fun windGen(): FloatArray {
        val b = buf(0.45f)
        var t = 0.03f
        var i = 0
        while (t < 0.36f) {
            click(b, (t * rate).toInt(), 0.3f + rnd.nextFloat() * 0.1f, 3400f + rnd.nextFloat() * 900f, 0.0016f)
            t += 0.024f + rnd.nextFloat() * 0.01f + i * 0.0012f
            i++
        }
        thump(b, (0.37f * rate).toInt(), 0.4f, 220f, 0.012f)
        click(b, (0.37f * rate).toInt(), 0.45f, 2600f, 0.003f)
        return b
    }

    private fun rewindGen(): FloatArray {
        val b = buf(1.6f)
        var t = 0.02f
        while (t < 1.5f) {
            click(b, (t * rate).toInt(), 0.2f + rnd.nextFloat() * 0.08f, 2800f + rnd.nextFloat() * 1200f, 0.0012f)
            t += 0.018f + rnd.nextFloat() * 0.012f + t * 0.01f
        }
        return b
    }

    private fun writeWav(f: File, pcm: FloatArray) {
        val data = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        pcm.forEach { data.putShort((it.coerceIn(-1f, 1f) * 32000).toInt().toShort()) }
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()); h.putInt(36 + pcm.size * 2); h.put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()); h.putInt(16); h.putShort(1); h.putShort(1)
        h.putInt(rate); h.putInt(rate * 2); h.putShort(2); h.putShort(16)
        h.put("data".toByteArray()); h.putInt(pcm.size * 2)
        FileOutputStream(f).use { it.write(h.array()); it.write(data.array()) }
    }
}
