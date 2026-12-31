package de.phonerevive.app.wizard

import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import de.phonerevive.app.platform.Microphone
import de.phonerevive.app.ui.Ui
import de.phonerevive.app.voice.WakeWordDetector
import de.phonerevive.app.voice.WakeWords
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Kleine Tests im Wizard: Jede Karte zeigt, ob die Hardware da ist, und bietet einen Test an.
 * Ergebnisse landen in [results] (für die Zusammenfassung und die Vorschläge).
 */
class DeviceTests(private val act: Activity, private val ui: Ui) {
    private val main = Handler(Looper.getMainLooper())
    private val stoppers = ArrayList<() -> Unit>()
    /** Testergebnis je Test-ID: true = funktioniert, false = Problem. */
    val results = LinkedHashMap<String, Boolean>()
    var onResult: (() -> Unit)? = null
    /** Fragt eine Laufzeit-Berechtigung an und ruft danach [then] auf (true = erteilt). */
    var requestPermission: ((String, (Boolean) -> Unit) -> Unit)? = null

    private val green = 0xFF2E7D32.toInt()
    private val red = 0xFFC62828.toInt()
    private val gray = 0xFF78909C.toInt()

    fun stopAll() {
        stoppers.toList().forEach { runCatching { it() } }
        stoppers.clear()
        main.removeCallbacksAndMessages(null)
    }

    private fun result(id: String, ok: Boolean) { results[id] = ok; onResult?.invoke() }

