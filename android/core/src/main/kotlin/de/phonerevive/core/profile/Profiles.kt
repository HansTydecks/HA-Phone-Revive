package de.phonerevive.core.profile

/** Einzelne Fähigkeiten, die ein Gerät übernehmen kann. */
enum class Capability(val id: String, val label: String, val description: String) {
    DASHBOARD("dashboard", "Dashboard", "Zeigt ein HA-Dashboard (WebView) oder das Lite-Panel an"),
    SCREEN_CONTROL("screen", "Bildschirmsteuerung", "Bildschirm an/aus und Helligkeit aus HA"),
    CAMERA("camera", "Kamera", "Kamerabild für HA und MJPEG-Stream"),
    MOTION("motion", "Bewegungsmelder", "Bewegungserkennung über die Kamera"),
    SENSORS("sensors", "Sensoren", "Licht, Annäherung, Luftdruck, Erschütterung"),
    MEDIA("media", "Lautsprecher", "Medien, Durchsagen und Sprachausgabe (TTS)"),
    SOUND_LEVEL("sound_level", "Geräuschpegel", "Lautstärke im Raum als Sensor"),
    ASSIST("assist", "Sprachassistent", "Assist-Satellit (nur ESPHome)"),
    BLE_PROXY("ble_proxy", "Bluetooth-Proxy", "Leitet BLE-Geräte an HA weiter (nur ESPHome)"),
    IR("ir", "Infrarot-Sender", "Fernbedienung über den IR-Sender (falls vorhanden)"),
    COMPUTE("compute", "PV-Rechnen", "Rechnet bei PV-Überschuss für BOINC"),
    SOUND_EVENTS("sound_events", "Geräusch-Erkennung", "Rauchmelder, Glasbruch, Baby, Hund, Klingel … (alles auf dem Gerät)"),
    PRESENCE("presence", "Anwesenheit", "Erkennt Gesichter vor dem Gerät, Bildschirm geht an"),
    BARCODE("barcode", "Barcode-Scanner", "Strichcode/QR vor die Kamera halten, z. B. für die Einkaufsliste"),
    DOOR_CONTACT("door_contact", "Türkontakt", "Magnetsensor als Tür-/Fensterkontakt (Magnet an die Tür)"),
    NFC("nfc", "NFC-Tags", "NFC-Tags antippen, löst HA-Tag-Ereignisse aus"),
    SMS("sms", "SMS-Gateway", "SMS senden und empfangen über die SIM-Karte (ohne mobile Daten)"),
    INTERCOM("intercom", "Gegensprechen", "Sprachnachrichten von Raum zu Raum"),
    POPUP("popup", "Popups und Türklingel", "Hinweise, Kamerabild und Knöpfe auf dem Display"),
    BUTTONS("buttons", "Tasten und Gesten", "Lautstärketasten, Schütteln und Tippen als HA-Ereignisse"),
}

