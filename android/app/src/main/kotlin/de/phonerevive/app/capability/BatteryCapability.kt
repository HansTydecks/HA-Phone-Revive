package de.phonerevive.app.capability

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager as AndroidBattery
import de.phonerevive.app.platform.AndroidRootShell
import de.phonerevive.core.battery.BatterySnapshot
import de.phonerevive.core.battery.RootChargeControl
import de.phonerevive.core.entity.Command
import de.phonerevive.core.entity.EntityCategory
import de.phonerevive.core.entity.EntityKind
import de.phonerevive.core.entity.EntitySpec
import de.phonerevive.core.runtime.BatteryManager
import de.phonerevive.core.runtime.ComputeManager
import de.phonerevive.core.util.Log

/** Liest den Akku über ACTION_BATTERY_CHANGED und füttert Akku- und Rechen-Manager. */
class BatteryCapability(sat: SatelliteContext, private val compute: ComputeManager?) : AppCapability(sat) {
    val root: RootChargeControl? = if (sat.config.store.getBool("charge.use_root", true) && AndroidRootShell.available) RootChargeControl(AndroidRootShell) else null
    val manager = BatteryManager(registry, sat.config.store, sat.bridge, root)
    @Volatile var last: BatterySnapshot? = null
        private set

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { handle(intent) }
    }

    override fun start() {
        restoreRootSwitch()
        manager.solarSurplus = { compute?.surplus == true }
        manager.registerEntities()
        if (root != null) {
            registry.register(EntitySpec("charge_detect_root", "Root-Ladeschalter suchen", EntityKind.BUTTON, icon = "mdi:magnify", category = EntityCategory.CONFIG)) { c ->
                if (c is Command.Press) Thread { detectRootSwitch() }.start()
            }
        }
        ctx.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let { handle(it) }
    }

    override fun stop() {
        runCatching { ctx.unregisterReceiver(receiver) }
        // Laden nie gesperrt zurücklassen
        root?.setCharging(true)
    }

    override fun tick() {
        ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let { handle(it) }
    }

    private fun restoreRootSwitch() {
        val path = sat.config.store.getString("charge.root_switch", "")
        if (root == null || path.isEmpty()) return
        RootChargeControl.CANDIDATES.firstOrNull { it.path == path }?.let { root.use(it) }
    }

    /** Sucht den Ladeschalter. Das Netzteil muss dafür angeschlossen sein. */
    fun detectRootSwitch(): String {
        val r = root ?: return "Kein Root"
        root.use(null)
        val found = r.detect({ last?.charging == true || readNow()?.charging == true })
        sat.config.store.putString("charge.root_switch", found?.path ?: "")
        last?.let { manager.onBattery(it) }
        return found?.toString() ?: "Kein funktionierender Schalter gefunden (Netzteil angeschlossen?)"
    }

    private fun readNow(): BatterySnapshot? = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let { parse(it) }

    private fun parse(i: Intent): BatterySnapshot {
        val level = i.getIntExtra(AndroidBattery.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(AndroidBattery.EXTRA_SCALE, 100).takeIf { it > 0 } ?: 100
        val plugged = i.getIntExtra(AndroidBattery.EXTRA_PLUGGED, 0) != 0
        val status = i.getIntExtra(AndroidBattery.EXTRA_STATUS, AndroidBattery.BATTERY_STATUS_UNKNOWN)
        val temp = i.getIntExtra(AndroidBattery.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        val health = when (i.getIntExtra(AndroidBattery.EXTRA_HEALTH, 0)) {
            AndroidBattery.BATTERY_HEALTH_GOOD -> "good"
            AndroidBattery.BATTERY_HEALTH_OVERHEAT -> "overheat"
            AndroidBattery.BATTERY_HEALTH_DEAD -> "dead"
            AndroidBattery.BATTERY_HEALTH_OVER_VOLTAGE -> "over_voltage"
            AndroidBattery.BATTERY_HEALTH_COLD -> "cold"
            AndroidBattery.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> "failure"
            else -> "unknown"
        }
        return BatterySnapshot(
            level = if (level < 0) 0 else level * 100 / scale,
            plugged = plugged,
            charging = status == AndroidBattery.BATTERY_STATUS_CHARGING || status == AndroidBattery.BATTERY_STATUS_FULL && plugged,
            temperatureC = if (temp == Int.MIN_VALUE) Float.NaN else temp / 10f,
            voltageMv = i.getIntExtra(AndroidBattery.EXTRA_VOLTAGE, 0).let { if (it in 1..20) it * 1000 else it },
            health = health,
        )
    }

    private fun handle(i: Intent) {
        val b = parse(i)
        last = b
        try {
            manager.onBattery(b)
            compute?.onBattery(b)
        } catch (e: Exception) {
            Log.w("Battery", "Fehler: $e")
        }
    }
}
