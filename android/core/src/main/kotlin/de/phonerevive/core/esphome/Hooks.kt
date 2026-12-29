package de.phonerevive.core.esphome

/** Kennung des Geräts gegenüber Home Assistant. */
data class DeviceIdentity(
    /** Hostname-artiger Name, z. B. "flur-panel" (max. 31 Zeichen, klein, Bindestriche). */
    val name: String,
    val friendlyName: String,
    /** Stabile Pseudo-MAC, z. B. "02:AB:CD:EF:01:23". HA nutzt sie als eindeutige ID. */
    val mac: String,
    val model: String,
    val manufacturer: String,
    val appVersion: String,
    val suggestedArea: String = "",
    /** Bluetooth-Adresse für den BLE-Proxy (darf eine Pseudo-Adresse sein). */
    val bluetoothMac: String = "",
)

/** Liefert JPEG-Bilder für die Kamera-Entity. */
fun interface CameraProvider {
    fun snapshotJpeg(): ByteArray?
}

/** Steuert den BLE-Scanner der Plattform. */
interface BleScannerControl {
    fun start(active: Boolean)
    fun stop()
}

class BleAdvertisement(val address: Long, val rssi: Int, val addressType: Int, val data: ByteArray)

/** Plattform-Seite des Sprach-Satelliten. */
interface VoiceSatelliteHandler {
    /** HA hat die Pipeline gestartet; ab jetzt Mikrofon-Audio per [EspHomeApiServer.sendVoiceAudio] senden. */
    fun onPipelineStarted()
    /** HA möchte, dass das Mikrofon stoppt (VAD-Ende, Fehler oder Pipeline-Ende). */
    fun onStopListening()
    fun onEvent(type: Int, data: Map<String, String>)
    /** HA möchte eine Durchsage abspielen; danach [EspHomeApiServer.announceFinished] aufrufen. */
    fun onAnnounce(mediaUrl: String, text: String, preannounceUrl: String, startConversation: Boolean)
}