/** Einsatzzweck. Setzt die Startwerte der Fähigkeiten; alles bleibt später änderbar. */
enum class Profile(val id: String, val title: String, val description: String, val capabilities: Set<Capability>,
                   val screenOffByDefault: Boolean = false, val icon: String = "📱") {
    WALL_PANEL(
        "wall_panel", "Wandpanel", "Dashboard an der Wand, mit Sprachsteuerung, Popups und Geräusch-Erkennung",
        setOf(Capability.DASHBOARD, Capability.SCREEN_CONTROL, Capability.SENSORS, Capability.MEDIA, Capability.ASSIST,
            Capability.POPUP, Capability.BUTTONS, Capability.NFC, Capability.SOUND_EVENTS, Capability.PRESENCE),
        icon = "🖼️",
    ),
    WALL_PANEL_CAMERA(
        "wall_panel_camera", "Wandpanel mit Kamera", "Wie Wandpanel, zusätzlich Kamerabild und Bewegungsmelder",
        setOf(Capability.DASHBOARD, Capability.SCREEN_CONTROL, Capability.SENSORS, Capability.MEDIA, Capability.ASSIST,
            Capability.CAMERA, Capability.MOTION, Capability.PRESENCE, Capability.POPUP, Capability.BUTTONS, Capability.NFC, Capability.SOUND_EVENTS),
        icon = "📹",
    ),
    VOICE_SATELLITE(
        "voice_satellite", "Sprach-Satellit", "„Okay Nabu“ im Raum: Assist, Timer, Durchsagen, Musik, Gegensprechen",
        setOf(Capability.ASSIST, Capability.MEDIA, Capability.SCREEN_CONTROL, Capability.DASHBOARD, Capability.INTERCOM,
            Capability.SOUND_EVENTS, Capability.POPUP, Capability.BUTTONS),
        icon = "🎙️",
    ),
    KITCHEN(
        "kitchen", "Küchen-Assistent", "Timer per Sprache, Einkaufsliste per Barcode, Rezepte und Rauchmelder im Blick",
        setOf(Capability.ASSIST, Capability.MEDIA, Capability.DASHBOARD, Capability.SCREEN_CONTROL, Capability.BARCODE,
            Capability.CAMERA, Capability.POPUP, Capability.SOUND_EVENTS, Capability.BUTTONS, Capability.PRESENCE),
        icon = "🍳",
    ),
    DOOR_STATION(
        "door_station", "Eingang / Türstation", "Am Eingang: Kamera, Bewegung, Türkontakt, NFC-Tags, Gegensprechen",
        setOf(Capability.CAMERA, Capability.MOTION, Capability.PRESENCE, Capability.DOOR_CONTACT, Capability.NFC, Capability.INTERCOM,
            Capability.MEDIA, Capability.ASSIST, Capability.POPUP, Capability.DASHBOARD, Capability.SCREEN_CONTROL, Capability.SOUND_EVENTS),
        icon = "🚪",
    ),
    SECURITY_CAMERA(
        "security_camera", "Überwachung", "Bildschirm aus: Kamera, Bewegung, Glasbruch/Rauchmelder hören, Türkontakt",
        setOf(Capability.CAMERA, Capability.MOTION, Capability.SOUND_LEVEL, Capability.SOUND_EVENTS, Capability.DOOR_CONTACT, Capability.SCREEN_CONTROL),
        screenOffByDefault = true, icon = "🛡️",
    ),
    INFO_DISPLAY(
        "info_display", "Info-Display", "Eine feste Ansicht: Uhr, Kalender, Abfahrten, Bilderrahmen; an, wenn jemand hinsieht",
        setOf(Capability.DASHBOARD, Capability.SCREEN_CONTROL, Capability.SENSORS, Capability.POPUP, Capability.PRESENCE),
        icon = "🗓️",
    ),
    SENSOR_BOX(
        "sensor_box", "Sensor- und BLE-Box", "Bildschirm aus: Bluetooth-Proxy, Sensoren, Geräusche, SMS-Gateway",
        setOf(Capability.BLE_PROXY, Capability.SENSORS, Capability.SOUND_LEVEL, Capability.SOUND_EVENTS, Capability.DOOR_CONTACT,
            Capability.SMS, Capability.SCREEN_CONTROL),
        screenOffByDefault = true, icon = "📡",
    ),
    COMPUTE_NODE(
        "compute_node", "Rechenknoten", "Nur PV-Rechnen und Akkuschutz",
        setOf(Capability.COMPUTE, Capability.SCREEN_CONTROL),
        screenOffByDefault = true, icon = "☀️",
    );

    companion object {
        fun fromId(id: String?) = values().firstOrNull { it.id == id } ?: WALL_PANEL
    }
}

/** Was das Gerät technisch kann. Wird beim Start ermittelt. */
data class DeviceFeatures(
    val sdkInt: Int,
    val hasCamera: Boolean,
    val hasFrontCamera: Boolean,
    val hasMicrophone: Boolean,
    val hasBluetoothLe: Boolean,
    val hasIrEmitter: Boolean,
    val hasLightSensor: Boolean,
    val hasProximitySensor: Boolean,
    val hasPressureSensor: Boolean,
    val hasAccelerometer: Boolean,
    val hasFlash: Boolean,
    val hasRoot: Boolean,
    val isDeviceOwner: Boolean,
    val supportedAbis: List<String>,
    /** Chromium-Hauptversion der WebView (0 = unbekannt). */
    val webViewMajor: Int,
    val hasMagnetometer: Boolean = false,
    val hasNfc: Boolean = false,
    val hasTelephony: Boolean = false,
    val hasSpeaker: Boolean = true,
    val cpuCores: Int = 1,
) {
    /** Das HA-Frontend braucht eine halbwegs aktuelle WebView (Chromium ~ 90+). */
    val canRunHaFrontend: Boolean get() = webViewMajor >= 90

    fun supports(c: Capability): Boolean = when (c) {
        Capability.CAMERA, Capability.MOTION -> hasCamera
        Capability.ASSIST, Capability.SOUND_LEVEL, Capability.SOUND_EVENTS -> hasMicrophone
        Capability.INTERCOM -> hasMicrophone && hasSpeaker
        Capability.PRESENCE -> hasFrontCamera
        Capability.BARCODE -> hasCamera
        Capability.DOOR_CONTACT -> hasMagnetometer
        Capability.NFC -> hasNfc
        Capability.SMS -> hasTelephony
        Capability.BLE_PROXY -> hasBluetoothLe
        Capability.IR -> hasIrEmitter
        Capability.SENSORS -> hasLightSensor || hasProximitySensor || hasPressureSensor || hasAccelerometer
        // Die BOINC-Binärdateien sind für API 16 gebaut, laufen also auf allen unterstützten Versionen
        Capability.COMPUTE -> supportedAbis.any { it in BOINC_ABIS }
        else -> true
    }

    companion object {
        val BOINC_ABIS = setOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
    }
}

/** Startwerte aus Profil und Geräteausstattung. */
fun defaultCapabilities(profile: Profile, features: DeviceFeatures): Set<Capability> {
    val caps = profile.capabilities.filter { features.supports(it) }.toMutableSet()
    if (features.hasIrEmitter && Capability.DASHBOARD in caps) caps += Capability.IR
    return caps
}
