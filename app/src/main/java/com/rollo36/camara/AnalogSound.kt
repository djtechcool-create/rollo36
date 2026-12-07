package com.rollo36.camara

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import java.util.Random

/**
 * Sonidos y vibración mecánicos. Los sonidos se sintetizan (ruido + resonancias cortas) para que
 * suenen a cortinilla, palanca de avance y manivela; se guardan como WAV y se tocan con SoundPool
 * por el canal de multimedia, que no se silencia con el modo vibración/notificaciones.
 */
class AnalogSound(private val ctx: Context) {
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

    private var shutterId = 0
    private var ratchetId = 0
    private var stopId = 0
    private var tickId = 0
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= 31) {
        (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    init {
        // grabaciones reales (Android Open Source Project, Apache 2.0)
        shutterId = pool.load(ctx, R.raw.obturador, 1)
        ratchetId = pool.load(ctx, R.raw.trinquete, 1)
        stopId = pool.load(ctx, R.raw.tope, 1)
        tickId = pool.load(ctx, R.raw.clic, 1)
    }

    // ---------------------------------------------------------------- reproducir

    fun shutter(exposureSec: Double) {
        // cortinilla abre (golpe fuerte) ... cortinilla cierra (golpe más suave)
        val gapMs = (exposureSec.coerceIn(0.012, 1.0) * 1000).toLong()
        vibrate(longArrayOf(0, 18, gapMs, 12), intArrayOf(0, 255, 0, 160))
        if (!enabled) return
        play(shutterId, 1f, 1f)
    }

    fun wind() {
        // trinquete de la palanca de avance: varios toques cortos
        val timings = LongArray(24) { if (it % 2 == 0) 22L else 6L }
        val amps = IntArray(24) { if (it % 2 == 0) 0 else 90 }
        vibrate(timings, amps)
        if (!enabled) return
        // palanca de avance: trinquete que acelera y tope al final del recorrido
        var t = 60L
        for (i in 0 until 9) {
            handler.postDelayed({ play(ratchetId, 0.55f, 1.35f + rnd.nextFloat() * 0.3f) }, t)
            t += 30L + rnd.nextInt(12)
        }
        handler.postDelayed({ play(stopId, 0.7f, 1.1f) }, t + 20)
    }

    fun rewindSound() {
        val timings = LongArray(60) { if (it % 2 == 0) 20L else 5L }
        val amps = IntArray(60) { if (it % 2 == 0) 0 else 60 }
        vibrate(timings, amps)
        if (!enabled) return
        var t = 0L
        while (t < 1350) {
            handler.postDelayed({ play(ratchetId, 0.35f, 1.7f + rnd.nextFloat() * 0.3f) }, t)
            t += 24L + rnd.nextInt(14) + t / 90
        }
    }

    private var lastTick = 0L
    fun tick() {
        val now = System.currentTimeMillis()
        if (now - lastTick < 35) return
        lastTick = now
        vibrate(longArrayOf(0, 8), intArrayOf(0, 120))
        if (enabled) play(tickId, 0.35f, 1.4f)
    }

    /** Arranque y paro del motor de la cámara de cine. */
    fun recStart() {
        vibrate(longArrayOf(0, 30, 40, 20), intArrayOf(0, 200, 0, 120))
        if (enabled) { play(stopId, 0.9f, 0.8f); handler.postDelayed({ play(shutterId, 0.5f, 0.6f) }, 90) }
    }

    fun recStop() {
        vibrate(longArrayOf(0, 25), intArrayOf(0, 180))
        if (enabled) play(stopId, 0.9f, 0.7f)
    }

    private fun play(id: Int, vol: Float, rate: Float = 1f) {
        if (id != 0) pool.play(id, vol, vol, 1, 0, rate.coerceIn(0.5f, 2f))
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

}
