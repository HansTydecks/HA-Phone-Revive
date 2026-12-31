package de.phonerevive.app

import android.content.Context
import android.os.Build
import android.util.Base64
import de.phonerevive.app.platform.AndroidStore
import de.phonerevive.core.profile.Capability
import de.phonerevive.core.profile.Profile
import java.security.SecureRandom
import java.util.Locale

/** Typisierter Zugriff auf alle Einstellungen der App. */
class Config(context: Context) {
    val store = AndroidStore(context.applicationContext)

    var setupDone: Boolean
        get() = store.getBool("setup.done", false)
        set(v) = store.putBool("setup.done", v)

    /** "esphome", "mqtt" oder "both" */
    var protocol: String
        get() = store.getString("net.protocol", "esphome")
        set(v) = store.putString("net.protocol", v)

    val useEspHome: Boolean get() = protocol == "esphome" || protocol == "both"
    val useMqtt: Boolean get() = protocol == "mqtt" || protocol == "both"

    var nodeName: String
        get() = store.getString("device.node", defaultNodeName())
        set(v) = store.putString("device.node", sanitizeNode(v))

    var friendlyName: String
        get() = store.getString("device.friendly", "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}")
        set(v) = store.putString("device.friendly", v.trim())

    /** Adresse von Home Assistant (vom Wizard gefunden), z. B. http://192.168.1.10:8123 */
    var haUrl: String
        get() = store.getString("ha.url", "")
        set(v) = store.putString("ha.url", v.trim().trimEnd('/'))

    var area: String
        get() = store.getString("device.area", "")
        set(v) = store.putString("device.area", v.trim())

    var espHomePort: Int
        get() = store.getInt("esphome.port", 6053)
        set(v) = store.putInt("esphome.port", v)

    /** Base64-PSK oder leer (unverschlüsselt). */
    var espHomeKey: String
        get() = store.getString("esphome.key", "")
        set(v) = store.putString("esphome.key", v.trim())

    var mqttHost: String
        get() = store.getString("mqtt.host", "")
        set(v) = store.putString("mqtt.host", v.trim())
    var mqttPort: Int
        get() = store.getInt("mqtt.port", 1883)
        set(v) = store.putInt("mqtt.port", v)
    var mqttUser: String
        get() = store.getString("mqtt.user", "")
        set(v) = store.putString("mqtt.user", v.trim())
    var mqttPassword: String
        get() = store.getString("mqtt.password", "")
        set(v) = store.putString("mqtt.password", v)

    var profile: Profile
        get() = Profile.fromId(store.getString("profile", Profile.WALL_PANEL.id))
        set(v) = store.putString("profile", v.id)

    var capabilities: Set<Capability>
        get() = store.getString("capabilities", "").split(',').mapNotNull { id -> Capability.values().firstOrNull { it.id == id } }.toSet()
        set(v) = store.putString("capabilities", v.joinToString(",") { it.id })

    fun has(c: Capability) = c in capabilities

    /** "web", "lite", "image" oder "blank" */
    var displayMode: String
        get() = store.getString("display.mode", "web")
        set(v) = store.putString("display.mode", v)

    var dashboardUrl: String
        get() = store.getString("display.url", "http://homeassistant.local:8123/")
        set(v) = store.putString("display.url", v.trim())

    var imageUrl: String
        get() = store.getString("display.image_url", "")
        set(v) = store.putString("display.image_url", v.trim())

    var imageRefreshSec: Int
        get() = store.getInt("display.image_refresh", 60)
        set(v) = store.putInt("display.image_refresh", v)

    /** Komma-getrennte HA-Entity-IDs für das Lite-Panel. */
    var panelEntities: String
        get() = store.getString("display.panel_entities", "")
        set(v) = store.putString("display.panel_entities", v.trim())

    /** Bildschirm-Timeout in Sekunden, 0 = immer an. */
    var screenTimeoutSec: Int
        get() = store.getInt("display.timeout", 0)
        set(v) = store.putInt("display.timeout", v)

    var adminPin: String
        get() = store.getString("admin.pin", "")
        set(v) = store.putString("admin.pin", v.trim())

    var lastCrash: String
        get() = store.getString("diag.last_crash", "")
        set(v) = store.putString("diag.last_crash", v)

    var updateUrl: String
        get() = store.getString("update.url", DEFAULT_UPDATE_URL)
        set(v) = store.putString("update.url", v.trim())

    var bootStart: Boolean
        get() = store.getBool("boot.start", true)
        set(v) = store.putBool("boot.start", v)

    var mjpegPort: Int
        get() = store.getInt("camera.mjpeg_port", 8080)
        set(v) = store.putInt("camera.mjpeg_port", v)

    var boincPassword: String
        get() = store.getString("boinc.rpc_password", "").ifEmpty { randomToken(16).also { store.putString("boinc.rpc_password", it) } }
        private set(v) = store.putString("boinc.rpc_password", v)

    /** HTTP-Proxy für BOINC ("host:port"), z. B. ein Squid-Add-on auf HA, das nur die Projekt-Server erlaubt. */
    var boincProxy: String
        get() = store.getString("boinc.proxy", "")
        set(v) = store.putString("boinc.proxy", v.trim())

    /** Stabile Pseudo-MAC (lokal verwaltet). HA nutzt sie als eindeutige Geräte-ID. */
    val pseudoMac: String
        get() = store.getString("device.mac", "").ifEmpty { randomMac().also { store.putString("device.mac", it) } }

    val bluetoothMac: String
        get() = store.getString("device.bt_mac", "").ifEmpty { randomMac().also { store.putString("device.bt_mac", it) } }

    companion object {
        /** Kein Standard aus dem Internet: Die Geräte hängen nur im Heimnetz. HA stellt die APK bereit
         *  (z. B. http://homeassistant.local:8123/local/phone_revive/update.json, siehe docs/UPDATES.md). */
        const val DEFAULT_UPDATE_URL = ""

        fun sanitizeNode(s: String): String {
            val translit = s.lowercase(Locale.ROOT).replace("ä", "ae").replace("ö", "oe").replace("ü", "ue").replace("ß", "ss")
            val norm = java.text.Normalizer.normalize(translit, java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
            val clean = norm.map { if (it in 'a'..'z' || it in '0'..'9') it else '-' }.joinToString("")
                .replace(Regex("-+"), "-").trim('-')
            return clean.take(31).ifEmpty { "phone-revive" }
        }

        fun defaultNodeName() = sanitizeNode("${Build.MODEL}-${Integer.toHexString(Build.MODEL.hashCode() and 0xFFF)}")

        fun randomMac(): String {
            val b = ByteArray(6).also { SecureRandom().nextBytes(it) }
            b[0] = ((b[0].toInt() and 0xFC) or 0x02).toByte() // lokal verwaltet, Unicast
            return b.joinToString(":") { String.format(Locale.ROOT, "%02X", it) }
        }

        fun newEspHomeKey(): String = Base64.encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) }, Base64.NO_WRAP)

        fun randomToken(n: Int): String {
            val chars = "abcdefghijkmnopqrstuvwxyz23456789"
            val r = SecureRandom()
            return (1..n).map { chars[r.nextInt(chars.length)] }.joinToString("")
        }
    }
}
