package de.phonerevive.app.wizard

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import de.phonerevive.app.AdminReceiver
import de.phonerevive.app.Config
import de.phonerevive.app.SatelliteService
import de.phonerevive.app.WatchdogReceiver
import de.phonerevive.app.capability.AssistCapability
import de.phonerevive.app.kiosk.KioskActivity
import de.phonerevive.app.platform.DeviceProbe
import de.phonerevive.app.platform.NetUtil
import de.phonerevive.app.ui.Ui
import de.phonerevive.core.compute.BoincProjects
import de.phonerevive.core.ha.HaSetupClient
import de.phonerevive.core.profile.Capability
import de.phonerevive.core.profile.DeviceFeatures
import de.phonerevive.core.profile.Profile
import de.phonerevive.core.profile.defaultCapabilities

/**
 * Einrichtung, die durch alles führt: Netz und Home Assistant finden, das Gerät prüfen und
 * testen, den Einsatzzweck wählen, Funktionen anpassen, das Gerät selbst in HA einbinden,
 * Akku/PV einstellen, Berechtigungen holen. Danach läuft alles über Home Assistant; am Gerät
 * bleibt nur der PIN-geschützte Admin-Zugang.
 */
class WizardActivity : Activity() {
    private lateinit var cfg: Config
    private lateinit var ui: Ui
    private lateinit var features: DeviceFeatures
    private lateinit var tests: DeviceTests
    private val main = Handler(Looper.getMainLooper())
    private var step = 0
    private var profile = Profile.WALL_PANEL
    private var caps: MutableSet<Capability> = mutableSetOf()
    private var wakeWordId = ""

    // Netz und Home Assistant
    private var finder: HaFinder? = null
    private var haSearch = "idle" // idle, running, found, missing
    private var internetChecked = false
    private var ha: HaSetupClient? = null
    private var haEntities: List<HaSetupClient.HaEntity> = emptyList()
    private var linked = false
    private var linkMessage = ""
    @Volatile private var linking = false
    private var askedPermissions = false

    private val steps = listOf(::stepWelcome, ::stepDevice, ::stepPurpose, ::stepFeatures, ::stepConnect, ::stepEnergy, ::stepDisplay, ::stepPermissions, ::stepDone)
    private val stepNames = listOf("Start", "Gerät", "Zweck", "Funktionen", "Verbinden", "Energie", "Anzeige", "Rechte", "Fertig")
    /** Wird beim Verlassen eines Schritts aufgerufen, um Eingaben zu übernehmen. */
    private var commit: (() -> Boolean)? = null
    private var pendingPermission: ((Boolean) -> Unit)? = null

