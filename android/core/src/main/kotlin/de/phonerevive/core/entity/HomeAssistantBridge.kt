package de.phonerevive.core.entity

/**
 * Rückkanal vom Gerät zu Home Assistant: Aktionen aufrufen und Zustände abonnieren.
 * Wird von den Transporten implementiert.
 */
interface HomeAssistantBridge {
    /** Ruft eine HA-Aktion auf, z. B. "switch.turn_on" mit {"entity_id": "switch.steckdose"}. */
    fun callAction(action: String, data: Map<String, String>): Boolean

    /** Abonniert den Zustand einer HA-Entity (optional ein Attribut). */
    fun subscribeState(entityId: String, attribute: String? = null, callback: (String) -> Unit)

    /**
     * Löst ein HA-Ereignis mit Daten aus (z. B. "esphome.phone_revive_sound"). Braucht anders als
     * [callAction] keine Freigabe „Aktionen erlauben“ in HA. Über MQTT landet es auf "<basis>/ha_event".
     */
    fun fireEvent(event: String, data: Map<String, String>): Boolean = false

    val connected: Boolean
}

/** Verteilt Aufrufe auf alle verbundenen Transporte. */
class CompositeBridge(private val bridges: List<HomeAssistantBridge>) : HomeAssistantBridge {
    override fun callAction(action: String, data: Map<String, String>): Boolean =
        bridges.filter { it.connected }.any { it.callAction(action, data) }

    override fun subscribeState(entityId: String, attribute: String?, callback: (String) -> Unit) {
        bridges.forEach { it.subscribeState(entityId, attribute, callback) }
    }

    override fun fireEvent(event: String, data: Map<String, String>): Boolean =
        bridges.filter { it.connected }.map { it.fireEvent(event, data) }.any { it }

    override val connected: Boolean get() = bridges.any { it.connected }
}
