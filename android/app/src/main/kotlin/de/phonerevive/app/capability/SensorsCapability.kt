package de.phonerevive.app.capability

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import de.phonerevive.app.kiosk.KioskBus
import de.phonerevive.core.entity.Command
import de.phonerevive.core.entity.EntityCategory
import de.phonerevive.core.entity.EntityKind
import de.phonerevive.core.entity.EntitySpec
import de.phonerevive.core.entity.StateClass

/**
 * Licht (lx), Annäherung, Luftdruck (hPa) und Erschütterung.
 * Erschütterung eignet sich z. B., um zu erkennen, ob die Waschmaschine noch schleudert.
 */
class SensorsCapability(sat: SatelliteContext) : AppCapability(sat), SensorEventListener {
    private val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val light = sm.getDefaultSensor(Sensor.TYPE_LIGHT)
    private val proximity = sm.getDefaultSensor(Sensor.TYPE_PROXIMITY)
    private val pressure = sm.getDefaultSensor(Sensor.TYPE_PRESSURE)
    private val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private var lastLight = -1f
    private var lastLightAt = 0L
    private var lastPressureAt = 0L
    private var gravity = FloatArray(3)
    private var vibrationPeak = 0f
    private var lastVibrationAt = 0L
    @Volatile private var wakeOnProximity = sat.config.store.getBool("sensors.wake_on_proximity", true)
    @Volatile private var vibrationThreshold = sat.config.store.getFloat("sensors.vibration_threshold", 0.6f)

    override fun start() {
        if (light != null) {
            registry.register(EntitySpec("illuminance", "Helligkeit", EntityKind.SENSOR, unit = "lx", deviceClass = "illuminance", stateClass = StateClass.MEASUREMENT))
            sm.registerListener(this, light, SensorManager.SENSOR_DELAY_NORMAL)
        }
        if (proximity != null) {
            registry.register(EntitySpec("proximity", "Annäherung", EntityKind.BINARY_SENSOR, deviceClass = "occupancy", icon = "mdi:hand-wave"), false)
            registry.register(EntitySpec("wake_on_proximity", "Bildschirm bei Annäherung an", EntityKind.SWITCH, icon = "mdi:hand-wave", category = EntityCategory.CONFIG), wakeOnProximity) { c ->
                if (c is Command.SetBool) { wakeOnProximity = c.value; sat.config.store.putBool("sensors.wake_on_proximity", c.value); registry.update("wake_on_proximity", c.value) }
            }
            sm.registerListener(this, proximity, SensorManager.SENSOR_DELAY_NORMAL)
        }
        if (pressure != null) {
            registry.register(EntitySpec("pressure", "Luftdruck", EntityKind.SENSOR, unit = "hPa", deviceClass = "atmospheric_pressure", accuracy = 1, stateClass = StateClass.MEASUREMENT))
            sm.registerListener(this, pressure, SensorManager.SENSOR_DELAY_NORMAL)
        }
        if (accel != null) {
            registry.register(EntitySpec("vibration", "Erschütterung", EntityKind.BINARY_SENSOR, deviceClass = "vibration"), false)
            registry.register(EntitySpec("vibration_level", "Erschütterung Stärke", EntityKind.SENSOR, unit = "m/s²", accuracy = 2, stateClass = StateClass.MEASUREMENT, category = EntityCategory.DIAGNOSTIC))
            registry.register(EntitySpec("vibration_threshold", "Erschütterung Schwelle", EntityKind.NUMBER, unit = "m/s²", min = 0.05f, max = 5f, step = 0.05f, category = EntityCategory.CONFIG), vibrationThreshold) { c ->
                if (c is Command.SetNumber) { vibrationThreshold = c.value; sat.config.store.putFloat("sensors.vibration_threshold", c.value); registry.update("vibration_threshold", c.value) }
            }
            sm.registerListener(this, accel, SensorManager.SENSOR_DELAY_UI)
        }
    }

    override fun stop() { sm.unregisterListener(this) }

    override fun onSensorChanged(e: SensorEvent) {
        val now = System.currentTimeMillis()
        when (e.sensor.type) {
            Sensor.TYPE_LIGHT -> {
                val v = e.values[0]
                // Nur bei deutlicher Änderung oder alle 60 s senden
                if (lastLight < 0 || Math.abs(v - lastLight) > maxOf(5f, lastLight * 0.15f) || now - lastLightAt > 60_000) {
                    lastLight = v; lastLightAt = now
                    registry.update("illuminance", v)
                }
            }
            Sensor.TYPE_PROXIMITY -> {
                val near = e.values[0] < minOf(e.sensor.maximumRange, 5f)
                registry.update("proximity", near)
                if (near && wakeOnProximity && !KioskBus.screenOn) KioskBus.requestScreen?.invoke(true)
                if (near) KioskBus.touched()
            }
            Sensor.TYPE_PRESSURE -> if (now - lastPressureAt > 60_000) { lastPressureAt = now; registry.update("pressure", e.values[0]) }
            Sensor.TYPE_ACCELEROMETER -> {
                // Hochpass: Schwerkraft herausfiltern
                val a = 0.8f
                var mag = 0f
                for (i in 0..2) {
                    gravity[i] = a * gravity[i] + (1 - a) * e.values[i]
                    val lin = e.values[i] - gravity[i]
                    mag += lin * lin
                }
                mag = Math.sqrt(mag.toDouble()).toFloat()
                if (mag > vibrationPeak) vibrationPeak = mag
                if (mag > vibrationThreshold) lastVibrationAt = now
            }
        }
    }

    override fun tick() {
        if (accel == null) return
        registry.update("vibration_level", vibrationPeak)
        vibrationPeak = 0f
        // Erschütterung gilt 60 s nach dem letzten Ausschlag als beendet
        registry.update("vibration", System.currentTimeMillis() - lastVibrationAt < 60_000)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
