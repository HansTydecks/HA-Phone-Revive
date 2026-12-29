package de.phonerevive.app

import de.phonerevive.core.entity.HomeAssistantBridge
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Zustände von HA-Entities, die das Gerät anzeigt (Lite-Panel). Jede Entity wird nur einmal
 * beim Transport abonniert, auch wenn die Oberfläche neu aufgebaut wird.
 */
class HaStateCache(private val bridge: HomeAssistantBridge) {
    data class Key(val entityId: String, val attribute: String?)

    private val values = ConcurrentHashMap<Key, String>()
    private val subscribed: MutableSet<Key> = java.util.Collections.newSetFromMap(ConcurrentHashMap<Key, Boolean>())
    private val listeners = CopyOnWriteArrayList<(Key, String) -> Unit>()

    fun watch(entityId: String, attribute: String? = null) {
        val k = Key(entityId, attribute)
        if (!subscribed.add(k)) return
        bridge.subscribeState(entityId, attribute) { v ->
            values[k] = v
            listeners.forEach { it(k, v) }
        }
    }

    fun get(entityId: String, attribute: String? = null): String? = values[Key(entityId, attribute)]

    fun addListener(l: (Key, String) -> Unit) = listeners.add(l)
    fun removeListener(l: (Key, String) -> Unit) = listeners.remove(l)

    fun call(action: String, entityId: String): Boolean = bridge.callAction(action, mapOf("entity_id" to entityId))
}
