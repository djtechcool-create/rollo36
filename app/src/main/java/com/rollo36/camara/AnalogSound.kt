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
 * Sonidos y vibración mecánicos: grabaciones de una réflex de película (obturador, arrastre, tope)
 * tocadas con SoundPool por el canal de multimedia, que no se silencia con el modo vibración.
 */
class AnalogSound(private val ctx: Context) {
    private val rnd = Random(36)
    var enabled = true

    private val pool: SoundPool? = runCatching {
        SoundPool.Builder()
            .setMaxStreams(6)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            ).build()
    }.getOrNull()

    private var shutterId = 0
    private var shutter2Id = 0
    private var driveId = 0
    private var stopId = 0
    private var tickId = 0
    private var alt = false
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= 31) {
        (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    init {
        // grabaciones reales de una réflex de película (ver SONIDOS-LICENCIA.txt)
        shutterId = pool?.load(ctx, R.raw.obturador, 1) ?: 0
        shutter2Id = pool?.load(ctx, R.raw.obturador2, 1) ?: 0
        driveId = pool?.load(ctx, R.raw.arrastre, 1) ?: 0
        stopId = pool?.load(ctx, R.raw.tope, 1) ?: 0
        tickId = pool?.load(ctx, R.raw.clic, 1) ?: 0
    }

    // ---------------------------------------------------------------- reproducir

    fun shutter(exposureSec: Double) {
        // espejo arriba + cortinilla ... espejo abajo
        val gapMs = (exposureSec.coerceIn(0.012, 1.0) * 1000).toLong()
        vibrate(longArrayOf(0, 18, gapMs, 12), intArrayOf(0, 255, 0, 160))
        if (!enabled) return
        alt = !alt
        play(if (alt) shutterId else shutter2Id, 1f, 0.97f + rnd.nextFloat() * 0.06f)
    }

    /** Avance de película: engranajes arrastrando y el tope al final de la carrera. */
    fun wind() {
        val timings = LongArray(20) { if (it % 2 == 0) 24L else 6L }
        val amps = IntArray(20) { if (it % 2 == 0) 0 else 70 }
        vibrate(timings, amps)
        if (!enabled) return
        play(driveId, 0.75f, 1.05f + rnd.nextFloat() * 0.1f)
        handler.postDelayed({ play(stopId, 0.9f, 1f) }, 290)
    }

    /** Pequeño trinquete mientras se mueve la palanca (solo vibración, muy suave). */
    fun ratchet() {
        vibrate(longArrayOf(0, 6), intArrayOf(0, 70))
    }

    fun rewindSound() {
        val timings = LongArray(60) { if (it % 2 == 0) 20L else 5L }
        val amps = IntArray(60) { if (it % 2 == 0) 0 else 60 }
        vibrate(timings, amps)
        if (!enabled) return
        var t = 0L
        var r = 1.5f
        repeat(5) {
            val rate = r
            handler.postDelayed({ play(driveId, 0.45f, rate) }, t)
            t += 230; r += 0.08f
        }
        handler.postDelayed({ play(stopId, 0.6f, 1.2f) }, t + 40)
    }

    private var lastTick = 0L
    fun tick() {
        val now = System.currentTimeMillis()
        if (now - lastTick < 35) return
        lastTick = now
        vibrate(longArrayOf(0, 8), intArrayOf(0, 120))
        if (enabled) play(tickId, 0.3f, 1f + rnd.nextFloat() * 0.15f)
    }

    /** Arranque y paro del motor de la cámara de cine. */
    fun recStart() {
        vibrate(longArrayOf(0, 30, 40, 20), intArrayOf(0, 200, 0, 120))
        if (enabled) { play(stopId, 0.9f, 0.85f); handler.postDelayed({ play(driveId, 0.5f, 0.7f) }, 60) }
    }

    fun recStop() {
        vibrate(longArrayOf(0, 25), intArrayOf(0, 180))
        if (enabled) play(stopId, 0.9f, 0.7f)
    }

    private fun play(id: Int, vol: Float, rate: Float = 1f) {
        if (id != 0) pool?.play(id, vol, vol, 1, 0, rate.coerceIn(0.5f, 2f))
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

    fun release() { pool?.release() }

}
