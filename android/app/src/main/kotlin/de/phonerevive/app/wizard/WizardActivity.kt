package de.phonerevive.app.wizard

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import de.phonerevive.app.AdminReceiver
import de.phonerevive.app.WatchdogReceiver
import de.phonerevive.app.Config
import de.phonerevive.app.SatelliteService
import de.phonerevive.app.kiosk.KioskActivity
import de.phonerevive.app.platform.DeviceProbe
import de.phonerevive.app.platform.NetUtil
import de.phonerevive.app.ui.Ui
import de.phonerevive.core.compute.BoincProjects
import de.phonerevive.core.profile.Capability
import de.phonerevive.core.profile.DeviceFeatures
import de.phonerevive.core.profile.Profile
import de.phonerevive.core.profile.defaultCapabilities

/**
 * Einrichtung in wenigen Schritten. Danach läuft alles über Home Assistant;
 * am Gerät bleibt nur der PIN-geschützte Admin-Zugang.
 */
class WizardActivity : Activity() {
    private lateinit var cfg: Config
    private lateinit var ui: Ui
    private lateinit var features: DeviceFeatures
    private var step = 0
    private var profile = Profile.WALL_PANEL
    private var caps: MutableSet<Capability> = mutableSetOf()
    private val steps = listOf(::stepWelcome, ::stepProfile, ::stepCapabilities, ::stepConnection, ::stepDisplay, ::stepBattery, ::stepCompute, ::stepPermissions, ::stepDone)
    /** Wird beim Verlassen eines Schritts aufgerufen, um Eingaben zu übernehmen. */
    private var commit: (() -> Boolean)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cfg = Config(this)
        ui = Ui(this)
        features = DeviceProbe.probe(this, checkRoot = false)
        profile = cfg.profile
        caps = if (cfg.setupDone) cfg.capabilities.toMutableSet() else defaultCapabilities(profile, features).toMutableSet()
        Thread {
            val withRoot = DeviceProbe.probe(this, checkRoot = true)
            runOnUiThread { features = withRoot; if (step == 0 || step == 5) show() }
        }.start()
        show()
    }

    private fun show() {
        val body = ui.column()
        commit = null
        steps[step](body)
        val nav = ui.row()
        if (step > 0) nav.addView(ui.button("Zurück") { step--; show() }, LinearLayout.LayoutParams(0, -2, 1f))
        if (step < steps.size - 1) nav.addView(ui.button("Weiter") {
            if (commit?.invoke() != false) { step++; show() }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        body.addView(ui.spacer(20))
        body.addView(nav, LinearLayout.LayoutParams(-1, -2))
        body.addView(ui.text("Schritt ${step + 1} von ${steps.size}", 12f))
        setContentView(ScrollView(this).apply { setBackgroundColor(0xFFFFFFFF.toInt()); addView(body) })
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (step > 0) { step--; show() } else super.onBackPressed()
    }

    // ---------- Schritte ----------

    private fun stepWelcome(b: LinearLayout) {
        b.addView(ui.title("Phone Revive"))
        b.addView(ui.text("Dieses Gerät wird ein Satellit für Home Assistant: Dashboard, Kamera, Sensoren, Lautsprecher, Sprachassistent, Bluetooth-Proxy oder Rechenknoten bei Sonnenstrom. Der Akku bleibt dabei zwischen 20 und 80 %."))
        b.addView(ui.heading("Was dieses Gerät kann"))
        DeviceProbe.summary(features).forEach { b.addView(ui.text("• $it")) }
        b.addView(ui.heading("Netzwerk"))
        val ssid = NetUtil.wifiSsid(this)
        b.addView(ui.text("IP-Adresse: ${NetUtil.ipAddress(this)}" + if (ssid.isNotEmpty() && ssid != "<unknown ssid>") "  ·  WLAN: $ssid" else ""))
        if (NetUtil.ipAddress(this) == "0.0.0.0") {
            b.addView(ui.text("Kein Netzwerk! Bitte zuerst mit dem WLAN verbinden.", color = 0xFFC62828.toInt()))
            // Seite neu aufbauen, sobald das Netz da ist (WLAN kommt nach dem Booten oft erst später)
            b.postDelayed({ if (step == 0 && !isFinishing) show() }, 5_000)
        }
    }

    private fun stepProfile(b: LinearLayout) {
        b.addView(ui.title("Wofür ist das Gerät?"))
        b.addView(ui.text("Das Profil legt nur die Startwerte fest. Alles lässt sich später in Home Assistant ändern."))
        val opts = Profile.values().map { it.id to "${it.title}\n${it.description}" }
        b.addView(ui.radioGroup(opts, profile.id) { id ->
            val p = Profile.fromId(id)
            if (p != profile) { profile = p; caps = defaultCapabilities(p, features).toMutableSet() }
        })
    }

    private fun stepCapabilities(b: LinearLayout) {
        b.addView(ui.title("Fähigkeiten"))
        b.addView(ui.text("Vorauswahl für „${profile.title}“. Ausgegraut = nicht vorhanden auf diesem Gerät."))
        val boxes = Capability.values().map { c ->
            val supported = features.supports(c)
            val box = ui.check("${c.label}: ${c.description}", c in caps && supported, supported)
            b.addView(box)
            c to box
        }
        commit = {
            caps = boxes.filter { it.second.isChecked }.map { it.first }.toMutableSet()
            true
        }
    }

    private fun stepConnection(b: LinearLayout) {
        b.addView(ui.title("Verbindung zu Home Assistant"))
        var protocol = cfg.protocol
        val mqttBox = ui.column(0)
        b.addView(ui.radioGroup(listOf(
            "esphome" to "ESPHome (empfohlen): HA findet das Gerät automatisch, mit Sprachassistent und Bluetooth-Proxy",
            "mqtt" to "MQTT: über einen vorhandenen Broker (z. B. Mosquitto-Add-on)",
            "both" to "Beides",
        ), protocol) { protocol = it; mqttBox.visibility = if (it == "esphome") View.GONE else View.VISIBLE })

        b.addView(ui.heading("Gerät"))
        val name = ui.labeled(b, "Anzeigename in HA", ui.input("z. B. Flur-Panel", cfg.friendlyName)) as EditText
        val node = ui.labeled(b, "Technischer Name (klein, ohne Leerzeichen)", ui.input("flur-panel", cfg.nodeName)) as EditText
        val area = ui.labeled(b, "Bereich (optional)", ui.input("z. B. Flur", cfg.area)) as EditText

        b.addView(mqttBox)
        mqttBox.addView(ui.heading("MQTT-Broker"))
        val host = ui.labeled(mqttBox, "Adresse", ui.input("192.168.1.10 oder homeassistant.local", cfg.mqttHost)) as EditText
        val port = ui.labeled(mqttBox, "Port", ui.input("1883", cfg.mqttPort.toString(), InputType.TYPE_CLASS_NUMBER)) as EditText
        val user = ui.labeled(mqttBox, "Benutzer", ui.input("", cfg.mqttUser)) as EditText
        val pass = ui.labeled(mqttBox, "Passwort", ui.input("", cfg.mqttPassword, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)) as EditText
        mqttBox.addView(ui.text("Für Dashboard-Werte im Lite-Panel braucht HA zusätzlich mqtt_statestream (siehe Doku).", 13f))
        mqttBox.visibility = if (protocol == "esphome") View.GONE else View.VISIBLE

        val encrypt = ui.check("ESPHome-Verbindung verschlüsseln (empfohlen)", cfg.espHomeKey.isNotEmpty() || !cfg.setupDone)
        b.addView(encrypt)

        commit = commit@{
            if (name.text.isBlank()) { name.error = "Bitte einen Namen eingeben"; return@commit false }
            if (protocol != "esphome" && host.text.isBlank()) { host.error = "Broker-Adresse fehlt"; return@commit false }
            cfg.protocol = protocol
            cfg.friendlyName = name.text.toString().trim()
            cfg.nodeName = node.text.toString().ifBlank { name.text.toString() }
            cfg.area = area.text.toString().trim()
            cfg.mqttHost = host.text.toString().trim()
            cfg.mqttPort = port.text.toString().toIntOrNull() ?: 1883
            cfg.mqttUser = user.text.toString().trim()
            cfg.mqttPassword = pass.text.toString()
            cfg.espHomeKey = if (encrypt.isChecked) cfg.espHomeKey.ifEmpty { Config.newEspHomeKey() } else ""
            true
        }
    }

    private fun stepDisplay(b: LinearLayout) {
        b.addView(ui.title("Anzeige und Admin-PIN"))
        var mode = cfg.displayMode
        val url = ui.input("http://homeassistant.local:8123/lovelace/0?kiosk", cfg.dashboardUrl, InputType.TYPE_TEXT_VARIATION_URI)
        if (Capability.DASHBOARD in caps) {
            val modes = mutableListOf("web" to "HA-Dashboard (WebView)", "lite" to "Lite-Panel (nativ, für alte Geräte)", "image" to "Bild (z. B. Kalender-Rendering, Bilderrahmen)", "blank" to "Nichts (schwarz)")
            if (!features.canRunHaFrontend) {
                b.addView(ui.text("Hinweis: Die WebView dieses Geräts (Chromium ${features.webViewMajor}) ist für das HA-Frontend zu alt. Empfohlen: Lite-Panel.", color = 0xFFE65100.toInt()))
                if (!cfg.setupDone) mode = "lite"
            }
            b.addView(ui.radioGroup(modes, mode) { mode = it })
            ui.labeled(b, "Dashboard-URL (mit ?kiosk für Vollbild, braucht kiosk-mode aus HACS)", url)
            b.addView(ui.text("Lite-Panel-Kacheln und Bild-URL stellst du später in HA ein.", 13f))
        } else {
            b.addView(ui.text("Für dieses Profil bleibt der Bildschirm normalerweise aus. Er lässt sich in HA einschalten."))
        }
        b.addView(ui.heading("Admin-PIN"))
        b.addView(ui.text("Admin-Zugang am Gerät: 5× schnell oben links tippen, dann PIN eingeben."))
        val pin = ui.input("mind. 4 Ziffern", cfg.adminPin, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        b.addView(pin)
        commit = commit@{
            if (pin.text.length < 4) { pin.error = "Mindestens 4 Ziffern"; return@commit false }
            cfg.adminPin = pin.text.toString()
            cfg.displayMode = mode
            cfg.dashboardUrl = url.text.toString().trim()
            true
        }
    }

    private fun stepBattery(b: LinearLayout) {
        b.addView(ui.title("Akkuschutz"))
        b.addView(ui.text("Dauerhaft am Netz und voll geladen altern Akkus schnell und können sich aufblähen. Die App hält den Akku daher standardmäßig zwischen 20 und 80 %."))
        b.addView(ui.heading("Wie wird das Laden geschaltet?"))
        if (features.hasRoot) b.addView(ui.text("✓ Root gefunden: Die App schaltet das Laden direkt im Gerät ab. Den passenden Schalter sucht sie beim Start (oder per Taste „Ladeschalter suchen“ in HA).", color = 0xFF2E7D32.toInt()))
        else b.addView(ui.text("Kein Root: Das Laden wird über eine smarte Steckdose geschaltet."))
        val plug = ui.input("switch.steckdose_flur_tablet", cfg.store.getString("charge.plug_entity", ""))
        ui.labeled(b, "Steckdose in HA (Entity-ID, optional)", plug)
        b.addView(ui.text("Alternativ in HA den Blueprint „Akku 20–80 %“ nutzen; dann hier leer lassen. Für den direkten Weg muss in HA beim ESPHome-Gerät „Aktionen ausführen erlauben“ an sein.", 13f))
        val lower = ui.input("20", cfg.store.getInt("charge.lower", 20).toString(), InputType.TYPE_CLASS_NUMBER)
        val upper = ui.input("80", cfg.store.getInt("charge.upper", 80).toString(), InputType.TYPE_CLASS_NUMBER)
        val r = ui.row()
        r.addView(ui.text("Laden ab "), LinearLayout.LayoutParams(-2, -2)); r.addView(lower, LinearLayout.LayoutParams(0, -2, 1f))
        r.addView(ui.text(" % bis "), LinearLayout.LayoutParams(-2, -2)); r.addView(upper, LinearLayout.LayoutParams(0, -2, 1f)); r.addView(ui.text(" %"))
        b.addView(r)
        val noBattery = ui.check("Gerät läuft ohne Akku / dauerhaft am Netzteil", cfg.store.getString("charge.mode", "RANGE") == "ALWAYS_ON")
        b.addView(noBattery)
        commit = commit@{
            val lo = lower.text.toString().toIntOrNull() ?: 20
            val hi = upper.text.toString().toIntOrNull() ?: 80
            if (lo < 5 || hi > 100 || hi - lo < 10) { upper.error = "Bereich prüfen (mind. 10 % Abstand)"; return@commit false }
            cfg.store.putInt("charge.lower", lo); cfg.store.putInt("charge.upper", hi)
            cfg.store.putString("charge.plug_entity", plug.text.toString().trim())
            if (noBattery.isChecked) cfg.store.putString("charge.mode", "ALWAYS_ON")
            else if (cfg.store.getString("charge.mode", "RANGE") == "ALWAYS_ON") cfg.store.putString("charge.mode", "RANGE")
            true
        }
    }

    private fun stepCompute(b: LinearLayout) {
        if (Capability.COMPUTE !in caps) { b.addView(ui.title("PV-Rechnen")); b.addView(ui.text("Nicht ausgewählt. Kann über das Profil „Rechenknoten“ oder die Fähigkeiten aktiviert werden.")); return }
        b.addView(ui.title("Rechnen mit Sonnenstrom"))
        b.addView(ui.text("Wenn die Sonne ordentlich scheint, rechnet das Gerät für ein gemeinnütziges Forschungsprojekt (BOINC). Es pausiert automatisch, wenn es zu warm wird, der Akku leer wird oder jemand das Gerät bedient."))
        var project = cfg.store.getString("boinc.project", "einstein")
        b.addView(ui.radioGroup(BoincProjects.ALL.map { it.id to "${it.name}: ${it.description}" }, project) { project = it })
        val key = ui.input("Konto-Schlüssel (account key) des Projekts", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        ui.labeled(b, "Konto-Schlüssel (optional, auch später in HA)", key)
        val pv = ui.input("sensor.netzeinspeisung", cfg.store.getString("pv.entity", ""))
        ui.labeled(b, "PV-Überschuss-Sensor in HA (Watt, positiv = Einspeisung)", pv)
        b.addView(ui.text("Standard: Start ab 300 W für 10 min, Stopp unter 100 W für 5 min. Alles in HA einstellbar.", 13f))
        commit = {
            cfg.store.putString("boinc.project", project)
            if (key.text.isNotBlank()) cfg.store.putString("boinc.key", key.text.toString().trim())
            cfg.store.putString("pv.entity", pv.text.toString().trim())
            true
        }
    }

    private fun stepPermissions(b: LinearLayout) {
        b.addView(ui.title("Berechtigungen und Kiosk"))
        DeviceProbe.grantPermissionsAsOwner(this)
        val perms = neededPermissions()
        val missing = perms.filter { Build.VERSION.SDK_INT >= 23 && checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (Build.VERSION.SDK_INT >= 23 && missing.isNotEmpty()) {
            b.addView(ui.text("Für die gewählten Fähigkeiten braucht die App: " + missing.joinToString { it.substringAfterLast('.') }))
            b.addView(ui.button("Berechtigungen erteilen") { requestPermissions(missing.toTypedArray(), 1) })
        } else {
            b.addView(ui.text("✓ Alle nötigen Berechtigungen vorhanden", color = 0xFF2E7D32.toInt()))
        }
        if (Build.VERSION.SDK_INT >= 23) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                b.addView(ui.text("Damit Android die App nicht beendet: Akku-Optimierung ausschalten."))
                b.addView(ui.button("Akku-Optimierung ausschalten") {
                    runCatching { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
                })
            } else b.addView(ui.text("✓ Akku-Optimierung ist aus", color = 0xFF2E7D32.toInt()))
            if (!Settings.System.canWrite(this)) {
                b.addView(ui.button("Helligkeit steuern erlauben") {
                    runCatching { startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName"))) }
                })
            }
        }
        b.addView(ui.heading("Kiosk-Sperre"))
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        when {
            DeviceProbe.isDeviceOwner(this) -> b.addView(ui.text("✓ Device Owner: volle Kiosk-Sperre, stille Updates, Neustart aus HA.", color = 0xFF2E7D32.toInt()))
            else -> {
                b.addView(ui.text("Beste Variante: App als Device Owner einrichten (einmalig per USB, Gerät ohne Google-Konto):"))
                val cmd = AdminReceiver.adbCommand(this)
                b.addView(ui.mono(cmd))
                b.addView(ui.button("Befehl kopieren") {
                    (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("adb", cmd))
                    Toast.makeText(this, "Kopiert", Toast.LENGTH_SHORT).show()
                })
                if (!dpm.isAdminActive(AdminReceiver.component(this))) {
                    b.addView(ui.text("Ohne USB: Geräteadministrator aktivieren (Bildschirm sperren aus HA)."))
                    b.addView(ui.button("Geräteadministrator aktivieren") {
                        startActivity(Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                            .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, AdminReceiver.component(this))
                            .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "Erlaubt Home Assistant, den Bildschirm auszuschalten."))
                    })
                }
                b.addView(ui.text("Zusätzlich: Phone Revive als Startbildschirm (Home-App) wählen, wenn Android fragt.", 13f))
            }
        }
        b.addView(ui.button("Seite aktualisieren") { show() })
    }

    private fun neededPermissions(): List<String> {
        val p = ArrayList<String>()
        if (Capability.CAMERA in caps || Capability.MOTION in caps) p += android.Manifest.permission.CAMERA
        if (Capability.ASSIST in caps || Capability.SOUND_LEVEL in caps) p += android.Manifest.permission.RECORD_AUDIO
        if (Capability.BLE_PROXY in caps) p += android.Manifest.permission.ACCESS_FINE_LOCATION
        return p
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        show()
    }

    override fun onResume() {
        super.onResume()
        if (step == steps.size - 2) show()
    }

    private fun stepDone(b: LinearLayout) {
        cfg.profile = profile
        cfg.capabilities = caps
        b.addView(ui.title("Fertig!"))
        b.addView(ui.text("„${cfg.friendlyName}“ als ${profile.title}."))
        if (cfg.useEspHome) {
            b.addView(ui.heading("In Home Assistant hinzufügen"))
            b.addView(ui.text("HA meldet das Gerät meist von selbst unter Einstellungen → Geräte & Dienste („Neu entdeckt: ESPHome“). Sonst: Integration ESPHome hinzufügen, Host:"))
            b.addView(ui.mono("${NetUtil.ipAddress(this)}  Port ${cfg.espHomePort}"))
            if (cfg.espHomeKey.isNotEmpty()) {
                b.addView(ui.text("Verschlüsselungsschlüssel (wird von HA abgefragt):"))
                b.addView(ui.mono(cfg.espHomeKey))
                b.addView(ui.button("Schlüssel kopieren") {
                    (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("key", cfg.espHomeKey))
                    Toast.makeText(this, "Kopiert", Toast.LENGTH_SHORT).show()
                })
            }
            b.addView(ui.text("Danach in den Optionen der ESPHome-Integration „Aktionen ausführen erlauben“ einschalten (für Steckdose, Lite-Panel und PV-Wert).", 13f))
        }
        if (cfg.useMqtt) b.addView(ui.text("MQTT: Das Gerät erscheint automatisch über MQTT-Discovery als „${cfg.friendlyName}“."))
        b.addView(ui.spacer(16))
        b.addView(ui.button("Satellit starten") {
            cfg.setupDone = true
            SatelliteService.restart(this)
            WatchdogReceiver.schedule(this)
            startActivity(Intent(this, KioskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            finish()
        })
    }

    @Suppress("unused")
    private fun CheckBox.bind(onChange: (Boolean) -> Unit) = setOnCheckedChangeListener { _, v -> onChange(v) }
}
