package de.phonerevive.app.capability

import de.phonerevive.app.platform.Microphone
import de.phonerevive.core.entity.Command
import de.phonerevive.core.entity.EntityCategory
import de.phonerevive.core.entity.EntityKind
import de.phonerevive.core.entity.EntitySpec
import de.phonerevive.core.entity.StateClass

/**
 * Geräuschpegel im Raum. Misst alle 10 s für 2 s und meldet Mittel- und Spitzenwert.
 * Angegeben in dB SPL (grob geschätzt: dBFS + 94; je nach Mikrofon ±10 dB).
 */
class SoundLevelCapability(sat: SatelliteContext) : AppCapability(sat) {
    private var sum = 0.0
    private var count = 0
    private var peak = -90.0
    @Volatile private var loudThreshold = sat.config.store.getFloat("sound.loud_threshold", 70f)
    private var measuring = false
    private val listener = Microphone.Listener { pcm, len ->
        val db = Microphone.dbfs(pcm, len) + 94
        synchronized(this) { sum += db; count++; if (db > peak) peak = db }
    }
    private val cycle = object : Runnable {
        override fun run() {
            if (!measuring) {
                measuring = true
                Microphone.add(listener)
                sat.main.postDelayed(this, 2000)
            } else {
                measuring = false
                Microphone.remove(listener)
                publish()
                sat.main.postDelayed(this, 8000)
            }
        }
    }

    override fun start() {
        sat.soundLevel = this
        registry.register(EntitySpec("sound_level", "Geräuschpegel", EntityKind.SENSOR, unit = "dB", deviceClass = "sound_pressure", accuracy = 0, stateClass = StateClass.MEASUREMENT))
        registry.register(EntitySpec("sound_peak", "Geräusch Spitze", EntityKind.SENSOR, unit = "dB", deviceClass = "sound_pressure", accuracy = 0, stateClass = StateClass.MEASUREMENT))
        registry.register(EntitySpec("loud_noise", "Lautes Geräusch", EntityKind.BINARY_SENSOR, deviceClass = "sound"), false)
        registry.register(EntitySpec("loud_threshold", "Laut ab", EntityKind.NUMBER, unit = "dB", min = 40f, max = 110f, step = 1f, category = EntityCategory.CONFIG), loudThreshold) { c ->
            if (c is Command.SetNumber) { loudThreshold = c.value; sat.config.store.putFloat("sound.loud_threshold", c.value); registry.update("loud_threshold", c.value) }
        }
        sat.main.postDelayed(cycle, 3000)
    }

    override fun stop() {
        sat.main.removeCallbacks(cycle)
        Microphone.remove(listener)
        sat.soundLevel = null
    }

    private fun publish() {
        val (avg, pk) = synchronized(this) {
            val r = (if (count == 0) Double.NaN else sum / count) to peak
            sum = 0.0; count = 0; peak = -90.0
            r
        }
        if (avg.isNaN()) return
        registry.update("sound_level", avg.toFloat())
        registry.update("sound_peak", pk.toFloat())
        registry.update("loud_noise", pk >= loudThreshold)
    }
}
