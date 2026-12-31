package de.phonerevive.app.capability

import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import de.phonerevive.app.AdminReceiver
import de.phonerevive.app.BuildConfig
import de.phonerevive.app.SatelliteService
import de.phonerevive.app.platform.AndroidRootShell
import de.phonerevive.app.platform.DeviceProbe
import de.phonerevive.app.platform.NetUtil
import de.phonerevive.app.update.UpdateManager
import de.phonerevive.core.entity.Command
import de.phonerevive.core.entity.EntityCategory
import de.phonerevive.core.entity.EntityKind
import de.phonerevive.core.entity.EntitySpec
import de.phonerevive.core.entity.StateClass
import de.phonerevive.core.profile.Profile
import de.phonerevive.core.util.Log

/** Diagnose, Profilwechsel, Neustart und Updates aus HA. */
class DeviceCapability(sat: SatelliteContext) : AppCapability(sat) {
    private val updater = UpdateManager(ctx, sat.config)
    private var lastUpdateCheck = 0L

    override fun start() {
        val diag = EntityCategory.DIAGNOSTIC
        registry.register(EntitySpec("app_version", "App-Version", EntityKind.TEXT_SENSOR, icon = "mdi:information", category = diag), BuildConfig.VERSION_NAME)
        registry.register(EntitySpec("android_version", "Android-Version", EntityKind.TEXT_SENSOR, icon = "mdi:android", category = diag),
            "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        registry.register(EntitySpec("ip_address", "IP-Adresse", EntityKind.TEXT_SENSOR, icon = "mdi:ip-network", category = diag))
        registry.register(EntitySpec("wifi_signal", "WLAN-Signal", EntityKind.SENSOR, unit = "dBm", deviceClass = "signal_strength", stateClass = StateClass.MEASUREMENT, category = diag))
        registry.register(EntitySpec("uptime", "Laufzeit", EntityKind.SENSOR, unit = "h", accuracy = 1, deviceClass = "duration", stateClass = StateClass.MEASUREMENT, category = diag))
        registry.register(EntitySpec("memory_free", "Freier Speicher", EntityKind.SENSOR, unit = "MB", stateClass = StateClass.MEASUREMENT, category = diag, icon = "mdi:memory"))
        registry.register(EntitySpec("last_crash", "Letzter Absturz", EntityKind.TEXT_SENSOR, icon = "mdi:bug", category = diag), sat.config.lastCrash)
        registry.register(EntitySpec("kiosk_mode", "Kiosk-Sperre", EntityKind.TEXT_SENSOR, icon = "mdi:lock-check", category = diag),
            if (DeviceProbe.isDeviceOwner(ctx)) "Device Owner" else if (isAdmin()) "Geräteadministrator" else "Startbildschirm")

        val profiles = Profile.values().map { it.title }
        registry.register(EntitySpec("profile", "Profil", EntityKind.SELECT, options = profiles, icon = "mdi:cellphone-cog", category = EntityCategory.CONFIG), sat.config.profile.title) { c ->
            if (c is Command.SetText) {
                val p = Profile.values().firstOrNull { it.title == c.value } ?: return@register
                if (p == sat.config.profile) return@register
                sat.config.profile = p
                sat.config.capabilities = de.phonerevive.core.profile.defaultCapabilities(p, DeviceProbe.probe(ctx, checkRoot = false))
                registry.update("profile", p.title)
                Log.i("Device", "Profil gewechselt auf ${p.title}, Dienst startet neu")
                sat.main.postDelayed({ SatelliteService.restart(ctx) }, 500)
            }
        }
        registry.register(EntitySpec("restart_app", "App neu starten", EntityKind.BUTTON, deviceClass = "restart", category = EntityCategory.CONFIG)) { c ->
            if (c is Command.Press) sat.main.postDelayed({ SatelliteService.restart(ctx) }, 300)
        }
        registry.register(EntitySpec("reboot", "Gerät neu starten", EntityKind.BUTTON, deviceClass = "restart", category = EntityCategory.CONFIG, icon = "mdi:restart-alert")) { c ->
            if (c is Command.Press) Thread { reboot() }.start()
        }
        registry.register(EntitySpec("update_available", "Update verfügbar", EntityKind.BINARY_SENSOR, deviceClass = "update", category = diag), false)
        registry.register(EntitySpec("latest_version", "Neueste Version", EntityKind.TEXT_SENSOR, icon = "mdi:new-box", category = diag))
        registry.register(EntitySpec("update_install", "Update installieren", EntityKind.BUTTON, deviceClass = "update", category = EntityCategory.CONFIG)) { c ->
            if (c is Command.Press) Thread { installUpdate() }.start()
        }
        registry.register(EntitySpec("update_url", "Update-Quelle (URL im Heimnetz)", EntityKind.TEXT, icon = "mdi:update", category = EntityCategory.CONFIG, textMaxLength = 255), sat.config.updateUrl) { c ->
            if (c is Command.SetText) { sat.config.updateUrl = c.value.trim(); registry.update("update_url", sat.config.updateUrl); Thread { checkUpdate() }.start() }
        }
        // HA kann ein Update auch direkt anstoßen: Aktion mit APK-Adresse im Heimnetz
        registry.registerAction(de.phonerevive.core.entity.DeviceAction("update_installieren", listOf(
            de.phonerevive.core.entity.ActionArg("apk_url", de.phonerevive.core.entity.ArgType.STRING),
            de.phonerevive.core.entity.ActionArg("version", de.phonerevive.core.entity.ArgType.STRING),
        )) { a ->
            val url = (a["apk_url"] as? String).orEmpty().trim()
            if (url.isNotEmpty()) Thread {
                val r = UpdateManager.Release((a["version"] as? String).orEmpty().ifEmpty { "999" }, url, "")
                runCatching { Log.i("Update", updater.install(r)) }.onFailure { Log.w("Update", "Installation fehlgeschlagen: $it") }
            }.start()
        })
        Thread { checkUpdate() }.start()
    }

    private fun isAdmin() = (ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager).isAdminActive(AdminReceiver.component(ctx))

    private fun reboot() {
        val dpm = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        if (Build.VERSION.SDK_INT >= 24 && DeviceProbe.isDeviceOwner(ctx)) {
            runCatching { dpm.reboot(AdminReceiver.component(ctx)); return }
        }
        if (AndroidRootShell.available) { AndroidRootShell.exec("reboot"); return }
        Log.w("Device", "Neustart braucht Device Owner (ab Android 7) oder Root")
    }

    private fun checkUpdate() {
        lastUpdateCheck = System.currentTimeMillis()
        try {
            val r = updater.check() ?: return
            registry.update("latest_version", r.version)
            registry.update("update_available", updater.isNewer(r))
        } catch (e: Exception) {
            Log.d("Update", "Prüfung fehlgeschlagen: ${e.message}")
        }
    }

    private fun installUpdate() {
        try {
            val r = updater.latest ?: updater.check() ?: return
            if (!updater.isNewer(r)) { Log.i("Update", "Bereits aktuell (${BuildConfig.VERSION_NAME})"); return }
            Log.i("Update", updater.install(r))
        } catch (e: Exception) {
            Log.w("Update", "Update fehlgeschlagen: $e")
        }
    }

    override fun tick() {
        registry.update("ip_address", NetUtil.ipAddress(ctx))
        NetUtil.wifiRssi(ctx)?.let { registry.update("wifi_signal", it.toFloat()) }
        registry.update("uptime", SystemClock.elapsedRealtime() / 3_600_000f)
        val mi = ActivityManager.MemoryInfo()
        (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
        registry.update("memory_free", (mi.availMem / 1_048_576).toFloat())
        if (System.currentTimeMillis() - lastUpdateCheck > 6 * 3_600_000L) Thread { checkUpdate() }.start()
    }
}