    private val green = 0xFF2E7D32.toInt()
    private val red = 0xFFC62828.toInt()
    private val orange = 0xFFE65100.toInt()
    private val gray = 0xFF78909C.toInt()
    private val blue = 0xFF0D47A1.toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cfg = Config(this)
        ui = Ui(this)
        tests = DeviceTests(this, ui)
        tests.requestPermission = { perm, then ->
            if (Build.VERSION.SDK_INT >= 23) { pendingPermission = then; requestPermissions(arrayOf(perm), 7) } else then(true)
        }
        features = DeviceProbe.probe(this, checkRoot = false)
        profile = cfg.profile
        caps = if (cfg.setupDone || cfg.store.getString("capabilities", "").isNotEmpty()) cfg.capabilities.toMutableSet() else defaultCapabilities(profile, features).toMutableSet()
        wakeWordId = cfg.store.getString("assist.wake_words", "").split(',').firstOrNull { it.isNotEmpty() } ?: ""
        Thread {
            val withRoot = DeviceProbe.probe(this, checkRoot = true)
            runOnUiThread { features = withRoot; if (step == 1 || step == 5) show() }
        }.start()
        show()
    }

    override fun onDestroy() {
        tests.stopAll()
        finder?.stop()
        ha?.let { c -> Thread { c.logout() }.start() }
        super.onDestroy()
    }

    // ---------- Rahmen ----------

    private fun show() {
        tests.stopAll()
        tests.onResult = null
        val outer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.WHITE) }
        outer.addView(progressBar(), LinearLayout.LayoutParams(-1, -2))
        val body = ui.column()
        commit = null
        steps[step](body)
        val nav = ui.row()
        if (step > 0) nav.addView(ui.button("‹ Zurück") { step--; show() }, LinearLayout.LayoutParams(0, -2, 1f))
        if (step < steps.size - 1) nav.addView(ui.button("Weiter ›") {
            if (commit?.invoke() != false) { step++; show() }
        }.apply { setTypeface(typeface, Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
        body.addView(ui.spacer(20))
        body.addView(nav, LinearLayout.LayoutParams(-1, -2))
        val scroll = ScrollView(this).apply { addView(body) }
        outer.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(outer)
    }

    /** Schrittleiste oben: erledigt, aktuell, kommt noch. */
    private fun progressBar(): View {
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(4)); setBackgroundColor(0xFFE3F2FD.toInt()) }
        stepNames.forEachIndexed { i, n ->
            bar.addView(TextView(this).apply {
                text = (if (i < step) "✓\n" else "${i + 1}\n") + n
                textSize = 10f
                gravity = Gravity.CENTER
                setTextColor(when { i == step -> blue; i < step -> green; else -> gray })
                if (i == step) setTypeface(typeface, Typeface.BOLD)
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        return bar
    }

    private fun card(parent: LinearLayout, icon: String, title: String, color: Int = 0xFFF5F5F5.toInt()): LinearLayout {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
            background = GradientDrawable().apply { cornerRadius = ui.dp(10).toFloat(); setColor(color) }
        }
        c.addView(TextView(this).apply { text = Ui.clean("$icon  $title"); textSize = 17f; setTextColor(Color.BLACK); setTypeface(typeface, Typeface.BOLD) })
        parent.addView(c, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ui.dp(10) })
        return c
    }

    private fun addCard(parent: LinearLayout, pair: Pair<LinearLayout, LinearLayout>): LinearLayout {
        parent.addView(pair.first, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ui.dp(10) })
        return pair.second
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (step > 0) { step--; show() } else super.onBackPressed()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        val ok = grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }
        pendingPermission?.let { pendingPermission = null; it(ok); return }
        if (step == steps.size - 2) show()
    }

    override fun onResume() {
        super.onResume()
        if (step == steps.size - 2) show()
    }

    // ---------- 1. Start: Netz, Home Assistant, Sicherheit ----------

    private fun stepWelcome(b: LinearLayout) {
        b.addView(ui.title("Willkommen bei Phone Revive"))
        b.addView(ui.text("In ein paar Minuten wird aus diesem Gerät ein Helfer für dein Smart Home: Panel, Sprachassistent, Kamera, Sensor oder Lautsprecher. " +
            "Es spricht nur mit Home Assistant in deinem Heimnetz und braucht kein Internet."))
        b.addView(ui.spacer(8))

        val net = card(b, "📶", "Heimnetz")
        val ip = NetUtil.ipAddress(this)
        val ssid = NetUtil.wifiSsid(this).takeIf { it.isNotEmpty() && it != "<unknown ssid>" }
        if (ip == "0.0.0.0") {
            net.addView(ui.text("Keine Netzwerkverbindung. Bitte zuerst mit dem WLAN verbinden.", color = red))
            net.addView(ui.button("WLAN-Einstellungen öffnen") { runCatching { startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) } })
            b.postDelayed({ if (step == 0 && !isFinishing) show() }, 5_000)
        } else {
            net.addView(ui.text("✓ Verbunden" + (ssid?.let { " mit „$it“" } ?: "") + " · IP $ip", color = green))
        }

        val haCard = card(b, "🏠", "Home Assistant")
        val haStatus = ui.text("")
        haCard.addView(haStatus)
        fun renderHa() {
            when (haSearch) {
                "found" -> { haStatus.text = "✓ Gefunden: ${cfg.haUrl}"; haStatus.setTextColor(green) }
                "missing" -> { haStatus.text = "Nicht automatisch gefunden. Die Adresse kannst du später im Schritt „Verbinden“ eintragen."; haStatus.setTextColor(orange) }
                else -> { haStatus.text = "Suche im Heimnetz …"; haStatus.setTextColor(gray) }
            }
        }
        if (cfg.haUrl.isNotEmpty() && haSearch == "idle") haSearch = "found"
        if (haSearch == "idle" && ip != "0.0.0.0") {
            haSearch = "running"
            finder = HaFinder(this, onFound = { url -> cfg.haUrl = url; haSearch = "found"; if (step == 0) renderHa() },
                onDone = { ok -> if (!ok && haSearch != "found") haSearch = "missing"; if (step == 0) renderHa() }).also { it.start() }
        }
        renderHa()

        val sec = card(b, "🛡️", "Sicherheit")
        val secStatus = ui.text("")
        sec.addView(secStatus)
        fun renderSec() {
            val off = tests.results["offline"] ?: return
            secStatus.text = if (off) "✓ Kein Internet-Zugang: Das Gerät spricht nur mit dem Heimnetz. So soll es sein." else
                "${Ui.WARN} Dieses Gerät erreicht das Internet. Für mehr Sicherheit im Router sperren (eigenes WLAN/VLAN). Die App braucht kein Internet."
            secStatus.setTextColor(if (off) green else orange)
        }
        tests.onResult = { renderSec() }
        if (!internetChecked) { internetChecked = true; tests.internetCheck(secStatus) } else renderSec()
        if (features.hasTelephony) sec.addView(ui.text("Hinweis: Dieses Gerät hat Mobilfunk. Mobile Daten bitte ausschalten, sonst umgeht es die Sperre. Eine SIM ohne Datentarif reicht für das SMS-Gateway.", 13f, gray))
    }

    // ---------- 2. Gerät prüfen und testen ----------

    private fun stepDevice(b: LinearLayout) {
        b.addView(ui.title("Was kann dieses Gerät?"))
        b.addView(ui.text("Hier siehst du, was eingebaut ist. Mit den Knöpfen kannst du alles kurz ausprobieren. Das ist freiwillig."))
        b.addView(ui.spacer(8))
        val f = features
        val dm = resources.displayMetrics
        val inch = Math.sqrt(Math.pow(dm.widthPixels / dm.xdpi.toDouble(), 2.0) + Math.pow(dm.heightPixels / dm.ydpi.toDouble(), 2.0))
        addCard(b, tests.card("🖥️", "Bildschirm", true, "%.1f Zoll, ${dm.widthPixels}×${dm.heightPixels}. ".format(inch) +
            if (f.canRunHaFrontend) "Zeigt HA-Dashboards direkt an." else "WebView ${f.webViewMajor}: für HA-Dashboards zu alt, das schnelle Lite-Panel übernimmt."))
        tests.speaker(addCard(b, tests.card("🔊", "Lautsprecher", f.hasSpeaker, "Durchsagen, Antworten des Assistenten, Musik, Wecker")))
        tests.microphone(addCard(b, tests.card("🎤", "Mikrofon", f.hasMicrophone, "Sprachassistent, Geräusch-Erkennung, Gegensprechen")))
        if (f.hasMicrophone) tests.wakeWord(addCard(b, tests.card("🗣️", "Wake-Word", true, "Erkennung auf dem Gerät, ohne Cloud"))) { wakeWordId = it }
        if (f.hasCamera) tests.camera(addCard(b, tests.card("📷", "Kamera", true, (if (f.hasFrontCamera) "Front- und " else "") + "Rückkamera: Bild für HA, Bewegung, Gesichter, Barcodes")), f.hasFrontCamera)
        else addCard(b, tests.card("📷", "Kamera", false, "Keine Kamera"))
        val sensorNames = listOfNotNull(if (f.hasLightSensor) "Licht" else null, if (f.hasProximitySensor) "Annäherung" else null,
            if (f.hasAccelerometer) "Lage/Erschütterung" else null, if (f.hasMagnetometer) "Magnetfeld (Türkontakt)" else null, if (f.hasPressureSensor) "Luftdruck" else null)
        tests.sensors(addCard(b, tests.card("📈", "Sensoren", sensorNames.isNotEmpty(), sensorNames.joinToString().ifEmpty { "keine" })))
        tests.bluetooth(addCard(b, tests.card("📡", "Bluetooth", f.hasBluetoothLe, if (f.hasBluetoothLe) "Bluetooth-Proxy für HA (Raumerkennung, BLE-Sensoren)" else "Kein Bluetooth LE")))
        if (f.hasNfc) tests.nfc(addCard(b, tests.card("🏷️", "NFC", true, "NFC-Tags antippen, löst Automationen aus")))
        if (f.hasIrEmitter) addCard(b, tests.card("🔦", "Infrarot", true, "Fernbedienung für Fernseher und Klimaanlage"))
        if (f.hasTelephony) addCard(b, tests.card("✉️", "Mobilfunk", true, "SMS-Gateway: Benachrichtigungen per SMS ohne Internet"))
        val bat = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = bat?.let { it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / maxOf(1, it.getIntExtra(BatteryManager.EXTRA_SCALE, 100)) } ?: -1
        val temp = bat?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)?.div(10f) ?: 0f
        addCard(b, tests.card("🔋", "Akku", level >= 0, (if (level >= 0) "$level %, ${Math.round(temp)} °C. " else "") +
            if (f.hasRoot) "Root vorhanden: Laden wird direkt geschaltet." else "Laden über eine smarte Steckdose (20–80 %)."))
        addCard(b, tests.card("⚙️", "System", true, "Android ${Build.VERSION.RELEASE} · ${f.cpuCores} Kerne · " +
            (if (f.isDeviceOwner) "Device Owner ✓" else "kein Device Owner") + (if (f.hasRoot) " · Root ✓" else "")))
    }

    // ---------- 3. Zweck, Raum, Name ----------

    private val rooms = listOf("Wohnzimmer", "Küche", "Flur", "Eingang", "Schlafzimmer", "Kinderzimmer", "Büro", "Bad", "Esszimmer", "Garage", "Keller", "Garten")

    private fun stepPurpose(b: LinearLayout) {
        b.addView(ui.title("Wofür möchtest du das Gerät nutzen?"))
        b.addView(ui.text("Wähle, was am besten passt. Die Funktionen stellst du im nächsten Schritt fein ein, später auch in Home Assistant."))
        b.addView(ui.spacer(8))
        val cards = ArrayList<Pair<Profile, LinearLayout>>()
        fun paint() = cards.forEach { (p, v) ->
            (v.background as GradientDrawable).apply {
                setColor(if (p == profile) 0xFFE3F2FD.toInt() else 0xFFF5F5F5.toInt())
                setStroke(ui.dp(2), if (p == profile) blue else 0x00000000)
            }
        }
        for (p in Profile.values()) {
            val missing = p.capabilities.filter { !features.supports(it) }
            val key = missing.filter { it in setOf(Capability.CAMERA, Capability.ASSIST, Capability.MEDIA, Capability.BLE_PROXY, Capability.COMPUTE, Capability.DOOR_CONTACT) }
            val c = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
                background = GradientDrawable().apply { cornerRadius = ui.dp(10).toFloat() }
                isClickable = true
            }
            c.addView(TextView(this).apply { text = Ui.clean("${p.icon}  ${p.title}"); textSize = 18f; setTextColor(Color.BLACK); setTypeface(typeface, Typeface.BOLD) })
            c.addView(ui.text(p.description, 14f))
            c.addView(ui.text(if (key.isEmpty()) "✓ Passt zu diesem Gerät" else "Eingeschränkt: " + key.joinToString { it.label } + " fehlt", 12f, if (key.isEmpty()) green else orange))
            c.setOnClickListener {
                if (p != profile) { profile = p; caps = defaultCapabilities(p, features).toMutableSet() }
                paint()
            }
            b.addView(c, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ui.dp(8) })
            cards += p to c
        }
        paint()

        b.addView(ui.heading("Wo steht das Gerät?"))
        var area = cfg.area
        val name = ui.input("z. B. Küchen-Panel", if (cfg.setupDone || cfg.store.getString("device.friendly", "").isNotEmpty()) cfg.friendlyName else "")
        val other = ui.input("anderer Raum", if (area !in rooms) area else "")
        val chips = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val chipViews = ArrayList<TextView>()
        fun paintChips() = chipViews.forEach { v ->
            val on = v.text == area
            (v.background as GradientDrawable).setColor(if (on) blue else 0xFFECEFF1.toInt())
            v.setTextColor(if (on) Color.WHITE else Color.BLACK)
        }
        fun suggestName() {
            if (area.isEmpty()) return
            val n = name.text.toString()
            if (n.isEmpty() || Profile.values().any { n.endsWith(" ${short(it)}") } || rooms.any { n.startsWith("$it ") }) name.setText("$area ${short(profile)}")
        }
        rooms.chunked(3).forEach { rowRooms ->
            val r = ui.row()
            rowRooms.forEach { room ->
                val chip = TextView(this).apply {
                    text = room; textSize = 15f; gravity = Gravity.CENTER
                    setPadding(ui.dp(6), ui.dp(10), ui.dp(6), ui.dp(10))
                    background = GradientDrawable().apply { cornerRadius = ui.dp(18).toFloat() }
                    setOnClickListener { area = room; other.setText(""); paintChips(); suggestName() }
                }
                chipViews += chip
                r.addView(chip, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(ui.dp(3), ui.dp(3), ui.dp(3), ui.dp(3)) })
            }
            chips.addView(r)
        }
        b.addView(chips)
        b.addView(other)
        paintChips()
        ui.labeled(b, "Name in Home Assistant", name)
        commit = commit@{
            other.text.toString().trim().takeIf { it.isNotEmpty() }?.let { area = it }
            if (name.text.isBlank()) name.setText(if (area.isNotEmpty()) "$area ${short(profile)}" else profile.title)
            cfg.area = area
            cfg.friendlyName = name.text.toString().trim()
            cfg.nodeName = name.text.toString()
            cfg.profile = profile
            true
        }
    }

    private fun short(p: Profile) = when (p) {
        Profile.WALL_PANEL, Profile.WALL_PANEL_CAMERA -> "Panel"
        Profile.VOICE_SATELLITE -> "Assistent"
        Profile.KITCHEN -> "Assistent"
        Profile.DOOR_STATION -> "Türstation"
        Profile.SECURITY_CAMERA -> "Kamera"
        Profile.INFO_DISPLAY -> "Display"
        Profile.SENSOR_BOX -> "Sensor"
        Profile.COMPUTE_NODE -> "Rechner"
    }

    // ---------- 4. Funktionen ----------

    private val groups = listOf(
        "🖥️ Anzeige" to listOf(Capability.DASHBOARD, Capability.SCREEN_CONTROL, Capability.POPUP),
        "🗣️ Sprache und Ton" to listOf(Capability.ASSIST, Capability.MEDIA, Capability.INTERCOM, Capability.SOUND_EVENTS, Capability.SOUND_LEVEL),
        "📷 Kamera" to listOf(Capability.CAMERA, Capability.MOTION, Capability.PRESENCE, Capability.BARCODE),
        "📈 Sensoren und Bedienung" to listOf(Capability.SENSORS, Capability.DOOR_CONTACT, Capability.BUTTONS, Capability.NFC),
        "📡 Funk" to listOf(Capability.BLE_PROXY, Capability.IR, Capability.SMS),
        "☀️ Energie" to listOf(Capability.COMPUTE),
    )

    private fun stepFeatures(b: LinearLayout) {
        b.addView(ui.title("Funktionen"))
        b.addView(ui.text("Vorausgewählt für „${profile.icon} ${profile.title}“. Alles lässt sich später in Home Assistant ändern."))
        val boxes = ArrayList<Pair<Capability, android.widget.CheckBox>>()
        val missing = ArrayList<Capability>()
        for ((title, list) in groups) {
            val avail = list.filter { features.supports(it) }
            missing += list.filter { !features.supports(it) }
            if (avail.isEmpty()) continue
            b.addView(ui.heading(title))
            for (c in avail) {
                val box = ui.check(c.label, c in caps)
                b.addView(box)
                b.addView(ui.text(c.description, 13f, gray).apply { setPadding(ui.dp(32), 0, 0, ui.dp(4)) })
                boxes += c to box
            }
        }
        if (missing.isNotEmpty()) {
            b.addView(ui.spacer(8))
            b.addView(ui.text("Nicht verfügbar auf diesem Gerät: " + missing.joinToString { it.label }, 13f, gray))
        }
        commit = {
            caps = boxes.filter { it.second.isChecked }.map { it.first }.toMutableSet()
            cfg.capabilities = caps
            true
        }
    }

    // ---------- 5. Verbinden und automatisch einbinden ----------

    private fun stepConnect(b: LinearLayout) {
        b.addView(ui.title("Mit Home Assistant verbinden"))
        val url = ui.input("http://192.168.1.10:8123", cfg.haUrl, InputType.TYPE_TEXT_VARIATION_URI)
        ui.labeled(b, "Adresse von Home Assistant", url)

        val auto = card(b, "✨", "Automatisch einbinden (empfohlen)", 0xFFE8F5E9.toInt())
        auto.addView(ui.text("Melde dich einmal mit deinem HA-Benutzer an (Administrator). Die App richtet das Gerät dann selbst ein: verschlüsselte Verbindung, Bereich, Aktionen. " +
            "Das Passwort wird nicht gespeichert, die Anmeldung danach wieder gelöscht.", 13f))
        val user = ui.input("Benutzername", cfg.store.getString("ha.user_hint", ""))
        val pass = ui.input("Passwort", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        auto.addView(user, LinearLayout.LayoutParams(-1, -2))
        auto.addView(pass, LinearLayout.LayoutParams(-1, -2))
        val progress = ui.text(linkMessage, 14f, if (linked) green else Color.BLACK)
        val go = ui.button(if (linked) "✓ Eingebunden" else "Jetzt einbinden") {}
        go.isEnabled = !linked && !linking
        go.setOnClickListener {
            val u = user.text.toString().trim()
            val p = pass.text.toString()
            val base = normalizeUrl(url.text.toString())
            if (base.isEmpty()) { url.error = "Adresse fehlt"; return@setOnClickListener }
            if (u.isEmpty() || p.isEmpty()) { pass.error = "Benutzer und Passwort eingeben"; return@setOnClickListener }
            cfg.haUrl = base
            cfg.store.putString("ha.user_hint", u)
            go.isEnabled = false
            linking = true
            autoLink(base, u, p) { msg, color -> progress.text = msg; progress.setTextColor(color) }
            main.postDelayed(object : Runnable {
                override fun run() {
                    if (linking) { main.postDelayed(this, 300); return }
                    go.isEnabled = !linked
                    go.text = if (linked) "✓ Eingebunden" else "Noch einmal versuchen"
                    if (linked) pass.setText("")
                }
            }, 300)
        }
        auto.addView(go)
        auto.addView(progress)

        // Von Hand / MQTT
        val manual = ui.column(0).apply { visibility = View.GONE }
        val toggle = ui.button("Von Hand einrichten oder MQTT nutzen …") { manual.visibility = if (manual.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        b.addView(toggle)
        b.addView(manual)
        var protocol = cfg.protocol
        val mqttBox = ui.column(0)
        manual.addView(ui.radioGroup(listOf(
            "esphome" to "ESPHome (empfohlen): mit Sprachassistent, Bluetooth-Proxy, Kamera",
            "mqtt" to "MQTT: über einen vorhandenen Broker",
            "both" to "Beides",
        ), protocol) { protocol = it; mqttBox.visibility = if (it == "esphome") View.GONE else View.VISIBLE })
        val encrypt = ui.check("ESPHome-Verbindung verschlüsseln (empfohlen)", cfg.espHomeKey.isNotEmpty() || !cfg.setupDone)
        manual.addView(encrypt)
        manual.addView(mqttBox)
        mqttBox.addView(ui.heading("MQTT-Broker"))
        val host = ui.labeled(mqttBox, "Adresse", ui.input("192.168.1.10", cfg.mqttHost)) as EditText
        val port = ui.labeled(mqttBox, "Port", ui.input("1883", cfg.mqttPort.toString(), InputType.TYPE_CLASS_NUMBER)) as EditText
        val muser = ui.labeled(mqttBox, "Benutzer", ui.input("", cfg.mqttUser)) as EditText
        val mpass = ui.labeled(mqttBox, "Passwort", ui.input("", cfg.mqttPassword, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)) as EditText
        mqttBox.visibility = if (protocol == "esphome") View.GONE else View.VISIBLE
        manual.addView(ui.text("Ohne automatisches Einbinden meldet HA das Gerät meist selbst („Neu entdeckt: ESPHome“). Den Schlüssel zeigt der letzte Schritt.", 13f, gray))
        if (Capability.ASSIST in caps || Capability.BLE_PROXY in caps) manual.addView(ui.text("Sprachassistent und Bluetooth-Proxy gibt es nur mit ESPHome.", 13f, gray))

        commit = commit@{
            if (protocol != "esphome" && host.text.isBlank()) { manual.visibility = View.VISIBLE; host.error = "Broker-Adresse fehlt"; return@commit false }
            normalizeUrl(url.text.toString()).takeIf { it.isNotEmpty() }?.let { cfg.haUrl = it }
            if (!linked) {
                cfg.protocol = protocol
                cfg.espHomeKey = if (encrypt.isChecked) cfg.espHomeKey.ifEmpty { Config.newEspHomeKey() } else ""
            }
            cfg.mqttHost = host.text.toString().trim()
            cfg.mqttPort = port.text.toString().toIntOrNull() ?: 1883
            cfg.mqttUser = muser.text.toString().trim()
            cfg.mqttPassword = mpass.text.toString()
            true
        }
    }

    private fun normalizeUrl(s: String): String {
        var u = s.trim().trimEnd('/')
        if (u.isEmpty()) return ""
        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "http://$u"
        if (Regex("^https?://[^/:]+$").matches(u)) u += ":8123"
        return u
    }

    /** Anmelden, Satellit starten, ESPHome in HA anlegen, Entities für die Auswahllisten lesen. */
    private fun autoLink(base: String, user: String, pass: String, report: (String, Int) -> Unit) {
        val say = { msg: String, color: Int -> runOnUiThread { linkMessage = msg; report(msg, color) } }
        Thread {
            val c = HaSetupClient(base)
            try {
                say("1/4 Verbinde mit Home Assistant …", Color.BLACK)
                if (!c.probe(5000)) throw HaSetupClient.HaException("Unter $base antwortet kein Home Assistant")
                if (c.needsOnboarding) throw HaSetupClient.HaException("Home Assistant ist noch nicht eingerichtet. Bitte zuerst im Browser das Onboarding abschließen.")
                c.login(user, pass)
                say("2/4 Angemeldet. Starte den Satelliten …", Color.BLACK)
                // ESPHome mit Schlüssel, Einstellungen speichern und Dienst (neu) starten, damit HA ihn erreicht
                if (cfg.protocol == "mqtt") cfg.protocol = "both"
                cfg.espHomeKey = cfg.espHomeKey.ifEmpty { Config.newEspHomeKey() }
                cfg.profile = profile
                cfg.capabilities = caps
                runOnUiThread { SatelliteService.restart(this) }
                Thread.sleep(2500)
                var waited = 0
                while (SatelliteService.current == null && waited < 15_000) { Thread.sleep(300); waited += 300 }
                Thread.sleep(800)
                say("3/4 Füge „${cfg.friendlyName}“ in Home Assistant hinzu …", Color.BLACK)
                val r = c.addEspHome(NetUtil.ipAddress(this), cfg.espHomePort, cfg.espHomeKey, cfg.friendlyName)
                if (!r.ok) throw HaSetupClient.HaException(r.message)
                say("4/4 Lese Steckdosen und Sensoren …", Color.BLACK)
                haEntities = runCatching { c.entities() }.getOrDefault(emptyList())
                ha = c
                linked = true
                val hint = if (r.message.contains("bitte")) " " + r.message else ""
                say("✓ Fertig: „${cfg.friendlyName}“ ist in Home Assistant" + (if (cfg.area.isNotEmpty()) " (Bereich ${cfg.area})" else "") + "." + hint, green)
            } catch (e: Exception) {
                c.logout()
                say("✗ ${e.message ?: e.toString()}", red)
            } finally {
                linking = false
            }
        }.start()
    }

    // ---------- 6. Energie: Akku und PV ----------

    private fun stepEnergy(b: LinearLayout) {
        b.addView(ui.title("Akku und Energie"))
        b.addView(ui.text("Dauerhaft am Netz und voll geladen altern Akkus schnell und können sich aufblähen. Die App hält den Akku zwischen 20 und 80 %."))
        val how = card(b, "🔌", "Wie wird das Laden geschaltet?")
        if (features.hasRoot) how.addView(ui.text("✓ Root gefunden: Die App schaltet das Laden direkt im Gerät ab. Eine Steckdose ist nicht nötig.", color = green))
        else how.addView(ui.text("Über eine smarte Steckdose, an der das Netzteil hängt."))

        var plug = cfg.store.getString("charge.plug_entity", "")
        val hints = listOf(cfg.area, cfg.friendlyName, "tablet", "handy", "phone", "laden", "usb")
        val plugs = HaSetupClient.plugCandidates(haEntities, hints, cfg.friendlyName).take(6)
        // Passt eine Steckdose eindeutig (Raum oder „Tablet“ im Namen), gleich vorauswählen
        if (plug.isEmpty() && !features.hasRoot) HaSetupClient.bestPlug(plugs, hints)?.let { plug = it.entityId }
        val plugInput = ui.input("switch.steckdose_flur_tablet", plug)
        if (plugs.isNotEmpty()) {
            how.addView(ui.text(if (plug.isNotEmpty()) "Diese Steckdose passt vermutlich (bitte prüfen):" else "Steckdose auswählen:", 14f))
            val opts = listOf("" to "Keine / später per Blueprint") + plugs.map { it.entityId to "${it.name}  (${it.state})" } + listOf("_other" to "Andere …")
            val sel = if (plug.isEmpty()) "" else if (plugs.any { it.entityId == plug }) plug else "_other"
            plugInput.visibility = if (sel == "_other") View.VISIBLE else View.GONE
            how.addView(ui.radioGroup(opts, sel) { id -> plug = id; plugInput.visibility = if (id == "_other") View.VISIBLE else View.GONE })
            how.addView(plugInput)
        } else if (!features.hasRoot) {
            ui.labeled(how, "Steckdose in HA (Entity-ID, optional)", plugInput)
            how.addView(ui.text("Alternativ in HA den Blueprint „Akku 20–80 %“ nutzen; dann hier leer lassen.", 13f, gray))
        }

        val range = card(b, "🔋", "Ladebereich")
        val lower = ui.input("20", cfg.store.getInt("charge.lower", 20).toString(), InputType.TYPE_CLASS_NUMBER)
        val upper = ui.input("80", cfg.store.getInt("charge.upper", 80).toString(), InputType.TYPE_CLASS_NUMBER)
        val r = ui.row()
        r.addView(ui.text("Laden ab "), LinearLayout.LayoutParams(-2, -2)); r.addView(lower, LinearLayout.LayoutParams(0, -2, 1f))
        r.addView(ui.text(" % bis "), LinearLayout.LayoutParams(-2, -2)); r.addView(upper, LinearLayout.LayoutParams(0, -2, 1f)); r.addView(ui.text(" %"))
        range.addView(r)
        val noBattery = ui.check("Gerät läuft ohne Akku / dauerhaft am Netzteil", cfg.store.getString("charge.mode", "RANGE") == "ALWAYS_ON")
        range.addView(noBattery)

        var pvCommit: (() -> Unit)? = null
        if (Capability.COMPUTE in caps) {
            val pvCard = card(b, "☀️", "Rechnen mit Sonnenstrom")
            pvCard.addView(ui.text("Bei PV-Überschuss rechnet das Gerät für ein gemeinnütziges Forschungsprojekt (BOINC). Es pausiert bei Wärme, leerem Akku oder wenn jemand das Gerät bedient.", 13f))
            var pv = cfg.store.getString("pv.entity", "")
            val pvInput = ui.input("sensor.netzeinspeisung", pv)
            val powers = HaSetupClient.powerCandidates(haEntities, cfg.friendlyName).take(6)
            if (powers.isNotEmpty()) {
                pvCard.addView(ui.text("PV-Überschuss-Sensor (Watt, positiv = Einspeisung):", 14f))
                val sel = if (pv.isEmpty()) powers.first().entityId.also { pv = it } else if (powers.any { it.entityId == pv }) pv else "_other"
                pvInput.visibility = if (sel == "_other") View.VISIBLE else View.GONE
                pvCard.addView(ui.radioGroup(powers.map { it.entityId to "${it.name}  (${it.state} ${it.unit})" } + listOf("_other" to "Anderer …"), sel) { id ->
                    pv = id; pvInput.visibility = if (id == "_other") View.VISIBLE else View.GONE
                })
                pvCard.addView(pvInput)
            } else ui.labeled(pvCard, "PV-Überschuss-Sensor in HA (Watt)", pvInput)
            var project = cfg.store.getString("boinc.project", "einstein")
            pvCard.addView(ui.text("Projekt:", 14f))
            pvCard.addView(ui.radioGroup(BoincProjects.ALL.map { it.id to "${it.name}: ${it.description}" }, project) { project = it })
            val key = ui.input("Konto-Schlüssel (optional, auch später in HA)", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
            pvCard.addView(key, LinearLayout.LayoutParams(-1, -2))
            val proxy = ui.input("Proxy im Heimnetz, z. B. 192.168.1.10:3128", cfg.boincProxy)
            pvCard.addView(proxy, LinearLayout.LayoutParams(-1, -2))
            pvCard.addView(ui.text("Ohne Internet braucht BOINC einen Proxy, der nur die Projekt-Server erlaubt (siehe Doku SICHERHEIT).", 12f, gray))
            pvCommit = {
                cfg.store.putString("boinc.project", project)
                if (key.text.isNotBlank()) cfg.store.putString("boinc.key", key.text.toString().trim())
                cfg.store.putString("pv.entity", if (pv == "_other") pvInput.text.toString().trim() else pv)
                cfg.boincProxy = proxy.text.toString()
            }
        }

        commit = commit@{
            val lo = lower.text.toString().toIntOrNull() ?: 20
            val hi = upper.text.toString().toIntOrNull() ?: 80
            if (lo < 5 || hi > 100 || hi - lo < 10) { upper.error = "Bereich prüfen (mind. 10 % Abstand)"; return@commit false }
            cfg.store.putInt("charge.lower", lo); cfg.store.putInt("charge.upper", hi)
            cfg.store.putString("charge.plug_entity", if (plug == "_other" || plugs.isEmpty()) plugInput.text.toString().trim() else plug)
            if (noBattery.isChecked) cfg.store.putString("charge.mode", "ALWAYS_ON")
            else if (cfg.store.getString("charge.mode", "RANGE") == "ALWAYS_ON") cfg.store.putString("charge.mode", "RANGE")
            pvCommit?.invoke()
            true
        }
    }

    // ---------- 7. Anzeige und PIN ----------

    private fun stepDisplay(b: LinearLayout) {
        b.addView(ui.title("Anzeige und Admin-PIN"))
        var mode = cfg.displayMode
        val defaultUrl = if (cfg.haUrl.isNotEmpty()) "${cfg.haUrl}/lovelace/0?kiosk" else ""
        val url = ui.input("http://homeassistant.local:8123/lovelace/0?kiosk", (if (cfg.store.getString("display.url", "").isEmpty() && defaultUrl.isNotEmpty()) defaultUrl else cfg.dashboardUrl), InputType.TYPE_TEXT_VARIATION_URI)
        if (Capability.DASHBOARD in caps) {
            val modes = listOf("web" to "HA-Dashboard", "lite" to "Lite-Panel (schnell, auch für alte Geräte)", "image" to "Bild (Kalender, Bilderrahmen)", "blank" to "Nichts (schwarz)")
            if (!features.canRunHaFrontend) {
                b.addView(ui.text("Die WebView dieses Geräts ist für das HA-Dashboard zu alt. Empfohlen: Lite-Panel. Kacheln stellst du in HA ein.", color = orange))
                if (!cfg.setupDone) mode = "lite"
            }
            b.addView(ui.radioGroup(modes, mode) { mode = it })
            ui.labeled(b, "Dashboard-Adresse (?kiosk blendet Kopf- und Seitenleiste aus, braucht kiosk-mode aus HACS)", url)
            if (Capability.SCREEN_CONTROL in caps) b.addView(ui.text("Der Bildschirm geht bei Annäherung, Bewegung oder einem Gesicht an und nach einer Weile wieder aus (in HA einstellbar).", 13f, gray))
        } else {
            b.addView(ui.text("Für „${profile.title}“ bleibt der Bildschirm meist aus. HA kann ihn jederzeit einschalten, z. B. für Popups."))
        }
        b.addView(ui.heading("Admin-PIN"))
        b.addView(ui.text("Zurück in die Einstellungen: 5× schnell oben links tippen, dann diese PIN."))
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

    // ---------- 8. Berechtigungen und Kiosk ----------

    private fun stepPermissions(b: LinearLayout) {
        b.addView(ui.title("Berechtigungen"))
        DeviceProbe.grantPermissionsAsOwner(this)
        val missing = neededPermissions().filter { Build.VERSION.SDK_INT >= 23 && checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        val perms = card(b, "🔐", "Zugriff für die gewählten Funktionen")
        if (Build.VERSION.SDK_INT >= 23 && missing.isNotEmpty()) {
            perms.addView(ui.text("Noch nötig: " + missing.joinToString { permLabel(it) }))
            perms.addView(ui.button("Erlauben") { requestPermissions(missing.toTypedArray(), 1) })
            // Einmal automatisch fragen, damit niemand suchen muss
            if (!askedPermissions) { askedPermissions = true; main.postDelayed({ if (step == steps.size - 2) requestPermissions(missing.toTypedArray(), 1) }, 400) }
        } else perms.addView(ui.text("✓ Alles erlaubt", color = green))

        if (Build.VERSION.SDK_INT >= 23) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val bat = card(b, "⚡", "Im Hintergrund weiterlaufen")
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                bat.addView(ui.text("Damit Android die App nicht beendet: Akku-Optimierung ausschalten."))
                bat.addView(ui.button("Akku-Optimierung ausschalten") {
                    runCatching { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
                })
            } else bat.addView(ui.text("✓ Akku-Optimierung ist aus", color = green))
            if (!Settings.System.canWrite(this) && Capability.SCREEN_CONTROL in caps) {
                bat.addView(ui.button("Helligkeit steuern erlauben") {
                    runCatching { startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName"))) }
                })
            }
        }
        val kiosk = card(b, "🔒", "Kiosk-Sperre")
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        if (DeviceProbe.isDeviceOwner(this)) kiosk.addView(ui.text("✓ Device Owner: volle Kiosk-Sperre, stille Updates, Uhr stellen, Neustart aus HA.", color = green))
        else {
            if (Build.VERSION.SDK_INT >= 21) {
                kiosk.addView(ui.text("Am besten: die App als Device Owner einrichten (einmalig per USB, Gerät ohne Google-Konto):", 14f))
                val cmd = AdminReceiver.adbCommand(this)
                kiosk.addView(ui.mono(cmd))
                kiosk.addView(ui.button("Befehl kopieren") {
                    (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("adb", cmd))
                    Toast.makeText(this, "Kopiert", Toast.LENGTH_SHORT).show()
                })
            } else {
                kiosk.addView(ui.text("Android ${Build.VERSION.RELEASE}: Die App läuft als Startbildschirm im Vollbild. Eine volle Sperre (Device Owner) gibt es erst ab Android 5." +
                    (if (features.hasRoot) " Mit Root sperrt die App zusätzlich die Statusleiste." else ""), 14f))
            }
            if (!dpm.isAdminActive(AdminReceiver.component(this))) {
                kiosk.addView(ui.text("Ohne USB: Geräteadministrator aktivieren (Bildschirm sperren aus HA).", 14f))
                kiosk.addView(ui.button("Geräteadministrator aktivieren") {
                    startActivity(Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                        .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, AdminReceiver.component(this))
                        .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "Erlaubt Home Assistant, den Bildschirm auszuschalten."))
                })
            }
            kiosk.addView(ui.text("Zusätzlich: Phone Revive als Startbildschirm (Home-App) wählen, wenn Android fragt.", 13f, gray))
        }
        b.addView(ui.button("Seite aktualisieren") { show() })
    }

    private fun permLabel(p: String) = when (p) {
        android.Manifest.permission.CAMERA -> "Kamera"
        android.Manifest.permission.RECORD_AUDIO -> "Mikrofon"
        android.Manifest.permission.ACCESS_FINE_LOCATION -> "Standort (für Bluetooth)"
        android.Manifest.permission.SEND_SMS -> "SMS senden"
        android.Manifest.permission.RECEIVE_SMS -> "SMS empfangen"
        else -> p.substringAfterLast('.')
    }

    private fun neededPermissions(): List<String> {
        val p = LinkedHashSet<String>()
        if (caps.any { it in setOf(Capability.CAMERA, Capability.MOTION, Capability.PRESENCE, Capability.BARCODE) }) p += android.Manifest.permission.CAMERA
        if (caps.any { it in setOf(Capability.ASSIST, Capability.SOUND_LEVEL, Capability.SOUND_EVENTS, Capability.INTERCOM) }) p += android.Manifest.permission.RECORD_AUDIO
        if (Capability.BLE_PROXY in caps) p += android.Manifest.permission.ACCESS_FINE_LOCATION
        if (Capability.SMS in caps) { p += android.Manifest.permission.SEND_SMS; p += android.Manifest.permission.RECEIVE_SMS }
        return p.toList()
    }

    // ---------- 9. Fertig ----------

    private fun stepDone(b: LinearLayout) {
        cfg.profile = profile
        cfg.capabilities = caps
        if (wakeWordId.isNotEmpty()) cfg.store.putString("assist.wake_words", wakeWordId)
        if (Capability.ASSIST in caps && cfg.store.getString("assist.wake_mode", "").isEmpty() && features.hasMicrophone) {
            cfg.store.putString("assist.wake_mode", AssistCapability.MODE_DEVICE)
        }
        // Mit allen Einstellungen (neu) starten, damit HA gleich das fertige Gerät sieht
        SatelliteService.restart(this)

        b.addView(ui.title("Fertig! 🎉"))
        b.addView(ui.text("„${cfg.friendlyName}“ als ${profile.icon} ${profile.title}" + (if (cfg.area.isNotEmpty()) " im Bereich ${cfg.area}" else "") + "."))
        val on = card(b, "✅", "Eingeschaltet")
        on.addView(ui.text(caps.sortedBy { it.ordinal }.joinToString(" · ") { it.label }, 14f))

        val status = card(b, "🏠", "Home Assistant")
        val live = ui.text("Warte auf Home Assistant …", 15f, gray)
        status.addView(live)
        val tick = object : Runnable {
            override fun run() {
                if (step != steps.size - 1 || isFinishing) return
                val connected = SatelliteService.current?.bridge?.connected == true
                live.text = if (connected) "✓ Verbunden. Das Gerät ist jetzt über Home Assistant steuerbar." else
                    if (linked) "Eingebunden, verbinde …" else "Warte auf Home Assistant …"
                live.setTextColor(if (connected) green else gray)
                main.postDelayed(this, 1000)
            }
        }
        main.postDelayed(tick, 1500)

        if (!linked && cfg.useEspHome) {
            status.addView(ui.text("HA meldet das Gerät meist von selbst: Einstellungen → Geräte & Dienste → „Neu entdeckt: ESPHome“ → Konfigurieren. Sonst ESPHome hinzufügen mit Host:", 14f))
            status.addView(ui.mono("${NetUtil.ipAddress(this)}  Port ${cfg.espHomePort}"))
            if (cfg.espHomeKey.isNotEmpty()) {
                status.addView(ui.text("Schlüssel (fragt HA ab):", 14f))
                status.addView(ui.mono(cfg.espHomeKey))
                status.addView(ui.button("Schlüssel kopieren") {
                    (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("key", cfg.espHomeKey))
                    Toast.makeText(this, "Kopiert", Toast.LENGTH_SHORT).show()
                })
            }
            status.addView(ui.text("Danach in den Optionen der Integration „Aktionen ausführen erlauben“ einschalten.", 13f, gray))
        }
        if (cfg.useMqtt) status.addView(ui.text("MQTT: Das Gerät erscheint über MQTT-Discovery als „${cfg.friendlyName}“.", 14f))

        val next = card(b, "💡", "Ideen für den Anfang")
        tips().forEach { next.addView(ui.text("• $it", 14f)) }

        b.addView(ui.spacer(12))
        b.addView(ui.button("Los geht's") {
            cfg.setupDone = true
            ha?.let { c -> Thread { c.logout() }.start() }
            ha = null
            WatchdogReceiver.schedule(this)
            startActivity(Intent(this, KioskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            finish()
        }.apply { textSize = 18f; setTypeface(typeface, Typeface.BOLD) })
    }

    private fun tips(): List<String> = buildList {
        if (Capability.ASSIST in caps) add("Sag „${wakeWordPhrase()}“ und frag nach dem Wetter oder stell einen Timer.")
        if (Capability.SOUND_EVENTS in caps) add("Blueprint „Geräusch erkannt“: Benachrichtigung bei Rauchmelder, Glasbruch oder Babyweinen.")
        if (Capability.POPUP in caps) add("Türklingel: Blueprint „Klingel-Popup“ zeigt das Kamerabild auf diesem Gerät.")
        if (Capability.BARCODE in caps) add("Leere Packung vor die Kamera halten: landet auf der Einkaufsliste (Blueprint).")
        if (Capability.DOOR_CONTACT in caps) add("Türkontakt: Magnet an die Tür, dann in HA „Türkontakt kalibrieren“ drücken.")
        if (Capability.PRESENCE in caps) add("Der Bildschirm geht an, wenn jemand davorsteht.")
        if (Capability.COMPUTE in caps) add("Blueprint „PV-Rechnen“ mit deinem Überschuss-Sensor anlegen.")
        add("Alle Einstellungen findest du in HA beim Gerät „${cfg.friendlyName}“.")
    }

    private fun wakeWordPhrase(): String = when (wakeWordId) {
        "hey_jarvis" -> "Hey Jarvis"
        "alexa" -> "Alexa"
        "hey_mycroft" -> "Hey Mycroft"
        else -> "Okay Nabu"
    }
}
