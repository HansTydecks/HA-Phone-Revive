package de.phonerevive.app.capability

import de.phonerevive.app.kiosk.KioskBus
import de.phonerevive.app.platform.Sounds
import de.phonerevive.core.entity.EntityKind
import de.phonerevive.core.entity.EntitySpec

/**
 * NFC-Tags antippen: löst in HA einen Tag-Scan aus (wie die Companion-App), sodass HA-Tags
 * und Automationen „Tag gescannt“ direkt funktionieren. Funktioniert, solange der Bildschirm an ist.
 */
class NfcCapability(sat: SatelliteContext) : AppCapability(sat) {
    private var lastId = ""
    private var lastAt = 0L

    override fun start() {
        registry.register(EntitySpec("nfc_tag", "Letzter NFC-Tag", EntityKind.TEXT_SENSOR, icon = "mdi:nfc-variant"), "")
        KioskBus.nfcTag = { id -> onTag(id) }
    }

    override fun stop() { KioskBus.nfcTag = null }

    private fun onTag(id: String) {
        val now = System.currentTimeMillis()
        if (id == lastId && now - lastAt < 3000) return // ein Tag liegt oft länger auf
        lastId = id; lastAt = now
        Sounds.done()
        registry.update("nfc_tag", id, force = true)
        // HA wertet "esphome.tag_scanned" als echten Tag-Scan (Tags-Liste, Trigger „Tag“)
        sat.bridge.fireEvent("esphome.tag_scanned", mapOf("tag_id" to id))
        sat.haEvent("nfc", mapOf("tag_id" to id))
    }
}