    /** Karte mit Symbol, Titel, Status und Bereich für den Test. */
    fun card(icon: String, title: String, available: Boolean, detail: String): Pair<LinearLayout, LinearLayout> {
        val card = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
            background = GradientDrawable().apply { cornerRadius = ui.dp(10).toFloat(); setColor(if (available) 0xFFF1F8E9.toInt() else 0xFFF5F5F5.toInt()) }
        }
        val head = ui.row()
        head.addView(TextView(act).apply { text = Ui.clean(icon); textSize = 24f; setPadding(0, 0, ui.dp(10), 0) })
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(act).apply { text = title + if (available) "  ✓" else "  –"; textSize = 17f; setTextColor(if (available) Color.BLACK else gray) })
        col.addView(TextView(act).apply { text = detail; textSize = 13f; setTextColor(gray) })
        head.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(head)
        val area = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        card.addView(area)
        return card to area
    }

    private fun status(area: LinearLayout): TextView = TextView(act).apply { textSize = 15f; setPadding(0, ui.dp(4), 0, 0) }.also { area.addView(it) }

    private fun bar(area: LinearLayout): ProgressBar = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }.also {
        area.addView(it, LinearLayout.LayoutParams(-1, ui.dp(14)).apply { topMargin = ui.dp(4) })
    }

    private fun withPermission(perm: String, then: () -> Unit) {
        if (Build.VERSION.SDK_INT < 23 || act.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED) { then(); return }
        requestPermission?.invoke(perm) { ok -> if (ok) then() } ?: then()
    }

    // ---------- Lautsprecher ----------

    fun speaker(area: LinearLayout) {
        val st = status(area)
        val answers = ui.row().apply { visibility = View.GONE }
        answers.addView(ui.button("Ja, gehört") { st.text = "✓ Lautsprecher funktioniert"; st.setTextColor(green); answers.visibility = View.GONE; result("speaker", true) }, LinearLayout.LayoutParams(0, -2, 1f))
        answers.addView(ui.button("Nichts gehört") { st.text = "Lautstärke prüfen. Durchsagen und Sprachausgabe brauchen den Lautsprecher."; st.setTextColor(red); answers.visibility = View.GONE; result("speaker", false) }, LinearLayout.LayoutParams(0, -2, 1f))
        area.addView(ui.button("🔊 Testton abspielen") {
            val am = act.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (am.getStreamVolume(AudioManager.STREAM_MUSIC) < max / 2) am.setStreamVolume(AudioManager.STREAM_MUSIC, (max * 0.7).toInt(), 0)
            runCatching {
                val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 90)
                tg.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 1200)
                main.postDelayed({ runCatching { tg.release() } }, 1600)
            }
            st.text = "Hast du den Ton gehört?"; st.setTextColor(Color.BLACK)
            answers.visibility = View.VISIBLE
        })
        area.addView(answers)
    }

    // ---------- Mikrofon ----------

    fun microphone(area: LinearLayout) {
        val st = status(area)
        val b = bar(area).apply { visibility = View.GONE }
        var listener: Microphone.Listener? = null
        val btn = ui.button("🎤 Mikrofon testen") {}
        btn.setOnClickListener {
            if (listener != null) return@setOnClickListener
            withPermission(android.Manifest.permission.RECORD_AUDIO) {
                b.visibility = View.VISIBLE
                st.text = "Sprich etwas oder klatsche …"; st.setTextColor(Color.BLACK)
                var peak = -100.0
                val start = System.currentTimeMillis()
                val l = Microphone.Listener { pcm, len ->
                    val db = Microphone.dbfs(pcm, len)
                    peak = maxOf(peak, db)
                    main.post {
                        b.progress = ((db + 70) / 70 * 100).toInt().coerceIn(0, 100)
                        if (peak > -35 && results["mic"] != true) { st.text = "✓ Mikrofon funktioniert (Spitze ${peak.toInt()} dB)"; st.setTextColor(green); result("mic", true) }
                        else if (System.currentTimeMillis() - start > 10_000 && results["mic"] == null) { st.text = "Kaum etwas zu hören (${peak.toInt()} dB). Ist das Mikrofon verdeckt?"; st.setTextColor(red); result("mic", false) }
                    }
                }
                listener = l
                Microphone.add(l)
                val stop = { Microphone.remove(l); listener = null }
                stoppers += stop
                main.postDelayed({ stop(); b.visibility = View.GONE }, 15_000)
            }
        }
        area.addView(btn)
    }

    // ---------- Wake-Word ----------

    fun wakeWord(area: LinearLayout, onSelected: (String) -> Unit) {
        val st = status(area)
        val det: WakeWordDetector? = runCatching { WakeWords.create(act) }.getOrNull()
        if (det == null) { st.text = "Wake-Word auf dem Gerät nicht verfügbar; Home Assistant kann es übernehmen."; st.setTextColor(gray); return }
        st.text = "Erkennt: " + det.available.joinToString { "„${it.phrase}“" }
        val picks = det.available.map { it.id to it.phrase }
        var chosen = picks.first().first
        area.addView(ui.radioGroup(picks, chosen) { chosen = it; onSelected(it) })
        val b = bar(area).apply { visibility = View.GONE }
        var running = false
        area.addView(ui.button("🗣️ Wake-Word ausprobieren") {
            if (running) return@button
            withPermission(android.Manifest.permission.RECORD_AUDIO) {
                running = true
                det.active = listOf(chosen)
                val phrase = det.available.firstOrNull { it.id == chosen }?.phrase ?: ""
                st.text = "Sag jetzt deutlich „$phrase“ …"; st.setTextColor(Color.BLACK)
                b.visibility = View.VISIBLE
                det.start { w -> main.post { st.text = "✓ Erkannt: „${w.phrase}“"; st.setTextColor(green); result("wake", true) } }
                val levelTick = object : Runnable {
                    override fun run() {
                        val lvl = (det as? de.phonerevive.app.voice.MicroWakeWordDetector)?.level ?: 0f
                        b.progress = (lvl * 100).toInt()
                        if (running) main.postDelayed(this, 100)
                    }
                }
                main.post(levelTick)
                val stop = { running = false; det.stop() }
                stoppers += stop
                main.postDelayed({ stop(); b.visibility = View.GONE; if (results["wake"] != true) { st.text = "Nicht erkannt. Näher ran, lauter sprechen oder später in HA die Empfindlichkeit ändern."; st.setTextColor(red) } }, 20_000)
            }
        })
    }

    // ---------- Kamera ----------

    @Suppress("DEPRECATION")
    fun camera(area: LinearLayout, front: Boolean) {
        val st = status(area)
        val frame = FrameLayout(act).apply { visibility = View.GONE; setBackgroundColor(Color.BLACK) }
        area.addView(frame, LinearLayout.LayoutParams(-1, ui.dp(220)).apply { topMargin = ui.dp(6) })
        var cam: android.hardware.Camera? = null
        var useFront = front
        fun close() { runCatching { cam?.setFaceDetectionListener(null); cam?.stopFaceDetection() }; runCatching { cam?.stopPreview(); cam?.release() }; cam = null; frame.removeAllViews(); frame.visibility = View.GONE }
        fun open() {
            close()
            val id = (0 until android.hardware.Camera.getNumberOfCameras()).firstOrNull {
                val info = android.hardware.Camera.CameraInfo(); android.hardware.Camera.getCameraInfo(it, info)
                (info.facing == android.hardware.Camera.CameraInfo.CAMERA_FACING_FRONT) == useFront
            } ?: 0
            val c = runCatching { android.hardware.Camera.open(id) }.getOrNull()
            if (c == null) { st.text = "Kamera lässt sich nicht öffnen (von einer anderen App belegt?)"; st.setTextColor(red); result("camera", false); return }
            cam = c
            frame.visibility = View.VISIBLE
            val sv = SurfaceView(act)
            sv.holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(h: SurfaceHolder) {
                    runCatching {
                        c.setPreviewDisplay(h)
                        val info = android.hardware.Camera.CameraInfo(); android.hardware.Camera.getCameraInfo(id, info)
                        val rot = when (act.windowManager.defaultDisplay.rotation) { 1 -> 90; 2 -> 180; 3 -> 270; else -> 0 }
                        c.setDisplayOrientation(if (info.facing == android.hardware.Camera.CameraInfo.CAMERA_FACING_FRONT) (360 - (info.orientation + rot) % 360) % 360 else (info.orientation - rot + 360) % 360)
                        c.startPreview()
                        st.text = "✓ Kamera läuft"; st.setTextColor(green); result("camera", true)
                        if (c.parameters.maxNumDetectedFaces > 0) {
                            c.setFaceDetectionListener { faces, _ -> st.text = if (faces.isEmpty()) "✓ Kamera läuft · kein Gesicht" else "✓ Kamera läuft · ${faces.size} Gesicht(er) erkannt"; if (faces.isNotEmpty()) result("face", true) }
                            c.startFaceDetection()
                        }
                    }.onFailure { st.text = "Vorschau nicht möglich: ${it.message}"; st.setTextColor(red) }
                }
                override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hh: Int) {}
                override fun surfaceDestroyed(h: SurfaceHolder) {}
            })
            frame.addView(sv, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        }
        val row = ui.row()
        row.addView(ui.button("📷 Vorschau") { withPermission(android.Manifest.permission.CAMERA) { open() } }, LinearLayout.LayoutParams(0, -2, 1f))
        if (android.hardware.Camera.getNumberOfCameras() > 1) row.addView(ui.button("🔄 Wechseln") { useFront = !useFront; if (cam != null) open() }, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(ui.button("Stopp") { close() }, LinearLayout.LayoutParams(0, -2, 1f))
        area.addView(row)
        stoppers += { close() }
    }

    // ---------- Sensoren ----------

    fun sensors(area: LinearLayout) {
        val st = status(area)
        val sm = act.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val values = LinkedHashMap<Int, String>()
        val names = mapOf(Sensor.TYPE_LIGHT to "Licht", Sensor.TYPE_PROXIMITY to "Annäherung", Sensor.TYPE_ACCELEROMETER to "Lage",
            Sensor.TYPE_MAGNETIC_FIELD to "Magnetfeld", Sensor.TYPE_PRESSURE to "Luftdruck")
        val l = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                val v = e.values
                values[e.sensor.type] = when (e.sensor.type) {
                    Sensor.TYPE_LIGHT -> "${v[0].toInt()} lx"
                    Sensor.TYPE_PROXIMITY -> if (v[0] < minOf(e.sensor.maximumRange, 3f)) "nah" else "frei"
                    Sensor.TYPE_ACCELEROMETER -> "%.1f g".format(Math.sqrt((v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).toDouble()) / 9.81)
                    Sensor.TYPE_MAGNETIC_FIELD -> "%.0f µT".format(Math.sqrt((v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).toDouble()))
                    Sensor.TYPE_PRESSURE -> "%.0f hPa".format(v[0])
                    else -> ""
                }
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        val types = names.keys.filter { sm.getDefaultSensor(it) != null }
        if (types.isEmpty()) { st.text = "Keine Sensoren gefunden"; st.setTextColor(gray); return }
        var on = false
        area.addView(ui.button("📈 Live-Werte anzeigen") {
            if (on) return@button
            on = true
            types.forEach { sm.registerListener(l, sm.getDefaultSensor(it), SensorManager.SENSOR_DELAY_UI) }
            val tick = object : Runnable {
                override fun run() {
                    st.text = types.joinToString("\n") { "${names[it]}: ${values[it] ?: "…"}" } + "\n\nHand vor das Display halten oder einen Magneten nähern, um zu testen."
                    if (values.isNotEmpty()) results["sensors"] = true
                    if (on) main.postDelayed(this, 300)
                }
            }
            main.post(tick)
            stoppers += { on = false; sm.unregisterListener(l) }
        })
    }

    // ---------- Bluetooth ----------

    @Suppress("DEPRECATION", "MissingPermission")
    fun bluetooth(area: LinearLayout) {
        val st = status(area)
        val adapter: BluetoothAdapter? = (act.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (adapter == null) { area.removeView(st); return }
        area.addView(ui.button("📡 Nach BLE-Geräten suchen") {
            // targetSdk 28: Standort statt BLUETOOTH_SCAN, auch auf neuen Android-Versionen
            val perm = android.Manifest.permission.ACCESS_FINE_LOCATION
            withPermission(perm) {
                if (!adapter.isEnabled) { runCatching { adapter.enable() }; st.text = "Bluetooth wird eingeschaltet, gleich noch einmal tippen"; return@withPermission }
                val seen = HashSet<String>()
                val cb = BluetoothAdapter.LeScanCallback { d, _, _ -> synchronized(seen) { seen += d.address } }
                st.text = "Suche 8 Sekunden …"; st.setTextColor(Color.BLACK)
                if (runCatching { adapter.startLeScan(cb) }.getOrDefault(false) != true) { st.text = "Suche nicht möglich (Standort an?)"; st.setTextColor(red); return@withPermission }
                val stop = { runCatching { adapter.stopLeScan(cb) }; Unit }
                stoppers += stop
                main.postDelayed({
                    stop()
                    val n = synchronized(seen) { seen.size }
                    st.text = if (n > 0) "✓ $n Bluetooth-Geräte in Reichweite. Gut als Bluetooth-Proxy." else "Keine BLE-Geräte gefunden (oder keine in der Nähe)."
                    st.setTextColor(if (n > 0) green else gray)
                    result("ble", n > 0)
                }, 8000)
            }
        })
    }

    // ---------- NFC ----------

    fun nfc(area: LinearLayout) {
        val st = status(area)
        val nfc = runCatching { android.nfc.NfcAdapter.getDefaultAdapter(act) }.getOrNull()
        if (nfc == null) { st.text = "Kein NFC"; st.setTextColor(gray); return }
        if (!nfc.isEnabled) { st.text = "NFC ist ausgeschaltet (Einstellungen → NFC)"; st.setTextColor(red) }
        area.addView(ui.button("🏷️ NFC-Tag testen") {
            if (Build.VERSION.SDK_INT < 19) return@button
            st.text = "Tag an die Rückseite halten …"; st.setTextColor(Color.BLACK)
            runCatching {
                nfc.enableReaderMode(act, { tag ->
                    val id = tag.id.joinToString("") { "%02x".format(it) }
                    main.post { st.text = "✓ Tag gelesen: $id"; st.setTextColor(green); result("nfc", true) }
                }, android.nfc.NfcAdapter.FLAG_READER_NFC_A or android.nfc.NfcAdapter.FLAG_READER_NFC_B or android.nfc.NfcAdapter.FLAG_READER_NFC_F or
                    android.nfc.NfcAdapter.FLAG_READER_NFC_V or android.nfc.NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK, null)
                stoppers += { runCatching { nfc.disableReaderMode(act) } }
            }
        })
    }

    // ---------- Internet-Sperre ----------

    /** Prüft ohne Knopfdruck, ob das Gerät ins Internet kommt. */
    fun internetCheck(st: TextView) {
        st.text = "Prüfe Internet-Sperre …"; st.setTextColor(gray)
        Thread {
            val reachable = listOf("1.1.1.1" to 443, "8.8.8.8" to 53, "9.9.9.9" to 443).any { (ip, port) ->
                runCatching { Socket().use { it.connect(InetSocketAddress(ip, port), 2500) }; true }.getOrDefault(false)
            }
            main.post {
                results["offline"] = !reachable
                if (reachable) {
                    st.text = "${Ui.WARN} Dieses Gerät erreicht das Internet. Für mehr Sicherheit im Router sperren (eigenes WLAN/VLAN für IoT). Die App funktioniert komplett ohne Internet."
                    st.setTextColor(0xFFE65100.toInt())
                } else {
                    st.text = "✓ Kein Internet-Zugang: Das Gerät spricht nur mit dem Heimnetz. So soll es sein."
                    st.setTextColor(green)
                }
                onResult?.invoke()
            }
        }.start()
    }
}
