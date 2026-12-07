package com.rollo36.camara

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.Random
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Sonidos mecánicos sintetizados: nada de grabaciones, se generan con ruido y resonancias
 * cortas para que suenen a cortinilla, palanca de avance y manivela de rebobinado.
 */
class AnalogSound {
    private val rate = 44100
    private val exec = Executors.newSingleThreadExecutor()
    private val rnd = Random(36)
    var enabled = true

    private val windPcm by lazy { windGen() }
    private val rewindPcm by lazy { rewindGen() }
    private val tickPcm by lazy { buf(0.02f).also { click(it, 0, 0.18f, 4200f, 0.0015f) } }

    fun shutter(exposureSec: Double) {
        if (!enabled) return
        exec.execute { play(shutterPcm(exposureSec)) }
    }

    fun wind() { if (enabled) exec.execute { play(windPcm) } }
    fun rewindSound() { if (enabled) exec.execute { play(rewindPcm) } }
    private val tickExec = Executors.newSingleThreadExecutor()
    private val ticking = java.util.concurrent.atomic.AtomicBoolean(false)
    fun tick() {
        if (!enabled || !ticking.compareAndSet(false, true)) return
        tickExec.execute { try { play(tickPcm) } finally { ticking.set(false) } }
    }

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
        val b = FloatArray(gap + (rate * 0.12f).toInt())
        // primera cortinilla + espejo
        click(b, 0, 0.75f, 2300f, 0.004f)
        thump(b, 0, 0.5f, 140f, 0.018f)
        click(b, (rate * 0.003).toInt(), 0.35f, 5200f, 0.002f)
        // segunda cortinilla
        click(b, gap, 0.65f, 1900f, 0.005f)
        thump(b, gap, 0.35f, 110f, 0.02f)
        click(b, gap + (rate * 0.006).toInt(), 0.25f, 3300f, 0.003f)
        return b
    }

    private fun windGen(): FloatArray {
        val b = buf(0.42f)
        var t = 0.03f
        var i = 0
        while (t < 0.36f) {
            click(b, (t * rate).toInt(), 0.22f + rnd.nextFloat() * 0.08f, 3400f + rnd.nextFloat() * 900f, 0.0016f)
            t += 0.024f + rnd.nextFloat() * 0.01f + i * 0.0012f
            i++
        }
        thump(b, (0.37f * rate).toInt(), 0.3f, 220f, 0.012f)
        click(b, (0.37f * rate).toInt(), 0.35f, 2600f, 0.003f)
        return b
    }

    private fun rewindGen(): FloatArray {
        val b = buf(1.6f)
        var t = 0.02f
        while (t < 1.5f) {
            click(b, (t * rate).toInt(), 0.14f + rnd.nextFloat() * 0.06f, 2800f + rnd.nextFloat() * 1200f, 0.0012f)
            t += 0.018f + rnd.nextFloat() * 0.012f + t * 0.01f
        }
        return b
    }

    private fun play(pcm: FloatArray) {
        val shorts = ShortArray(pcm.size) { (pcm[it].coerceIn(-1f, 1f) * 30000).toInt().toShort() }
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            )
            .setAudioFormat(
                AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
            )
            .setBufferSizeInBytes(shorts.size * 2)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        track.write(shorts, 0, shorts.size)
        track.play()
        Thread.sleep((shorts.size * 1000L / rate) + 40)
        track.release()
    }
}
