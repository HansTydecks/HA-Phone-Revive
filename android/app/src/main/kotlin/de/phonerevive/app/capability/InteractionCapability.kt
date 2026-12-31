package de.phonerevive.app.capability

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import de.phonerevive.app.kiosk.KioskBus
import de.phonerevive.app.platform.Sounds
import de.phonerevive.core.entity.ActionArg
import de.phonerevive.core.entity.ArgType
import de.phonerevive.core.entity.Command
import de.phonerevive.core.entity.DeviceAction
import de.phonerevive.core.entity.EntityCategory
import de.phonerevive.core.entity.EntityKind
import de.phonerevive.core.entity.EntitySpec

/**
 * Tasten und Gesten als HA-Ereignisse (Lautstärketasten, Doppeltippen, langes Drücken, Wischen,
 * Schütteln, Winken vor dem Annäherungssensor) sowie Popups aus HA (Türklingel mit Kamerabild,
 * Erinnerungen, Fragen mit Knöpfen).
 */
class InteractionCapability(sat: SatelliteContext, private val buttons: Boolean, private val popups: Boolean) : AppCapability(sat), SensorEventListener {
    private val store = sat.config.store
    private val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private var shakeCount = 0
    private var lastShakeAt = 0L
    private var lastShakeEvent = 0L
    private var nearSince = 0L
    private var proximityMax = 5f
    private var popupSeq = 0

    companion object {
        val GESTURES = listOf("taste_lauter", "taste_leiser", "doppeltipp", "langdruck", "wischen_links", "wischen_rechts", "schuetteln", "winken")
    }

    override fun start() {
        if (buttons) startButtons()
        if (popups) startPopups()
    }

    private fun startButtons() {
        registry.register(EntitySpec("gesture", "Taste/Geste", EntityKind.EVENT, options = GESTURES, icon = "mdi:gesture-tap-button"))
        val volKeys = store.getBool("buttons.volume_to_ha", false)
        KioskBus.volumeKeysToHa = volKeys
        registry.register(EntitySpec("volume_keys_to_ha", "Lautstärketasten an HA", EntityKind.SWITCH, category = EntityCategory.CONFIG, icon = "mdi:volume-vibrate"), volKeys) { c ->
            if (c is Command.SetBool) { KioskBus.volumeKeysToHa = c.value; store.putBool("buttons.volume_to_ha", c.value); registry.update("volume_keys_to_ha", c.value) }
        }
        KioskBus.gesture = { g -> sat.main.post { onGesture(g) } }
        sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_UI, sat.main) }
        sm.getDefaultSensor(Sensor.TYPE_PROXIMITY)?.let { proximityMax = it.maximumRange; sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL, sat.main) }
    }

    private fun onGesture(g: String) {
        registry.fireEvent("gesture", g)
        sat.haEvent("gesture", mapOf("gesture" to g))
    }

    override fun onSensorChanged(e: SensorEvent) {
        val now = System.currentTimeMillis()
        when (e.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> {
                val g = Math.sqrt((e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]).toDouble()) / SensorManager.GRAVITY_EARTH
                if (g > 2.3) {
                    shakeCount = if (now - lastShakeAt < 500) shakeCount + 1 else 1
                    lastShakeAt = now
                    // Drei kräftige Ausschläge kurz hintereinander, höchstens alle 3 s ein Ereignis
                    if (shakeCount >= 3 && now - lastShakeEvent > 3000) { lastShakeEvent = now; shakeCount = 0; onGesture("schuetteln") }
                }
            }
            Sensor.TYPE_PROXIMITY -> {
                val near = e.values[0] < proximityMax && e.values[0] < 3f
                if (near) nearSince = now
                else if (nearSince > 0 && now - nearSince in 80..1200) { nearSince = 0; onGesture("winken") } else nearSince = 0
            }
        }
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    private fun startPopups() {
        registry.register(EntitySpec("popup_answer", "Popup-Antwort", EntityKind.TEXT_SENSOR, icon = "mdi:message-reply"), "")
        registry.registerAction(DeviceAction("popup", listOf(
            ActionArg("titel", ArgType.STRING), ActionArg("text", ArgType.STRING), ActionArg("bild_url", ArgType.STRING),
            ActionArg("knoepfe", ArgType.STRING), ActionArg("dauer", ArgType.INT), ActionArg("bild_intervall", ArgType.INT),
            ActionArg("ton", ArgType.BOOL), ActionArg("id", ArgType.STRING),
        )) { a ->
            val id = (a["id"] as? String).orEmpty().ifEmpty { "p${++popupSeq}" }
            val p = KioskBus.Popup(
                id = id,
                title = (a["titel"] as? String).orEmpty(),
                message = (a["text"] as? String).orEmpty(),
                imageUrl = (a["bild_url"] as? String).orEmpty(),
                buttons = (a["knoepfe"] as? String).orEmpty().split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }.take(4),
                timeoutSec = ((a["dauer"] as? Int) ?: 60).coerceIn(0, 3600),
                refreshSec = ((a["bild_intervall"] as? Int) ?: 2).coerceIn(0, 60),
            )
            sat.main.post {
                sat.wakeScreen("popup")
                KioskBus.touched()
                bringKioskToFront()
                KioskBus.showPopup(p)
                if ((a["ton"] as? Boolean) == true) Sounds.chime()
            }
        })
        registry.registerAction(DeviceAction("popup_schliessen", listOf(ActionArg("id", ArgType.STRING))) { a ->
            sat.main.post { KioskBus.closePopup((a["id"] as? String).orEmpty()) }
        })
        KioskBus.popupAnswer = { id, button ->
            sat.main.post {
                val b = button ?: "(keine Antwort)"
                registry.update("popup_answer", b, force = true)
                sat.haEvent("popup", mapOf("id" to id, "button" to (button ?: ""), "answered" to (button != null).toString()))
            }
        }
    }

    private fun bringKioskToFront() {
        if (KioskBus.activityVisible) return
        runCatching {
            ctx.startActivity(android.content.Intent(ctx, de.phonerevive.app.kiosk.KioskActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }
    }

    override fun stop() {
        sm.unregisterListener(this)
        KioskBus.gesture = null
        KioskBus.popupAnswer = null
    }
}
