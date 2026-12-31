package de.phonerevive.app.capability

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.os.Build
import android.telephony.TelephonyManager
import de.phonerevive.app.AdminReceiver
import de.phonerevive.app.platform.AndroidRootShell
import de.phonerevive.core.entity.Command
import de.phonerevive.core.entity.EntityCategory
import de.phonerevive.core.entity.EntityKind
import de.phonerevive.core.entity.EntitySpec
import de.phonerevive.core.entity.StateClass
import de.phonerevive.core.runtime.HaClock
import de.phonerevive.core.util.Log
import java.net.InetSocketAddress
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Sicherheit im reinen Heimnetz:
 *  - prüft, ob das Gerät doch ins Internet kommt (sollte es nicht: Router/Firewall sperren),
 *  - warnt, wenn mobile Daten über eine SIM-Karte aktiv sind (Umgehung der Sperre),
 *  - stellt die Uhr nach Home Assistant (ohne Internet gibt es kein NTP).
 */
class NetworkGuardCapability(sat: SatelliteContext) : AppCapability(sat) {
    private val store = sat.config.store
    @Volatile private var checkInternet = store.getBool("guard.internet_check", true)
    @Volatile private var setClock = store.getBool("guard.set_clock", true)
    private var lastInternetCheck = 0L

    override fun start() {
        registry.register(EntitySpec("internet_reachable", "Internet erreichbar (sollte aus sein)", EntityKind.BINARY_SENSOR, deviceClass = "problem",
            icon = "mdi:web-off", category = EntityCategory.DIAGNOSTIC), false)
        registry.register(EntitySpec("mobile_data", "Mobile Daten aktiv", EntityKind.BINARY_SENSOR, deviceClass = "problem",
            icon = "mdi:signal-cellular-3", category = EntityCategory.DIAGNOSTIC), false)
        registry.register(EntitySpec("internet_check", "Internet-Sperre prüfen", EntityKind.SWITCH, category = EntityCategory.CONFIG, icon = "mdi:shield-check"), checkInternet) { c ->
            if (c is Command.SetBool) { checkInternet = c.value; store.putBool("guard.internet_check", c.value); registry.update("internet_check", c.value) }
        }
        registry.register(EntitySpec("clock_offset", "Uhr-Abweichung zu HA", EntityKind.SENSOR, unit = "s", accuracy = 0, stateClass = StateClass.MEASUREMENT,
            category = EntityCategory.DIAGNOSTIC, icon = "mdi:clock-alert"), 0f)
        registry.register(EntitySpec("set_clock", "Uhr nach HA stellen", EntityKind.SWITCH, category = EntityCategory.CONFIG, icon = "mdi:clock-check"), setClock) { c ->
            if (c is Command.SetBool) { setClock = c.value; store.putBool("guard.set_clock", c.value); registry.update("set_clock", c.value) }
        }
        sat.espHome?.timeListener = { epoch, tz -> sat.main.post { onHaTime(epoch, tz) } }
        sat.main.postDelayed({ tick() }, 20_000)
    }

    override fun stop() { sat.espHome?.timeListener = null }

    override fun tick() {
        registry.update("mobile_data", mobileDataActive())
        val now = System.currentTimeMillis()
        if (checkInternet && now - lastInternetCheck > 15 * 60_000L) {
            lastInternetCheck = now
            Thread({ val r = internetReachable(); sat.main.post { onInternet(r) } }, "net-check").start()
        }
        // Alle 6 h neu synchronisieren
        if (now % (6 * 3600_000L) < 30_000) sat.espHome?.requestTime()
    }

    private fun onInternet(reachable: Boolean) {
        registry.update("internet_reachable", reachable)
        if (reachable) Log.w("Guard", "Gerät erreicht das Internet. Für reinen Heimnetz-Betrieb im Router sperren (siehe docs/SICHERHEIT.md).")
    }

    /** TCP-Verbindungsversuch zu bekannten öffentlichen Adressen, ohne DNS und ohne Daten zu senden. */
    private fun internetReachable(): Boolean = listOf("1.1.1.1" to 443, "8.8.8.8" to 53, "9.9.9.9" to 443).any { (ip, port) ->
        runCatching { Socket().use { it.connect(InetSocketAddress(ip, port), 3000) }; true }.getOrDefault(false)
    }

    @Suppress("DEPRECATION")
    private fun mobileDataActive(): Boolean = runCatching {
        val tm = ctx.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager ?: return false
        tm.dataState == TelephonyManager.DATA_CONNECTED
    }.getOrDefault(false)

    private fun onHaTime(epoch: Long, tz: String) {
        val offset = HaClock.update(epoch, tz)
        registry.update("clock_offset", offset / 1000f)
        Log.i("Guard", "Zeit von HA: Abweichung ${offset / 1000} s" + if (tz.isNotEmpty()) ", Zeitzone $tz" else "")
        if (setClock && Math.abs(offset) > 5000) {
            if (setSystemTime(epoch * 1000, tz)) {
                HaClock.systemTimeCorrected()
                registry.update("clock_offset", 0f)
            }
        }
    }

    /** Systemzeit setzen: als Device Owner ab Android 9, sonst mit Root. */
    private fun setSystemTime(ms: Long, tz: String): Boolean {
        if (Build.VERSION.SDK_INT >= 28) {
            val dpm = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            if (runCatching { dpm.isDeviceOwnerApp(ctx.packageName) }.getOrDefault(false)) {
                val admin = AdminReceiver.component(ctx)
                val ok = runCatching { dpm.setTime(admin, ms) }.getOrDefault(false)
                if (tz.isNotEmpty() && TimeZone.getTimeZone(tz).id == tz) runCatching { dpm.setTimeZone(admin, tz) }
                if (ok) { Log.i("Guard", "Systemzeit gestellt (Device Owner)"); return true }
            }
        }
        if (AndroidRootShell.available) {
            val utc = SimpleDateFormat("yyyyMMdd.HHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))
            val cmds = buildList {
                if (tz.isNotEmpty() && TimeZone.getTimeZone(tz).id == tz) add("setprop persist.sys.timezone $tz")
                // toolbox (4.4) kennt -s JJJJMMTT.hhmmss, toybox (ab 6) „date -u @Sekunden“
                add("TZ=UTC date -s $utc || date -u @${ms / 1000}")
            }
            val (code, _) = AndroidRootShell.exec(cmds.joinToString("; "))
            if (code == 0) { Log.i("Guard", "Systemzeit gestellt (Root)"); return true }
        }
        return false
    }
}
