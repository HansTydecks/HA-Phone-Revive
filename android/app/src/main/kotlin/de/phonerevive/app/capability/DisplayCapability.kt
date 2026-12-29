package de.phonerevive.app.capability

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import de.phonerevive.app.AdminReceiver
import de.phonerevive.app.kiosk.KioskActivity
import de.phonerevive.app.kiosk.KioskBus
import de.phonerevive.core.entity.Command
import de.phonerevive.core.entity.EntityCategory
import de.phonerevive.core.entity.EntityKind
import de.phonerevive.core.entity.EntitySpec
import de.phonerevive.core.entity.LightState

/**
 * Bildschirm als Licht-Entity (an/aus, Helligkeit), Anzeige-Modus, Dashboard-URL, Timeout.
 * Ausschalten: mit Geräteadministrator über lockNow(), sonst abdunkeln.
 */
class DisplayCapability(sat: SatelliteContext, private val dashboard: Boolean) : AppCapability(sat) {
    private val cfg = sat.config
    private val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val dpm = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager

    override fun start() {
        KioskBus.lockWhenOff = cfg.store.getBool("display.lock_when_off", !cfg.profile.screenOffByDefault)
        KioskBus.brightness = cfg.store.getFloat("display.brightness", 0.8f)
        val initialOn = !cfg.profile.screenOffByDefault
        KioskBus.screenOn = initialOn

        registry.register(EntitySpec("screen", "Bildschirm", EntityKind.LIGHT, icon = "mdi:tablet"), LightState(initialOn, KioskBus.brightness)) { c ->
            if (c is Command.SetLight) setScreen(c.on ?: true, c.brightness)
        }
        registry.register(EntitySpec("screen_lock_when_off", "Bildschirm aus sperrt Gerät", EntityKind.SWITCH, icon = "mdi:lock", category = EntityCategory.CONFIG), KioskBus.lockWhenOff) { c ->
            if (c is Command.SetBool) { KioskBus.lockWhenOff = c.value; cfg.store.putBool("display.lock_when_off", c.value); registry.update("screen_lock_when_off", c.value) }
        }
        registry.register(EntitySpec("screen_timeout", "Bildschirm-Timeout", EntityKind.NUMBER, unit = "s", min = 0f, max = 3600f, step = 10f, icon = "mdi:timer-outline", category = EntityCategory.CONFIG), cfg.screenTimeoutSec.toFloat()) { c ->
            if (c is Command.SetNumber) { cfg.screenTimeoutSec = c.value.toInt(); registry.update("screen_timeout", c.value) }
        }
        registry.register(EntitySpec("in_use", "Wird bedient", EntityKind.BINARY_SENSOR, deviceClass = "occupancy", icon = "mdi:gesture-tap"), false)

        if (dashboard) {
            registry.register(EntitySpec("dashboard_url", "Dashboard-URL", EntityKind.TEXT, icon = "mdi:web", category = EntityCategory.CONFIG, textMaxLength = 255), cfg.dashboardUrl) { c ->
                if (c is Command.SetText) { cfg.dashboardUrl = c.value; registry.update("dashboard_url", cfg.dashboardUrl); KioskBus.displayChanged() }
            }
            val modes = listOf("web", "lite", "image", "blank")
            registry.register(EntitySpec("display_mode", "Anzeige", EntityKind.SELECT, options = modes, icon = "mdi:monitor-dashboard", category = EntityCategory.CONFIG), cfg.displayMode) { c ->
                if (c is Command.SetText && c.value in modes) { cfg.displayMode = c.value; registry.update("display_mode", c.value); KioskBus.displayChanged() }
            }
            registry.register(EntitySpec("panel_entities", "Lite-Panel Entities", EntityKind.TEXT, icon = "mdi:view-grid", category = EntityCategory.CONFIG), cfg.panelEntities) { c ->
                if (c is Command.SetText) { cfg.panelEntities = c.value; registry.update("panel_entities", cfg.panelEntities); KioskBus.displayChanged() }
            }
            registry.register(EntitySpec("image_url", "Bild-URL", EntityKind.TEXT, icon = "mdi:image", category = EntityCategory.CONFIG), cfg.imageUrl) { c ->
                if (c is Command.SetText) { cfg.imageUrl = c.value; registry.update("image_url", cfg.imageUrl); KioskBus.displayChanged() }
            }
            registry.register(EntitySpec("reload", "Dashboard neu laden", EntityKind.BUTTON, icon = "mdi:refresh")) { c ->
                if (c is Command.Press) KioskBus.reload()
            }
        }
        KioskBus.requestScreen = { on -> if (on != KioskBus.screenOn) setScreen(on, null) }
        if (!initialOn) setScreen(false, null)
    }

    override fun stop() { KioskBus.requestScreen = null }

    fun setScreen(on: Boolean, brightness: Float?) {
        KioskBus.setScreen(on, brightness)
        if (brightness != null) sat.config.store.putFloat("display.brightness", KioskBus.brightness)
        registry.update("screen", LightState(on, KioskBus.brightness))
        if (on) {
            KioskBus.touched()
            wake()
            sat.main.post {
                runCatching { ctx.startActivity(Intent(ctx, KioskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)) }
            }
        } else if (KioskBus.lockWhenOff && dpm.isAdminActive(AdminReceiver.component(ctx))) {
            runCatching { dpm.lockNow() }
        }
    }

    @Suppress("DEPRECATION")
    private fun wake() {
        val wl = pm.newWakeLock(PowerManager.FULL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE, "phonerevive:wake")
        wl.acquire(5000)
    }

    override fun tick() {
        registry.update("in_use", KioskBus.inUse())
        // Timeout: nach x Sekunden ohne Bedienung oder Bewegung ausschalten
        val t = cfg.screenTimeoutSec
        if (t > 0 && KioskBus.screenOn && System.currentTimeMillis() - KioskBus.lastInteraction > t * 1000L) setScreen(false, null)
    }
}
