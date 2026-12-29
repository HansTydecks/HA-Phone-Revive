package de.phonerevive.app.settings

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import de.phonerevive.app.BuildConfig
import de.phonerevive.app.Config
import de.phonerevive.app.SatelliteService
import de.phonerevive.app.platform.DeviceProbe
import de.phonerevive.app.platform.NetUtil
import de.phonerevive.app.ui.Ui
import de.phonerevive.app.update.UpdateManager
import de.phonerevive.app.wizard.WizardActivity

/** Admin-Bereich am Gerät (hinter der PIN). Normale Einstellungen laufen über HA. */
class SettingsActivity : Activity() {
    private lateinit var cfg: Config
    private lateinit var ui: Ui

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cfg = Config(this)
        ui = Ui(this)
        show()
    }

    private fun show() {
        val b = ui.column()
        b.addView(ui.title("Admin"))
        val sat = SatelliteService.current
        b.addView(ui.text("Version ${BuildConfig.VERSION_NAME} · ${cfg.friendlyName} (${cfg.nodeName})"))
        b.addView(ui.text("Profil: ${cfg.profile.title}"))
        b.addView(ui.text("Status: ${sat?.statusLine() ?: "Dienst läuft nicht"}"))
        b.addView(ui.text("IP: ${NetUtil.ipAddress(this)}"))
        if (cfg.espHomeKey.isNotEmpty()) { b.addView(ui.text("ESPHome-Schlüssel:")); b.addView(ui.mono(cfg.espHomeKey)) }
        if (cfg.has(de.phonerevive.core.profile.Capability.CAMERA)) b.addView(ui.text("Kamera-Stream: http://${NetUtil.ipAddress(this)}:${cfg.mjpegPort}/stream.mjpeg"))
        b.addView(ui.heading("Gerät"))
        DeviceProbe.summary(DeviceProbe.probe(this, checkRoot = false)).forEach { b.addView(ui.text("• $it", 13f)) }
        if (cfg.lastCrash.isNotEmpty()) { b.addView(ui.heading("Letzter Absturz")); b.addView(ui.mono(cfg.lastCrash.take(1500))) }

        b.addView(ui.heading("Aktionen"))
        val wide = LinearLayout.LayoutParams(-1, -2)
        b.addView(ui.button("Einrichtung erneut durchlaufen") { startActivity(Intent(this, WizardActivity::class.java)); finish() }, wide)
        b.addView(ui.button("Dienst neu starten") { SatelliteService.restart(this); Toast.makeText(this, "Startet neu …", Toast.LENGTH_SHORT).show() }, wide)
        b.addView(ui.button("Nach Update suchen") { checkUpdate() }, wide)
        b.addView(ui.button("Android-Einstellungen öffnen") { startActivity(Intent(Settings.ACTION_SETTINGS)) }, wide)
        b.addView(ui.button("WLAN-Einstellungen") { startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }, wide)
        b.addView(ui.button("App-Info (Berechtigungen)") { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }, wide)
        b.addView(ui.button("Neuen ESPHome-Schlüssel erzeugen") {
            AlertDialog.Builder(this).setMessage("Danach muss das Gerät in HA neu verbunden werden. Fortfahren?")
                .setPositiveButton("Ja") { _, _ -> cfg.espHomeKey = Config.newEspHomeKey(); SatelliteService.restart(this); show() }
                .setNegativeButton("Nein", null).show()
        }, wide)
        if (android.os.Build.VERSION.SDK_INT >= 21 && DeviceProbe.isDeviceOwner(this)) b.addView(ui.button("Device Owner aufgeben") {
            AlertDialog.Builder(this).setMessage("Kiosk-Sperre, stille Updates und Neustart aus HA gehen danach nicht mehr. Fortfahren?")
                .setPositiveButton("Ja") { _, _ ->
                    if (android.os.Build.VERSION.SDK_INT >= 21) runCatching {
                        stopLockTask()
                        @Suppress("DEPRECATION")
                        (getSystemService(DEVICE_POLICY_SERVICE) as android.app.admin.DevicePolicyManager).clearDeviceOwnerApp(packageName)
                    }.onFailure { Toast.makeText(this, "Fehler: ${it.message}", Toast.LENGTH_LONG).show() }
                    show()
                }.setNegativeButton("Nein", null).show()
        }, wide)
        b.addView(ui.button("Zurück zum Kiosk") { finish() }, wide)
        setContentView(ScrollView(this).apply { setBackgroundColor(0xFFFFFFFF.toInt()); addView(b) })
    }

    private fun checkUpdate() {
        val um = UpdateManager(this, cfg)
        Toast.makeText(this, "Suche …", Toast.LENGTH_SHORT).show()
        Thread {
            val msg = try {
                val r = um.check()
                when {
                    r == null -> "Keine Version gefunden"
                    !um.isNewer(r) -> "Aktuell (${BuildConfig.VERSION_NAME})"
                    else -> um.install(r)
                }
            } catch (e: Exception) { "Fehler: ${e.message}" }
            runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }
        }.start()
    }
}
