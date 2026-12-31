package de.phonerevive.app.capability

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import de.phonerevive.core.entity.Command
import de.phonerevive.core.entity.EntityCategory
import de.phonerevive.core.entity.EntityKind
import de.phonerevive.core.entity.EntitySpec
import de.phonerevive.core.entity.StateClass
import de.phonerevive.core.sensor.MagneticContact

/**
 * Tür-/Fensterkontakt über den Magnetsensor: Handy an den Rahmen, Magnet an die Tür,
 * bei geschlossener Tür „Kalibrieren“ drücken.
 */
class DoorContactCapability(sat: SatelliteContext) : AppCapability(sat), SensorEventListener {
    private val store = sat.config.store
    private val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val contact = MagneticContact(store.getFloat("door.threshold", 15f))
    private var lastPublish = 0L

    override fun start() {
        store.getString("door.base", "").split(',').mapNotNull { it.toFloatOrNull() }.takeIf { it.size == 3 }?.let { contact.restore(it.toFloatArray()) }
        registry.register(EntitySpec("door", "Tür/Fenster", EntityKind.BINARY_SENSOR, deviceClass = "door"), false)
        registry.register(EntitySpec("door_field", "Magnetfeld-Abweichung", EntityKind.SENSOR, unit = "µT", accuracy = 1, stateClass = StateClass.MEASUREMENT,
            category = EntityCategory.DIAGNOSTIC, icon = "mdi:magnet"), 0f)
        registry.register(EntitySpec("door_calibrate", "Türkontakt kalibrieren (Tür zu)", EntityKind.BUTTON, category = EntityCategory.CONFIG, icon = "mdi:magnet-on")) { c ->
            if (c is Command.Press) calibrate()
        }
        registry.register(EntitySpec("door_threshold", "Türkontakt Schwelle", EntityKind.NUMBER, unit = "µT", min = 3f, max = 200f, step = 1f, category = EntityCategory.CONFIG),
            contact.thresholdUt) { c ->
            if (c is Command.SetNumber) { contact.thresholdUt = c.value; store.putFloat("door.threshold", c.value); registry.update("door_threshold", c.value) }
        }
        registry.register(EntitySpec("door_calibrated", "Türkontakt kalibriert", EntityKind.BINARY_SENSOR, category = EntityCategory.DIAGNOSTIC), contact.calibrated)
        sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL, sat.main) }
    }

    override fun stop() { sm.unregisterListener(this) }

    /** Ruhewert übernehmen; vom Wizard und aus HA aufrufbar. */
    fun calibrate(): Boolean {
        val b = contact.calibrate() ?: return false
        store.putString("door.base", b.joinToString(","))
        registry.update("door_calibrated", true)
        registry.update("door", false)
        return true
    }

    override fun onSensorChanged(e: SensorEvent) {
        if (contact.onSample(e.values[0], e.values[1], e.values[2])) {
            registry.update("door", contact.open)
            sat.haEvent("door", mapOf("state" to if (contact.open) "offen" else "zu"))
        }
        val now = System.currentTimeMillis()
        if (contact.calibrated && now - lastPublish > 10_000) { lastPublish = now; registry.update("door_field", contact.deviation) }
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}
}
